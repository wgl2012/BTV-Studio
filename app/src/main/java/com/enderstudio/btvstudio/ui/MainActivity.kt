package com.enderstudio.btvstudio.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.enderstudio.btvstudio.AppSettings
import com.enderstudio.btvstudio.R
import com.enderstudio.btvstudio.core.FormatUtil
import com.enderstudio.btvstudio.core.MediaFile
import com.enderstudio.btvstudio.core.PairItem
import com.enderstudio.btvstudio.core.Pairer
import com.enderstudio.btvstudio.core.RootShell
import com.enderstudio.btvstudio.core.Scanner
import com.enderstudio.btvstudio.service.ConvertMode
import com.enderstudio.btvstudio.service.ConvertService
import com.enderstudio.btvstudio.service.ConvertTask
import com.enderstudio.btvstudio.service.TaskStore
import com.google.android.material.button.MaterialButton
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var rvPairs: RecyclerView
    private lateinit var spinnerMode: Spinner
    private lateinit var btnStart: MaterialButton

    private val items = mutableListOf<PairItem>()
    private val adapter = PairAdapter(items) { refreshStartButton() }

    @Volatile
    private var cancelScan = false
    private var scanThread: Thread? = null
    private var scanning = false

    private val notifPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val launcher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            val mode = data.getIntExtra(BrowserActivity.EXTRA_MODE, BrowserActivity.MODE_PICK_FILES)
            val paths = data.getStringArrayListExtra(BrowserActivity.EXTRA_PATHS)
            val dir = data.getStringExtra(BrowserActivity.EXTRA_DIR)
            when {
                !paths.isNullOrEmpty() -> scanPaths(paths)
                dir != null && mode == BrowserActivity.MODE_PICK_OUT_DIR -> {
                    AppSettings.setOutDir(this, dir)
                    toast("输出目录已设为：$dir")
                }

                dir != null -> scanFolder(dir, true)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        tvStatus = findViewById(R.id.tvStatus)
        tvEmpty = findViewById(R.id.tvEmpty)
        rvPairs = findViewById(R.id.rvPairs)
        spinnerMode = findViewById(R.id.spinnerMode)
        btnStart = findViewById(R.id.btnStart)

        rvPairs.layoutManager = LinearLayoutManager(this)
        rvPairs.adapter = adapter

        val modes = ConvertMode.values().toList()
        spinnerMode.adapter = ArrayAdapter(
            this, R.layout.item_spinner, modes.map { it.label }
        )

        findViewById<MaterialButton>(R.id.btnRootScan).setOnClickListener { rootScan() }
        findViewById<MaterialButton>(R.id.btnManual).setOnClickListener {
            launcher.launch(
                Intent(this, BrowserActivity::class.java)
                    .putExtra(BrowserActivity.EXTRA_MODE, BrowserActivity.MODE_PICK_FILES)
                    .putExtra(BrowserActivity.EXTRA_PATH, "/storage/emulated/0")
            )
        }

        btnStart.setOnClickListener { startConvert() }

        updateStatusLine()
        refreshStartButton()
        requestNotificationPermission()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsMenuClosed(menu: android.view.Menu) {
        super.onOptionsMenuClosed(menu)
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_tasks -> {
                startActivity(Intent(this, TasksActivity::class.java))
                true
            }

            R.id.action_bili -> {
                startActivity(Intent(this, BiliActivity::class.java))
                true
            }

            R.id.action_concat -> {
                startActivity(Intent(this, ConcatActivity::class.java))
                true
            }

            R.id.action_history -> {
                startActivity(Intent(this, HistoryActivity::class.java))
                true
            }

            R.id.action_settings -> {
                showSettings()
                true
            }

            R.id.action_help -> {
                showHelp()
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    // ---------------- 扫描 ----------------

    private fun rootScan() {
        if (scanning) {
            toast("正在扫描中…")
            return
        }
        tvStatus.text = "申请 root 权限…"
        Thread {
            val hasRoot = RootShell.detect()
            runOnUiThread {
                if (hasRoot) {
                    toast("已获得 root，开始全盘扫描")
                    scanFolder("/data/media/0", true)
                } else {
                    toast("未获得 root，改用普通权限扫描")
                    if (!ensureAllFilesSilently()) {
                        toast("建议先授予「所有文件访问」权限")
                    }
                    scanFolder("/storage/emulated/0", true)
                }
            }
        }.start()
    }

    private fun scanFolder(dir: String, recursive: Boolean) {
        if (scanning) return
        scanning = true
        cancelScan = false
        tvStatus.text = "扫描中：$dir"
        scanThread = Thread {
            val result = try {
                Scanner.scanFolder(dir, recursive, cacheDir, onProgress = { msg ->
                    runOnUiThread { if (tvStatus != null) tvStatus.text = msg }
                }, isCanceled = { cancelScan })
            } catch (e: Exception) {
                runOnUiThread { toast("扫描失败：${e.message}") }
                Scanner.Result()
            }
            val files = result.files.map { rewriteRootPath(it) }
            val pairs = Pairer.build(files)
            runOnUiThread {
                scanning = false
                tvStatus.text = "找到 ${files.size} 个文件，组成 ${pairs.size} 组（跳过 ${result.skipped} 个无法识别）"
                items.clear()
                items.addAll(pairs)
                adapter.notifyDataSetChanged()
                tvEmpty.visibility = if (pairs.isEmpty()) View.VISIBLE else View.GONE
                refreshStartButton()
            }
        }.also { it.start() }
    }

    private fun scanPaths(paths: List<String>) {
        if (scanning) return
        scanning = true
        tvStatus.text = "识别 ${paths.size} 个文件…"
        Thread {
            val result = Scanner.scanPaths(paths, cacheDir) { msg ->
                runOnUiThread { tvStatus.text = msg }
            }
            val pairs = Pairer.build(result.files.map { rewriteRootPath(it) })
            runOnUiThread {
                scanning = false
                tvStatus.text = "识别 ${result.files.size} 个文件，组成 ${pairs.size} 组"
                items.clear()
                items.addAll(pairs)
                adapter.notifyDataSetChanged()
                tvEmpty.visibility = if (pairs.isEmpty()) View.VISIBLE else View.GONE
                refreshStartButton()
            }
        }.also { it.start() }
    }

    private fun rewriteRootPath(f: MediaFile): MediaFile =
        if (f.path.startsWith("/data/media/0")) {
            f.copy(path = f.path.replaceFirst("/data/media/0", "/storage/emulated/0"))
        } else f

    // ---------------- 转换 ----------------

    private fun startConvert() {
        val chosen = items.filter { it.selected }
        if (chosen.isEmpty()) {
            toast("请先勾选要处理的条目")
            return
        }
        if (!ensureAllFilesSilently()) {
            promptAllFiles()
            return
        }
        val outDir = AppSettings.outDir(this)
        val mode = ConvertMode.values().getOrElse(spinnerMode.selectedItemPosition) { ConvertMode.MERGE_MP4 }
        TaskStore.tasks.removeAll {
            it.state == com.enderstudio.btvstudio.service.TaskState.DONE ||
                    it.state == com.enderstudio.btvstudio.service.TaskState.CANCELED ||
                    it.state == com.enderstudio.btvstudio.service.TaskState.FAILED
        }
        val naming = AppSettings.naming(this)
        var created = 0
        chosen.forEach { item ->
            if (mode == ConvertMode.MERGE_MP4 && item.videoPath == null) {
                return@forEach
            }
            val base = if (naming == AppSettings.NAMING_FILENAME) {
                val p = item.videoPath ?: item.audioPath
                p?.substringAfterLast('/')?.substringBeforeLast('.') ?: item.title
            } else item.title
            TaskStore.add(
                ConvertTask(
                    id = TaskStore.newId(),
                    baseName = FormatUtil.sanitizeFileName(base),
                    videoPath = item.videoPath,
                    audioPath = item.audioPath,
                    mode = mode,
                    outDir = outDir,
                    deleteSource = AppSettings.deleteSource(this),
                    mp3Bitrate = AppSettings.mp3Bitrate(this),
                    expectedBytes = item.totalSize,
                    skipIfExists = AppSettings.skipExisting(this)
                )
            )
            created++
        }
        if (created == 0) {
            toast("勾选的条目里没有可转换的轨道")
            return
        }
        toast("已加入队列：$created 个任务，输出到 $outDir")
        ConvertService.start(this)
        startActivity(Intent(this, TasksActivity::class.java))
    }

    private fun refreshStartButton() {
        val count = items.count { it.selected }
        btnStart.text = "开始转换 ($count)"
        btnStart.isEnabled = count > 0
    }

    private fun updateStatusLine() {
        val storage = if (Environment.isExternalStorageManager()) "已授予「所有文件访问」" else "未授予「所有文件访问」"
        tvStatus.text = "$storage · ${if (RootShell.available) "root 可用" else "未检测 root"}"
    }

    // ---------------- 权限 ----------------

    private fun ensureAllFilesSilently(): Boolean {
        if (Environment.isExternalStorageManager()) return true
        return false
    }

    private fun promptAllFiles() {
        AlertDialog.Builder(this)
            .setTitle("需要文件访问权限")
            .setMessage("Android 11 起，读写共享存储（含 Android/data、Android/obb 之外的所有目录）需要授予「所有文件访问权限」。\n\n不授予也能用 root 模式转换，但输出只能落在应用私有目录。")
            .setPositiveButton("去授予") { _, _ ->
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            .setData(Uri.parse("package:$packageName"))
                    )
                }.onFailure { toast("请手动到系统设置里开启「所有文件访问」") }
            }
            .setNegativeButton("稍后", null)
            .show()
    }

    // ---------------- 设置 / 说明 ----------------

    private fun showSettings() {
        val density = resources.displayMetrics.density
        val padding = (16 * density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }

        val outLabel = TextView(this).apply {
            text = "输出目录：\n${AppSettings.outDir(this@MainActivity)}"
            textSize = 13f
            setTextColor(resources.getColor(R.color.text_sub, theme))
        }
        val outBtn = MaterialButton(this).apply {
            text = "选择输出目录"
            setOnClickListener {
                launcher.launch(
                    Intent(this@MainActivity, BrowserActivity::class.java)
                        .putExtra(BrowserActivity.EXTRA_MODE, BrowserActivity.MODE_PICK_OUT_DIR)
                        .putExtra(BrowserActivity.EXTRA_PATH, "/storage/emulated/0")
                )
            }
        }
        container.addView(outLabel)
        container.addView(outBtn)

        val deleteSwitch = Switch(this).apply {
            text = "转换成功后删除源 m4s 文件"
            isChecked = AppSettings.deleteSource(this@MainActivity)
        }
        container.addView(deleteSwitch)

        val skipSwitch = Switch(this).apply {
            text = "跳过已存在的同名输出（长视频省时间）"
            isChecked = AppSettings.skipExisting(this@MainActivity)
        }
        container.addView(skipSwitch)

        val bitrateLabel = TextView(this).apply { text = "MP3 码率（kbps）" }
        container.addView(bitrateLabel)
        val bitrateSpinner = Spinner(this)
        bitrateSpinner.adapter = ArrayAdapter(
            this, R.layout.item_spinner, listOf(128, 192, 256, 320)
        )
        val rates = listOf(128, 192, 256, 320)
        bitrateSpinner.setSelection(rates.indexOf(AppSettings.mp3Bitrate(this@MainActivity)).coerceAtLeast(0))
        container.addView(bitrateSpinner)

        val namingLabel = TextView(this).apply { text = "输出命名方式" }
        container.addView(namingLabel)
        val namingSpinner = Spinner(this)
        namingSpinner.adapter = ArrayAdapter(
            this, R.layout.item_spinner, listOf("B 站标题 / entry.json", "源文件名")
        )
        namingSpinner.setSelection(AppSettings.naming(this@MainActivity))
        container.addView(namingSpinner)

        AlertDialog.Builder(this)
            .setTitle("设置")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                AppSettings.setDeleteSource(this, deleteSwitch.isChecked)
                AppSettings.setSkipExisting(this, skipSwitch.isChecked)
                AppSettings.setMp3Bitrate(this, rates[bitrateSpinner.selectedItemPosition])
                AppSettings.setNaming(this, namingSpinner.selectedItemPosition)
                toast("已保存")
                updateStatusLine()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle("使用说明")
            .setMessage(
                """
                1. 普通模式：先授予「所有文件访问」，点「手动选择」从 /storage/emulated/0 里挑目录或文件。
                2. Root 模式：点「Root 全盘扫描」，会用 su 扫描 /data/media/0（包含 Android/data 里的 B 站缓存），只读的文件会自动拷到应用缓存再处理。
                3. 自动配对：同一目录下按「视频流 + 音频流」配对；B 站缓存的 30080（视频）/30280（音频）这类编号会自动识别。
                4. 转换：默认无损转封装成 MP4（不重新编码）；也可以只导出 M4A 或 MP3。
                5. 输出目录默认 /storage/emulated/0/M4SMerger，可在设置里改。
                """.trimIndent()
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

/** 结果列表适配器 */
class PairAdapter(
    private val data: List<PairItem>,
    private val onChange: () -> Unit
) : RecyclerView.Adapter<PairAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val cb: CheckBox = view.findViewById(R.id.cbSelect)
        val title: TextView = view.findViewById(R.id.tvTitle)
        val meta: TextView = view.findViewById(R.id.tvMeta)
        val path: TextView = view.findViewById(R.id.tvPath)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_pair, parent, false)
        return VH(view)
    }

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = data[position]
        holder.title.text = item.title
        holder.meta.text = item.summary + if (item.complete) "" else "  ⚠ 未配齐"
        holder.path.text = item.dir
        holder.cb.setOnCheckedChangeListener(null)
        holder.cb.isChecked = item.selected
        holder.cb.setOnCheckedChangeListener { _, checked ->
            item.selected = checked
            onChange()
        }
        holder.itemView.setOnClickListener {
            holder.cb.isChecked = !holder.cb.isChecked
        }
    }
}
