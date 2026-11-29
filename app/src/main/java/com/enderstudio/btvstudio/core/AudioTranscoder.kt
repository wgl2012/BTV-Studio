package com.enderstudio.btvstudio.core

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * 音频导出：
 *  - M4A：AAC 原样转封装（秒级，无损）
 *  - MP3：AAC 解码 → PCM → libmp3lame 编码
 *
 * v1.2 起 MP3 走「解码线程 + 编码线程 + 有界队列」流水线：
 *   MediaCodec 解码（多在硬解/DSP 上）与 LAME 编码（纯 CPU）重叠执行，
 *   队列容量 8 块、缓冲区池复用，编码慢时自动背压，不会把内存顶爆。
 */
object AudioTranscoder {

    private const val TAG = "AudioTranscoder"
    private const val PCM_BUFFER_FRAMES = 8192
    private const val QUEUE_CAPACITY = 8
    private const val PROGRESS_INTERVAL_MS = 400L

    fun extractM4a(
        sourcePath: String,
        outFile: File,
        progress: (Float) -> Unit,
        isCanceled: () -> Boolean,
        onTrackFinished: ((String) -> Unit)? = null
    ) {
        Remuxer.remux(
            videoPath = null,
            audioPath = sourcePath,
            outFile = outFile,
            wantVideo = false,
            wantAudio = true,
            progress = progress,
            isCanceled = isCanceled,
            onTrackFinished = onTrackFinished
        )
    }

