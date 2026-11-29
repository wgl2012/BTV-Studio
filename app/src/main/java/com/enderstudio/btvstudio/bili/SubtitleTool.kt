package com.enderstudio.btvstudio.bili

import android.util.Log
import org.json.JSONObject
import java.util.Locale

/** B 站字幕 json（{"body":[{"from":..,"to":..,"content":".."}]}）→ SRT */
object SubtitleTool {

    private const val TAG = "SubtitleTool"

    fun jsonToSrt(json: String): String? {
        return try {
            val body = JSONObject(json).optJSONArray("body") ?: return null
            val sb = StringBuilder()
            for (i in 0 until body.length()) {
                val item = body.optJSONObject(i) ?: continue
                val from = item.optDouble("from", -1.0)
                val to = item.optDouble("to", -1.0)
                val content = item.optString("content")
                if (from < 0 || to <= from || content.isBlank()) continue
                sb.append(i + 1).append('\n')
                sb.append(ts(from)).append(" --> ").append(ts(to)).append('\n')
                sb.append(content.trim()).append("\n\n")
            }
            sb.toString().takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            Log.w(TAG, "字幕 json 解析失败", e)
            null
        }
    }

    private fun ts(sec: Double): String {
        val totalMs = (sec * 1000).toLong()
        val h = totalMs / 3_600_000
        val m = (totalMs % 3_600_000) / 60_000
        val s = (totalMs % 60_000) / 1000
        val ms = totalMs % 1000
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, ms)
    }
}
