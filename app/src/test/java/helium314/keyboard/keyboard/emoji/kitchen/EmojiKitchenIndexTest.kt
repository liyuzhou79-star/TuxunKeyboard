// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji.kitchen

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EmojiKitchenIndexTest {
    private val index by lazy { File("src/main/assets/emoji_kitchen/index.bin").inputStream().use { EmojiKitchenIndex.read(it) } }

    @Test fun loadsEverything() {
        assertEquals(619, index.emojiCount)
        assertEquals(147000, index.latestComboCount)
        assertTrue(index.comboCount >= index.latestComboCount)
    }

    @Test fun coffeeWithItself() {
        val coffee = index.indexOf("☕")
        val c = assertNotNull(index.combine(coffee, coffee))
        assertEquals("${EmojiKitchenIndex.BASE_URL}/20201001/u2615/u2615_u2615.png", index.url(c))
    }

    @Test fun eitherOrderGivesSameImage() {
        val a = index.indexOf("😀")
        val b = index.indexOf("☕")
        assertTrue(a >= 0 && b >= 0)
        assertEquals(index.combine(a, b), index.combine(b, a))
    }

    @Test fun variationSelectorAndSkinToneAreIgnored() {
        val tornado = index.indexOf("🌪")
        assertTrue(tornado >= 0)
        assertEquals(tornado, index.indexOf("🌪️"))
        assertEquals(index.codepoints(tornado), "1f32a-fe0f")
        assertTrue(index.indexOf("🤷") < 0 || index.indexOf("🤷🏽") == index.indexOf("🤷"))
    }

    @Test fun combosForListsLatestFirstAndAllPartners() {
        val smile = index.indexOf("😀")
        val combos = index.combosFor(smile)
        val firstOlder = combos.indexOfFirst { !it.isLatest }
        if (firstOlder >= 0) assertTrue(combos.drop(firstOlder).none { it.isLatest })
        assertTrue(combos.all { it.left == smile || it.right == smile })
        assertEquals(index.partners(smile).size, combos.filter { it.isLatest }.size)
    }

    @Test fun suggestionsPutPreferredFirst() {
        val smile = index.indexOf("😀")
        val tornado = index.indexOf("🌪")
        val all = index.suggestions(smile)
        assertEquals(index.partners(smile).size, all.size)
        assertTrue(all.all { it.isLatest })
        val withPreferred = index.suggestions(smile, preferred = listOf(tornado))
        assertEquals(index.combine(smile, tornado), withPreferred[0])
        assertEquals(all.toSet(), withPreferred.toSet())
        assertTrue(index.suggestions(-1).isEmpty())
    }

    @Test fun suggestionsForTwoEmojiAreOnlyTheirMashup() {
        val smile = index.indexOf("😀")
        val coffee = index.indexOf("☕")
        assertEquals(listOf(index.combine(smile, coffee)!!), index.suggestions(smile, previous = coffee, preferred = listOf(coffee)))
        val noPair = (0 until index.emojiCount).firstOrNull { index.combine(smile, it) == null }
        if (noPair != null) assertTrue(index.suggestions(smile, previous = noPair).isEmpty())
    }

    @Test fun lastEmojisReadsGraphemesBeforeCursor() {
        val smile = index.indexOf("😀")
        val coffee = index.indexOf("☕")
        assertEquals(smile to coffee, index.lastEmojis("hi ☕😀"))
        assertEquals(smile to -1, index.lastEmojis("hi 😀"))
        assertEquals(smile to -1, index.lastEmojis("😀"))
        assertEquals(-1 to -1, index.lastEmojis("😀 "))
        assertEquals(-1 to -1, index.lastEmojis(""))
        assertEquals(index.indexOf("🌪") to -1, index.lastEmojis("a🌪️"))
    }

    @Test fun lastGraphemesKeepTheTextAsWritten() { // the sticker row deletes exactly these strings
        assertEquals("😀" to "☕", index.lastGraphemes("hi ☕😀"))
        assertEquals("\u2764\uFE0F" to "a", index.lastGraphemes("a\u2764\uFE0F")) // ❤️ with its variation selector
        assertEquals("👍🏽" to null, index.lastGraphemes("👍🏽")) // skin tone stays with its emoji
        assertEquals(null to null, index.lastGraphemes(""))
    }

    @Test fun urlsUseMultiCodepointScheme() {
        val tornado = index.indexOf("🌪️")
        val c = index.combosFor(tornado).first()
        val url = index.url(c)
        assertTrue("u1f32a-ufe0f" in url, url)
        assertTrue(index.relativePath(c).endsWith(".png"))
    }
}