    fun extractMp3(
        sourcePath: String,
        outFile: File,
        bitrateKbps: Int = 192,
        progress: (Float) -> Unit = {},
        isCanceled: () -> Boolean = { false }
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var pipeline: Mp3Pipeline? = null
        var lastReport = 0L
        var durationUs = 0L

        fun report(v: Float, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (force || now - lastReport >= PROGRESS_INTERVAL_MS) {
                lastReport = now
                progress(v.coerceIn(0f, 1f))
            }
        }

        try {
            extractor.setDataSource(sourcePath)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) throw IllegalStateException("没有音频轨，无法导出 MP3")
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            durationUs =
                if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            if (channels <= 0) channels = 2
            if (channels > 2) channels = 2

            FileOutputStream(outFile).use { fos ->
                fun ensurePipeline(): Mp3Pipeline {
                    pipeline?.let { return it }
                    val p = Mp3Pipeline(channels, sampleRate, bitrateKbps, fos)
                    if (!p.valid) throw IllegalStateException("MP3 编码器初始化失败")
                    p.start()
                    pipeline = p
                    return p
                }

                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false

                while (!outputDone) {
                    if (isCanceled()) throw Remuxer.CancelException()
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(5000)
                        if (inIdx >= 0) {
                            val input = decoder.getInputBuffer(inIdx)!!
                            val size = extractor.readSampleData(input, 0)
                            if (size < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = decoder.dequeueOutputBuffer(info, 5000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = decoder.outputFormat
                            sampleRate = if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                                of.getInteger(MediaFormat.KEY_SAMPLE_RATE) else sampleRate
                            channels = if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                                of.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else channels
                            if (channels <= 0) channels = 2
                            if (channels > 2) channels = 2
                            pcmEncoding = try {
                                if (of.containsKey(MediaFormat.KEY_PCM_ENCODING))
                                    of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                else AudioFormat.ENCODING_PCM_16BIT
                            } catch (e: Exception) {
                                AudioFormat.ENCODING_PCM_16BIT
                            }
                            ensurePipeline()
                        }

                        outIdx >= 0 -> {
                            if (info.size > 0) {
                                val pipe = ensurePipeline()
                                val buffer = decoder.getOutputBuffer(outIdx)!!
                                buffer.position(info.offset)
                                buffer.limit(info.offset + info.size)
                                val isFloat = pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT
                                val sampleCount = if (isFloat) info.size / 4 else info.size / 2
                                var srcPos = 0
                                var remaining = sampleCount
                                while (remaining > 0) {
                                    if (isCanceled()) throw Remuxer.CancelException()
                                    val target = pipe.acquireBuffer()
                                        ?: throw IllegalStateException("MP3 编码线程异常退出")
                                    val take = minOf(remaining, target.size)
                                    if (isFloat) {
                                        val fb = buffer.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                                        fb.position(srcPos)
                                        for (i in 0 until take) {
                                            val v = (fb.get() * 32767f).coerceIn(-32768f, 32767f)
                                            target[i] = v.toInt().toShort()
                                        }
                                    } else {
                                        buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                            .apply { position(srcPos) }.get(target, 0, take)
                                    }
                                    val frames = take / channels
                                    if (!pipe.submit(target, frames)) {
                                        throw IllegalStateException("MP3 编码线程异常退出")
                                    }
                                    srcPos += take
                                    remaining -= take
                                }
                                if (durationUs > 0) report(info.presentationTimeUs * 1f / durationUs)
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                        }

                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                    }
                }

                pipeline?.let { p ->
                    val err = p.finish()
                    if (err != null) throw err
                    if (isCanceled()) throw Remuxer.CancelException()
                }
                report(1f, force = true)
            }
        } catch (e: Remuxer.CancelException) {
            pipeline?.abort()
            outFile.delete()
            throw e
        } catch (e: Exception) {
            pipeline?.abort()
            Log.e(TAG, "MP3 导出失败", e)
            outFile.delete()
            throw e
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 编码侧：单线程消费 PCM 块 → LAME 编码 → 写 MP3。
     * 缓冲区由生产者归还，形成「池 + 有界队列」的背压结构。
     */
    private class Mp3Pipeline(
        private val channels: Int,
        sampleRate: Int,
        bitrateKbps: Int,
        private val out: OutputStream
    ) {
        private data class Chunk(val buffer: ShortArray, val frames: Int)

        private val queue = ArrayBlockingQueue<Chunk>(QUEUE_CAPACITY)
        private val pool = ArrayBlockingQueue<ShortArray>(QUEUE_CAPACITY)
        private val encoder = Mp3Encoder(sampleRate, channels, bitrateKbps)

        @Volatile
        var error: Throwable? = null
            private set

        private var thread: Thread? = null
        val valid: Boolean get() = encoder.valid

        fun start() {
            repeat(QUEUE_CAPACITY) { pool.offer(ShortArray(PCM_BUFFER_FRAMES * channels)) }
            thread = Thread({ runWriter() }, "m4s-mp3-encoder").also { it.start() }
        }

        /** 取一块空的 PCM 缓冲；编码线程挂掉时返回 null 让调用方中止 */
        fun acquireBuffer(): ShortArray? {
            while (true) {
                error?.let { return null }
                pool.poll(150, TimeUnit.MILLISECONDS)?.let { return it }
            }
        }

        /** 提交一块 PCM（阻塞式，队列满就等编码线程消化） */
        fun submit(buffer: ShortArray, frames: Int): Boolean {
            while (true) {
                if (error != null) {
                    pool.offer(buffer)
                    return false
                }
                if (queue.offer(Chunk(buffer, frames), 150, TimeUnit.MILLISECONDS)) return true
            }
        }

        /** 发送结束标记并等待编码线程收尾 */
        fun finish(): Throwable? {
            try {
                while (!queue.offer(Chunk(ShortArray(0), -1), 200, TimeUnit.MILLISECONDS)) {
                    if (error != null) break
                }
            } catch (_: InterruptedException) {
            }
            if (error != null) thread?.interrupt()
            thread?.join(5000)
            return error
        }

        fun abort() {
            error = error ?: Remuxer.CancelException()
            thread?.interrupt()
        }

        private fun runWriter() {
            val mp3Out = ByteArray(96 * 1024)
            try {
                while (true) {
                    val chunk = queue.take()
                    if (chunk.frames < 0) break
                    if (chunk.frames > 0) {
                        val written = encoder.encode(chunk.buffer, chunk.frames, mp3Out)
                        if (written > 0) out.write(mp3Out, 0, written)
                    }
                    pool.offer(chunk.buffer)
                }
                val flushed = encoder.flush(mp3Out)
                if (flushed > 0) out.write(mp3Out, 0, flushed)
                out.flush()
            } catch (t: Throwable) {
                Log.e(TAG, "MP3 编码线程异常", t)
                error = t
            } finally {
                runCatching { encoder.close() }
            }
        }
    }
}
