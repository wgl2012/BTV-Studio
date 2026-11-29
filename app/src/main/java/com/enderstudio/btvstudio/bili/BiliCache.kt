package com.enderstudio.btvstudio.bili

import android.util.Log
import com.enderstudio.btvstudio.core.FormatUtil
import com.enderstudio.btvstudio.core.M4sProbe
import com.enderstudio.btvstudio.core.MediaFile
import com.enderstudio.btvstudio.core.RootShell
import org.json.JSONObject
import java.io.File

/**
 * B 站（含 HD 版）离线缓存解析。
 *
 * 已验证的真实结构：
 * ```
 * download/
 * └── <avid>/                      # 一个投稿（合集会在这里聚合成多个 c_ 目录）
 *     ├── entry.json?              # 顶层可能没有
 *     └── c_<cid>/                 # 一个分P
 *         ├── entry.json           # 本P元数据：title / page_data.page / part / owner / 时长
 *         ├── danmaku.xml          # 弹幕
 *         └── <清晰度>/            # 例：16 = 360P
 *             ├── video.m4s
 *             ├── audio.m4s
 *             └── index.json       # DASH 元数据：codecid / 宽高 / 帧率 / 大小
 * ```
 *
 * 顺序一律以 entry.json 的 `page_data.page` 为准，绝不按文件夹名字排序
 * （c_31634360785 和 c_31634295890 的字典序就是反的）。
 */
object BiliCache {

    private const val TAG = "BiliCache"

    data class Episode(
        val cid: String,
        val dir: String,
        val page: Int,
        val partName: String,
        val videoPath: String?,
        val audioPath: String?,
        val videoSize: Long,
        val audioSize: Long,
        val durationMs: Long,
        val qualityLabel: String,
        val width: Int,
        val height: Int,
        val codecId: Int,
        val danmakuPath: String?,
        val subtitleFiles: List<String>,
        val hasVideo: Boolean,
        val hasAudio: Boolean
    ) {
        val totalSize: Long get() = videoSize + audioSize
        val codecName: String
            get() = when (codecId) {
                7 -> "H.264"
                12 -> "HEVC"
                13 -> "AV1"
                else -> "未知编码"
            }
        val aiSummary: String
            get() = buildString {
                append("P$page")
                append(" · ")
                append(qualityLabel.ifBlank { "${width}×$height" })
                if (width > 0) append(" · ${width}×$height")
                append(" · ")
                append(codecName)
                if (durationMs > 0) append(" · ").append(FormatUtil.duration(durationMs))
                if (danmakuPath != null) append(" · 含弹幕")
            }
    }

    data class Series(
        val dir: String,
        val title: String,
        val owner: String,
        val avid: Long,
        val bvid: String,
        val episodes: List<Episode>
    ) {
        val totalSize: Long get() = episodes.sumOf { it.totalSize }
    }

    class NoRootException : Exception("读取 Android/data 下的缓存需要 root 权限")

    private data class EntryMeta(
        val title: String,
        val part: String,
        val page: Int,
        val avid: Long,
        val bvid: String,
        val owner: String,
        val durationMs: Long,
        val qualityLabel: String
    )

    /** 默认候选根目录（普通版 + HD 版） */
    val DEFAULT_ROOTS = listOf(
        "/storage/emulated/0/Android/data/tv.danmaku.bilibilihd/download",
        "/storage/emulated/0/Android/data/tv.danmaku.bili/download"
    )

