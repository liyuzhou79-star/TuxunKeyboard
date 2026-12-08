// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji.kitchen

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Local Emoji Kitchen image store in the app's private files (excluded from backups).
 * Images are fetched from gstatic only when an emoji is opened in the kitchen, or by [EmojiKitchenDownloadJob].
 */
object EmojiKitchenStore {
    private const val TAG = "EmojiKitchenStore"
    private const val DIR = "emoji_kitchen"

    @Volatile private var index: EmojiKitchenIndex? = null
    private val executor = Executors.newFixedThreadPool(4) { r -> Thread(r, "emoji-kitchen-dl").apply { isDaemon = true } }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlight = HashMap<String, MutableList<(File?) -> Unit>>() // guarded by itself
    /** Paths that returned 404, so we don't retry them in this process. */
    private val missing: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    @Synchronized
    fun index(context: Context): EmojiKitchenIndex =
        index ?: context.assets.open("emoji_kitchen/index.bin").use { EmojiKitchenIndex.read(it) }.also { index = it }

    /** Loads the index on a background thread, so the first sticker suggestion doesn't block typing. */
    fun preload(context: Context) {
        if (index != null) return
        val appContext = context.applicationContext
        executor.execute {
            val start = System.currentTimeMillis()
            runCatching { index(appContext).warmUp() }.onFailure { Log.w(TAG, "could not load index", it) }
            Log.i(TAG, "index loaded in ${System.currentTimeMillis() - start} ms")
        }
    }

    fun dir(context: Context) = File(context.filesDir, DIR)

    fun file(context: Context, combo: KitchenCombo) = File(dir(context), index(context).relativePath(combo))

    fun isDownloaded(context: Context, combo: KitchenCombo) = file(context, combo).isFile

    fun contentUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.getString(R.string.emoji_kitchen_provider_authority), file)

    /** Calls [callback] on the main thread with the image file, downloading it first if necessary (null on failure). */
    fun fetch(context: Context, combo: KitchenCombo, callback: (File?) -> Unit) {
        val appContext = context.applicationContext
        val target = file(appContext, combo)
        if (target.isFile) { callback(target); return }
        val key = target.path
        synchronized(inFlight) {
            val waiting = inFlight[key]
            if (waiting != null) { waiting.add(callback); return }
            inFlight[key] = mutableListOf(callback)
        }
        executor.execute {
            val ok = downloadBlocking(appContext, combo)
            val callbacks = synchronized(inFlight) { inFlight.remove(key) } ?: return@execute
            mainHandler.post { callbacks.forEach { it(if (ok) target else null) } }
        }
    }

    /** Downloads all combinations of [emoji] in the background, so the kitchen works offline for it. */
    fun prefetchEmoji(context: Context, emoji: Int) {
        val appContext = context.applicationContext
        executor.execute {
            index(appContext).combosFor(emoji).forEach { c -> if (!isDownloaded(appContext, c)) fetch(appContext, c) { } }
        }
    }

    /** Blocking download of one image. Returns whether the file is now available. */
    fun downloadBlocking(context: Context, combo: KitchenCombo): Boolean {
        val target = file(context, combo)
        if (target.isFile) return true
        if (target.path in missing) return false
        val url = index(context).url(combo)
        return try {
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            try {
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        target.parentFile?.mkdirs()
                        val tmp = File(target.path + ".part")
                        connection.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                        tmp.renameTo(target)
                    }
                    HttpURLConnection.HTTP_NOT_FOUND -> { missing.add(target.path); false }
                    else -> false
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            Log.w(TAG, "download failed: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Whether gstatic answered 404 for [combo] in this process (not published any more). */
    fun isMissing(context: Context, combo: KitchenCombo) = file(context, combo).path in missing

    /** Number of downloaded images and their total size in bytes. Walks the directory; call off the main thread. */
    fun stats(context: Context): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        dir(context).walkTopDown().filter { it.isFile && it.name.endsWith(".png") }.forEach { count++; bytes += it.length() }
        return count to bytes
    }

    fun deleteAll(context: Context) {
        missing.clear()
        dir(context).deleteRecursively()
    }
}

/** Serves downloaded kitchen images to the target app for commitContent / clipboard / sharing. */
class EmojiKitchenProvider : FileProvider()
