package com.enderstudio.btvstudio.core

import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * 扫描目录 / 指定文件，产出 [MediaFile] 列表。
 *
 * 长视频优化点：
 *  - root 模式批量取「大小 + 文件头」（一次 su 40 个文件），不再一个文件一次 su
 *  - 文件头只读 512KB，与视频时长无关，10 小时和 10 分钟一样快
 */
object Scanner {

    private const val TAG = "Scanner"
    private const val BATCH_SIZE = 40

    data class Result(
        val files: List<MediaFile> = emptyList(),
        val skipped: Int = 0
    )

    fun scanFolder(
        dir: String,
        recursive: Boolean,
        cacheDir: File,
        onProgress: (String) -> Unit = {},
        isCanceled: () -> Boolean = { false }
    ): Result {
        return if (requiresRoot(dir)) {
            scanWithRoot(dir, recursive, cacheDir, onProgress, isCanceled)
        } else {
            scanWithFile(dir, recursive, cacheDir, onProgress, isCanceled)
        }
    }

    fun scanPaths(paths: List<String>, cacheDir: File, onProgress: (String) -> Unit = {}): Result {
        val files = mutableListOf<MediaFile>()
        var skipped = 0
        val unreadable = mutableListOf<String>()
        paths.forEach { p ->
            val readable = isReadable(p)
            if (readable) {
                val mf = classifyLocal(p, File(p).length())
                if (mf == null) skipped++ else files += mf
            } else {
                unreadable += p
            }
        }
        if (unreadable.isNotEmpty() && RootShell.detect()) {
            val headDir = File(cacheDir, "heads")
            unreadable.chunked(BATCH_SIZE).forEach { batch ->
                val items = RootShell.readBatch(batch, headDir)
                items.forEach { item ->
                    val mf = classifyHead(item.path, item.size, item.headFile) ?: guessByName(item.path, item.size)
                    if (mf == null) skipped++ else files += mf
                    item.headFile?.delete()
                }
            }
        } else {
            skipped += unreadable.size
        }
        onProgress("识别完成：${files.size} 个文件")
        return Result(files, skipped)
    }

    private fun requiresRoot(dir: String): Boolean {
        return try {
            val f = File(dir)
            if (!f.isDirectory) return true
            !isReadableDir(f)
        } catch (e: Exception) {
            true
        }
    }

