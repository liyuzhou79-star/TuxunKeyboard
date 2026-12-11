// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import android.content.Context
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.RichInputConnection
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.suggestions.SuggestionStripViewAccessor

/**
 * Connects a [ChineseComposer] to the editor and the suggestion strip.
 * [helium314.keyboard.latin.inputlogic.InputLogic] offers every event here first while a Chinese subtype is active.
 *
 * Pinyin extras (v1.0.1): fuzzy pinyin and correction run inside the composer (see [PinyinOptions]);
 * next-word prediction shows after a word is committed; the user dictionary supplies
 * custom words first and auto-learns custom words the user assembles by typing.
 */
class ChineseInputHandler private constructor(
    val spec: String,
    private val composer: ChineseComposer,
    private val connection: RichInputConnection,
    private val strip: SuggestionStripViewAccessor,
    private val userDictionary: UserDictionary?,
    private val nextWordStore: NextWordStore?,
    // v1.0.43: learned-frequency stores (pinyin only, null for zhuyin).
    private val userPickStore: UserPickStore?,
    private val historyBigram: HistoryBigram?,
) {
    private var shownCandidates: List<Candidate> = emptyList()
    private var shownInfos: List<SuggestedWordInfo> = emptyList()
    private var candidateView: ChineseCandidateView? = null

    // next-word prediction state
    private var lastCommittedWord: String? = null
    // v1.0.43: whether the last committed word is a dictionary word (for the
    // next pair's prevKnown); computed in onCandidatePicked with the same
    // exact(key) check the stores use, true for next-word suggestions.
    private var lastCommittedKnown: Boolean = false
    private var lastOptions: PinyinOptions = PinyinOptions.DEFAULT
    private var nextWordInfos: List<SuggestedWordInfo> = emptyList()
    private var nextWordCandidates: List<String> = emptyList()

    // consecutive picks that assemble one custom word (e.g. 李 + 小 + 明 -> 李小明)
    private val assembly = ArrayList<Pair<String, String>>()

    val isComposing get() = composer.isComposing

    init {
        composer.onPick = { key, word -> onCandidatePicked(key, word) }
    }

    // Chinese can't be typed without conversion, so only password fields get plain letters
    // (fields that merely ask for "no suggestions", like some chat apps, still get candidates)
    private fun enabled(settings: SettingsValues): Boolean = !settings.mInputAttributes.mIsPasswordField

    /** Returns true if the event was fully handled. Called inside a batch edit. */
    fun onEvent(event: Event, settings: SettingsValues): Boolean {
        if (!enabled(settings)) {
            if (composer.isComposing) finish()
            return false
        }
        applyOptions(settings)
        if (!composer.isComposing) flushAssembly()
        if (event.isFunctionalKeyEvent) {
            if (event.keyCode == KeyCode.DELETE && composer.isComposing) {
                composer.backspace()
                refresh()
                return true
            }
            return false
        }
        val cp = event.codePoint
        if (composer.type(cp)) {
            refresh()
            return true
        }
        if (!composer.isComposing) {
            // Next-word suggestions are on the strip: digits 1/2/3 pick them,
            // mirroring the digit keys for composition candidates below.
            // No suggestions shown -> the digit falls through to normal input.
            if (cp in '1'.code..'3'.code) {
                val word = nextWordCandidates.getOrNull(cp - '1'.code)
                if (word != null) {
                    commit(word)
                    val prev = lastCommittedWord
                    if (prev != null && prev != word) {
                        nextWordStore?.noteCommit(prev, word)
                        // v1.0.43: a picked suggestion has no key, so the pair
                        // is recorded with prevKnown = true (suggestions come
                        // from the built-in table or filtered learned pairs).
                        if (lastOptions.historyBigramEnabled) historyBigram?.noteCommit(prev, word, null, true)
                    }
                    lastCommittedWord = word
                    lastCommittedKnown = true
                    composer.prevWord = word
                    showNextWordsOrClear()
                    return true
                }
            }
            val punctuation = fullWidthPunctuation(cp) ?: return false
            connection.commitText(punctuation, 1)
            return true
        }
        when (cp) {
            Constants.CODE_SPACE -> composer.space()?.let { commit(it) }
            Constants.CODE_ENTER -> commit(composer.commitRaw())
            in '1'.code..'9'.code -> {
                val candidate = shownCandidates.getOrNull(cp - '1'.code) ?: return true
                commit(composer.pick(candidate))
            }
            else -> {
                commit(composer.commitBest())
                refresh()
                val punctuation = fullWidthPunctuation(cp) ?: return false
                connection.commitText(punctuation, 1)
                return true
            }
        }
        refresh()
        return true
    }

    /** Returns true if [info] is one of our candidates and was handled. */
    fun onPickSuggestion(info: SuggestedWordInfo): Boolean {
        if (composer.isComposing) {
            val index = shownInfos.indexOfFirst { it === info }.takeIf { it >= 0 }
                ?: shownInfos.indexOfFirst { it.word == info.word }.takeIf { it >= 0 }
                ?: return false
            connection.beginBatchEdit()
            commit(composer.pick(shownCandidates[index]))
            refresh()
            connection.endBatchEdit()
            return true
        }
        // Not composing: maybe a next-word suggestion shown after the last committed word.
        val index = nextWordInfos.indexOfFirst { it === info }.takeIf { it >= 0 }
            ?: nextWordInfos.indexOfFirst { it.word == info.word }.takeIf { it >= 0 }
            ?: return false
        val word = nextWordCandidates.getOrNull(index) ?: return false
        flushAssembly()
        connection.beginBatchEdit()
        commit(word)
        val prev = lastCommittedWord
        if (prev != null && prev != word) {
            nextWordStore?.noteCommit(prev, word)
            // v1.0.43: same as the digit-key pick above (no key, prevKnown = true).
            if (lastOptions.historyBigramEnabled) historyBigram?.noteCommit(prev, word, null, true)
        }
        lastCommittedWord = word
        lastCommittedKnown = true
        composer.prevWord = word
        showNextWordsOrClear()
        connection.endBatchEdit()
        return true
    }

    /** Whether next-word suggestions are currently shown (so InputLogic offers us the pick). */
    fun hasNextWordSuggestions(): Boolean = nextWordInfos.isNotEmpty()

    /** Leaves the raw input in the editor, e.g. when the cursor was moved or input finished. */
    fun finish() {
        flushAssembly()
        if (!composer.isComposing) {
            clearStrip()
            return
        }
        composer.reset()
        connection.finishComposingText()
        clearStrip()
    }

    private fun applyOptions(settings: SettingsValues) {
        lastOptions = PinyinOptions.fromSettings(settings)
        composer.options = lastOptions
        composer.userWords = if (spec == SPEC_PINYIN) userDictionary else null
        // v1.0.43: learned-frequency stores + previous word for bigram scoring
        // (the composer reads the switch itself and returns the raw freq when off).
        composer.userPickStore = userPickStore
        composer.historyBigram = historyBigram
        composer.prevWord = lastCommittedWord
    }

    private fun onCandidatePicked(key: String, word: String) {
        assembly.add(key to word)
        userDictionary?.notePick(word)
        val prev = lastCommittedWord
        // v1.0.43: learn from the pick (card §4.4 order — user-dictionary
        // pick first, then the unigram pick count, then the pair). The switch
        // off stops both new-store writes; UserDictionary auto-learn and
        // NextWordStore keep their own switches.
        if (lastOptions.historyBigramEnabled) {
            // A user-dictionary word takes the notePick line above and is
            // never double-counted here.
            if (userDictionary?.contains(word) != true) userPickStore?.notePick(key, word)
            if (prev != null && prev != word) historyBigram?.noteCommit(prev, word, key, lastCommittedKnown)
        }
        if (prev != null && prev != word) nextWordStore?.noteCommit(prev, word)
        lastCommittedWord = word
        // Whether this word is a dictionary word, for the next pair's
        // prevKnown — the same exact(key) check the stores use.
        lastCommittedKnown = userDictionary?.contains(word) == true ||
            userPickStore?.systemDict?.exact(key)?.any { it.word == word } == true
        composer.prevWord = word
    }

    /**
     * The assembled word is done (user moved on): a genuinely custom word typed twice
     * is auto-added to the user dictionary. System words are ignored there.
     */
    private fun flushAssembly() {
        if (assembly.isEmpty()) return
        val word = assembly.joinToString("") { it.second }
        val key = assembly.joinToString(" ") { it.first }
        assembly.clear()
        if (lastOptions.userDictAutoLearn) userDictionary?.noteCommit(key, word)
    }

    private fun commit(text: String) {
        if (text.isNotEmpty()) connection.commitText(text, 1)
    }

    private fun refresh() {
        if (!composer.isComposing) {
            connection.setComposingText("", 1)
            showNextWordsOrClear()
            return
        }
        nextWordInfos = emptyList()
        nextWordCandidates = emptyList()
        connection.setComposingText(composer.composingText, 1)
        // v1.0.52 §1: runtime-restoration hint fallback. The live composer
        // is incremental (backspace / pick / space all mutate it), so the
        // fallback never replaces it — it only decides what this refresh
        // SHOWS. When the live composer has no hint, the entry re-runs a
        // full compose per dropped deletion candidate (each trial on a
        // fresh composer over AllowOneEngine, no global state); a unique
        // restorer's complete result (candidates + hint) is shown instead.
        // The trial typed the same raw input, so its Candidate objects
        // pick cleanly through the live composer (pick() reads only the
        // candidate's syllable count and text), and the restorer rule
        // guarantees top1 is unchanged, so space / commitBest agree.
        // quiet = true: the FB diag line is test/probe output, never
        // logcat spam on a real keypress. Pinyin only: the mechanism is
        // defined on PinyinEngine's correctChunk loops.
        var displayCandidates = composer.candidates
        var displayHint = composer.correctionHint
        if (displayHint == null && composer.engine is PinyinEngine) {
            val (outcome, _) = composeWithFallback(
                composer.rawInput, composer.engine, composer.options, quiet = true,
                caseSource = composer
            ) { trial ->
                trial.userWords = composer.userWords
                trial.userPickStore = composer.userPickStore
                trial.historyBigram = composer.historyBigram
                trial.prevWord = composer.prevWord
            }
            // Pass-1 hint was null, so a non-null outcome hint means the
            // unique restorer was adopted; anything else keeps pass 1.
            if (outcome.hint != null) {
                displayCandidates = outcome.candidates
                displayHint = outcome.hint
            }
        }
        val candidates = displayCandidates.take(MAX_SHOWN)
        val infos = candidates.mapIndexed { i, c ->
            SuggestedWordInfo(c.text, "", MAX_SHOWN - i, SuggestedWordInfo.KIND_PREDICTION, Dictionary.DICTIONARY_HARDCODED,
                SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        }
        shownCandidates = candidates
        shownInfos = infos
        val view = candidateView()
        if (view == null) {
            strip.setSuggestions(SuggestedWords(infos, null, null, false, false, false, InputStyle.PREDICTION,
                SuggestedWords.NOT_A_SEQUENCE_NUMBER))
            strip.showSuggestionStrip()
            return
        }
        view.setCandidates(candidates.map { it.text })
        view.setCorrectionHint(displayHint)
        if (!view.isAttachedToWindow) strip.setCustomStripView(view)
    }

    /** After a word was committed, show likely next words; otherwise show the neutral strip. */
    private fun showNextWordsOrClear() {
        val words = if (spec == SPEC_PINYIN && lastOptions.nextWordEnabled) {
            lastCommittedWord?.let { nextWordStore?.suggest(it) }.orEmpty()
        } else emptyList()
        if (words.isEmpty()) {
            clearStrip()
            return
        }
        nextWordCandidates = words
        val infos = words.mapIndexed { i, w ->
            SuggestedWordInfo(w, "", words.size - i, SuggestedWordInfo.KIND_PREDICTION, Dictionary.DICTIONARY_HARDCODED,
                SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        }
        nextWordInfos = infos
        val view = candidateView()
        if (view == null) {
            strip.setSuggestions(SuggestedWords(infos, null, null, false, false, false, InputStyle.PREDICTION,
                SuggestedWords.NOT_A_SEQUENCE_NUMBER))
            strip.showSuggestionStrip()
            return
        }
        view.setCandidates(words)
        view.setCorrectionHint(null)
        if (!view.isAttachedToWindow) strip.setCustomStripView(view)
    }

    /** Scrolling candidate row with an expandable grid, or null if there is no keyboard view (e.g. in tests). */
    private fun candidateView(): ChineseCandidateView? {
        val frame = strip.keyboardFrame ?: return null
        val view = candidateView?.takeIf { it.context === frame.context }
            ?: ChineseCandidateView(frame.context) { index ->
                // the row shows either composition candidates or next-word suggestions
                val infos = if (composer.isComposing) shownInfos else nextWordInfos
                infos.getOrNull(index)?.let { strip.pickSuggestion(it) }
            }.also { candidateView = it }
        view.gridParent = frame
        return view
    }

    private fun clearStrip() {
        shownCandidates = emptyList()
        shownInfos = emptyList()
        nextWordInfos = emptyList()
        nextWordCandidates = emptyList()
        candidateView?.setCandidates(emptyList())
        candidateView?.setCorrectionHint(null)
        strip.setNeutralSuggestionStrip()
    }

    companion object {
        const val SPEC_PINYIN = "zh_pinyin"
        const val SPEC_ZHUYIN = "zh_zhuyin"
        private const val MAX_SHOWN = 120

        fun isChineseSpec(spec: String?) = spec == SPEC_PINYIN || spec == SPEC_ZHUYIN

        /** Returns a handler for the combining [spec], reusing [current] if it matches, or null if not Chinese. */
        @JvmStatic
        fun forSpec(spec: String?, current: ChineseInputHandler?, context: Context,
                    connection: RichInputConnection, strip: SuggestionStripViewAccessor): ChineseInputHandler? {
            if (!isChineseSpec(spec)) return null
            // v1.0.2 opt (stability): no forced non-null assertion — the
            // explicit null check gives the compiler the smart cast, same
            // behaviour, no crash possible.
            val nonNullSpec = spec ?: return null
            if (current != null && current.spec == nonNullSpec) return current
            val name = if (nonNullSpec == SPEC_PINYIN) ChineseDictionaries.PINYIN_SIMPLIFIED else ChineseDictionaries.ZHUYIN_TRADITIONAL
            val dict = ChineseDictionaries.get(context, name) ?: return null
            val engine = if (nonNullSpec == SPEC_PINYIN) PinyinEngine(dict) else ZhuyinEngine(dict)
            val composer = ChineseComposer(engine)
            val userDict = if (nonNullSpec == SPEC_PINYIN) UserDictionary.get(context).also { it.systemDict = dict } else null
            val nextWords = if (nonNullSpec == SPEC_PINYIN) NextWordStore.get(context) else null
            val pickStore = if (nonNullSpec == SPEC_PINYIN) UserPickStore.get(context).also { it.systemDict = dict } else null
            val bigram = if (nonNullSpec == SPEC_PINYIN) HistoryBigram.get(context).also {
                it.systemDict = dict
                it.userDictionary = userDict
            } else null
            return ChineseInputHandler(nonNullSpec, composer, connection, strip, userDict, nextWords, pickStore, bigram)
        }

        private fun fullWidthPunctuation(cp: Int): String? = when (cp) {
            ','.code -> "，"
            '.'.code -> "。"
            '?'.code -> "？"
            '!'.code -> "！"
            ':'.code -> "："
            ';'.code -> "；"
            '('.code -> "（"
            ')'.code -> "）"
            else -> null
        }
    }
}
