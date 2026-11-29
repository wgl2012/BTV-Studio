package com.enderstudio.btvstudio.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.enderstudio.btvstudio.R
import com.enderstudio.btvstudio.service.TaskState
import com.enderstudio.btvstudio.service.TaskStore

class TasksActivity : AppCompatActivity() {

    private val adapter = TaskAdapter()
    private lateinit var tvFooter: TextView
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            adapter.notifyDataSetChanged()
            updateFooter()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tasks)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        toolbar.title = "转换任务"
        setSupportActionBar(toolbar)

        tvFooter = findViewById(R.id.tvFooter)
        val rv = findViewById<RecyclerView>(R.id.rvTasks)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
    }

    override fun onStart() {
        super.onStart()
        handler.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(ticker)
    }

    private fun updateFooter() {
        val tasks = TaskStore.tasks
        val done = tasks.count { it.state == TaskState.DONE }
        val failed = tasks.count { it.state == TaskState.FAILED }
        val running = tasks.count { it.state == TaskState.RUNNING }
        tvFooter.text = "共 ${tasks.size} 个 · 完成 $done · 失败 $failed · 进行中 $running"
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_tasks, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_cancel_all -> {
                TaskStore.cancelAll()
                adapter.notifyDataSetChanged()
                true
            }

            R.id.action_clear -> {
                TaskStore.clearFinished()
                adapter.notifyDataSetChanged()
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    inner class TaskAdapter : RecyclerView.Adapter<TaskAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val name: TextView = view.findViewById(R.id.tvName)
            val progress: ProgressBar = view.findViewById(R.id.progress)
            val state: TextView = view.findViewById(R.id.tvState)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_task, parent, false))

        override fun getItemCount(): Int = TaskStore.tasks.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val task = TaskStore.tasks.getOrNull(position) ?: return
            holder.name.text = task.displayName
            val percent = (task.progress * 100).toInt().coerceIn(0, 100)
            holder.progress.progress = percent
            val extra = buildString {
                if (task.speedText.isNotBlank()) append(" · ").append(task.speedText)
                if (task.etaText.isNotBlank()) append(" · 剩余 ").append(task.etaText)
            }
            holder.state.text = "${task.state.label} · $percent%$extra  ${task.message}"
            val color = when (task.state) {
                TaskState.DONE -> R.color.ok
                TaskState.FAILED -> R.color.err
                TaskState.CANCELED -> R.color.warn
                else -> R.color.text_sub
            }
            holder.state.setTextColor(ContextCompat.getColor(this@TasksActivity, color))
        }
    }
}
