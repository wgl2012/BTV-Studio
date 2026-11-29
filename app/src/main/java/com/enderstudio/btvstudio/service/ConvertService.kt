package com.enderstudio.btvstudio.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.enderstudio.btvstudio.R
import com.enderstudio.btvstudio.core.TaskRunner

/**
 * 前台服务：顺序执行队列，长时间任务持 WakeLock 防止深度睡眠中断。
 */
class ConvertService : Service() {

    companion object {
        private const val TAG = "ConvertService"
        private const val CHANNEL_ID = "m4s_convert"
        private const val NOTIF_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, ConvertService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val lock = Any()
    @Volatile
    private var worker: Thread? = null
    private var ticker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification("准备中…", 0f))
        synchronized(lock) {
            if (worker == null) {
                acquireWakeLock()
                worker = Thread({
                    try {
                        loop()
                    } finally {
                        synchronized(lock) { worker = null }
                        releaseWakeLock()
                        stopTicker()
                    }
                }, "m4s-convert").also { it.start() }
                startTicker()
            }
        }
        return START_NOT_STICKY
    }

    private fun loop() {
        while (true) {
            TaskStore.tasks.filter { it.state == TaskState.WAITING && it.canceled }.forEach {
                it.state = TaskState.CANCELED
                it.message = "已取消"
            }
            val task = TaskStore.tasks.firstOrNull { it.state == TaskState.WAITING } ?: break
            val index = TaskStore.tasks.indexOf(task) + 1
            val total = TaskStore.tasks.size
            try {
                TaskRunner.run(this, task)
            } catch (t: Throwable) {
                Log.e(TAG, "任务异常", t)
                task.state = TaskState.FAILED
                task.message = t.message ?: "未知错误"
            }
            notify(buildNotification("已完成 $index/$total", task.progress))
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** 每 1.5 秒把当前任务的百分比 / 速度刷到通知栏 */
    private fun startTicker() {
        ticker = Thread({
            while (worker != null) {
                val running = TaskStore.runningTask()
                if (running != null) {
                    val percent = (running.progress * 100).toInt().coerceIn(0, 100)
                    val title = buildString {
                        append(running.phase.ifBlank { "转换中" })
                        append(" ")
                        append(percent)
                        append("%")
                        if (running.speedText.isNotBlank()) append(" · ").append(running.speedText)
                        if (running.etaText.isNotBlank()) append(" · 剩余 ").append(running.etaText)
                    }
                    notify(buildNotification(title, running.progress))
                }
                try {
                    Thread.sleep(1500)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }, "m4s-ticker").also { it.start() }
    }

    private fun stopTicker() {
        ticker?.interrupt()
        ticker = null
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "M4SMerger:convert").also {
                it.setReferenceCounted(false)
                it.acquire(6 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock 获取失败", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun notify(n: Notification) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, n)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "M4S 转换任务", NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "显示 m4s 合并/提取进度"
                setShowBadge(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, progress: Float): Notification {
        val percent = (progress * 100).toInt().coerceIn(0, 100)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_m4s)
            .setContentTitle(title)
            .setContentText("$percent% · 前台服务运行中，切后台不会中断")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setProgress(100, percent, false)
            .build()
    }
}
