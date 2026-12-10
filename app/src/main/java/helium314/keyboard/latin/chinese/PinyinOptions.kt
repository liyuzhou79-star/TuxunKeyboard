// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

/**
 * User-facing options for the pinyin input features (v1.0.1).
 * Every feature defaults to on, for new installs and for upgrades alike.
 */
data class PinyinOptions(
    val fuzzyEnabled: Boolean = true,
    /** Bitmask of enabled [FuzzyPair] entries. */
    val fuzzyPairs: Int = FuzzyPair.ALL_BITS,
    val nextWordEnabled: Boolean = true,
    val userDictAutoLearn: Boolean = true,
    /** Learn from picks: unigram pick counts + history-bigram pools (v1.0.43). */
    val historyBigramEnabled: Boolean = true,
    val correction: CorrectionStrength = CorrectionStrength.STANDARD,
) {
    fun fuzzyPairEnabled(pair: FuzzyPair): Boolean = fuzzyEnabled && fuzzyPairs and pair.bit != 0

    companion object {
        val DEFAULT = PinyinOptions()

        /** Reads the options from the current [helium314.keyboard.latin.settings.SettingsValues]. */
        fun fromSettings(settings: helium314.keyboard.latin.settings.SettingsValues): PinyinOptions =
            PinyinOptions(
                fuzzyEnabled = settings.mPinyinFuzzyEnabled,
                fuzzyPairs = settings.mPinyinFuzzyPairs,
                nextWordEnabled = settings.mPinyinNextWordEnabled,
                userDictAutoLearn = settings.mPinyinUserDictAutoLearn,
                historyBigramEnabled = settings.mPinyinHistoryBigramEnabled,
                correction = CorrectionStrength.fromKey(settings.mPinyinCorrectionStrength),
            )
    }
}

enum class CorrectionStrength(val key: String) {
    OFF("off"),
    STANDARD("standard"),
    STRONG("strong");

    companion object {
        val DEFAULT = STANDARD
        fun fromKey(key: String?): CorrectionStrength =
            entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * One confusable sound pair for fuzzy pinyin. [bit] is the persistence bit,
 * [prefSuffix] the SharedPreferences key suffix, [label] the settings UI label.
 * The eight pairs of the v1.0.1 design card, plus r~l (named in the v1.0.1 task),
 * plus ian~iang and uan~uang (v1.0.39: the last two of Sogou's official 11 pairs).
 */
enum class FuzzyPair(val bit: Int, val prefSuffix: String, val label: String) {
    Z_ZH(1 shl 0, "z_zh", "z ~ zh"),
    C_CH(1 shl 1, "c_ch", "c ~ ch"),
    S_SH(1 shl 2, "s_sh", "s ~ sh"),
    N_L(1 shl 3, "n_l", "n ~ l"),
    R_L(1 shl 4, "r_l", "r ~ l"),
    F_H(1 shl 5, "f_h", "f ~ h"),
    AN_ANG(1 shl 6, "an_ang", "an ~ ang"),
    EN_ENG(1 shl 7, "en_eng", "en ~ eng"),
    IN_ING(1 shl 8, "in_ing", "in ~ ing"),
    IAN_IANG(1 shl 9, "ian_iang", "ian ~ iang"),
    UAN_UANG(1 shl 10, "uan_uang", "uan ~ uang");

    companion object {
        val ALL = entries.toList()
        val ALL_BITS = ALL.fold(0) { acc, pair -> acc or pair.bit }
        fun fromPrefSuffix(suffix: String): FuzzyPair? = ALL.firstOrNull { it.prefSuffix == suffix }
    }
}
