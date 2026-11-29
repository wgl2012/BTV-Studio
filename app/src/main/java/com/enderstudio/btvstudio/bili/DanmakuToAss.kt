package com.enderstudio.btvstudio.bili

import android.util.Log
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.util.Locale

/**
 * danmaku.xml → ASS 弹幕字幕。
 *
 * B 站 danmaku.xml 的 p 属性：time, mode, size, color, timestamp, pool, uid, rowid
 * mode：1/2/3 滚动，4 底部，5 顶部，6 逆向，7/8 高级弹幕（跳过）
 */
object DanmakuToAss {

    private const val TAG = "DanmakuToAss"
    private const val PLAY_W = 1920
    private const val PLAY_H = 1080
    private const val FONT_SIZE = 48
    private const val SCROLL_SECONDS = 9.0
    private const val STATIC_SECONDS = 4.0

    private data class Item(val time: Double, val mode: Int, val color: Int, val text: String)

    fun convert(xmlText: String, outFile: File): Boolean {
        val items = parse(xmlText)
        if (items.isEmpty()) return false
        val sb = StringBuilder(1024 * 64)
        sb.append(
            """
            [Script Info]
            ScriptType: v4.00+
            PlayResX: $PLAY_W
            PlayResY: $PLAY_H
            WrapStyle: 2
            ScaledBorderAndShadow: yes
            Collisions: Normal

            [V4+ Styles]
            Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
            Style: Danmaku,Microsoft YaHei,$FONT_SIZE,&H00FFFFFF,&H00FFFFFF,&H00000000,&H80000000,0,0,0,0,100,100,0,0,1,2,1,7,0,0,0,1

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text

            """.trimIndent()
        )
        sb.append('\n')

        val laneFreeAt = DoubleArray(14) { 0.0 }
        val bottomFreeAt = DoubleArray(4) { 0.0 }
        items.sortedBy { it.time }.forEach { item ->
            val text = escape(item.text)
            if (text.isBlank()) return@forEach
            val color = colorTag(item.color)
            val widthEst = estimateWidth(text)
            when (item.mode) {
                4 -> {
                    val lane = pickLane(bottomFreeAt, item.time, 0.0)
                    val y = PLAY_H - 60 - lane * (FONT_SIZE + 10)
                    bottomFreeAt[lane] = item.time + STATIC_SECONDS
                    val body = if (color.isEmpty()) "{\\an2\\pos(${PLAY_W / 2},$y)}$text"
                    else "{\\an2\\c$color\\pos(${PLAY_W / 2},$y)}$text"
                    sb.append(dialogue(item.time, item.time + STATIC_SECONDS, body))
                }

                5 -> {
                    val lane = pickLane(laneFreeAt, item.time, 0.0)
                    val y = 20 + lane * (FONT_SIZE + 6)
                    laneFreeAt[lane] = item.time + STATIC_SECONDS
                    val start = item.time
                    val end = start + STATIC_SECONDS
                    val body = if (color.isEmpty()) "{\\an8\\pos(${PLAY_W / 2},$y)}$text"
                    else "{\\an8\\c$color\\pos(${PLAY_W / 2},$y)}$text"
                    sb.append(dialogue(start, end, body))
                }

                6 -> {
                    val lane = pickLane(laneFreeAt, item.time, widthEst)
                    val y = 20 + lane * (FONT_SIZE + 6)
                    laneFreeAt[lane] = item.time + SCROLL_SECONDS
                    val body = "{\\move(${-widthEst},$y,${PLAY_W},$y)" +
                            (if (color.isEmpty()) "" else "\\c$color") + "}$text"
                    sb.append(dialogue(item.time, item.time + SCROLL_SECONDS, body))
                }

                else -> {
                    val lane = pickLane(laneFreeAt, item.time, widthEst)
                    val y = 20 + lane * (FONT_SIZE + 6)
                    laneFreeAt[lane] = item.time + SCROLL_SECONDS
                    val body = "{\\move($PLAY_W,$y,${-widthEst},$y)" +
                            (if (color.isEmpty()) "" else "\\c$color") + "}$text"
                    sb.append(dialogue(item.time, item.time + SCROLL_SECONDS, body))
                }
            }
        }

        outFile.parentFile?.mkdirs()
        outFile.writeText(sb.toString())
        Log.i(TAG, "弹幕转 ASS 完成：${items.size} 条 → ${outFile.name}")
        return true
    }

    private fun pickLane(laneFreeAt: DoubleArray, time: Double, width: Double): Int {
        // 优先找已经空出来的轨道，且尽量不让同屏文字重叠
        var best = 0
        var bestScore = Double.MAX_VALUE
        for (i in laneFreeAt.indices) {
            val free = laneFreeAt[i] - time
            if (free <= 0) return i
            if (free < bestScore) {
                bestScore = free
                best = i
            }
        }
        return best
    }

    private fun dialogue(start: Double, end: Double, text: String): String =
        String.format(Locale.US, "Dialogue: 0,%s,%s,Danmaku,,0,0,0,,%s\n", ts(start), ts(end), text)

    private fun ts(sec: Double): String {
        val total = sec.coerceAtLeast(0.0)
        val h = (total / 3600).toInt()
        val m = ((total % 3600) / 60).toInt()
        val s = total % 60
        return String.format(Locale.US, "%d:%02d:%05.2f", h, m, s)
    }

    private fun colorTag(color: Int): String {
        if (color == 0xFFFFFF || color == 16777215) return ""
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return String.format(Locale.US, "&H%02X%02X%02X&", b, g, r)
    }

    private fun estimateWidth(text: String): Double {
        var w = 0.0
        text.forEach { c ->
            w += if (c.code < 128) FONT_SIZE * 0.55 else FONT_SIZE.toDouble()
        }
        return w.coerceAtLeast(40.0)
    }

    private fun escape(raw: String): String {
        var s = raw.replace("\r", "").replace("\n", " ")
        s = s.replace("\\", "\\\\").replace("{", "\\{").replace("}", "\\}")
        return s.trim()
    }

    private fun parse(xml: String): List<Item> {
        val out = mutableListOf<Item>()
        try {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(StringReader(xml))
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "d") {
                    val p = parser.getAttributeValue(null, "p")
                    val text = parser.nextText()
                    if (p != null && text.isNotBlank()) {
                        val parts = p.split(',')
                        if (parts.size >= 4) {
                            val time = parts[0].toDoubleOrNull() ?: 0.0
                            val mode = parts[1].toIntOrNull() ?: 1
                            val color = parts[3].toIntOrNull() ?: 0xFFFFFF
                            if (mode in 1..6) out += Item(time, mode, color, text)
                        }
                    }
                }
                event = parser.next()
            }
        } catch (e: Exception) {
            Log.w(TAG, "弹幕解析失败", e)
        }
        return out
    }
}
