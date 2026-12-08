// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import android.content.Context
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap

/**
 * Extracts the bundled conversion dictionaries from assets once per app install/update
 * and memory-maps them, so they cost (almost) no heap.
 */
object ChineseDictionaries {
    private const val TAG = "ChineseDictionaries"
    const val PINYIN_SIMPLIFIED = "pinyin_simp.dict"
    const val ZHUYIN_TRADITIONAL = "zhuyin_trad.dict"

    private val loaded = ConcurrentHashMap<String, ConversionDictionary>()

    @Synchronized
    fun get(context: Context, name: String): ConversionDictionary? {
        loaded[name]?.let { return it }
        return try {
            val file = extract(context.applicationContext, name)
            RandomAccessFile(file, "r").use { raf ->
                ConversionDictionary(raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()))
            }.also { loaded[name] = it }
        } catch (e: Exception) {
            Log.e(TAG, "could not load $name", e)
            null
        }
    }

    /** Loads the dictionary on a background thread so the first key press does not wait for extraction. */
    fun preload(context: Context, name: String) {
        if (loaded.containsKey(name)) return
        val appContext = context.applicationContext
        Thread({ get(appContext, name) }, "chinese-dict-preload").start()
    }

    private fun extract(context: Context, name: String): File {
        val stamp = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val dir = File(context.noBackupFilesDir, "chinese").apply { mkdirs() }
        val target = File(dir, "$stamp-$name")
        if (target.isFile && target.length() > 0) return target
        dir.listFiles()?.filter { it.name.endsWith("-$name") }?.forEach { it.delete() }
        val tmp = File(dir, "$name.tmp")
        context.assets.open("chinese/$name").use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
        if (!tmp.renameTo(target)) throw IllegalStateException("could not move $tmp to $target")
        return target
    }
}
