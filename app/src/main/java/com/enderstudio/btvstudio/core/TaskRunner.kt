package com.enderstudio.btvstudio.core

import android.content.Context
import android.media.MediaScannerConnection
import android.os.StatFs
import android.util.Log
import com.enderstudio.btvstudio.service.ConvertMode
import com.enderstudio.btvstudio.service.ConvertTask
import com.enderstudio.btvstudio.service.TaskState
import java.io.File

/**
 * 单个任务的完整流程（长视频版）：
 * 空间预检 → 准备源（root 时流式拷贝，带进度）→ 转封装/编码 → 收尾清理。
 *
 * 长视频关键点：
 *  - 开工前先算「需要多少可用空间」，不够立刻失败，不会拷到一半才炸
 *  - 每条轨处理完立刻删临时文件，尽早腾空间
 *  - 进度 500ms 节流，并给出速度 / 剩余时间
 */
object TaskRunner {

    private const val TAG = "TaskRunner"
    private const val COPY_WEIGHT = 0.2f
    private const val SPACE_MARGIN = 200L * 1024 * 1024

    fun run(ctx: Context, task: ConvertTask) {
        task.state = TaskState.RUNNING
        task.progress = 0f
        task.phase = "准备"
        task.message = "准备源文件…"

        val cache = File(ctx.cacheDir, "src").apply { mkdirs() }
        val prepared = LinkedHashMap<String, SourcePrep.Prepared>()
        val startedAt = System.currentTimeMillis()
        var lastUiAt = 0L

        fun updateProgress(value: Float) {
            task.progress = value.coerceIn(0f, 1f)
            val now = System.currentTimeMillis()
            if (now - lastUiAt < 500) return
            lastUiAt = now
            val elapsed = (now - startedAt) / 1000.0
            val doneBytes = task.expectedBytes.toDouble() * value
            if (elapsed > 1.0 && value > 0.03 && doneBytes > 0) {
                val speed = doneBytes / elapsed
                task.speedText = FormatUtil.size(speed.toLong()) + "/s"
                task.etaText = FormatUtil.eta(elapsed / value * (1 - value))
            }
        }

        fun sizeOf(path: String?): Long {
            if (path == null) return 0L
            val f = File(path)
            return if (Scanner.isReadable(path)) f.length() else RootShell.statSize(path)
        }

        val outDir = File(task.outDir).apply { mkdirs() }
        try {
            // 1. 空间预检：只有「本进程读不到、必须 root 拷贝」的源才需要额外空间
            val rawSources = if (task.mode.isConcat) task.concatInputs + task.concatAudioInputs
            else listOfNotNull(task.videoPath, task.audioPath)
            val copySources = rawSources.distinct().filter { SourcePrep.needsCopy(it) }
            if (copySources.isNotEmpty()) {
                val need = copySources.sumOf { sizeOf(it) } + SPACE_MARGIN
                val outFree = availableBytes(task.outDir)
                val cacheFree = availableBytes(ctx.cacheDir.absolutePath)
                if (outFree < need || cacheFree < need) {
                    throw IllegalStateException(
                        "空间不足：root 源文件需先拷一份到应用缓存，约需 ${FormatUtil.size(need)}；" +
                                "当前可用 输出 ${FormatUtil.size(outFree)} / 缓存 ${FormatUtil.size(cacheFree)}"
                    )
                }
            }

            val mode = task.mode
            val copyTotal = copySources.size
            var copyDoneCount = 0

            fun prep(path: String, label: String): String {
                val cached = prepared[path]
                if (cached != null) return cached.path
                task.phase = "$label 拷贝"
                val result = SourcePrep.prepare(
                    path = path,
                    cacheDir = cache,
                    onBytes = { done, expected ->
                        val frac = if (expected > 0) (done.toFloat() / expected) else 0f
                        task.message = "$label 拷贝 ${(frac * 100).toInt()}%（${FormatUtil.size(done)}/${FormatUtil.size(expected)}）"
                        if (copyTotal > 0) {
                            updateProgress(((copyDoneCount + frac) / copyTotal) * COPY_WEIGHT)
                        }
                    },
                    isCanceled = { task.canceled }
                )
                prepared[path] = result
                if (result.temp != null) copyDoneCount++
                return result.path
            }

            val videoSrc: String? =
                if (mode == ConvertMode.MERGE_MP4) task.videoPath?.let { prep(it, "视频") } else null
            val audioSrc: String? =
                when {
                    task.audioPath != null -> prep(task.audioPath, "音频")
                    mode != ConvertMode.MERGE_MP4 && task.videoPath != null -> prep(task.videoPath, "音频")
                    else -> null
                }

            val concatSrc: List<String> =
                if (mode.isConcat) task.concatInputs.map { prep(it, "源") } else emptyList()
            val concatAudio: List<String> =
                if (mode.isConcat && task.concatAudioInputs.isNotEmpty()) {
                    task.concatAudioInputs.map { prep(it, "音频源") }
                } else {
                    concatSrc
                }

            if (!mode.isConcat) {
                if (mode == ConvertMode.MERGE_MP4 && videoSrc == null) {
                    throw IllegalStateException("缺少视频轨，无法合并")
                }
                if (mode != ConvertMode.MERGE_MP4 && audioSrc == null) {
                    throw IllegalStateException("缺少音频轨，无法导出音频")
                }
            } else if (concatSrc.size < 2) {
                throw IllegalStateException("拼接至少需要 2 个文件")
            }

            // 2. 输出文件
            val plain = File(outDir, "${task.baseName}.${mode.ext}")
            if (task.skipIfExists && plain.exists() && plain.length() > 0) {
                task.resultPath = plain.absolutePath
                task.progress = 1f
                task.state = TaskState.DONE
                task.message = "已存在，跳过：${plain.name}"
                return
            }
            val outFile = uniqueOutput(plain)

            task.phase = "转换"
            task.message = "转换中…"

            fun convertProgress(p: Float) {
                updateProgress(COPY_WEIGHT + p * (1f - COPY_WEIGHT))
            }

            when (mode) {
                ConvertMode.MERGE_MP4 -> Remuxer.remux(
                    videoPath = videoSrc,
                    audioPath = audioSrc,
                    outFile = outFile,
                    wantVideo = true,
                    wantAudio = audioSrc != null,
                    progress = { convertProgress(it) },
                    isCanceled = { task.canceled },
                    onTrackFinished = {
                        // 视频轨写完后，若音频来自另一个文件，视频临时文件可以马上删
                        if (task.videoPath != null && task.audioPath != null && task.audioPath != task.videoPath) {
                            deleteTempOf(prepared, task.videoPath)
                        }
                    }
                )

                ConvertMode.AUDIO_M4A -> AudioTranscoder.extractM4a(
                    sourcePath = audioSrc!!,
                    outFile = outFile,
                    progress = { convertProgress(it) },
                    isCanceled = { task.canceled }
                )

                ConvertMode.AUDIO_MP3 -> AudioTranscoder.extractMp3(
                    sourcePath = audioSrc!!,
                    outFile = outFile,
                    bitrateKbps = task.mp3Bitrate,
                    progress = { convertProgress(it) },
                    isCanceled = { task.canceled }
                )

                ConvertMode.CONCAT_MP4 -> ConcatMuxer.concatMuxed(
                    inputs = concatSrc,
                    outFile = outFile,
                    wantVideo = true,
                    wantAudio = true,
                    audioInputs = concatAudio,
                    progress = { convertProgress(it) },
                    isCanceled = { task.canceled }
                )

                ConvertMode.CONCAT_M4A -> ConcatMuxer.concatMuxed(
                    inputs = if (task.concatAudioInputs.isNotEmpty()) concatAudio else concatSrc,
                    outFile = outFile,
                    wantVideo = false,
                    wantAudio = true,
                    progress = { convertProgress(it) },
                    isCanceled = { task.canceled }
                )

                ConvertMode.CONCAT_MP3 -> ConcatMuxer.concatMp3(
                    inputs = concatSrc,
                    outFile = outFile,
                    progress = { convertProgress(it) },
                    isCanceled = { task.canceled }
                )
            }

            task.resultPath = outFile.absolutePath
            updateProgress(1f)
            task.speedText = ""
            task.etaText = ""
            task.state = TaskState.DONE
            task.message = "已保存：${outFile.name}（${FormatUtil.size(outFile.length())}）"

            runCatching {
                MediaScannerConnection.scanFile(ctx, arrayOf(outFile.absolutePath), null, null)
            }

            // B 站模式：字幕 / 弹幕 ASS / NFO 跟成片放一起（必须在删源文件之前）
            task.bili?.let { extra ->
                try {
                    com.enderstudio.btvstudio.bili.BiliOutputWriter.write(outFile, extra)
                } catch (e: Exception) {
                    Log.w(TAG, "附加产物写入失败", e)
                }
            }

            if (task.deleteSource) {
                if (task.mode.isConcat) {
                    task.concatInputs.forEach { deleteSourceFile(it) }
                } else {
                    deleteSourceFile(task.videoPath)
                    if (task.audioPath != null && task.audioPath != task.videoPath) deleteSourceFile(task.audioPath)
                }
            }
        } catch (e: Remuxer.CancelException) {
            task.state = TaskState.CANCELED
            task.message = "已取消"
        } catch (e: ConcatMuxer.CancelException) {
            task.state = TaskState.CANCELED
            task.message = "已取消"
        } catch (e: Exception) {
            Log.e(TAG, "任务失败: ${task.baseName}", e)
            task.state = TaskState.FAILED
            task.message = e.message?.takeIf { it.isNotBlank() } ?: (e.javaClass.simpleName + " 转换失败")
        } finally {
            prepared.values.forEach { p -> runCatching { p.temp?.delete() } }
            if (task.mode.isConcat) {
                val cacheRoot = ctx.cacheDir.absolutePath
                task.concatInputs.filter { it.startsWith(cacheRoot) }.forEach { runCatching { File(it).delete() } }
            }
            task.speedText = ""
            task.etaText = ""
            task.phase = ""

            runCatching {
                val out = task.resultPath?.let { File(it) }
                HistoryStore.record(
                    ctx,
                    HistoryStore.Entry(
                        id = task.id,
                        time = System.currentTimeMillis(),
                        mode = task.mode.label,
                        title = task.baseName,
                        output = task.resultPath,
                        size = out?.length() ?: 0L,
                        ok = task.state == TaskState.DONE,
                        message = task.message,
                        inputCount = if (task.mode.isConcat) task.concatInputs.size
                        else listOfNotNull(task.videoPath, task.audioPath).distinct().size
                    )
                )
            }
        }
    }

    private fun deleteTempOf(prepared: Map<String, SourcePrep.Prepared>, origin: String?) {
        if (origin == null) return
        prepared[origin]?.temp?.let { runCatching { it.delete() } }
    }

    private fun availableBytes(path: String): Long = try {
        StatFs(path).availableBytes
    } catch (e: Exception) {
        0L
    }

    private fun uniqueOutput(file: File): File {
        if (!file.exists()) return file
        val parent = file.parentFile
        val base = file.nameWithoutExtension
        val ext = file.extension
        var i = 1
        while (true) {
            val candidate = File(parent, "${base}_$i.$ext")
            if (!candidate.exists()) return candidate
            i++
        }
    }

    private fun deleteSourceFile(path: String?) {
        if (path == null) return
        val f = File(path)
        if (f.delete()) return
        if (RootShell.detect()) {
            RootShell.exec("rm -f '${RootShell.escape(path)}'", 20_000)
        }
    }
}
