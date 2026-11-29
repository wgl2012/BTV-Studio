package com.enderstudio.btvstudio.core

/** 磁盘上的一个候选媒体文件 */
data class MediaFile(
    val path: String,
    val size: Long,
    val hasVideo: Boolean,
    val hasAudio: Boolean
) {
    val name: String get() = path.substringAfterLast('/')
    val dir: String get() = if (path.contains('/')) path.substringBeforeLast('/') else ""

    /** 单文件内同时含视频和音频，可直接转封装 */
    val isMuxed: Boolean get() = hasVideo && hasAudio
}

/** 配对后的一集影片：视频 + 音频（可能缺一） */
data class PairItem(
    val id: String,
    val title: String,
    val videoPath: String?,
    val audioPath: String?,
    val videoSize: Long,
    val audioSize: Long,
    val dir: String,
    var selected: Boolean = true,
    var outName: String = title
) {
    val hasVideo: Boolean get() = videoPath != null
    val hasAudio: Boolean get() = audioPath != null
    val complete: Boolean get() = videoPath != null && audioPath != null
    val totalSize: Long get() = videoSize + audioSize

    val summary: String
        get() {
            val sb = StringBuilder()
            if (videoPath != null) sb.append("视频 ").append(FormatUtil.size(videoSize))
            if (audioPath != null) {
                if (sb.isNotEmpty()) sb.append("  ·  ")
                sb.append("音频 ").append(FormatUtil.size(audioSize))
            }
            if (videoPath == null && audioPath == null) sb.append("无轨道")
            return sb.toString()
        }
}

object FormatUtil {
    fun size(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.size - 1) {
            v /= 1024
            i++
        }
        return if (i == 0) "${bytes} B" else String.format("%.2f %s", v, units[i])
    }

    fun duration(ms: Long): String {
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    /** 剩余时间（秒）转成人话 */
    fun eta(seconds: Double): String {
        if (seconds.isNaN() || seconds <= 0) return "—"
        val total = seconds.toLong()
        return when {
            total < 60 -> "${total} 秒"
            total < 3600 -> "${total / 60} 分 ${total % 60} 秒"
            else -> "${total / 3600} 小时 ${(total % 3600) / 60} 分"
        }
    }

    fun sanitizeFileName(raw: String): String {
        var s = raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_").trim()
        s = s.trimEnd('.', ' ')
        if (s.isEmpty()) s = "output"
        if (s.length > 80) s = s.substring(0, 80)
        return s
    }
}
