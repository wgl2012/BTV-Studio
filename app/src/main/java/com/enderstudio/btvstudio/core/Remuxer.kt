package com.enderstudio.btvstudio.core

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * 纯系统接口转封装：MediaExtractor 拆轨 → MediaMuxer 封箱。
 *
 * 长视频优化：
 *  - 8MB 直连缓冲，减少 readSampleData 次数
 *  - 进度按 400ms 节流，10 小时（百万级 sample）也不会把主线程刷爆
 *  - 每条轨拷完立即回调，调用方可以马上删临时文件，早点腾出空间
 */
object Remuxer {

    private const val TAG = "Remuxer"
    private const val BUFFER_SIZE = 8 * 1024 * 1024
    private const val PROGRESS_INTERVAL_MS = 400L

    class CancelException : Exception("任务已取消")

    private data class Source(
        val path: String,
        val mimePrefix: String,
        val trackIndex: Int,
        val outIndex: Int,
        val durationUs: Long
    )

    fun remux(
        videoPath: String?,
        audioPath: String?,
        outFile: File,
        wantVideo: Boolean = true,
        wantAudio: Boolean = true,
        progress: (Float) -> Unit = {},
        isCanceled: () -> Boolean = { false },
        onTrackFinished: ((String) -> Unit)? = null
    ) {
        val extractors = HashMap<String, MediaExtractor>()
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        var lastReport = 0L
        fun report(v: Float, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (force || now - lastReport >= PROGRESS_INTERVAL_MS) {
                lastReport = now
                progress(v.coerceIn(0f, 1f))
            }
        }

        try {
            val sources = mutableListOf<Source>()
            var orientation = 0

            fun addSource(path: String, prefix: String) {
                val ex = extractors.getOrPut(path) {
                    MediaExtractor().also { it.setDataSource(path) }
                }
                var index = -1
                for (i in 0 until ex.trackCount) {
                    val fmt = ex.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith(prefix)) {
                        index = i
                        break
                    }
                }
                if (index < 0) {
                    Log.w(TAG, "$path 没有 $prefix 轨道")
                    return
                }
                val fmt = ex.getTrackFormat(index)
                val duration =
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
                val outIndex = muxer.addTrack(fmt)
                if (prefix == "video/" && fmt.containsKey(MediaFormat.KEY_ROTATION)) {
                    orientation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                }
                sources += Source(path, prefix, index, outIndex, duration)
            }

            if (wantVideo && videoPath != null) addSource(videoPath, "video/")
            if (wantAudio && audioPath != null) addSource(audioPath, "audio/")
            if (sources.isEmpty()) throw IllegalStateException("没有找到可转换的轨道")

            if (orientation != 0) muxer.setOrientationHint(orientation)
            muxer.start()
            started = true

            val totalDuration = sources.sumOf { it.durationUs }
            var finishedDuration = 0L
            val buffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
            val info = MediaCodec.BufferInfo()

            for (src in sources) {
                val ex = extractors.getValue(src.path)
                ex.selectTrack(src.trackIndex)
                ex.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                var lastTs = -1L
                while (true) {
                    if (isCanceled()) throw CancelException()
                    val size = ex.readSampleData(buffer, 0)
                    if (size < 0) break
                    var ts = ex.sampleTime
                    if (ts < lastTs) ts = lastTs
                    lastTs = ts
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = ts
                    info.flags = ex.sampleFlags
                    muxer.writeSampleData(src.outIndex, buffer, info)
                    ex.advance()
                    if (src.durationUs > 0 && totalDuration > 0) {
                        report((finishedDuration + ts) * 1f / totalDuration)
                    }
                }
                finishedDuration += src.durationUs
                onTrackFinished?.invoke(src.mimePrefix)
            }
            report(1f, force = true)
        } catch (e: CancelException) {
            outFile.delete()
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "转封装失败: ${outFile.absolutePath}", e)
            outFile.delete()
            throw e
        } finally {
            try {
                if (started) muxer.stop()
            } catch (_: Exception) {
            }
            try {
                muxer.release()
            } catch (_: Exception) {
            }
            extractors.values.forEach {
                try {
                    it.release()
                } catch (_: Exception) {
                }
            }
        }
    }
}
