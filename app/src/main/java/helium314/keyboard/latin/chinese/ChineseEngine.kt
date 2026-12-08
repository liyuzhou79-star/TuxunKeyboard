// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

/** One syllable of the composing input. [key] is the dictionary form, [raw] what the user typed. */
data class Syllable(val raw: String, val key: String, val complete: Boolean)

/** A conversion candidate that replaces the first [syllables] syllables of the composing input. */
data class Candidate(val text: String, val syllables: Int)

/** Converts raw keyboard input of one Chinese input method into syllables for dictionary lookup. */
interface ChineseEngine {
    val dictionary: ConversionDictionary

    /** Whether [codePoint] continues the composition, given the current [raw] input. */
    fun accepts(codePoint: Int, raw: CharSequence): Boolean

    /** Normalized form of [codePoint] that is stored in the raw buffer. */
    fun normalize(codePoint: Int): Int = codePoint

    fun segment(raw: String): List<Syllable>

    /** New raw input if a space press is part of the input (e.g. zhuyin first tone), or null if space means "convert". */
    fun absorbSpace(raw: String): String? = null

    /** Raw input as it should be shown in the editor while composing. */
    fun display(syllables: List<Syllable>): String

    /** Raw input as plain text when the user commits without converting. */
    fun rawText(raw: String): String = raw

    /** Raw input that remains after the first [count] syllables were converted. */
    fun remainingRaw(syllables: List<Syllable>, count: Int): String
}

/** QWERTY Hanyu Pinyin (toneless, ü typed as v) to Simplified Chinese. */
class PinyinEngine(override val dictionary: ConversionDictionary) : ChineseEngine {
    override fun accepts(codePoint: Int, raw: CharSequence): Boolean = when {
        codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code -> true
        codePoint == '\''.code -> raw.isNotEmpty() && raw.last() != '\''
        else -> false
    }

    override fun normalize(codePoint: Int) = Character.toLowerCase(codePoint)

    override fun segment(raw: String): List<Syllable> {
        val chunks = raw.split('\'').filter { it.isNotEmpty() }
        return chunks.flatMapIndexed { i, chunk -> segmentChunk(chunk, isLast = i == chunks.lastIndex && !raw.endsWith('\'')) }
    }

    private fun segmentChunk(chunk: String, isLast: Boolean): List<Syllable> {
        val n = chunk.length
        // best[i]: fewest complete syllables covering chunk[0, i)
        val best = IntArray(n + 1) { Int.MAX_VALUE }
        val parent = IntArray(n + 1) { -1 }
        best[0] = 0
        for (i in 0 until n) {
            if (best[i] == Int.MAX_VALUE) continue
            for (len in minOf(MAX_SYLLABLE_LENGTH, n - i) downTo 1) {
                if (chunk.substring(i, i + len) !in SYLLABLES) continue
                if (best[i] + 1 < best[i + len]) { best[i + len] = best[i] + 1; parent[i + len] = i }
            }
        }
        val result = ArrayList<Syllable>()
        var end = n
        var lastPartial: String? = null
        if (best[n] == Int.MAX_VALUE) {
            // the input ends in an incomplete syllable: pick the earliest reachable start that leaves a valid prefix
            val start = (0 until n).firstOrNull { best[it] != Int.MAX_VALUE && chunk.substring(it) in SYLLABLE_PREFIXES }
            if (start == null) return listOf(Syllable(chunk, chunk, complete = !isLast)) // unparseable, keep as-is
            lastPartial = chunk.substring(start)
            end = start
        }
        while (end > 0) {
            val start = parent[end]
            val s = chunk.substring(start, end)
            result.add(Syllable(s, ALIASES[s] ?: s, true))
            end = start
        }
        result.reverse()
        if (lastPartial != null) result.add(Syllable(lastPartial, lastPartial, complete = false))
        // a complete final syllable may still be the prefix of a longer one while the user keeps typing
        if (isLast && lastPartial == null && result.isNotEmpty()) {
            val last = result.last()
            if (last.raw in SYLLABLE_PREFIXES_STRICT) result[result.lastIndex] = last.copy(complete = false)
        }
        return result
    }

