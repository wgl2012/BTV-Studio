package com.enderstudio.btvstudio.core

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Locale

/**
 * 拼接引擎（无损，不解码不重编码）。
 *
 * - MP4 / M4A：逐轨读取样本，时间戳整体平移后写进同一个 MediaMuxer。
 *   要求各文件轨道参数一致（编码、分辨率、采样率、声道），不一致直接报错而不是悄悄出错片。
 * - MP3：MP3 是帧序列，字节级拼接即可；顺便去掉后续文件的 ID3 标签与 Xing/Info 头帧，避免时长信息错乱。
 */
object ConcatMuxer {

    private const val TAG = "ConcatMuxer"
    private const val BUFFER_SIZE = 8 * 1024 * 1024

    class CancelException : Exception("任务已取消")

    class MismatchException(message: String) : Exception(message)

    /** 拼接 MP4 / M4A。wantVideo=false 时只拼音频（用于 m4a）。 */
    fun concatMuxed(
        inputs: List<String>,
        outFile: File,
        wantVideo: Boolean,
        wantAudio: Boolean,
        audioInputs: List<String> = inputs,
        progress: (Float) -> Unit = {},
        isCanceled: () -> Boolean = { false }
    ) {
        require(inputs.isNotEmpty()) { "没有输入文件" }
        if (!wantVideo) require(audioInputs.isNotEmpty()) { "没有音频输入" }
        val extractors = mutableListOf<MediaExtractor>()
        var muxer: MediaMuxer? = null
        var started = false

        try {
            val formats = inspect(inputs, audioInputs, wantVideo, wantAudio)

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val videoOut = if (wantVideo) muxer.addTrack(formats.video!!) else -1
            val audioOut = if (wantAudio) muxer.addTrack(formats.audio!!) else -1
            formats.video?.let { f ->
                if (f.containsKey(MediaFormat.KEY_ROTATION)) {
                    val rot = f.getInteger(MediaFormat.KEY_ROTATION)
                    if (rot != 0) muxer.setOrientationHint(rot)
                }
            }
            muxer.start()
            started = true

            val pairs = inputs.indices.map { it }
            val totalBytes = (inputs + audioInputs).distinct().sumOf { File(it).length() }.coerceAtLeast(1L)
            var bytesDone = 0L
            var baseUs = 0L
            val buffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
            val info = MediaCodec.BufferInfo()

            pairs.forEach { idx ->
                val path = inputs[idx]
                val vEx = if (wantVideo) trackExtractor(path, "video/") else null
                val aPath = audioInputs.getOrElse(idx) { path }
                val aEx = if (wantAudio) trackExtractor(aPath, "audio/") else null
                vEx?.let { extractors += it }
                aEx?.let { extractors += it }

                var maxTs = 0L
                while (true) {
                    if (isCanceled()) throw CancelException()
                    val vTs = vEx?.sampleTime ?: -1L
                    val aTs = aEx?.sampleTime ?: -1L
                    if (vTs < 0 && aTs < 0) break
                    val useVideo = if (vTs >= 0 && aTs >= 0) vTs <= aTs else vTs >= 0
                    val ex = if (useVideo) vEx!! else aEx!!
                    val size = ex.readSampleData(buffer, 0)
                    if (size < 0) {
                        ex.advance()
                        continue
                    }
                    val ts = ex.sampleTime
                    maxTs = maxOf(maxTs, ts)
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = baseUs + ts
                    info.flags = ex.sampleFlags
                    muxer.writeSampleData(if (useVideo) videoOut else audioOut, buffer, info)
                    bytesDone += size
                    progress((bytesDone.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f))
                    ex.advance()
                }
                val declared = maxOf(durationOf(vEx), durationOf(aEx))
                baseUs += if (declared > 0) declared else maxTs + 33_000L
                try { vEx?.release() } catch (_: Exception) {}
                try { aEx?.release() } catch (_: Exception) {}
            }
            progress(1f)
        } catch (e: CancelException) {
            outFile.delete()
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "拼接失败: ${outFile.absolutePath}", e)
            outFile.delete()
            throw e
        } finally {
            try {
                if (started) muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
            extractors.forEach {
                try {
                    it.release()
                } catch (_: Exception) {
                }
            }
        }
    }

    private class Formats(val video: MediaFormat?, val audio: MediaFormat?)

