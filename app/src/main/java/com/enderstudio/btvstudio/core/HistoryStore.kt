package com.enderstudio.btvstudio.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 操作历史（3 天）。
 * 存在 filesDir/history.json，启动时清理过期条目，最多保留 200 条。
 */
object HistoryStore {

    private const val KEEP_DAYS = 3L
    private const val MAX_ENTRIES = 200

    data class Entry(
        val id: Long,
        val time: Long,
        val mode: String,
        val title: String,
        val output: String?,
        val size: Long,
        val ok: Boolean,
        val message: String,
        val inputCount: Int
    ) {
        val timeText: String
            get() = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(time))
    }

    private fun file(ctx: Context) = File(ctx.filesDir, "history.json")

    @Synchronized
    fun list(ctx: Context): List<Entry> {
        val f = file(ctx)
        val raw = runCatching { if (f.exists()) f.readText() else "[]" }.getOrDefault("[]")
        val parsed = mutableListOf<Entry>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                parsed += Entry(
                    id = o.optLong("id"),
                    time = o.optLong("time"),
                    mode = o.optString("mode"),
                    title = o.optString("title"),
                    output = o.optString("output").takeIf { it.isNotBlank() },
                    size = o.optLong("size"),
                    ok = o.optBoolean("ok"),
                    message = o.optString("message"),
                    inputCount = o.optInt("inputCount", 1)
                )
            }
        }
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 24 * 3600 * 1000
        val kept = parsed.filter { it.time >= cutoff }.sortedByDescending { it.time }.take(MAX_ENTRIES)
        if (kept.size != parsed.size) save(ctx, kept)
        return kept
    }

    @Synchronized
    fun record(ctx: Context, entry: Entry) {
        val all = list(ctx)
        val merged = (listOf(entry) + all).take(MAX_ENTRIES)
        save(ctx, merged)
    }

    @Synchronized
    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }

    private fun save(ctx: Context, entries: List<Entry>) {
        runCatching {
            val arr = JSONArray()
            entries.forEach { e ->
                arr.put(
                    JSONObject().apply {
                        put("id", e.id)
                        put("time", e.time)
                        put("mode", e.mode)
                        put("title", e.title)
                        put("output", e.output ?: "")
                        put("size", e.size)
                        put("ok", e.ok)
                        put("message", e.message)
                        put("inputCount", e.inputCount)
                    }
                )
            }
            file(ctx).writeText(arr.toString())
        }
    }
}