    private fun isReadableDir(f: File): Boolean {
        val children = f.listFiles() ?: return false
        if (children.isEmpty()) return f.canRead()
        val sample = children.first()
        return try {
            if (sample.isDirectory) {
                isReadableDir(sample)
            } else {
                RandomAccessFile(sample, "r").use { it.readInt() }
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun scanWithFile(
        dir: String,
        recursive: Boolean,
        cacheDir: File,
        onProgress: (String) -> Unit,
        isCanceled: () -> Boolean
    ): Result {
        val files = mutableListOf<MediaFile>()
        var skipped = 0
        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(File(dir) to 1)
        var counter = 0
        while (queue.isNotEmpty()) {
            if (isCanceled()) break
            val (current, depth) = queue.removeFirst()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (isCanceled()) break
                if (child.isDirectory) {
                    if (recursive && depth < 8 && !child.name.startsWith(".")) queue.add(child to depth + 1)
                } else if (isTarget(child.name)) {
                    counter++
                    if (counter % 20 == 0) onProgress("已识别 $counter 个文件…")
                    val mf = classifyLocal(child.path, child.length())
                    if (mf == null) skipped++ else files += mf
                }
            }
        }
        onProgress("扫描完成：${files.size} 个文件")
        return Result(files, skipped)
    }

    private fun scanWithRoot(
        dir: String,
        recursive: Boolean,
        cacheDir: File,
        onProgress: (String) -> Unit,
        isCanceled: () -> Boolean
    ): Result {
        if (!RootShell.detect()) return Result()
        val depthArg = if (recursive) "" else "-maxdepth 1"
        val findCmd = "find '${RootShell.escape(dir)}' $depthArg -type f \\( -iname '*.m4s' -o -iname '*.mp4' \\) 2>/dev/null"
        onProgress("root 扫描：列文件…")
        val listRes = RootShell.exec(findCmd, 300_000)
        val paths = listRes.output.lineSequence()
            .filter { it.isNotBlank() && isTarget(it.substringAfterLast('/')) }
            .toList()
        Log.i(TAG, "root find 得到 ${paths.size} 个文件")
        if (paths.isEmpty()) {
            onProgress("扫描完成：0 个文件")
            return Result()
        }

        val files = mutableListOf<MediaFile>()
        var skipped = 0
        val headDir = File(cacheDir, "heads")
        var processed = 0
        paths.chunked(BATCH_SIZE).forEach { batch ->
            if (isCanceled()) return@forEach
            onProgress("识别 ${processed}/${paths.size}…")
            val items = RootShell.readBatch(batch, headDir)
            items.forEach { item ->
                val mf = classifyHead(item.path, item.size, item.headFile) ?: guessByName(item.path, item.size)
                if (mf == null) skipped++ else files += mf
                item.headFile?.delete()
            }
            processed += batch.size
        }
        headDir.delete()
        onProgress("扫描完成：${files.size} 个文件（跳过 ${skipped}）")
        return Result(files, skipped)
    }

    fun isTarget(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".m4s") || lower.endsWith(".mp4")
    }

    /** 本进程能直接读的路径 */
    fun isReadable(path: String): Boolean = try {
        val f = File(path)
        if (!f.isFile || !f.canRead()) {
            false
        } else {
            RandomAccessFile(f, "r").use { it.readInt() }
            true
        }
    } catch (e: Exception) {
        false
    }

    fun classifyLocal(path: String, size: Long): MediaFile? {
        val info = try {
            M4sProbe.probe(path)
        } catch (e: Exception) {
            M4sProbe.TrackInfo()
        }
        if (info.ok && (info.hasVideo || info.hasAudio)) {
            return MediaFile(path, size, info.hasVideo, info.hasAudio)
        }
        return guessByName(path, size)
    }

    private fun classifyHead(path: String, size: Long, headFile: File?): MediaFile? {
        if (headFile == null) return null
        val info = try {
            M4sProbe.probe(headFile.path)
        } catch (e: Exception) {
            M4sProbe.TrackInfo()
        }
        if (info.ok && (info.hasVideo || info.hasAudio)) {
            return MediaFile(path, size, info.hasVideo, info.hasAudio)
        }
        return null
    }

    /** 兜底：按 B 站命名里的清晰度 / 音质编号判断 */
    private fun guessByName(path: String, size: Long): MediaFile? {
        val name = path.substringAfterLast('/').lowercase()
        val audioQuality = Regex("[-_](302\\d{2}|303\\d{2})").containsMatchIn(name)
        val videoQuality = Regex("[-_](3[01]\\d{2})").containsMatchIn(name)
        return when {
            audioQuality -> MediaFile(path, size, false, true)
            videoQuality -> MediaFile(path, size, true, false)
            Regex("(^|[-_.])audio([-_.]|$)").containsMatchIn(name) -> MediaFile(path, size, false, true)
            Regex("(^|[-_.])video([-_.]|$)").containsMatchIn(name) -> MediaFile(path, size, true, false)
            else -> {
                Log.w(TAG, "无法识别轨道，跳过: $path")
                null
            }
        }
    }
}

/**
 * 保证给解码器的是「本进程能直接按路径打开」的文件。
 * 需要 root 拷贝时用流式 cat，并回调字节进度（长视频能看到动了没）。
 */
object SourcePrep {

    data class Prepared(val path: String, val temp: File?)

    class SourceUnreadableException(message: String) : Exception(message)

    fun needsCopy(path: String): Boolean = !Scanner.isReadable(path)

    fun prepare(
        path: String,
        cacheDir: File,
        onBytes: (Long, Long) -> Unit = { _, _ -> },
        isCanceled: () -> Boolean = { false }
    ): Prepared {
        if (Scanner.isReadable(path)) return Prepared(path, null)
        val tmp = File(cacheDir, "src_" + md5(path) + ".tmp")
        val expected = RootShell.statSize(path)
        onBytes(0L, expected)
        if (RootShell.copyToPrivateStreaming(
                src = path,
                dst = tmp,
                onProgress = { bytes -> onBytes(bytes, expected) },
                isCanceled = isCanceled
            )
        ) {
            return Prepared(tmp.absolutePath, tmp)
        }
        tmp.delete()
        throw SourceUnreadableException("无法读取源文件（root 拷贝失败或空间不足）：$path")
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        return d.joinToString("") { "%02x".format(it) }.substring(0, 12)
    }
}