    /** 检查所有输入是否同参数；返回第一份的轨道格式 */
    private fun inspect(
        inputs: List<String>,
        audioInputs: List<String>,
        wantVideo: Boolean,
        wantAudio: Boolean
    ): Formats {
        var videoFmt: MediaFormat? = null
        var audioFmt: MediaFormat? = null
        var videoKey = ""
        var audioKey = ""

        inputs.forEachIndexed { index, path ->
            val ex = MediaExtractor()
            try {
                ex.setDataSource(path)
                val vIdx = findTrack(ex, "video/")
                val aIdx = findTrack(ex, "audio/")
                if (wantVideo && vIdx < 0) throw MismatchException("第 ${index + 1} 个文件没有视频轨道：${fileName(path)}")
                if (wantAudio && aIdx < 0) throw MismatchException("第 ${index + 1} 个文件没有音频轨道：${fileName(path)}")
                if (vIdx >= 0) {
                    val f = ex.getTrackFormat(vIdx)
                    val key = "${f.getString(MediaFormat.KEY_MIME)}/${f.getInteger(MediaFormat.KEY_WIDTH)}x${f.getInteger(MediaFormat.KEY_HEIGHT)}"
                    if (videoKey.isEmpty()) {
                        videoKey = key
                        videoFmt = f
                    } else if (key != videoKey) {
                        throw MismatchException("视频参数不一致：${fileName(inputs[0])} 是 $videoKey，${fileName(path)} 是 $key")
                    }
                }
                if (wantAudio && aIdx >= 0 && index < audioInputs.size && audioInputs == inputs) {
                    val f = ex.getTrackFormat(aIdx)
                    val sr = if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) f.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
                    val ch = if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
                    val key = "${f.getString(MediaFormat.KEY_MIME)}/${sr}Hz/${ch}ch"
                    if (audioKey.isEmpty()) {
                        audioKey = key
                        audioFmt = f
                    } else if (key != audioKey) {
                        throw MismatchException("音频参数不一致：${fileName(inputs[0])} 是 $audioKey，${fileName(path)} 是 $key")
                    }
                }
            } finally {
                try {
                    ex.release()
                } catch (_: Exception) {
                }
            }
        }
        if (wantAudio && audioInputs !== inputs) {
            audioFmt = null
            audioInputs.forEachIndexed { index, path ->
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(path)
                    val aIdx = findTrack(ex, "audio/")
                    if (aIdx < 0) throw MismatchException("第 ${index + 1} 个音频文件没有音频轨道：${fileName(path)}")
                    val f = ex.getTrackFormat(aIdx)
                    val sr = if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) f.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
                    val ch = if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
                    val key = "${f.getString(MediaFormat.KEY_MIME)}/${sr}Hz/${ch}ch"
                    if (audioKey.isEmpty()) {
                        audioKey = key
                        audioFmt = f
                    } else if (key != audioKey) {
                        throw MismatchException("音频参数不一致：${fileName(audioInputs[0])} 是 $audioKey，${fileName(path)} 是 $key")
                    }
                } finally {
                    try {
                        ex.release()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        if (wantVideo && videoFmt == null) throw MismatchException("没有可用的视频轨道")
        if (wantAudio && audioFmt == null) throw MismatchException("没有可用的音频轨道")
        return Formats(videoFmt, audioFmt)
    }

    private fun trackExtractor(path: String, prefix: String): MediaExtractor {
        val ex = MediaExtractor()
        ex.setDataSource(path)
        val idx = findTrack(ex, prefix)
        if (idx < 0) {
            ex.release()
            throw MismatchException("${fileName(path)} 缺少 $prefix 轨道")
        }
        ex.selectTrack(idx)
        return ex
    }

    private fun findTrack(ex: MediaExtractor, prefix: String): Int {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return -1
    }

    private fun durationOf(ex: MediaExtractor?): Long {
        if (ex == null) return 0L
        var best = 0L
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.containsKey(MediaFormat.KEY_DURATION)) best = maxOf(best, f.getLong(MediaFormat.KEY_DURATION))
        }
        return best
    }

    private fun fileName(path: String): String = path.substringAfterLast('/')

    // ---------------- MP3 字节级拼接 ----------------

    /**
     * MP3 是「帧的序列」，直接首尾相接就能播。
     * 需要处理：ID3v2（只保留第一个文件的）、ID3v1 尾巴、以及后续文件开头的 Xing/Info 头帧。
     */
    fun concatMp3(
        inputs: List<String>,
        outFile: File,
        progress: (Float) -> Unit = {},
        isCanceled: () -> Boolean = { false }
    ) {
        require(inputs.isNotEmpty()) { "没有输入文件" }
        val totalBytes = inputs.sumOf { File(it).length() }.coerceAtLeast(1L)
        var done = 0L
        var firstTag: ByteArray? = null

        try {
            outFile.outputStream().use { out ->
                inputs.forEachIndexed { index, path ->
                    if (isCanceled()) throw CancelException()
                    RandomAccessFile(File(path), "r").use { raf ->
                        val len = raf.length()
                        var pos = 0L

                        // ID3v2
                        val head = ByteArray(10)
                        var tagSize = 0L
                        if (len >= 10) {
                            raf.seek(0)
                            raf.readFully(head)
                            if (head.toString(Charsets.US_ASCII).startsWith("ID3")) {
                                val v2Size = ((head[6].toInt() and 0x7F) shl 21) or
                                        ((head[7].toInt() and 0x7F) shl 14) or
                                        ((head[8].toInt() and 0x7F) shl 7) or
                                        (head[9].toInt() and 0x7F)
                                val flag = head[5].toInt()
                                var tag = (10 + v2Size).toLong()
                                if (flag and 0x10 != 0) tag += 10 // footer
                                tagSize = tag
                                pos = tag
                                if (index == 0) {
                                    raf.seek(0)
                                    val buf = ByteArray(tagSize.toInt())
                                    raf.readFully(buf)
                                    firstTag = buf
                                }
                            }
                        }

                        // 第一个文件写自己的 ID3，后面文件不写
                        firstTag?.let { tag ->
                            if (index == 0) out.write(tag)
                        }

                        raf.seek(pos)
                        var first = true
                        while (pos < len) {
                            if (isCanceled()) throw CancelException()
                            val h = ByteArray(4)
                            if (pos + 4 > len) break
                            raf.readFully(h)
                            if ((h[0].toInt() and 0xFF) != 0xFF || (h[1].toInt() and 0xE0) != 0xE0) {
                                // 不是帧头：跳过一个字节继续同步
                                pos += 1
                                raf.seek(pos)
                                done += 1
                                continue
                            }
                            val version = (h[1].toInt() and 0x18) shr 3
                            val layer = (h[1].toInt() and 0x06) shr 1
                            val bitrateIdx = (h[2].toInt() and 0xF0) shr 4
                            val sampleIdx = (h[2].toInt() and 0x0C) shr 2
                            val pad = (h[2].toInt() and 0x02) shr 1
                            val mono = (h[3].toInt() and 0xC0) shr 6
                            val frameLen = frameLength(version, layer, bitrateIdx, sampleIdx, pad, mono)
                            if (frameLen <= 0 || pos + frameLen > len) {
                                pos += 1
                                raf.seek(pos)
                                done += 1
                                continue
                            }
                            val body = ByteArray(frameLen.toInt() - 4)
                            raf.readFully(body)
                            // 后续文件：跳过 Xing/Info 头帧
                            val isXing = String(body, Charsets.US_ASCII).let {
                                it.contains("Xing") || it.contains("Info")
                            }
                            if (!(index > 0 && first && isXing)) {
                                out.write(h)
                                out.write(body)
                            }
                            first = false
                            pos += frameLen
                            done += frameLen
                            progress((done.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f))
                        }
                    }
                }
            }
            progress(1f)
        } catch (e: CancelException) {
            outFile.delete()
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "MP3 拼接失败", e)
            outFile.delete()
            throw e
        }
    }

    private fun frameLength(
        versionBits: Int,
        layerBits: Int,
        bitrateIdx: Int,
        sampleIdx: Int,
        pad: Int,
        channelBits: Int
    ): Long {
        // 只处理 MPEG1/MPEG2 Layer III（LAME 输出的就是这种）
        val isMpeg1 = versionBits == 3
        val bitrateTable = if (isMpeg1) {
            intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        } else {
            intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
        }
        val sampleTable = if (isMpeg1) {
            intArrayOf(44100, 48000, 32000)
        } else {
            intArrayOf(22050, 24000, 16000)
        }
        if (bitrateIdx <= 0 || bitrateIdx >= 15) return 0
        if (sampleIdx >= 3) return 0
        if (layerBits != 1) return 0 // 只接受 Layer III
        val bitrate = bitrateTable[bitrateIdx] * 1000L
        val sampleRate = sampleTable[sampleIdx]
        val padding = pad
        return if (isMpeg1) {
            (144L * bitrate / sampleRate + padding)
        } else {
            (72L * bitrate / sampleRate + padding)
        }
    }

    fun describe(inputs: List<String>): String = String.format(
        Locale.US, "%d 个文件，共 %s",
        inputs.size,
        com.enderstudio.btvstudio.core.FormatUtil.size(inputs.sumOf { File(it).length() })
    )
}
