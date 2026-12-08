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
 */
class ChineseInputHandler private constructor(
    val spec: String,
    private val composer: ChineseComposer,
    private val connection: RichInputConnection,
    private val strip: SuggestionStripViewAccessor,
) {
    private var shownCandidates: List<Candidate> = emptyList()
    private var shownInfos: List<SuggestedWordInfo> = emptyList()
    private var candidateView: ChineseCandidateView? = null

    val isComposing get() = composer.isComposing

    // Chinese can't be typed without conversion, so only password fields get plain letters
    // (fields that merely ask for "no suggestions", like some chat apps, still get candidates)
    private fun enabled(settings: SettingsValues): Boolean = !settings.mInputAttributes.mIsPasswordField

    /** Returns true if the event was fully handled. Called inside a batch edit. */
    fun onEvent(event: Event, settings: SettingsValues): Boolean {
        if (!enabled(settings)) {
            if (composer.isComposing) finish()
            return false
        }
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
        if (!composer.isComposing) return false
        val index = shownInfos.indexOfFirst { it === info }.takeIf { it >= 0 }
            ?: shownInfos.indexOfFirst { it.word == info.word }.takeIf { it >= 0 }
            ?: return false
        connection.beginBatchEdit()
        commit(composer.pick(shownCandidates[index]))
        refresh()
        connection.endBatchEdit()
        return true
    }

    /** Leaves the raw input in the editor, e.g. when the cursor was moved or input finished. */
    fun finish() {
        if (!composer.isComposing) return
        composer.reset()
        connection.finishComposingText()
        clearStrip()
    }

    private fun commit(text: String) {
        if (text.isNotEmpty()) connection.commitText(text, 1)
    }

    private fun refresh() {
        if (!composer.isComposing) {
            connection.setComposingText("", 1)
            clearStrip()
            return
        }
        connection.setComposingText(composer.composingText, 1)
        val candidates = composer.candidates.take(MAX_SHOWN)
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
        if (!view.isAttachedToWindow) strip.setCustomStripView(view)
    }

    /** Scrolling candidate row with an expandable grid, or null if there is no keyboard view (e.g. in tests). */
    private fun candidateView(): ChineseCandidateView? {
        val frame = strip.keyboardFrame ?: return null
        val view = candidateView?.takeIf { it.context === frame.context }
            ?: ChineseCandidateView(frame.context) { index -> shownInfos.getOrNull(index)?.let { strip.pickSuggestion(it) } }
                .also { candidateView = it }
        view.gridParent = frame
        return view
    }

    private fun clearStrip() {
        shownCandidates = emptyList()
        shownInfos = emptyList()
        candidateView?.setCandidates(emptyList())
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
            if (current != null && current.spec == spec) return current
            val name = if (spec == SPEC_PINYIN) ChineseDictionaries.PINYIN_SIMPLIFIED else ChineseDictionaries.ZHUYIN_TRADITIONAL
            val dict = ChineseDictionaries.get(context, name) ?: return null
            val engine = if (spec == SPEC_PINYIN) PinyinEngine(dict) else ZhuyinEngine(dict)
            return ChineseInputHandler(spec!!, ChineseComposer(engine), connection, strip)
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
