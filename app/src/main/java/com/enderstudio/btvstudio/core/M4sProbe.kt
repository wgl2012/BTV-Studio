package com.enderstudio.btvstudio.core

import android.util.Log
import java.io.RandomAccessFile

/**
 * 轻量 ISO-BMFF(MP4) 盒解析器。
 *
 * 只读取文件头部的 box 结构，用于判断一个 .m4s 文件里到底有视频轨还是音频轨，
 * 比 MediaExtractor 逐个打开快很多（扫描上千个文件也不会卡）。
 */
object M4sProbe {

    data class TrackInfo(
        val hasVideo: Boolean = false,
        val hasAudio: Boolean = false,
        val fragmented: Boolean = false,
        val ok: Boolean = false
    ) {
        val isMuxed: Boolean get() = hasVideo && hasAudio
    }

    private const val MAX_HEADER_BYTES = 6L * 1024 * 1024

    fun probe(path: String): TrackInfo {
        return try {
            RandomAccessFile(path, "r").use { raf -> scanTopLevel(raf) }
        } catch (e: Exception) {
            Log.w("M4sProbe", "probe failed: $path", e)
            TrackInfo()
        }
    }

    private fun scanTopLevel(raf: RandomAccessFile): TrackInfo {
        val length = raf.length()
        var pos = 0L
        while (pos + 8 <= length && pos < MAX_HEADER_BYTES) {
            raf.seek(pos)
            val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
            val type = readType(raf)
            var headerSize = 8L
            var boxSize = size32
            if (size32 == 1L) {
                boxSize = raf.readLong()
                headerSize = 16L
            } else if (size32 == 0L) {
                boxSize = length - pos
            }
            if (boxSize < headerSize) return TrackInfo()
            when (type) {
                "moov" -> return parseMoov(raf, pos + headerSize, pos + boxSize)
                "moof" -> { /* 片段头，继续往后找 moov */ }
            }
            pos += boxSize
        }
        return TrackInfo()
    }

    private fun parseMoov(raf: RandomAccessFile, start: Long, end: Long): TrackInfo {
        var hasVideo = false
        var hasAudio = false
        var fragmented = false
        forEachChild(raf, start, end) { type, payloadStart, payloadEnd ->
            when (type) {
                "trak" -> when (handlerTypeOfTrak(raf, payloadStart, payloadEnd)) {
                    "vide" -> hasVideo = true
                    "soun" -> hasAudio = true
                }
                "mvex" -> fragmented = true
            }
        }
        return TrackInfo(hasVideo, hasAudio, fragmented, ok = true)
    }

    private fun handlerTypeOfTrak(raf: RandomAccessFile, start: Long, end: Long): String? {
        var handler: String? = null
        forEachChild(raf, start, end) { type, payloadStart, payloadEnd ->
            if (type == "mdia" && handler == null) {
                handler = handlerTypeOfMdia(raf, payloadStart, payloadEnd)
            }
        }
        return handler
    }

    private fun handlerTypeOfMdia(raf: RandomAccessFile, start: Long, end: Long): String? {
        var handler: String? = null
        forEachChild(raf, start, end) { type, payloadStart, payloadEnd ->
            if (type == "hdlr" && handler == null && payloadEnd - payloadStart >= 12) {
                // 版本+flags(4) + pre_defined(4) + handler_type(4)
                raf.seek(payloadStart + 8)
                handler = readType(raf)
            }
        }
        return handler
    }

    /** 遍历 [start,end) 内的子 box，跳过内容不深入读取。 */
    private inline fun forEachChild(
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        action: (type: String, payloadStart: Long, payloadEnd: Long) -> Unit
    ) {
        var pos = start
        while (pos + 8 <= end) {
            raf.seek(pos)
            val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
            val type = readType(raf)
            var headerSize = 8L
            var boxSize = size32
            if (size32 == 1L) {
                if (pos + 16 > end) return
                boxSize = raf.readLong()
                headerSize = 16L
            } else if (size32 == 0L) {
                boxSize = end - pos
            }
            val payloadStart = pos + headerSize
            var payloadEnd = pos + boxSize
            if (boxSize < headerSize) return
            if (payloadEnd > end) payloadEnd = end
            action(type, payloadStart, payloadEnd)
            pos += boxSize
        }
    }

    private fun readType(raf: RandomAccessFile): String {
        val b = ByteArray(4)
        raf.readFully(b)
        return String(b, Charsets.US_ASCII)
    }
}
