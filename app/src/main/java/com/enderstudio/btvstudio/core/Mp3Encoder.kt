package com.enderstudio.btvstudio.core

/** libmp3lame 的 JNI 封装（编译产物：libm4slame.so） */
class Mp3Encoder(
    private val sampleRate: Int,
    private val channels: Int,
    bitrateKbps: Int,
    quality: Int = 3
) : AutoCloseable {

    private var handle: Long = nativeInit(sampleRate, channels, bitrateKbps, quality)

    val valid: Boolean get() = handle != 0L

    /** @param frames 每声道采样点数（interleaved 时 pcm 长度 = frames * channels） */
    fun encode(pcm: ShortArray, frames: Int, out: ByteArray): Int {
        if (handle == 0L) return -1
        return nativeEncode(handle, pcm, frames, out)
    }

    fun flush(out: ByteArray): Int {
        if (handle == 0L) return 0
        return nativeFlush(handle, out)
    }

    override fun close() {
        if (handle != 0L) {
            nativeClose(handle)
            handle = 0L
        }
    }

    companion object {
        init {
            System.loadLibrary("m4slame")
        }

        @JvmStatic
        private external fun nativeInit(sampleRate: Int, channels: Int, bitrate: Int, quality: Int): Long

        @JvmStatic
        private external fun nativeEncode(handle: Long, pcm: ShortArray, frames: Int, out: ByteArray): Int

        @JvmStatic
        private external fun nativeFlush(handle: Long, out: ByteArray): Int

        @JvmStatic
        private external fun nativeClose(handle: Long)
    }
}
