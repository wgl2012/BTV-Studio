package com.enderstudio.btvstudio.core

import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * 从 B 站缓存目录里的 entry.json 里取标题，取不到再依次往上找。
 * 其它来源的 m4s 直接返回 null。
 */
object TitleResolver {

    fun resolve(dir: String): String? {
        var d = dir
        repeat(4) {
            val entry = File(d, "entry.json")
            if (entry.isFile && entry.length() in 1..2_000_000) {
                val title = parse(entry)
                if (!title.isNullOrBlank()) return title
            }
            if (!d.contains('/')) return null
            d = d.substringBeforeLast('/')
            if (d.count { it == '/' } < 3) return null
        }
        return null
    }

    private fun parse(file: File): String? {
        return try {
            val json = JSONObject(file.readText())
            val part = json.optJSONObject("page_data")?.optString("part").orEmpty()
            val title = json.optString("title").orEmpty()
            when {
                part.isNotBlank() && title.isNotBlank() && !part.contains(title) -> "$title - $part"
                part.isNotBlank() -> part
                title.isNotBlank() -> title
                else -> null
            }
        } catch (e: Exception) {
            Log.w("TitleResolver", "entry.json 解析失败: ${file.path}", e)
            null
        }
    }
}

/**
 * 把一堆 m4s 按目录 + 文件名分组，配成「视频 + 音频」一集一集的形式。
 *
 * 兼容常见命名：
 *  - video.m4s / audio.m4s
 *  - 123456-1-30080.m4s（视频）/ 123456-1-30280.m4s（音频）
 *  - xxx-video.m4s / xxx-audio.m4s
 *  - 单文件同时含视频与音频（直接转封装）
 */
object Pairer {

    private val trailingStreamId = Regex("^(.*?)[-_](\\d{2,6})$")
    private val roleSuffix = Regex("(?i)[-_ .]?(video|audio|vide|aud|v|a)$")

    fun keyOf(name: String): String {
        var n = name.substringBeforeLast('.')
        trailingStreamId.matchEntire(n)?.let { m ->
            val base = m.groupValues[1]
            if (base.isNotBlank()) n = base
        }
        n = n.replace(roleSuffix, "")
        return n.trim().lowercase()
    }

    fun build(files: List<MediaFile>): List<PairItem> {
        val result = mutableListOf<PairItem>()
        files.groupBy { it.dir }.forEach { (dir, group) ->
            val title = TitleResolver.resolve(dir)
            val muxed = group.filter { it.isMuxed }
            val videos = group.filter { it.hasVideo && !it.isMuxed }
            val audios = group.filter { it.hasAudio && !it.hasVideo }

            muxed.sortedBy { it.name }.forEach { f ->
                result += itemOf(title, dir, f.path, null, f.size, 0)
            }

            val usedAudio = mutableSetOf<String>()
            val unmatchedVideos = mutableListOf<MediaFile>()
            videos.sortedBy { it.name }.forEach { v ->
                val key = keyOf(v.name)
                val best = audios
                    .filter { it.path !in usedAudio && keyOf(it.name) == key }
                    .maxByOrNull { it.size }
                if (best != null) {
                    usedAudio += best.path
                    result += itemOf(title, dir, v.path, best.path, v.size, best.size)
                } else {
                    unmatchedVideos += v
                }
            }

            val leftoverAudios = audios.filter { it.path !in usedAudio }.sortedBy { it.name }
            if (unmatchedVideos.isNotEmpty() && leftoverAudios.isNotEmpty()) {
                val vids = unmatchedVideos.sortedBy { it.name }
                if (vids.size == leftoverAudios.size) {
                    vids.forEachIndexed { i, v ->
                        val a = leftoverAudios[i]
                        result += itemOf(title, dir, v.path, a.path, v.size, a.size)
                    }
                } else {
                    // 数量对不上：只保留视频，交给用户手动确认
                    vids.forEach { v ->
                        result += itemOf(title, dir, v.path, null, v.size, 0)
                    }
                }
            } else {
                unmatchedVideos.forEach { v ->
                    result += itemOf(title, dir, v.path, null, v.size, 0)
                }
            }
        }
        return result.sortedWith(compareBy({ it.dir }, { it.title }))
    }

    private fun itemOf(
        title: String?, dir: String, video: String?, audio: String?, vsize: Long, asize: Long
    ): PairItem {
        val fallbackName = (video ?: audio ?: "output").substringAfterLast('/').substringBeforeLast('.')
        val baseTitle = title ?: fallbackName
        val display = if (title != null && audio != null) baseTitle else baseTitle
        return PairItem(
            id = (video ?: audio ?: dir + baseTitle) + "#" + System.nanoTime(),
            title = FormatUtil.sanitizeFileName(display),
            videoPath = video,
            audioPath = audio,
            videoSize = vsize,
            audioSize = asize,
            dir = dir,
            outName = FormatUtil.sanitizeFileName(display)
        )
    }
}
