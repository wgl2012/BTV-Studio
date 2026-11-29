package com.enderstudio.btvstudio.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.enderstudio.btvstudio.R
import com.enderstudio.btvstudio.core.FormatUtil
import com.enderstudio.btvstudio.core.RootShell
import com.google.android.material.button.MaterialButton
import java.io.File

/**
 * 内置文件浏览器：
 * 普通目录走 java.io.File，进不去的（Android/data 等）自动切到 root ls。
 */
class BrowserActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_MODE = "extra_mode"
        const val EXTRA_PATH = "extra_path"
        const val EXTRA_PATHS = "extra_paths"
        const val EXTRA_DIR = "extra_dir"

        const val MODE_PICK_FILES = 0
        const val MODE_PICK_DIR = 1
        const val MODE_PICK_OUT_DIR = 2
    }

    data class Entry(val path: String, val name: String, val isDir: Boolean, val size: Long)

    private var mode = MODE_PICK_FILES
    private var currentPath = "/storage/emulated/0"
    private val selected = LinkedHashSet<String>()

    private lateinit var tvPath: TextView
    private lateinit var tvHint: TextView
    private lateinit var adapter: FileAdapter
    private lateinit var btnScanHere: MaterialButton
    private lateinit var btnConfirm: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser)

        mode = intent.getIntExtra(EXTRA_MODE, MODE_PICK_FILES)
        currentPath = intent.getStringExtra(EXTRA_PATH) ?: "/storage/emulated/0"

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        toolbar.title = when (mode) {
            MODE_PICK_FILES -> "选择 m4s 文件"
            MODE_PICK_DIR -> "选择要扫描的文件夹"
            else -> "选择输出目录"
        }
        setSupportActionBar(toolbar)

        tvPath = findViewById(R.id.tvPath)
        tvHint = findViewById(R.id.tvHint)
        btnScanHere = findViewById(R.id.btnScanHere)
        btnConfirm = findViewById(R.id.btnConfirm)

        val rv = findViewById<RecyclerView>(R.id.rvFiles)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = FileAdapter { position -> onEntryClick(position) }
        rv.adapter = adapter

        btnScanHere.text = when (mode) {
            MODE_PICK_FILES -> "扫描此文件夹"
            else -> "选择此文件夹"
        }
        btnConfirm.visibility = if (mode == MODE_PICK_FILES) View.VISIBLE else View.GONE

        btnScanHere.setOnClickListener { finishWithDir() }
        btnConfirm.setOnClickListener { finishWithFiles() }

        tvHint.text = "点文件夹进入；勾选 .m4s 文件后点「确定选择」；也可以直接「扫描此文件夹」自动配对合并。"
        load(currentPath)
    }

    private fun load(path: String) {
        currentPath = path
        tvPath.text = path
        tvHint.postDelayed({
            tvHint.text = "点文件夹进入；勾选 .m4s 后确定；也可直接「扫描此文件夹」。" +
                    if (RootShell.available) "  root：可用" else ""
        }, 300)
        Thread {
            val entries = listEntries(path)
            runOnUiThread {
                adapter.submit(entries)
                tvPath.text = "$path  (${entries.size})"
            }
        }.start()
    }

    private fun listEntries(path: String): List<Entry> {
        val out = mutableListOf<Entry>()
        val parent = path.trimEnd('/').substringBeforeLast('/')
        if (parent.isNotEmpty() && parent != path) {
            out += Entry(parent, ".. 上级目录", true, 0)
        }
        try {
            val dir = File(path)
            val children = dir.listFiles()
            if (children != null && (dir.canRead() || children.isNotEmpty())) {
                children.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                    .forEach { out += Entry(it.path, it.name, it.isDirectory, if (it.isDirectory) 0 else it.length()) }
                return out
            }
        } catch (_: Exception) {
        }
        if (RootShell.detect()) {
            RootShell.listDir(path)
                .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
                .forEach { out += Entry(it.path, it.name, it.isDir, it.size) }
        }
        return out
    }

    private fun onEntryClick(position: Int) {
        val entry = adapter.itemAt(position) ?: return
        if (entry.isDir) {
            load(entry.path)
            return
        }
        val name = entry.name.lowercase()
        if (!name.endsWith(".m4s") && !name.endsWith(".mp4")) {
            Toast.makeText(this, "只能选择 .m4s / .mp4 文件", Toast.LENGTH_SHORT).show()
            return
        }
        if (selected.contains(entry.path)) selected.remove(entry.path) else selected += entry.path
        adapter.notifyItemChanged(position)
        btnConfirm.text = "确定选择 (${selected.size})"
    }

    private fun finishWithDir() {
        setResult(
            Activity.RESULT_OK,
            Intent().putExtra(EXTRA_MODE, mode).putExtra(EXTRA_DIR, currentPath)
        )
        finish()
    }

    private fun finishWithFiles() {
        if (selected.isEmpty()) {
            Toast.makeText(this, "还没有勾选文件", Toast.LENGTH_SHORT).show()
            return
        }
        setResult(
            Activity.RESULT_OK,
            Intent().putExtra(EXTRA_MODE, mode).putExtra(EXTRA_PATHS, ArrayList(selected))
        )
        finish()
    }

    inner class FileAdapter(private val onClick: (Int) -> Unit) :
        RecyclerView.Adapter<FileAdapter.VH>() {

        private val data = mutableListOf<Entry>()

        fun submit(list: List<Entry>) {
            data.clear()
            data.addAll(list)
            notifyDataSetChanged()
        }

        fun itemAt(position: Int): Entry? = data.getOrNull(position)

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val icon: TextView = view.findViewById(R.id.tvIcon)
            val name: TextView = view.findViewById(R.id.tvName)
            val info: TextView = view.findViewById(R.id.tvInfo)
            val cb: CheckBox = view.findViewById(R.id.cbSelect)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false))

        override fun getItemCount(): Int = data.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val entry = data[position]
            val lower = entry.name.lowercase()
            holder.icon.text = when {
                entry.isDir -> "📁"
                lower.endsWith(".m4s") -> "🎬"
                lower.endsWith(".mp4") -> "🎬"
                else -> "📄"
            }
            holder.name.text = entry.name
            holder.info.text = if (entry.isDir) "文件夹" else FormatUtil.size(entry.size)
            holder.cb.visibility = if (entry.isDir || (!lower.endsWith(".m4s") && !lower.endsWith(".mp4"))) {
                View.INVISIBLE
            } else View.VISIBLE
            holder.cb.isChecked = selected.contains(entry.path)
            holder.itemView.setOnClickListener { onClick(position) }
        }
    }
}