    override fun display(syllables: List<Syllable>) = syllables.joinToString("'") { it.raw }

    override fun remainingRaw(syllables: List<Syllable>, count: Int) = syllables.drop(count).joinToString("'") { it.raw }

    override fun rawText(raw: String) = raw.replace("'", "")

    companion object {
        private val SYLLABLES: Set<String> = ("a ai an ang ao ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bu " +
            "ca cai can cang cao ce cei cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang " +
            "chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die ding diu dong " +
            "dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fiao fo fou fu ga gai gan gang gao ge gei gen geng gong " +
            "gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo " +
            "ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai " +
            "kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun " +
            "luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen " +
            "neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve o ou pa pai pan pang pao pei pen peng pi pian piao " +
            "pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong " +
            "rou ru rua ruan rui run ruo sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu " +
            "shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie " +
            "ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu " +
            "xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai " +
            "zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui " +
            "zun zuo lue nue").split(' ').toSet()

        /** Spellings accepted on input that the dictionary stores differently. */
        private val ALIASES = mapOf("lue" to "lve", "nue" to "nve")

        private val MAX_SYLLABLE_LENGTH = SYLLABLES.maxOf { it.length }
        private val SYLLABLE_PREFIXES: Set<String> = SYLLABLES.flatMap { s -> (1..s.length).map { s.substring(0, it) } }.toSet()
        /** Strings that are a proper prefix of some longer syllable. */
        private val SYLLABLE_PREFIXES_STRICT: Set<String> = SYLLABLES.flatMap { s -> (1 until s.length).map { s.substring(0, it) } }.toSet()
    }
}

/** Standard (Dachen) Zhuyin / Bopomofo to Traditional Chinese, as used in Taiwan. Space types the first tone. */
class ZhuyinEngine(override val dictionary: ConversionDictionary) : ChineseEngine {
    override fun accepts(codePoint: Int, raw: CharSequence): Boolean = when (category(codePoint)) {
        INITIAL, MEDIAL, FINAL -> true
        TONE -> raw.isNotEmpty() && category(raw.last().code) != TONE
        else -> false
    }

    override fun segment(raw: String): List<Syllable> {
        val result = ArrayList<Syllable>()
        val current = StringBuilder()
        var lastCategory = -1
        fun close(complete: Boolean) {
            if (current.isEmpty()) return
            val s = current.toString()
            result.add(Syllable(s, s.replace(FIRST_TONE.toString(), ""), complete))
            current.setLength(0)
            lastCategory = -1
        }
        for (ch in raw) {
            val cat = category(ch.code)
            if (cat == TONE) {
                current.append(ch)
                close(true)
                continue
            }
            if (cat <= lastCategory) close(true) // untoned syllable in the middle: implicit first tone
            current.append(ch)
            lastCategory = cat
        }
        close(false)
        return result
    }

    override fun absorbSpace(raw: String): String? {
        if (raw.isEmpty() || category(raw.last().code) == TONE) return null
        return raw + FIRST_TONE
    }

    override fun display(syllables: List<Syllable>) = syllables.joinToString("") { it.raw.replace(FIRST_TONE.toString(), "") }

    override fun remainingRaw(syllables: List<Syllable>, count: Int) = syllables.drop(count).joinToString("") { it.raw }

    override fun rawText(raw: String) = raw.replace(FIRST_TONE.toString(), "")

    companion object {
        /** Stored in the raw buffer for an explicit first tone (space); dictionary keys leave it out. */
        const val FIRST_TONE = 'ˉ'
        private const val NONE = -1
        private const val INITIAL = 0
        private const val MEDIAL = 1
        private const val FINAL = 2
        private const val TONE = 3

        fun category(cp: Int): Int = when (cp) {
            in 0x3105..0x3119 -> INITIAL // ㄅ..ㄙ
            in 0x3127..0x3129 -> MEDIAL // ㄧㄨㄩ
            in 0x311A..0x3126 -> FINAL // ㄚ..ㄦ
            0x02CA, 0x02C7, 0x02CB, 0x02D9, FIRST_TONE.code -> TONE // ˊ ˇ ˋ ˙ ˉ
            else -> NONE
        }
    }
}
