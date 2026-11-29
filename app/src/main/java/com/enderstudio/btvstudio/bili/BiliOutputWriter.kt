package com.enderstudio.btvstudio.bili

import android.util.Log
import com.enderstudio.btvstudio.core.RootShell
import java.io.File

/** 转码完成后要一起落地的附加产物：字幕 / 弹幕 ASS / NFO */
data class BiliExtra(
    val seriesTitle: String,
    val episodeIndex: Int,
    val episodeTitle: String,
    val partName: String,
    val owner: String,
    val avid: Long,
    val bvid: String,
    val durationMs: Long,
    val qualityLabel: String,
    val codecName: String,
    val danmakuPath: String?,
    val subtitleFiles: List<String>,
    val wantDanmakuAss: Boolean,
    val wantNfo: Boolean
)

object BiliOutputWriter {

    private const val TAG = "BiliOutputWriter"

    fun write(outFile: File, extra: BiliExtra) {
        val dir = outFile.parentFile ?: return
        val base = outFile.nameWithoutExtension
        try {
            writeSubtitles(dir, base, extra)
            writeDanmaku(dir, base, extra)
            if (extra.wantNfo) writeNfo(dir, base, extra)
        } catch (e: Exception) {
            Log.w(TAG, "附加产物写入失败", e)
        }
    }

    private fun writeSubtitles(dir: File, base: String, extra: BiliExtra) {
        extra.subtitleFiles.forEach { path ->
            val lower = path.lowercase()
            val text = RootShell.readText(path, 4 * 1024 * 1024) ?: return@forEach
            when {
                lower.endsWith(".srt") -> File(dir, "$base.srt").writeText(text)
                lower.endsWith(".ass") -> File(dir, "$base.ass").writeText(text)
                lower.endsWith(".json") -> {
                    val srt = SubtitleTool.jsonToSrt(text) ?: return@forEach
                    File(dir, "$base.srt").writeText(srt)
                }
            }
        }
    }

    private fun writeDanmaku(dir: File, base: String, extra: BiliExtra) {
        if (!extra.wantDanmakuAss) return
        val path = extra.danmakuPath ?: return
        val xml = RootShell.readText(path, 8 * 1024 * 1024) ?: return
        DanmakuToAss.convert(xml, File(dir, "$base.danmaku.ass"))
    }

    private fun writeNfo(dir: File, base: String, extra: BiliExtra) {
        val runtimeMin = (extra.durationMs / 60000.0).let { if (it > 0) it else 0.0 }
        val nfo = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
            append("<episodedetails>\n")
            append("  <title>").append(xml(extra.episodeTitle)).append("</title>\n")
            append("  <showtitle>").append(xml(extra.seriesTitle)).append("</showtitle>\n")
            append("  <season>1</season>\n")
            append("  <episode>").append(extra.episodeIndex).append("</episode>\n")
            append("  <plot>").append(xml(extra.partName)).append("</plot>\n")
            append("  <runtime>").append(String.format("%.1f", runtimeMin)).append("</runtime>\n")
            append("  <studio>").append(xml(extra.owner)).append("</studio>\n")
            append("  <genre>bilibili</genre>\n")
            append("  <uniqueid type=\"bilibili\" default=\"true\">")
                .append(if (extra.bvid.isNotBlank()) extra.bvid else extra.avid.toString())
                .append("</uniqueid>\n")
            append("  <fileinfo>\n    <streamdetails>\n      <video>\n")
            append("        <codec>").append(xml(extra.codecName)).append("</codec>\n")
            append("      </video>\n    </streamdetails>\n  </fileinfo>\n")
            append("</episodedetails>\n")
        }
        File(dir, "$base.nfo").writeText(nfo)
    }

    private fun xml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
}
