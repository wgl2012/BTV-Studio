package com.enderstudio.btvstudio.service

import com.enderstudio.btvstudio.bili.BiliExtra
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

enum class ConvertMode(val label: String, val ext: String) {
    MERGE_MP4("视频+音频 → MP4", "mp4"),
    AUDIO_M4A("仅音频 → M4A（无损快转）", "m4a"),
    AUDIO_MP3("仅音频 → MP3（LAME 重编码）", "mp3"),
    CONCAT_MP4("多文件拼接 → 单个 MP4（无损）", "mp4"),
    CONCAT_M4A("多文件拼接 → 单个 M4A（无损）", "m4a"),
    CONCAT_MP3("多文件拼接 → 单个 MP3（帧拼接）", "mp3");

    val isConcat: Boolean
        get() = this == CONCAT_MP4 || this == CONCAT_M4A || this == CONCAT_MP3
}

enum class TaskState(val label: String) {
    WAITING("等待中"),
    RUNNING("转换中"),
    DONE("已完成"),
    FAILED("失败"),
    CANCELED("已取消")
}

class ConvertTask(
    val id: Long,
    val baseName: String,
    val videoPath: String?,
    val audioPath: String?,
    val mode: ConvertMode,
    val outDir: String,
    val deleteSource: Boolean,
    val mp3Bitrate: Int,
    val expectedBytes: Long = 0L,
    val skipIfExists: Boolean = false,
    val bili: BiliExtra? = null,
    val concatInputs: List<String> = emptyList(),
    val concatAudioInputs: List<String> = emptyList()
) {
    @Volatile var state: TaskState = TaskState.WAITING
    @Volatile var progress: Float = 0f
    @Volatile var message: String = "等待中"
    @Volatile var phase: String = ""
    @Volatile var speedText: String = ""
    @Volatile var etaText: String = ""
    @Volatile var resultPath: String? = null
    @Volatile var canceled: Boolean = false

    val displayName: String get() = "$baseName.${mode.ext}"
}

object TaskStore {

    private val seq = AtomicLong(0)

    val tasks = CopyOnWriteArrayList<ConvertTask>()

    fun newId(): Long = seq.incrementAndGet()

    fun add(task: ConvertTask) {
        tasks += task
    }

    fun clearFinished() {
        tasks.removeAll {
            it.state == TaskState.DONE || it.state == TaskState.CANCELED || it.state == TaskState.FAILED
        }
    }

    fun cancelAll() {
        tasks.forEach {
            if (it.state == TaskState.WAITING || it.state == TaskState.RUNNING) it.canceled = true
        }
    }

    fun hasActive(): Boolean = tasks.any { it.state == TaskState.WAITING || it.state == TaskState.RUNNING }

    fun runningTask(): ConvertTask? = tasks.firstOrNull { it.state == TaskState.RUNNING }
}
