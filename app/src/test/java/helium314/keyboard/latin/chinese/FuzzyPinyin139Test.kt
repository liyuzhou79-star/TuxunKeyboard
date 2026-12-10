// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * v1.0.39 fuzzy pinyin P0: Sogou's 11 pairs (ian/iang and uan/uang are new)
 * plus Rime-style key_correction.
 *
 * Two assertion levels, kept apart on purpose (see impl/NOTES.md §0.6):
 * - Expansion level ([PinyinEngine.fuzzyAlternates]): the decoupling proof.
 *   A pair's switch must add/remove its own alternates and nothing else.
 *   Composer-level "off -> word disappears" does NOT hold for the nasal
 *   pairs, because a word like 当 reaches "dan" through the literal-prefix
 *   completion path (dan is a prefix of dang) and through per-syllable
 *   insertion, neither of which reads the fuzzy switches — by design.
 * - Composer level: positive probes (the word IS there with the pair on)
 *   and the K8 switch-independence check (din -> 定 with IN_ING off).
 */
class FuzzyPinyin139Test {
    private fun dict(name: String): ConversionDictionary {
        val channel = RandomAccessFile("src/main/assets/chinese/$name", "r").channel
        return ConversionDictionary(channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()))
    }

    private val pinyinDict by lazy { dict("pinyin_simp.dict") }

    private fun ChineseComposer.typeAll(s: String) = s.codePoints().forEach { assertTrue(type(it), "rejected ${String(Character.toChars(it))}") }

    private fun optsWithout(vararg pairs: FuzzyPair): PinyinOptions {
        var bits = FuzzyPair.ALL_BITS
        for (p in pairs) bits = bits and p.bit.inv()
        return PinyinOptions.DEFAULT.copy(fuzzyPairs = bits)
    }

    private fun alternates(syllable: String, options: PinyinOptions = PinyinOptions.DEFAULT): List<String> =
        PinyinEngine.fuzzyAlternates(syllable, options)

    private fun corrections(raw: String): List<String> =
        PinyinEngine.correctRaw(raw, CorrectionStrength.STANDARD)

    private fun composerFor(input: String, options: PinyinOptions = PinyinOptions.DEFAULT): ChineseComposer {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = options
        c.typeAll(input)
        return c
    }

    // ---- 11 pairs, one test each: on -> variant contains the target, off -> it does not ----

    @Test fun pairZZh() {
        assertTrue("zhi" in alternates("zi"), alternates("zi").toString())
        assertFalse("zhi" in alternates("zi", optsWithout(FuzzyPair.Z_ZH)))
    }

    @Test fun pairCCh() {
        assertTrue("chi" in alternates("ci"), alternates("ci").toString())
        assertFalse("chi" in alternates("ci", optsWithout(FuzzyPair.C_CH)))
    }

    @Test fun pairSSh() {
        assertTrue("shi" in alternates("si"), alternates("si").toString())
        assertFalse("shi" in alternates("si", optsWithout(FuzzyPair.S_SH)))
    }

    @Test fun pairNL() {
        assertTrue("la" in alternates("na"), alternates("na").toString())
        assertFalse("la" in alternates("na", optsWithout(FuzzyPair.N_L)))
    }

    @Test fun pairRL() {
        assertTrue("li" in alternates("ri"), alternates("ri").toString())
        assertFalse("li" in alternates("ri", optsWithout(FuzzyPair.R_L)))
    }

    @Test fun pairFH() {
        assertTrue("ha" in alternates("fa"), alternates("fa").toString())
        assertFalse("ha" in alternates("fa", optsWithout(FuzzyPair.F_H)))
    }

    @Test fun pairAnAng() {
        assertTrue("dang" in alternates("dan"), alternates("dan").toString())
        assertFalse("dang" in alternates("dan", optsWithout(FuzzyPair.AN_ANG)))
    }

    @Test fun pairEnEng() {
        assertTrue("reng" in alternates("ren"), alternates("ren").toString())
        assertFalse("reng" in alternates("ren", optsWithout(FuzzyPair.EN_ENG)))
    }

    @Test fun pairInIng() {
        assertTrue("jing" in alternates("jin"), alternates("jin").toString())
        assertFalse("jing" in alternates("jin", optsWithout(FuzzyPair.IN_ING)))
    }

    @Test fun pairIanIang() {
        assertTrue("xiang" in alternates("xian"), alternates("xian").toString())
        assertFalse("xiang" in alternates("xian", optsWithout(FuzzyPair.IAN_IANG)))
        // composer-level positive (probe 正例): 想 is offered for xian.
        assertTrue("想" in composerFor("xian").candidates.map { it.text })
    }

    @Test fun pairUanUang() {
        assertTrue("guang" in alternates("guan"), alternates("guan").toString())
        assertFalse("guang" in alternates("guan", optsWithout(FuzzyPair.UAN_UANG)))
        // composer-level positive (probe 正例): 光 is offered for guan.
        assertTrue("光" in composerFor("guan").candidates.map { it.text })
    }

    // ---- Decoupling matrix: the new pairs no longer ride on AN_ANG, and AN_ANG still works ----

    @Test fun matrixAnOnIanOff() {
        // ian/iang off, an/ang on: xian loses 想's expansion, dan keeps 当's.
        assertFalse("xiang" in alternates("xian", optsWithout(FuzzyPair.IAN_IANG)))
        assertTrue("dang" in alternates("dan", optsWithout(FuzzyPair.IAN_IANG)))
    }

    @Test fun matrixAnOffIanOn() {
        assertTrue("xiang" in alternates("xian", optsWithout(FuzzyPair.AN_ANG)))
        assertFalse("dang" in alternates("dan", optsWithout(FuzzyPair.AN_ANG)))
    }

    @Test fun matrixAnOnUanOff() {
        assertFalse("guang" in alternates("guan", optsWithout(FuzzyPair.UAN_UANG)))
        assertTrue("dang" in alternates("dan", optsWithout(FuzzyPair.UAN_UANG)))
    }

    @Test fun matrixAnOffUanOn() {
        assertTrue("guang" in alternates("guan", optsWithout(FuzzyPair.AN_ANG)))
        assertFalse("dang" in alternates("dan", optsWithout(FuzzyPair.AN_ANG)))
    }

    @Test fun matrixAnOffIanOnBareYan() {
        // bare syllable through the new pair, not AN_ANG.
        assertTrue("yang" in alternates("yan", optsWithout(FuzzyPair.AN_ANG)))
        assertFalse("dang" in alternates("dan", optsWithout(FuzzyPair.AN_ANG)))
    }

    @Test fun matrixAnOffUanOnBareWan() {
        assertTrue("wang" in alternates("wan", optsWithout(FuzzyPair.AN_ANG)))
        assertFalse("dang" in alternates("dan", optsWithout(FuzzyPair.AN_ANG)))
    }

    // ---- y/w bare syllables: yan<->yang, wan<->wang, gated on the new pairs ----

    @Test fun bareYanYang() {
        assertTrue("yang" in alternates("yan"))
        assertTrue("yan" in alternates("yang"))
        assertFalse("yang" in alternates("yan", optsWithout(FuzzyPair.IAN_IANG)))
        assertFalse("yan" in alternates("yang", optsWithout(FuzzyPair.IAN_IANG)))
        // composer-level positive: 阳 is offered for yan.
        assertTrue("阳" in composerFor("yan").candidates.map { it.text })
    }

    @Test fun bareWanWang() {
        assertTrue("wang" in alternates("wan"))
        assertTrue("wan" in alternates("wang"))
        assertFalse("wang" in alternates("wan", optsWithout(FuzzyPair.UAN_UANG)))
        assertFalse("wan" in alternates("wang", optsWithout(FuzzyPair.UAN_UANG)))
        // composer-level positive: 王 is offered for wan.
        assertTrue("王" in composerFor("wan").candidates.map { it.text })
    }

    // ---- key_correction K1–K11: the normalized candidate comes first ----

    @Test fun keyCorrectionK1GnToNg() {
        assertEquals("dang", corrections("dagn").first())
        assertEquals("ying", corrections("yign").first())
    }

    @Test fun keyCorrectionK2SingleO() {
        val corrected = corrections("nizho")
        assertTrue("nizhou" in corrected, corrected.toString())
        assertTrue("nizhong" in corrected, corrected.toString())
        assertEquals("nizhou", corrected.first())
    }

    @Test fun keyCorrectionK3OngSplit() {
        assertEquals("zhong'guo", corrections("zhonguo").first())
    }

    @Test fun keyCorrectionK4OaToAo() {
        assertEquals("hao", corrections("hoa").first())
    }

    @Test fun keyCorrectionK5AiAuSwap() {
        assertEquals("tian", corrections("tain").first())
        assertEquals("dian", corrections("dain").first())
    }

    @Test fun keyCorrectionK6VAsU() {
        assertEquals("ju", corrections("jv").first())
        assertEquals("qu", corrections("qv").first())
        assertEquals("xu", corrections("xv").first())
        assertEquals("yu", corrections("yv").first())
    }

    @Test fun keyCorrectionK7OnToOng() {
        assertEquals("zong", corrections("zon").first())
        assertEquals("zhong", corrections("zhon").first())
    }

    @Test fun keyCorrectionK8DinToDingOnly() {
        assertEquals("ding", corrections("din").first())
        // ... and it does not depend on the IN_ING fuzzy switch: with that
        // pair off, 定 still reaches "din" through the correction tier.
        val c = composerFor("din", optsWithout(FuzzyPair.IN_ING))
        assertTrue("定" in c.candidates.map { it.text }, c.candidates.take(15).toString())
    }

    @Test fun keyCorrectionK9Transpositions() {
        assertEquals("xiang", corrections("xiagn").first())
        assertEquals("xue", corrections("xeu").first())
        assertEquals("zhua", corrections("zhau").first())
    }

    @Test fun keyCorrectionK10UangTransposition() {
        assertEquals("zhuang", corrections("zhuagn").first())
    }

    @Test fun keyCorrectionK11EhAndNu() {
        assertEquals("zhe", corrections("zeh").first())
        assertEquals("sun", corrections("snu").first())
    }

    // ---- K3 dedup: 中国 appears exactly once for zhonguo ----

    @Test fun keyCorrectionK3DedupZhonguo() {
        val words = composerFor("zhonguo").candidates.map { it.text }
        assertTrue("中国" in words, words.take(15).toString())
        assertEquals(1, words.count { it == "中国" }, words.take(15).toString())
    }

    // ---- Penalty layering, nailed by number (private consts, read back by reflection) ----

    @Test fun penaltyConstantsPinned() {
        // exact /1 > prefix /2 > fuzzy /8 > fuzzy-prefix /16 = corrected /16.
        // The constants are private consts in ChineseComposer's companion
        // object; a slip here would silently re-rank the tiers.
        fun longValue(name: String): Long {
            val field = try {
                ChineseComposer.Companion::class.java.getDeclaredField(name)
            } catch (_: NoSuchFieldException) {
                ChineseComposer::class.java.getDeclaredField(name)
            }.apply { isAccessible = true }
            return field.getLong(null)
        }
        assertEquals(8L, longValue("FUZZY_PENALTY"))
        assertEquals(2L, longValue("PREFIX_PENALTY"))
        assertEquals(16L, longValue("FUZZY_PREFIX_PENALTY"))
        assertEquals(16L, longValue("CORRECTED_PENALTY"))
    }
}
