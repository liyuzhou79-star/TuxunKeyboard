// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChineseComposerTest {
    private fun dict(name: String): ConversionDictionary {
        val channel = RandomAccessFile("src/main/assets/chinese/$name", "r").channel
        return ConversionDictionary(channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()))
    }

    private val pinyinDict by lazy { dict("pinyin_simp.dict") }
    private val zhuyinDict by lazy { dict("zhuyin_trad.dict") }

    private fun ChineseComposer.typeAll(s: String) = s.codePoints().forEach { assertTrue(type(it), "rejected ${String(Character.toChars(it))}") }

    @Test fun dictionaryExactAndPrefix() {
        assertEquals("你好", pinyinDict.exact("ni hao").first().word)
        assertTrue(pinyinDict.exact("not a key").isEmpty())
        val prefix = pinyinDict.prefix("ni h", 20).map { it.word }
        assertTrue("你好" in prefix, prefix.toString())
        assertTrue(prefix.all { it.length == 2 }, "prefix lookup must keep syllable count: $prefix")
    }

    @Test fun pinyinSegmentation() {
        val e = PinyinEngine(pinyinDict)
        assertEquals(listOf("ni", "hao"), e.segment("nihao").map { it.raw })
        assertEquals(listOf("xian"), e.segment("xian").map { it.raw })
        assertEquals(listOf("xi", "an"), e.segment("xi'an").map { it.raw })
        assertEquals(listOf("zhong", "guo", "r"), e.segment("zhongguor").map { it.raw })
        assertFalse(e.segment("zhongguor").last().complete)
        assertEquals("lve", e.segment("lue").single().key)
    }

    @Test fun pinyinNihao() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihao")
        assertEquals("ni'hao", c.composingText)
        assertEquals("你好", c.candidates.first().text)
        assertEquals(2, c.candidates.first().syllables)
        assertEquals("你好", c.space())
        assertFalse(c.isComposing)
    }

    @Test fun pinyinPartialLastSyllable() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nih")
        assertTrue(c.candidates.take(5).any { it.text == "你好" }, c.candidates.take(10).toString())
    }

    @Test fun pinyinPartialPickKeepsRest() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("woshixuesheng")
        val wo = c.candidates.first { it.syllables == 1 && it.text == "我" }
        assertEquals("我", c.pick(wo))
        assertEquals("shi'xue'sheng", c.composingText)
        assertEquals(3, c.candidates.first().syllables)
        assertTrue(c.candidates.any { it.text == "学" || it.text == "是" })
    }

    @Test fun commitBestChainsPhrases() {
        // no single dictionary phrase covers the whole input, so conversion is assembled from several picks
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("woaizhongguo")
        val text = c.commitBest()
        assertTrue(text.endsWith("中国"), text)
        assertTrue(text.startsWith("我"), text)
        assertFalse(c.isComposing)
    }

    @Test fun pinyinUppercaseAndRaw() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("Ni'Hao")
        assertEquals("你好", c.candidates.first().text)
        assertEquals("nihao", c.commitRaw())
        assertFalse(c.type('\''.code), "apostrophe must not start a composition")
        assertFalse(c.type('1'.code))
    }

    @Test fun pinyinBackspace() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("ni")
        assertTrue(c.backspace())
        assertTrue(c.backspace())
        assertFalse(c.isComposing)
        assertFalse(c.backspace())
    }

    @Test fun zhuyinSegmentation() {
        val e = ZhuyinEngine(zhuyinDict)
        // ㄋㄧˇ ㄏㄠˇ
        val s = e.segment("ㄋㄧˇㄏㄠˇ")
        assertEquals(listOf("ㄋㄧˇ", "ㄏㄠˇ"), s.map { it.key })
        assertTrue(s.all { it.complete })
        // untoned syllable followed by an initial gets an implicit first tone
        assertEquals(listOf("ㄊㄚ", "ㄇㄣ˙"), e.segment("ㄊㄚㄇㄣ˙").map { it.key })
        assertFalse(e.segment("ㄋㄧ").single().complete)
    }

    @Test fun zhuyinNihaoTraditional() {
        val c = ChineseComposer(ZhuyinEngine(zhuyinDict))
        c.typeAll("ㄋㄧˇㄏㄠˇ")
        assertEquals("ㄋㄧˇㄏㄠˇ", c.composingText)
        assertEquals("你好", c.candidates.first().text)
        assertEquals("你好", c.space())
    }

    @Test fun zhuyinSpaceIsFirstTone() {
        val c = ChineseComposer(ZhuyinEngine(zhuyinDict))
        c.typeAll("ㄊㄞˊㄨㄢ") // 臺灣 / 台灣: ㄊㄞˊ ㄨㄢ (first tone)
        assertNull(c.space(), "space after an untoned syllable types the first tone")
        val top = c.candidates.take(3).map { it.text }
        assertTrue(top.any { it == "臺灣" || it == "台灣" }, top.toString())
        assertTrue(c.space()!!.endsWith("灣"))
        assertFalse(c.isComposing)
    }

    @Test fun zhuyinToneNeedsSyllable() {
        val c = ChineseComposer(ZhuyinEngine(zhuyinDict))
        assertFalse(c.type('ˇ'.code))
        c.typeAll("ㄇㄚˇ")
        assertFalse(c.type('ˋ'.code), "two tones in a row")
        assertEquals("馬", c.candidates.first { it.text == "馬" }.text)
    }

    @Test fun commitBestFallsBackToRaw() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("iii")
        assertEquals("iii", c.commitBest())
        assertFalse(c.isComposing)
    }

    @Test fun commonSingleCharactersAreCandidates() {
        // 课 (class) is the 6th candidate for "ke": the candidate bar must offer more than the 3 strip slots
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("ke")
        val words = c.candidates.map { it.text }
        assertTrue("课" in words.take(10), words.take(10).toString())
        assertTrue(words.size > 30, "only ${words.size} candidates")
    }
}
