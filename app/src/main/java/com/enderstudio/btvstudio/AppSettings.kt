package com.enderstudio.btvstudio

import android.content.Context
import android.os.Environment
import java.io.File

object AppSettings {

    private const val PREF = "m4s_prefs"

    const val NAMING_TITLE = 0
    const val NAMING_FILENAME = 1

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun defaultOutDir(ctx: Context): String {
        return if (Environment.isExternalStorageManager()) {
            "/storage/emulated/0/M4SMerger"
        } else {
            (ctx.getExternalFilesDir(null) ?: ctx.filesDir).absolutePath + "/M4SMerger"
        }
    }

    fun outDir(ctx: Context): String {
        val saved = prefs(ctx).getString("out_dir", null)
        return if (saved.isNullOrBlank()) defaultOutDir(ctx) else saved
    }

    fun setOutDir(ctx: Context, path: String) {
        prefs(ctx).edit().putString("out_dir", path).apply()
        File(path).mkdirs()
    }

    fun deleteSource(ctx: Context): Boolean = prefs(ctx).getBoolean("delete_source", false)
    fun setDeleteSource(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("delete_source", v).apply()

    fun mp3Bitrate(ctx: Context): Int = prefs(ctx).getInt("mp3_bitrate", 192)
    fun setMp3Bitrate(ctx: Context, v: Int) = prefs(ctx).edit().putInt("mp3_bitrate", v).apply()

    fun skipExisting(ctx: Context): Boolean = prefs(ctx).getBoolean("skip_existing", false)
    fun setSkipExisting(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("skip_existing", v).apply()

    fun biliRoot(ctx: Context): String? = prefs(ctx).getString("bili_root", null)
    fun setBiliRoot(ctx: Context, path: String) = prefs(ctx).edit().putString("bili_root", path).apply()

    fun biliDanmakuAss(ctx: Context): Boolean = prefs(ctx).getBoolean("bili_danmaku", true)
    fun setBiliDanmakuAss(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("bili_danmaku", v).apply()

    fun biliNfo(ctx: Context): Boolean = prefs(ctx).getBoolean("bili_nfo", true)
    fun setBiliNfo(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("bili_nfo", v).apply()

    fun biliDeleteSource(ctx: Context): Boolean = prefs(ctx).getBoolean("bili_delete_source", false)
    fun setBiliDeleteSource(ctx: Context, v: Boolean) = prefs(ctx).edit().putBoolean("bili_delete_source", v).apply()

    fun naming(ctx: Context): Int = prefs(ctx).getInt("naming", NAMING_TITLE)
    fun setNaming(ctx: Context, v: Int) = prefs(ctx).edit().putInt("naming", v).apply()
}
