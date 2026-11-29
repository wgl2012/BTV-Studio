package com.enderstudio.btvstudio.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.enderstudio.btvstudio.R
import com.enderstudio.btvstudio.core.FormatUtil
import com.enderstudio.btvstudio.core.HistoryStore
import java.io.File

/** 近 3 天的操作记录，可打开结果文件、可清空 */
class HistoryActivity : AppCompatActivity() {

    private lateinit var adapter: HistoryAdapter
    private lateinit var tvEmpty: TextView
    private var entries: List<HistoryStore.Entry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history)
        setSupportActionBar(findViewById<Toolbar>(R.id.toolbar))

        tvEmpty = findViewById(R.id.tvEmpty)
        val rv = findViewById<RecyclerView>(R.id.rvHistory)
        rv.layoutManager = LinearLayoutManager(this)
        entries = HistoryStore.list(this)
        adapter = HistoryAdapter()
        rv.adapter = adapter
        tvEmpty.text = "还没有记录。转换 / 拼接完成或失败都会记在这里，保留 3 天。"
        refresh()
    }

    private fun refresh() {
        entries = HistoryStore.list(this)
        adapter.notifyDataSetChanged()
        tvEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "清空记录")
        menu.add(0, 2, 1, "打开输出目录")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> {
                AlertDialog.Builder(this)
                    .setTitle("清空历史")
                    .setMessage("只删记录，不动文件。")
                    .setPositiveButton("清空") { _, _ ->
                        HistoryStore.clear(this)
                        refresh()
                    }
                    .setNegativeButton("取消", null)
                    .show()
                return true
            }

            2 -> {
                val dir = com.enderstudio.btvstudio.AppSettings.outDir(this)
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(File(dir)), "resource/folder"))
                }
                Toast.makeText(this, dir, Toast.LENGTH_LONG).show()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private inner class HistoryAdapter : RecyclerView.Adapter<HistoryAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.tvTitle)
            val meta: TextView = view.findViewById(R.id.tvMeta)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_history, parent, false))

        override fun getItemCount(): Int = entries.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val e = entries[position]
            val mark = if (e.ok) "✓" else if (e.message.contains("取消")) "×" else "!"
            holder.title.text = "$mark  ${e.title}"
            holder.meta.text = buildString {
                append(e.timeText)
                append(" · ")
                append(e.mode)
                if (e.inputCount > 1) append(" · ${e.inputCount} 个输入")
                if (e.size > 0) append(" · ").append(FormatUtil.size(e.size))
                if (!e.ok) append("\n").append(e.message)
            }
            holder.itemView.setOnClickListener {
                val path = e.output ?: return@setOnClickListener
                val f = File(path)
                if (!f.exists()) {
                    Toast.makeText(this@HistoryActivity, "文件已不存在：$path", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val uri = runCatching {
                    FileProvider.getUriForFile(this@HistoryActivity, "$packageName.fileprovider", f)
                }.getOrNull()
                if (uri == null) {
                    Toast.makeText(this@HistoryActivity, path, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val mime = when (f.extension.lowercase()) {
                    "mp4" -> "video/mp4"
                    "mp3" -> "audio/mpeg"
                    "m4a" -> "audio/mp4"
                    else -> "*/*"
                }
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { startActivity(intent) }
            }
        }
    }
}
