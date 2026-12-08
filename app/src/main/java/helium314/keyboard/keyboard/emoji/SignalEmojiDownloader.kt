// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import helium314.keyboard.latin.utils.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Downloads the emoji artwork Signal uses (Apple-style) from Signal's update server into the app's private files,
 * where [SignalEmojiImages] picks it up. Nothing of it is part of the app itself.
 *
 * Signal publishes the images in "jumbomoji" packs: protobuf messages
 * `JumbomojiPack { repeated JumbomojiItem items = 1 }`, `JumbomojiItem { string name = 1; bytes image = 2 }`,
 * where the name is the emoji as hex UTF-16 code units and the image a 256 px WebP.
 */
object SignalEmojiDownloader {
    private const val TAG = "SignalEmojiDownloader"
    private const val STATIC = "https://updates.signal.org/static/android/emoji"
    private const val DYNAMIC = "https://updates.signal.org/dynamic/android/emoji"

    sealed interface State {
        data object Idle : State
        data class Running(val done: Int, val total: Int) : State
        data class Failed(val message: String) : State
        data object Done : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> get() = _state
    private val cancelled = AtomicBoolean(false)
    @Volatile private var worker: Thread? = null

    fun start(context: Context) {
        if (worker?.isAlive == true) return
        val appContext = context.applicationContext
        cancelled.set(false)
        _state.value = State.Running(0, 0)
        worker = Thread({
            _state.value = try {
                download(appContext)
                if (cancelled.get()) State.Idle else State.Done
            } catch (e: Exception) {
                Log.w(TAG, "download failed", e)
                if (cancelled.get()) State.Idle else State.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                SignalEmojiImages.dir(appContext, partial = true).deleteRecursively()
            }
        }, "signal-emoji-download").apply { isDaemon = true; start() }
    }

    fun cancel() { cancelled.set(true) }

    private fun download(context: Context) {
        val version = fetch("$DYNAMIC/version_v3.txt").toString(Charsets.UTF_8).trim().toInt()
        val data = JSONObject(fetch("$STATIC/$version/emoji_data.json").toString(Charsets.UTF_8))
        val densities = data.getJSONArray("densities").strings()
        val density = if ("xhdpi" in densities) "xhdpi" else densities.last()
        val packs = when (val jumbo = data.get("jumbomoji")) {
            is JSONObject -> jumbo.keys().asSequence().toList()
            is JSONArray -> jumbo.strings()
            else -> throw IOException("unexpected emoji data")
        }.sorted()

        val target = SignalEmojiImages.dir(context, partial = true)
        target.deleteRecursively()
        if (!target.mkdirs()) throw IOException("cannot create $target")
        val names = LinkedHashSet<String>()
        packs.forEachIndexed { i, pack ->
            if (cancelled.get()) return
            _state.value = State.Running(i, packs.size)
            parsePack(fetch("$STATIC/$version/$density/jumbo/$pack.proto")) { signalName, image ->
                val name = fileName(signalName)
                if (names.add(name)) File(target, "$name.webp").writeBytes(image)
            }
        }
        if (cancelled.get()) return
        File(target, SignalEmojiImages.NAMES_FILE).writeText("# Signal emoji version $version\n" + names.sorted().joinToString("\n") + "\n")
        SignalEmojiImages.install(context, target)
        Log.i(TAG, "installed ${names.size} Signal emoji, version $version")
    }

    private fun fetch(url: String): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK)
                throw IOException("HTTP ${connection.responseCode} for $url")
            return connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled.get()) throw IOException("cancelled")
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    /** Signal names are hex UTF-16 code units; files are named by hex code points without variation selectors. */
    fun fileName(signalName: String): String {
        val chars = CharArray(signalName.length / 4) { signalName.substring(it * 4, it * 4 + 4).toInt(16).toChar() }
        return SignalEmojiImages.nameOf(String(chars))
    }

    /** Calls [onItem] with name and image of each item in a jumbomoji pack. */
    fun parsePack(buf: ByteArray, onItem: (String, ByteArray) -> Unit) {
        var i = 0
        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                val b = buf[i++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        while (i < buf.size) {
            val key = varint()
            val length = varint().toInt()
            val itemEnd = i + length
            if (key.toInt() ushr 3 != 1 || key.toInt() and 7 != 2) { i = itemEnd; continue }
            var name: String? = null
            var image: ByteArray? = null
            while (i < itemEnd) {
                val k = varint().toInt()
                val n = varint().toInt()
                when (k ushr 3) {
                    1 -> name = String(buf, i, n, Charsets.UTF_8)
                    2 -> image = buf.copyOfRange(i, i + n)
                }
                i += n
            }
            i = itemEnd
            if (name != null && image != null) onItem(name, image)
        }
    }
}
