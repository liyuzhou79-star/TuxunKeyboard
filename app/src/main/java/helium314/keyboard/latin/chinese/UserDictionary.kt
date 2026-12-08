// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/**
 * The user dictionary: custom words added by hand in settings, or auto-learned
 * from typing. Stored on-device only, never uploaded.
 *
 * File format (one entry per line): word<TAB>pinyin key<TAB>manual|auto<TAB>freq
 * Pending auto-learn counts live in a second file: key<TAB>word<TAB>count.
 * A word is auto-added once it has been typed twice and is not in the system dictionary.
 */
class UserDictionary(private val dir: File) : UserWordSource {
    data class Entry(val word: String, val key: String, val manual: Boolean, val freq: Int)

    /** System dictionary, used only to tell custom words apart from system words. */
    var systemDict: ConversionDictionary? = null

    private val byKey = HashMap<String, MutableList<Entry>>()
    private val byWord = HashMap<String, Entry>()
    private val pending = HashMap<String, Int>() // "key\tword" -> times typed
    private val saver = Executors.newSingleThreadExecutor { r ->
        Thread(r, "user-dict-save").apply { isDaemon = true }
    }

    init {
        load()
    }

    @Synchronized fun entries(): List<Entry> =
        byWord.values.sortedWith(compareByDescending<Entry> { it.freq }.thenBy { it.word })

    @Synchronized fun count(): Int = byWord.size

    @Synchronized fun contains(word: String): Boolean = byWord.containsKey(word)

    @Synchronized override fun exact(key: String, limit: Int): List<ConversionDictionary.Entry> =
        byKey[key].orEmpty().sortedByDescending { it.freq }.take(limit)
            .map { ConversionDictionary.Entry(it.word, it.freq) }

    @Synchronized override fun prefix(prefix: String, limit: Int): List<ConversionDictionary.Entry> {
        val out = ArrayList<ConversionDictionary.Entry>()
        for ((key, list) in byKey) {
            if (key.startsWith("$prefix "))
                for (e in list) out.add(ConversionDictionary.Entry(e.word, e.freq))
        }
        return out.sortedByDescending { it.freq }.take(limit)
    }

    /**
     * Adds a word with its pinyin (syllables separated by spaces, apostrophes, or nothing).
     * Returns false if the pinyin is invalid, the word is blank, or the word is already in the dictionary.
     */
    @Synchronized fun add(word: String, pinyin: String, manual: Boolean): Boolean {
        val cleanWord = word.trim()
        if (cleanWord.isEmpty() || cleanWord.any { it == '\t' || it == '\n' }) return false
        val key = PinyinEngine.parsePinyinKey(pinyin) ?: return false
        if (byWord.containsKey(cleanWord)) return false
        put(Entry(cleanWord, key, manual, 0))
        saveAsync()
        return true
    }

    /** Re-adds a previously removed entry (undo), keeping its original flags. */
    @Synchronized fun addEntry(entry: Entry): Boolean {
        if (byWord.containsKey(entry.word)) return false
        put(entry)
        saveAsync()
        return true
    }

    @Synchronized fun remove(word: String): Entry? {
        val entry = byWord.remove(word) ?: return null
        byKey[entry.key]?.remove(entry)
        saveAsync()
        return entry
    }

    /** Records that a user word was picked, so frequently used custom words rank higher. */
    @Synchronized fun notePick(word: String) {
        val entry = byWord[word] ?: return
        put(entry.copy(freq = entry.freq + 1))
        saveAsync()
    }

    /**
     * Records that [word] (pinyin [key]) was typed as a whole. Words already in this
     * dictionary or in the system dictionary are ignored; a genuinely custom word is
     * auto-added after [AUTO_LEARN_COUNT] occurrences. Returns true if a new entry was added.
     */
    @Synchronized fun noteCommit(key: String, word: String): Boolean {
        if (word.length < 2) return false
        if (byWord.containsKey(word)) return false
        val dict = systemDict ?: return false
        if (dict.exact(key).any { it.word == word }) return false // system word, not custom
        val pendingKey = "$key\t$word"
        val count = (pending[pendingKey] ?: 0) + 1
        if (count < AUTO_LEARN_COUNT) {
            pending[pendingKey] = count
            saveAsync()
            return false
        }
        pending.remove(pendingKey)
        put(Entry(word, key, manual = false, freq = 1))
        saveAsync()
        return true
    }

    private fun put(entry: Entry) {
        byKey[entry.key]?.removeAll { it.word == entry.word }
        byWord[entry.word] = entry
        byKey.getOrPut(entry.key) { ArrayList() }.add(entry)
    }

    private fun saveAsync() {
        saver.execute { synchronized(this) { save() } }
    }

    private fun file() = File(dir, FILE_NAME)
    private fun pendingFile() = File(dir, PENDING_FILE_NAME)

    private fun save() {
        try {
            dir.mkdirs()
            val tmp = File(dir, "$FILE_NAME.tmp")
            tmp.bufferedWriter().use { w ->
                for (e in byWord.values)
                    w.write("${e.word}\t${e.key}\t${if (e.manual) "manual" else "auto"}\t${e.freq}\n")
            }
            tmp.renameTo(file())
            val ptmp = File(dir, "$PENDING_FILE_NAME.tmp")
            ptmp.bufferedWriter().use { w ->
                for ((k, c) in pending) w.write("$k\t$c\n")
            }
            ptmp.renameTo(pendingFile())
        } catch (_: Exception) {
            // never crash typing over a dictionary save
        }
    }

    private fun load() {
        try {
            dir.mkdirs()
            file().takeIf { it.isFile }?.readLines()?.forEach { line ->
                val parts = line.split('\t')
                if (parts.size != 4) return@forEach
                val entry = Entry(parts[0], parts[1], parts[2] == "manual", parts[3].toIntOrNull() ?: 0)
                if (entry.word.isNotEmpty() && entry.key.isNotEmpty()) {
                    byWord[entry.word] = entry
                    byKey.getOrPut(entry.key) { ArrayList() }.add(entry)
                }
            }
            pendingFile().takeIf { it.isFile }?.readLines()?.forEach { line ->
                val parts = line.split('\t')
                if (parts.size != 3) return@forEach
                pending["${parts[0]}\t${parts[1]}"] = parts[2].toIntOrNull() ?: 0
            }
        } catch (_: Exception) {
            // corrupt file: start empty, never crash typing
        }
    }

    companion object {
        const val AUTO_LEARN_COUNT = 2
        private const val FILE_NAME = "user_dict.txt"
        private const val PENDING_FILE_NAME = "user_dict_pending.txt"

        @Volatile private var instance: UserDictionary? = null

        /** Shared instance backed by the app's private files dir. */
        fun get(context: Context): UserDictionary =
            instance ?: synchronized(this) {
                instance ?: UserDictionary(File(context.applicationContext.noBackupFilesDir, "chinese"))
                    .also { instance = it }
            }
    }
}
