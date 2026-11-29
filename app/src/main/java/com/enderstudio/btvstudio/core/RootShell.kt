package com.enderstudio.btvstudio.core

import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * root 能力封装（长视频版优化）：
 *  - 批量读文件头：一次 su 处理 N 个文件，避免「每个文件一次 su」的巨量开销
 *  - 流式拷贝：cat 直通应用私有目录，带字节进度、可随时取消
 *  - 目录列举、单文件大小
 */
object RootShell {

    private const val TAG = "RootShell"
    const val HEAD_BYTES = 512 * 1024

    @Volatile
    private var detected = false

    @Volatile
    var available = false
        private set

    data class ExecResult(val code: Int, val output: String)

    data class Entry(val name: String, val path: String, val isDir: Boolean, val size: Long)

    data class BatchItem(val path: String, val size: Long, val headFile: File?)

    fun detect(timeoutMs: Long = 8000): Boolean {
        if (detected) return available
        synchronized(this) {
            if (detected) return available
            val res = try {
                exec("id", timeoutMs)
            } catch (e: Exception) {
                null
            }
            available = res != null && res.output.contains("uid=0")
            detected = true
            Log.i(TAG, "root = $available")
            return available
        }
    }

    fun exec(cmd: String, timeoutMs: Long = 30_000): ExecResult {
        val process = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread {
            try {
                process.inputStream.use { stream ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        out.append(String(buf, 0, n))
                    }
                }
            } catch (_: Exception) {
            }
        }
        reader.start()
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            try {
                process.destroy()
            } catch (_: Exception) {
            }
        }
        reader.join(2000)
        return ExecResult(if (finished) process.exitValue() else -1, out.toString())
    }

    fun listDir(path: String): List<Entry> {
        val res = exec("LC_ALL=C ls -la '${escape(path)}'")
        val entries = mutableListOf<Entry>()
        res.output.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("total ")) return@forEach
            val parts = trimmed.split(Regex("\\s+"), limit = 8)
            if (parts.size < 8) return@forEach
            val typeChar = parts[0].firstOrNull() ?: return@forEach
            if (typeChar !in charArrayOf('-', 'd', 'l', 'c', 'b', 's')) return@forEach
            val name = parts[7]
            if (name == "." || name == "..") return@forEach
            val isDir = typeChar == 'd'
            val realName = if (typeChar == 'l' && name.contains(" -> ")) name.substringBefore(" -> ") else name
            val size = parts[4].toLongOrNull() ?: 0L
            entries += Entry(realName, if (path.endsWith("/")) path + realName else "$path/$realName", isDir, size)
        }
        return entries
    }

    /**
     * 批量取「大小 + 文件头」：一次 su 处理 [paths] 里的所有文件。
     * 长视频场景下文件本身很大，但只读 512KB 头，成本与时长无关。
     */
    fun readBatch(paths: List<String>, headDir: File, headBytes: Int = HEAD_BYTES): List<BatchItem> {
        if (paths.isEmpty()) return emptyList()
        headDir.mkdirs()
        val cmd = StringBuilder()
        cmd.append("i=0; for f in ")
        paths.forEach { cmd.append('\'').append(escape(it)).append("' ") }
        cmd.append("; do s=\$(stat -c %s \"\$f\" 2>/dev/null); ")
        cmd.append("head -c ").append(headBytes).append(" \"\$f\" > \"")
        cmd.append(headDir.absolutePath.replace("\"", "\\\"")).append("/\$i\" 2>/dev/null; ")
        cmd.append("echo \"\$s|\$i\"; i=\$((i+1)); done")

        val res = exec(cmd.toString(), 90_000)
        val sizeByIndex = HashMap<Int, Long>()
        res.output.lineSequence().forEach { line ->
            val idx = line.substringAfter('|').trim().toIntOrNull() ?: return@forEach
            sizeByIndex[idx] = line.substringBefore('|').trim().toLongOrNull() ?: 0L
        }
        return paths.mapIndexed { i, p ->
            val head = File(headDir, "$i")
            BatchItem(p, sizeByIndex[i] ?: 0L, if (head.exists() && head.length() > 0) head else null)
        }
    }

    /**
     * 流式把 [src] 拷到 [dst]（su cat 直通），带着进度、支持取消。
     * 比 `cp` 好在：能显示进度、能中途停、不占额外进程开销。
     */
    fun copyToPrivateStreaming(
        src: String,
        dst: File,
        onProgress: (Long) -> Unit = {},
        isCanceled: () -> Boolean = { false }
    ): Boolean {
        dst.parentFile?.mkdirs()
        var process: Process? = null
        var total = 0L
        try {
            val p = ProcessBuilder("su", "-c", "cat '${escape(src)}'").start()
            process = p
            val input = p.inputStream
            dst.outputStream().use { out ->
                val buf = ByteArray(1024 * 1024)
                var lastReport = 0L
                while (true) {
                    if (isCanceled()) {
                        p.destroy()
                        dst.delete()
                        return false
                    }
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                    val now = System.currentTimeMillis()
                    if (now - lastReport >= 400) {
                        lastReport = now
                        onProgress(total)
                    }
                }
            }
            p.waitFor(10, TimeUnit.SECONDS)
            onProgress(total)
            return dst.exists() && dst.length() > 0
        } catch (e: Exception) {
            Log.w(TAG, "流式拷贝失败: $src", e)
            return false
        } finally {
            try {
                process?.destroy()
            } catch (_: Exception) {
            }
        }
    }

    fun statSize(path: String): Long {
        val res = exec("stat -c %s '${escape(path)}' 2>/dev/null", 10_000)
        return res.output.trim().toLongOrNull() ?: 0L
    }

    /** 读小文本文件（app 能读就直接读，否则 su cat） */
    fun readText(path: String, maxBytes: Int = 2 * 1024 * 1024): String? {
        val f = File(path)
        if (f.isFile && f.canRead()) {
            return try {
                f.readText().take(maxBytes)
            } catch (e: Exception) {
                null
            }
        }
        val res = exec("head -c $maxBytes '${escape(path)}' 2>/dev/null", 20_000)
        return res.output.takeIf { it.isNotBlank() }
    }

    fun escape(s: String): String = s.replace("'", "'\\''")
}
