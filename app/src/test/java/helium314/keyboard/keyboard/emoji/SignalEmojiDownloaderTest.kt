// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class SignalEmojiDownloaderTest {
    private fun field(number: Int, value: ByteArray) = byteArrayOf(((number shl 3) or 2).toByte(), value.size.toByte()) + value

    @Test fun parsesJumbomojiPack() {
        val item1 = field(1, "d83dde00".toByteArray()) + field(2, byteArrayOf(1, 2, 3))
        val item2 = field(1, "2764fe0f".toByteArray()) + field(2, byteArrayOf(4))
        val pack = field(1, item1) + field(1, item2)
        val items = mutableListOf<Pair<String, ByteArray>>()
        SignalEmojiDownloader.parsePack(pack) { name, image -> items.add(name to image) }
        assertEquals(listOf("d83dde00", "2764fe0f"), items.map { it.first })
        assertArrayEquals(byteArrayOf(1, 2, 3), items[0].second)
        assertArrayEquals(byteArrayOf(4), items[1].second)
    }

    @Test fun convertsSignalNamesToCodePoints() {
        assertEquals("1f600", SignalEmojiDownloader.fileName("d83dde00"))
        assertEquals("2764", SignalEmojiDownloader.fileName("2764fe0f")) // variation selector dropped
        assertEquals("1f44d-1f3fd", SignalEmojiDownloader.fileName("d83ddc4dd83cdffd")) // skin tone kept
        assertEquals(SignalEmojiImages.nameOf("👍🏽"), SignalEmojiDownloader.fileName("d83ddc4dd83cdffd"))
    }
}