    fun scan(
        root: String,
        cacheDir: File,
        onProgress: (String) -> Unit,
        isCanceled: () -> Boolean
    ): List<Series> {
        if (!RootShell.detect()) throw NoRootException()
        val esc = RootShell.escape(root)
        onProgress("枚举缓存文件…")
        val findCmd = "find '$esc' -type f \\( -name '*.m4s' -o -name 'entry.json' " +
                "-o -name 'danmaku.xml' -o -name 'index.json' -o -name '*.srt' -o -name '*.ass' " +
                "-o -name '*subtitle*.json' \\) 2>/dev/null"
        val all = RootShell.exec(findCmd, 300_000).output.lineSequence()
            .filter { it.isNotBlank() }
            .toList()
        if (all.isEmpty()) {
            onProgress("没有找到缓存文件")
            return emptyList()
        }
        onProgress("发现 ${all.size} 个文件，读取元数据…")

        val m4sList = all.filter { it.lowercase().endsWith(".m4s") }
        val jsonList = all.filter { it.endsWith("/entry.json") || it.endsWith("/index.json") }
        val danmakuList = all.filter { it.endsWith("/danmaku.xml") }
        val subtitleList = all.filter {
            it.lowercase().endsWith(".srt") || it.lowercase().endsWith(".ass") ||
                    (it.lowercase().endsWith(".json") && it.lowercase().contains("subtitle") &&
                            !it.endsWith("/entry.json") && !it.endsWith("/index.json"))
        }

        val jsonDir = File(cacheDir, "bili_json").apply { mkdirs() }
        val texts = HashMap<String, String>()
        jsonList.chunked(40).forEach { batch ->
            if (isCanceled()) return emptyList()
            RootShell.readBatch(batch, jsonDir, 300_000).forEach { item ->
                item.headFile?.let { f ->
                    runCatching { texts[item.path] = f.readText() }
                    f.delete()
                }
            }
        }

        onProgress("识别 m4s 轨道…")
        val headsDir = File(cacheDir, "bili_heads").apply { mkdirs() }
        val media = mutableListOf<MediaFile>()
        var done = 0
        m4sList.chunked(40).forEach { batch ->
            if (isCanceled()) return emptyList()
            RootShell.readBatch(batch, headsDir, 128_000).forEach { item ->
                val info = item.headFile?.let {
                    runCatching { M4sProbe.probe(it.path) }.getOrElse { M4sProbe.TrackInfo() }
                }
                val name = item.path.substringAfterLast('/').lowercase()
                val hasVideo = info?.ok == true && info.hasVideo
                val hasAudio = info?.ok == true && info.hasAudio
                if (hasVideo || hasAudio) {
                    media += MediaFile(item.path, item.size, hasVideo, hasAudio)
                } else {
                    // 兜底：文件命名
                    when {
                        name.contains("video") -> media += MediaFile(item.path, item.size, true, false)
                        name.contains("audio") -> media += MediaFile(item.path, item.size, false, true)
                    }
                }
                item.headFile?.delete()
            }
            done += batch.size
            onProgress("识别 $done/${m4sList.size}…")
        }
        jsonDir.delete()
        headsDir.delete()

        val seriesRoot = root.trimEnd('/')
        val episodes = mutableListOf<Episode>()
        // 每个 c_<cid> 目录一集
        val cDirs = media.mapNotNull { it.dir }.distinct().mapNotNull { dir ->
            when {
                // m4s 直接躺在 c_ 目录里
                dir.substringAfterLast('/').startsWith("c_") -> dir
                // 常规：m4s 在清晰度子目录里，上一级才是 c_<cid>
                dir.substringBeforeLast('/').substringAfterLast('/').startsWith("c_") -> dir.substringBeforeLast('/')
                else -> null
            }
        }.distinct()

        for (cDir in cDirs) {
            if (isCanceled()) break
            val filesInC = media.filter { it.dir == cDir || it.dir.startsWith("$cDir/") }
            if (filesInC.isEmpty()) continue
            // 一个 c_ 目录下可能有多档清晰度，取总体积最大的一档
            val bestDir = filesInC.groupBy { it.dir }
                .maxByOrNull { (_, list) -> list.sumOf { it.size } }?.key ?: cDir
            val candidates = filesInC.filter { it.dir == bestDir }
            val video = candidates.filter { it.hasVideo }.maxByOrNull { it.size }
            val audio = candidates.filter { it.hasAudio && !it.hasVideo }.maxByOrNull { it.size }

            val meta = readMeta(texts, cDir, seriesRoot)
            val indexJson = texts["$bestDir/index.json"]
            val (w, h, codecId) = parseIndex(indexJson)
            val cid = cDir.substringAfterLast('/').removePrefix("c_")

            episodes += Episode(
                cid = cid,
                dir = cDir,
                page = meta.page,
                partName = meta.part,
                videoPath = video?.path,
                audioPath = audio?.path ?: video?.takeIf { it.isMuxed }?.path,
                videoSize = video?.size ?: 0L,
                audioSize = audio?.size ?: 0L,
                durationMs = meta.durationMs,
                qualityLabel = meta.qualityLabel,
                width = w,
                height = h,
                codecId = codecId,
                danmakuPath = danmakuList.firstOrNull { it.substringBeforeLast('/') == cDir },
                subtitleFiles = subtitleList.filter { it.startsWith("$cDir/") },
                hasVideo = video != null,
                hasAudio = audio != null || video?.isMuxed == true
            )
        }

        // 聚合：第一层目录 = 一个投稿/合集
        val groups = episodes.groupBy { relTop(it.dir, seriesRoot) }
        val series = groups.map { (top, eps) ->
            val sorted = eps.sortedWith(compareBy({ it.page }, { it.cid.toLongOrNull() ?: 0L }))
            val first = sorted.first()
            val title = readMeta(texts, first.dir, seriesRoot).title.ifBlank { "未命名合集_$top" }
            Series(
                dir = "$seriesRoot/$top",
                title = title,
                owner = readMeta(texts, first.dir, seriesRoot).owner,
                avid = readMeta(texts, first.dir, seriesRoot).avid,
                bvid = readMeta(texts, first.dir, seriesRoot).bvid,
                episodes = sorted
            )
        }.sortedBy { it.dir }
        Log.i(TAG, "解析出 ${series.size} 个合集 / ${episodes.size} 个分P")
        onProgress("解析完成：${series.size} 个合集，共 ${episodes.size} 个分 P")
        return series
    }

