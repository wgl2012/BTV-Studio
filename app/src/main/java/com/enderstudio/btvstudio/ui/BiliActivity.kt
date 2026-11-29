package com.enderstudio.btvstudio.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.enderstudio.btvstudio.AppSettings
import com.enderstudio.btvstudio.R
import com.enderstudio.btvstudio.bili.BiliCache
import com.enderstudio.btvstudio.bili.BiliExtra
import com.enderstudio.btvstudio.core.FormatUtil
import com.enderstudio.btvstudio.core.RootShell
import com.enderstudio.btvstudio.service.ConvertMode
import com.enderstudio.btvstudio.service.ConvertService
import com.enderstudio.btvstudio.service.ConvertTask
import com.enderstudio.btvstudio.service.TaskStore
import com.google.android.material.button.MaterialButton
import java.io.File

/**
 * B 站缓存专用导出：按「投稿 → 分P」结构聚合，顺序取自 entry.json 的 page_data.page。
 */
class BiliActivity : AppCompatActivity() {

    private sealed class Row {
        data class Season(val series: BiliCache.Series) : Row()
        data class Episode(val series: BiliCache.Series, val ep: BiliCache.Episode) : Row()
    }

    private val seriesList = mutableListOf<BiliCache.Series>()
    private val selected = mutableSetOf<String>()
    private val rows = mutableListOf<Row>()
    private val adapter = BiliAdapter()

