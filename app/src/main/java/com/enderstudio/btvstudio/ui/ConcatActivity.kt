package com.enderstudio.btvstudio.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.enderstudio.btvstudio.AppSettings
import com.enderstudio.btvstudio.R
import com.enderstudio.btvstudio.core.FormatUtil
import com.enderstudio.btvstudio.service.ConvertMode
import com.enderstudio.btvstudio.service.ConvertService
import com.enderstudio.btvstudio.service.ConvertTask
import com.enderstudio.btvstudio.service.TaskStore
import com.google.android.material.button.MaterialButton
import java.io.File

/**
 * 手动拼接：mp4 拼接（视频+音频）、m4a/mp3 拼接，以及单文件 m4a → mp3。
 * SAF 只给流，而无损拼接要随机读 + 多次 seek，所以先落到应用缓存。
 */
class ConcatActivity : AppCompatActivity() {

    private data class Item(val path: String, val display: String, var size: Long)

    private enum class Act(val label: String) {
        CONCAT_MP4("拼接 → MP4（视频+音频）"),
        CONCAT_M4A("拼接 → M4A（仅音频）"),
        CONCAT_MP3("拼接 → MP3"),
        M4A_TO_MP3("M4A 转 MP3（重编码）")
    }

    private val items = mutableListOf<Item>()
    private lateinit var adapter: FileAdapter
    private lateinit var spinner: Spinner
    private lateinit var etName: EditText
    private lateinit var tvSummary: TextView
    private lateinit var btnStart: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_concat)
        setSupportActionBar(findViewById<Toolbar>(R.id.toolbar))

        spinner = findViewById(R.id.spinnerTask)
        etName = findViewById(R.id.etName)
        tvSummary = findViewById(R.id.tvSummary)
        btnStart = findViewById(R.id.btnStart)

        spinner.adapter = ArrayAdapter(this, R.layout.item_spinner, Act.values().map { it.label })
        spinner.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) = refresh()
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) = Unit
        })

        val rv = findViewById<RecyclerView>(R.id.rvConcat)
        rv.layoutManager = LinearLayoutManager(this)
        adapter = FileAdapter()
        rv.adapter = adapter

        findViewById<MaterialButton>(R.id.btnPick).setOnClickListener { pick() }
        findViewById<MaterialButton>(R.id.btnClear).setOnClickListener {
            items.clear()
            refresh()
        }
        btnStart.setOnClickListener { start() }
        refresh()
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        val act = current()
        val total = items.sumOf { it.size }
        tvSummary.text = "${items.size} 个文件 · ${FormatUtil.size(total)}"
        btnStart.isEnabled = when (act) {
            Act.M4A_TO_MP3 -> items.size == 1
            else -> items.size >= 2
        }
        if (items.isNotEmpty() && etName.text.isNullOrBlank()) {
            val base = items.first().display.substringBeforeLast('.')
            etName.setText(base + "_拼接")
        }
    }

    private fun current(): Act = Act.values().getOrElse(spinner.selectedItemPosition) { Act.CONCAT_MP4 }

    private fun pick() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(intent, REQ_PICK)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != Activity.RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) uris += clip.getItemAt(i).uri
        }
        data.data?.let { uris += it }
        if (uris.isEmpty()) return
        copyInto(uris)
    }

    private fun copyInto(uris: List<Uri>) {
        val cacheDir = File(cacheDir, "concat").apply { mkdirs() }
        tvSummary.text = "准备中…"
        Thread {
            var added = 0
            uris.forEachIndexed { idx, uri ->
                try {
                    val name = queryName(uri)
                    val target = File(cacheDir, "${System.currentTimeMillis()}_$idx-$name")
                    contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output, 1 shl 20) }
                    }
                    items += Item(target.absolutePath, name, target.length())
                    added++
                } catch (e: Exception) {
                    runCatching { toast("读取失败：${e.message}") }
                }
            }
            runOnUiThread {
                refresh()
                if (added > 0) toast("已加入 $added 个文件")
            }
        }.start()
    }

    private fun queryName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) return c.getString(i)
            }
        }
        return uri.lastPathSegment ?: "file"
    }

    private fun start() {
        val act = current()
        if (!Environment.isExternalStorageManager()) {
            AlertDialog.Builder(this)
                .setTitle("需要「所有文件访问」")
                .setMessage("结果要写进共享存储。")
                .setPositiveButton("去授予") { _, _ ->
                    runCatching {
                        startActivity(
                            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                                .setData(Uri.parse("package:$packageName"))
                        )
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        if (items.isEmpty()) {
            toast("先选文件")
            return
        }
        val name = etName.text.toString().trim().ifBlank { "拼接输出" }
        val safeName = FormatUtil.sanitizeFileName(name)
        val outRoot = AppSettings.outDir(this)

        val (mode, inputs) = when (act) {
            Act.CONCAT_MP4 -> ConvertMode.CONCAT_MP4 to items.map { it.path }
            Act.CONCAT_M4A -> ConvertMode.CONCAT_M4A to items.map { it.path }
            Act.CONCAT_MP3 -> ConvertMode.CONCAT_MP3 to items.map { it.path }
            Act.M4A_TO_MP3 -> ConvertMode.AUDIO_MP3 to emptyList()
        }
        if (act != Act.M4A_TO_MP3 && inputs.size < 2) {
            toast("至少选 2 个文件")
            return
        }
        if (act == Act.M4A_TO_MP3 && items.size != 1) {
            toast("这个模式只能选 1 个 m4a")
            return
        }

        TaskStore.add(
            ConvertTask(
                id = TaskStore.newId(),
                baseName = safeName,
                videoPath = null,
                audioPath = if (act == Act.M4A_TO_MP3) items.first().path else null,
                mode = mode,
                outDir = outRoot,
                deleteSource = false,
                mp3Bitrate = AppSettings.mp3Bitrate(this),
                expectedBytes = items.sumOf { it.size },
                skipIfExists = AppSettings.skipExisting(this),
                concatInputs = inputs
            )
        )
        toast("已加入队列")
        ConvertService.start(this)
        startActivity(Intent(this, TasksActivity::class.java))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private inner class FileAdapter : RecyclerView.Adapter<FileAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val index: TextView = view.findViewById(R.id.tvIndex)
            val name: TextView = view.findViewById(R.id.tvName)
            val meta: TextView = view.findViewById(R.id.tvMeta)
            val up: TextView = view.findViewById(R.id.btnUp)
            val del: TextView = view.findViewById(R.id.btnDel)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_concat_file, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.index.text = "#${position + 1}"
            holder.name.text = item.display
            holder.meta.text = FormatUtil.size(item.size)
            holder.up.visibility = if (position == 0) View.INVISIBLE else View.VISIBLE
            holder.up.setOnClickListener {
                if (position > 0) {
                    val tmp = items[position - 1]
                    items[position - 1] = items[position]
                    items[position] = tmp
                    notifyItemRangeChanged(position - 1, 2)
                    refresh()
                }
            }
            holder.del.setOnClickListener {
                items.removeAt(position)
                notifyDataSetChanged()
                refresh()
            }
        }
    }

    companion object {
        private const val REQ_PICK = 1001
    }
}