    private fun relTop(dir: String, root: String): String {
        val rel = dir.removePrefix("$root/")
        return rel.substringBefore('/')
    }

    /** 从 c_ 目录自身的 entry.json 读；没有就往上一层找 */
    private fun readMeta(texts: Map<String, String>, cDir: String, root: String): EntryMeta {
        var dir = cDir
        repeat(3) {
            val text = texts["$dir/entry.json"]
            if (text != null) return parseEntry(text)
            if (dir == root || !dir.contains('/')) return@repeat
            dir = dir.substringBeforeLast('/')
        }
        return EntryMeta("", "", 0, 0L, "", "", 0L, "")
    }

    private fun parseEntry(text: String): EntryMeta {
        return try {
            val json = JSONObject(text)
            val pageData = json.optJSONObject("page_data")
            val page = pageData?.optInt("page", 0) ?: 0
            val part = pageData?.optString("part").orEmpty()
            EntryMeta(
                title = json.optString("title"),
                part = part,
                page = page,
                avid = json.optLong("avid", 0L),
                bvid = json.optString("bvid"),
                owner = json.optString("owner_name"),
                durationMs = json.optLong("total_time_milli", 0L),
                qualityLabel = json.optString("quality_pithy_description")
            )
        } catch (e: Exception) {
            Log.w(TAG, "entry.json 解析失败", e)
            EntryMeta("", "", 0, 0L, "", "", 0L, "")
        }
    }

    private fun parseIndex(text: String?): Triple<Int, Int, Int> {
        if (text == null) return Triple(0, 0, 0)
        return try {
            val json = JSONObject(text)
            val v = json.optJSONArray("video")?.optJSONObject(0)
            Triple(
                v?.optInt("width", 0) ?: 0,
                v?.optInt("height", 0) ?: 0,
                v?.optInt("codecid", 0) ?: 0
            )
        } catch (e: Exception) {
            Triple(0, 0, 0)
        }
    }

    /** 诊断：把目录树 + entry.json 关键字段导成文本，方便核对真实结构 */
    fun diagnose(root: String, outFile: File): String {
        if (!RootShell.detect()) throw NoRootException()
        val sb = StringBuilder()
        sb.append("B站缓存结构诊断\n根目录：").append(root).append("\n\n")
        val tree = RootShell.exec("find '${RootShell.escape(root)}' -maxdepth 3 2>/dev/null | head -300", 60_000)
        sb.append("=== 目录树（前 300 行）===\n").append(tree.output).append("\n")
        val entries = RootShell.exec(
            "find '${RootShell.escape(root)}' -type f -name 'entry.json' 2>/dev/null | head -20", 60_000
        ).output.lineSequence().filter { it.isNotBlank() }.toList()
        entries.forEach { p ->
            sb.append("=== $p ===\n")
            RootShell.readText(p)?.let { sb.append(it.take(4000)).append("\n") }
        }
        outFile.parentFile?.mkdirs()
        outFile.writeText(sb.toString())
        return outFile.absolutePath
    }
}