    private lateinit var tvStatus: TextView
    private lateinit var tvRoot: TextView
    private lateinit var spinnerMode: Spinner
    private lateinit var btnExport: MaterialButton
    private lateinit var swConcat: android.widget.Switch
    private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_bili)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        tvStatus = findViewById(R.id.tvStatus)
        tvRoot = findViewById(R.id.tvRoot)
        spinnerMode = findViewById(R.id.spinnerMode)
        btnExport = findViewById(R.id.btnExport)
        swConcat = findViewById(R.id.swConcat)

        // B 站页只暴露三种基础模式，拼接由上面的开关决定
        spinnerMode.adapter = ArrayAdapter(
            this, R.layout.item_spinner, baseModes.map { it.label }
        )

        val rv = findViewById<RecyclerView>(R.id.rvBili)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter

        findViewById<MaterialButton>(R.id.btnScan).setOnClickListener { startScan() }
        findViewById<MaterialButton>(R.id.btnDiagnose).setOnClickListener { diagnose() }
        btnExport.setOnClickListener { export() }

        updateRootLine()
        updateExportButton()
    }

    private val baseModes = ConvertMode.values().filter { !it.isConcat }

    private fun updateRootLine() {
        val root = AppSettings.biliRoot(this) ?: BiliCache.DEFAULT_ROOTS.first()
        tvRoot.text = "根目录：$root"
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_bili, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_options -> {
                showOptions()
                true
            }

            R.id.action_root -> {
                showRootPicker()
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    // ---------------- 扫描 ----------------

    private fun startScan() {
        if (scanning) {
            toast("正在扫描…")
            return
        }
        scanning = true
        tvStatus.text = "申请 root 权限…"
        Thread {
            if (!RootShell.detect()) {
                runOnUiThread {
                    scanning = false
                    tvStatus.text = "需要 root：Android/data 下的缓存普通权限读不到"
                }
                return@Thread
            }
            val configured = AppSettings.biliRoot(this)
            val roots = if (configured != null) listOf(configured) else BiliCache.DEFAULT_ROOTS
            var lastMsg = ""
            for (root in roots) {
                if (!dirExists(root)) {
                    lastMsg = "目录不存在：$root"
                    continue
                }
                try {
                    val series = BiliCache.scan(root, cacheDir, { msg ->
                        runOnUiThread { tvStatus.text = msg }
                    }, { false })
                    if (series.isNotEmpty()) {
                        runOnUiThread {
                            scanning = false
                            applyResult(root, series)
                        }
                        return@Thread
                    }
                    lastMsg = "该目录没有解析出分 P：$root"
                } catch (e: Exception) {
                    lastMsg = e.message ?: e.toString()
                }
            }
            runOnUiThread {
                scanning = false
                tvStatus.text = lastMsg.ifBlank { "没有找到 B 站缓存" }
            }
        }.start()
    }

    private fun dirExists(path: String): Boolean {
        if (File(path).isDirectory) return true
        val res = RootShell.exec("test -d '${RootShell.escape(path)}' && echo yes", 10_000)
        return res.output.contains("yes")
    }

    private fun applyResult(root: String, series: List<BiliCache.Series>) {
        seriesList.clear()
        seriesList.addAll(series)
        selected.clear()
        series.forEach { s -> s.episodes.forEach { selected += it.cid } }
        rebuildRows()
        val total = series.sumOf { it.episodes.size }
        tvStatus.text = "解析到 ${series.size} 个合集 / $total 个分 P，默认已全选"
        updateRootLine()
    }

    private fun rebuildRows() {
        rows.clear()
        seriesList.forEach { s ->
            rows += Row.Season(s)
            s.episodes.forEach { e -> rows += Row.Episode(s, e) }
        }
        adapter.notifyDataSetChanged()
        updateExportButton()
    }

    private fun updateExportButton() {
        btnExport.text = "导出 (${selected.size})"
        btnExport.isEnabled = selected.isNotEmpty()
    }

    // ---------------- 诊断 ----------------

    private fun diagnose() {
        tvStatus.text = "生成结构诊断…"
        Thread {
            try {
                if (!RootShell.detect()) throw BiliCache.NoRootException()
                val root = AppSettings.biliRoot(this) ?: BiliCache.DEFAULT_ROOTS.first()
                val out = File(AppSettings.outDir(this), "bili_diagnose.txt")
                val path = BiliCache.diagnose(root, out)
                runOnUiThread {
                    tvStatus.text = "诊断已写入：$path"
                    toast("诊断文件：$path")
                }
            } catch (e: Exception) {
                runOnUiThread { tvStatus.text = "诊断失败：${e.message}" }
            }
        }.start()
    }

    // ---------------- 导出 ----------------

    private data class Plan(
        val series: BiliCache.Series,
        val eps: List<BiliCache.Episode>,
        val concat: Boolean,
        val defaultName: String,
        var finalName: String = defaultName
    )

    private fun export() {
        val pickedSeries = seriesList.mapNotNull { s ->
            val eps = s.episodes.filter { it.cid in selected }.sortedBy { it.page }
            if (eps.isEmpty()) null else s to eps
        }
        if (pickedSeries.isEmpty()) {
            toast("先勾选要导出的分 P")
            return
        }
        if (!Environment.isExternalStorageManager()) {
            promptAllFiles()
            return
        }

        val mode = baseModes.getOrElse(spinnerMode.selectedItemPosition) { ConvertMode.MERGE_MP4 }
        val concat = swConcat.isChecked

        val plans = mutableListOf<Plan>()
        pickedSeries.forEach { (series, eps) ->
            if (concat) {
                val name = FormatUtil.sanitizeFileName(series.title + " 合集")
                plans += Plan(series, eps, true, name)
            } else {
                eps.forEach { ep ->
                    val base = if (series.episodes.size > 1) {
                        "P" + String.format("%02d", ep.page) + " " + ep.partName
                    } else {
                        series.title
                    }
                    val name = FormatUtil.sanitizeFileName(base).replace(Regex(" {2,}"), " ").trim()
                    plans += Plan(series, listOf(ep), false, name)
                }
            }
        }

        showPlanDialog(plans, mode, concat)
    }

    /** 导出前的清单：每条都能改名字 */
    private fun showPlanDialog(plans: List<Plan>, mode: ConvertMode, concat: Boolean) {
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val scroll = android.widget.ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(container)

        val editors = mutableListOf<EditText>()
        container.addView(TextView(this).apply {
            text = if (concat) {
                "将把每个合集拼成一个文件，共 ${plans.size} 个输出。可直接改文件名："
            } else {
                "共 ${plans.size} 个输出，可直接改文件名："
            }
            textSize = 12f
            setTextColor(getColor(R.color.text_sub))
        })
        plans.forEach { plan ->
            val label = TextView(this).apply {
                text = if (plan.concat) {
                    "合集：${plan.series.title}（${plan.eps.size} 个分P）"
                } else {
                    "P${String.format("%02d", plan.eps.first().page)}  ${plan.eps.first().partName}"
                }
                textSize = 11f
                setTextColor(getColor(R.color.text_sub))
                setPadding(0, (10 * density).toInt(), 0, 0)
            }
            val et = EditText(this).apply {
                setText(plan.finalName)
                setSingleLine()
                textSize = 13f
                setHint("文件名（不含扩展名）")
            }
            container.addView(label)
            container.addView(et)
            editors += et
        }

        AlertDialog.Builder(this)
            .setTitle("确认导出清单（可改名）")
            .setView(scroll)
            .setPositiveButton("开始") { _, _ ->
                plans.forEachIndexed { i, p ->
                    val v = editors[i].text.toString().trim()
                    if (v.isNotBlank()) p.finalName = FormatUtil.sanitizeFileName(v)
                }
                enqueue(plans, mode)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun enqueue(plans: List<Plan>, mode: ConvertMode) {
        val outRoot = AppSettings.outDir(this)
        var created = 0

        plans.forEach { plan ->
            val series = plan.series
            val eps = plan.eps
            val outDir = File(outRoot, FormatUtil.sanitizeFileName(series.title)).apply { mkdirs() }
            val realMode = if (plan.concat) {
                when (mode) {
                    ConvertMode.AUDIO_M4A -> ConvertMode.CONCAT_M4A
                    ConvertMode.AUDIO_MP3 -> ConvertMode.CONCAT_MP3
                    else -> ConvertMode.CONCAT_MP4
                }
            } else {
                mode
            }
            val first = eps.first()
            // B 站的 video.m4s 与 audio.m4s 是分开的：视频拼接需要两份平行列表
            val pairEps = if (realMode == ConvertMode.CONCAT_MP4) {
                eps.filter { it.videoPath != null && it.audioPath != null }
            } else {
                eps
            }
            val inputs = when {
                !plan.concat -> emptyList()
                realMode == ConvertMode.CONCAT_MP4 -> pairEps.mapNotNull { it.videoPath }
                realMode == ConvertMode.CONCAT_M4A || realMode == ConvertMode.CONCAT_MP3 ->
                    eps.mapNotNull { it.audioPath ?: it.videoPath }
                else -> eps.mapNotNull { it.videoPath }
            }
            val audioInputs = if (plan.concat && realMode == ConvertMode.CONCAT_MP4) {
                pairEps.mapNotNull { it.audioPath }
            } else {
                emptyList()
            }

            TaskStore.add(
                ConvertTask(
                    id = TaskStore.newId(),
                    baseName = plan.finalName,
                    videoPath = if (plan.concat) null else first.videoPath,
                    audioPath = if (plan.concat) null else first.audioPath,
                    mode = realMode,
                    outDir = outDir.absolutePath,
                    deleteSource = AppSettings.biliDeleteSource(this),
                    mp3Bitrate = AppSettings.mp3Bitrate(this),
                    expectedBytes = eps.sumOf { it.totalSize },
                    skipIfExists = AppSettings.skipExisting(this),
                    bili = if (plan.concat) null else BiliExtra(
                        seriesTitle = series.title,
                        episodeIndex = first.page,
                        episodeTitle = first.partName,
                        partName = first.partName,
                        owner = series.owner,
                        avid = series.avid,
                        bvid = series.bvid,
                        durationMs = first.durationMs,
                        qualityLabel = first.qualityLabel,
                        codecName = first.codecName,
                        danmakuPath = first.danmakuPath,
                        subtitleFiles = first.subtitleFiles,
                        wantDanmakuAss = AppSettings.biliDanmakuAss(this),
                        wantNfo = AppSettings.biliNfo(this)
                    ),
                    concatInputs = inputs,
                    concatAudioInputs = audioInputs
                )
            )
            created++
            writeCatalog(outDir, series, eps)
        }

        toast("已加入队列：$created 个任务 → $outRoot")
        ConvertService.start(this)
        startActivity(Intent(this, TasksActivity::class.java))
    }

    private fun writeCatalog(dir: File, series: BiliCache.Series, eps: List<BiliCache.Episode>) {
        try {
            dir.mkdirs()
            val sb = StringBuilder()
            sb.append(series.title).append('\n')
            sb.append("UP 主：").append(series.owner).append('\n')
            sb.append("avid：").append(series.avid)
            if (series.bvid.isNotBlank()) sb.append("   bvid：").append(series.bvid)
            sb.append('\n')
            sb.append("共 ").append(eps.size).append(" 个分 P，合计 ").append(FormatUtil.size(eps.sumOf { it.totalSize })).append('\n')
            sb.append("说明：顺序按 entry.json 的 page_data.page 排列\n\n")
            eps.forEach { e ->
                sb.append("P").append(String.format("%02d", e.page)).append('\t')
                    .append(if (e.partName.isBlank()) "(未命名)" else e.partName).append('\t')
                    .append(if (e.durationMs > 0) FormatUtil.duration(e.durationMs) else "-").append('\t')
                    .append(e.qualityLabel).append('\t')
                    .append(e.width).append('x').append(e.height).append('\t')
                    .append(e.codecName).append('\t')
                    .append(FormatUtil.size(e.totalSize)).append('\n')
            }
            File(dir, "合集目录.txt").writeText(sb.toString())
        } catch (e: Exception) {
            // 目录写不进去就算了，不影响转换
        }
    }

    private fun promptAllFiles() {
        AlertDialog.Builder(this)
            .setTitle("需要「所有文件访问」")
            .setMessage("B 站缓存通过 root 读取，但导出结果要写进共享存储，还是需要这个权限。")
            .setPositiveButton("去授予") { _, _ ->
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            .setData(Uri.parse("package:$packageName"))
                    )
                }
            }
            .setNegativeButton("稍后", null)
            .show()
    }

    // ---------------- 选项 ----------------

    private fun showOptions() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val danmakuSwitch = Switch(this).apply {
            text = "弹幕 danmaku.xml → ASS 字幕"
            isChecked = AppSettings.biliDanmakuAss(this@BiliActivity)
        }
        val nfoSwitch = Switch(this).apply {
            text = "写入 NFO 与「合集目录.txt」"
            isChecked = AppSettings.biliNfo(this@BiliActivity)
        }
        val deleteSwitch = Switch(this).apply {
            text = "转换成功后删除该分 P 的缓存源（不建议）"
            isChecked = AppSettings.biliDeleteSource(this@BiliActivity)
        }
        container.addView(danmakuSwitch)
        container.addView(nfoSwitch)
        container.addView(deleteSwitch)

        AlertDialog.Builder(this)
            .setTitle("导出选项")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                AppSettings.setBiliDanmakuAss(this, danmakuSwitch.isChecked)
                AppSettings.setBiliNfo(this, nfoSwitch.isChecked)
                AppSettings.setBiliDeleteSource(this, deleteSwitch.isChecked)
                toast("已保存")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showRootPicker() {
        val candidates = BiliCache.DEFAULT_ROOTS
        val builder = AlertDialog.Builder(this)
        builder.setTitle("选择缓存根目录")
        builder.setItems(candidates.toTypedArray()) { _, which ->
            AppSettings.setBiliRoot(this, candidates[which])
            updateRootLine()
            toast("已切换，请重新扫描")
        }
        builder.setNeutralButton("手动输入") { _, _ ->
            val input = EditText(this).apply {
                setText(AppSettings.biliRoot(this@BiliActivity) ?: candidates.first())
                setSingleLine()
            }
            AlertDialog.Builder(this)
                .setTitle("输入缓存根目录")
                .setView(input)
                .setPositiveButton("确定") { _, _ ->
                    val p = input.text.toString().trim()
                    if (p.isNotBlank()) {
                        AppSettings.setBiliRoot(this, p)
                        updateRootLine()
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
        builder.show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ---------------- 列表 ----------------

    private inner class BiliAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Row.Season) 0 else 1

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) {
                SeasonVH(inflater.inflate(R.layout.item_bili_season, parent, false))
            } else {
                EpisodeVH(inflater.inflate(R.layout.item_bili_episode, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Season -> (holder as SeasonVH).bind(row.series)
                is Row.Episode -> (holder as EpisodeVH).bind(row.series, row.ep)
            }
        }

        private inner class SeasonVH(view: View) : RecyclerView.ViewHolder(view) {
            private val title: TextView = view.findViewById(R.id.tvSeasonTitle)
            private val info: TextView = view.findViewById(R.id.tvSeasonInfo)

            fun bind(series: BiliCache.Series) {
                title.text = series.title
                val picked = series.episodes.count { it.cid in selected }
                info.text = "${series.episodes.size} 个分 P · ${FormatUtil.size(series.totalSize)} · " +
                        "UP ${series.owner.ifBlank { "-" }} · 已选 $picked/${series.episodes.size}"
                itemView.setOnClickListener {
                    val allSelected = series.episodes.all { it.cid in selected }
                    series.episodes.forEach {
                        if (allSelected) selected.remove(it.cid) else selected += it.cid
                    }
                    notifyDataSetChanged()
                    updateExportButton()
                }
            }
        }

        private inner class EpisodeVH(view: View) : RecyclerView.ViewHolder(view) {
            private val cb: CheckBox = view.findViewById(R.id.cbSelect)
            private val title: TextView = view.findViewById(R.id.tvEpTitle)
            private val info: TextView = view.findViewById(R.id.tvEpInfo)

            fun bind(series: BiliCache.Series, ep: BiliCache.Episode) {
                title.text = "P${String.format("%02d", ep.page)}  " +
                        (if (ep.partName.isBlank()) "(未命名分P)" else ep.partName)
                info.text = ep.aiSummary + " · " + FormatUtil.size(ep.totalSize)
                cb.setOnCheckedChangeListener(null)
                cb.isChecked = ep.cid in selected
                cb.setOnCheckedChangeListener { _, checked ->
                    if (checked) selected += ep.cid else selected -= ep.cid
                    updateExportButton()
                }
                itemView.setOnClickListener {
                    if (ep.cid in selected) selected -= ep.cid else selected += ep.cid
                    notifyItemChanged(adapterPosition)
                    updateExportButton()
                }
            }
        }
    }
}
