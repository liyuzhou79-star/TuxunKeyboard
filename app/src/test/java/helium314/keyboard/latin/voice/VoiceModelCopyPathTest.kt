// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import org.mockito.Mockito
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Built-in model copy-path tests (v1.0.27-5). Pure JVM — no Android runtime.
 *
 * The voice tap copies the bundled Paraformer model from APK assets into the
 * app's private files dir ([VoiceModelDownload.prepare] /
 * [ParaformerVoiceEngine.prepareModelFromAssets]); the recognizer is then
 * built for exactly that dir ([VoiceModels.dir] /
 * [ParaformerVoiceEngine.create]). These tests feed the copy with canned
 * asset streams of the exact pinned sizes and assert the files really land
 * on the path the recognizer config points at — a size-only install check
 * would pass on sparse files, so the copy itself has to be exercised.
 */
class VoiceModelCopyPathTest {

    /** Endless zero bytes: the 82 MB model without an 82 MB allocation. */
    private class ZeroInputStream(private var remaining: Long) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            remaining--
            return 0
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val n = minOf(len.toLong(), remaining).toInt()
            b.fill(0, off, off + n)
            remaining -= n
            return n
        }
    }

    private var tempDir: File? = null

    @AfterTest
    fun cleanup() {
        tempDir?.deleteRecursively()
        tempDir = null
    }

    @Test fun prepareCopiesModelToRecognizerDir() {
        val filesDir = Files.createTempDirectory("voice-copy-test").toFile()
        tempDir = filesDir
        val assets = Mockito.mock(AssetManager::class.java)
        Mockito.`when`(assets.list(VoiceModels.BUILTIN_DIR_NAME)).thenReturn(
            arrayOf(ParaformerVoiceEngine.MODEL_FILE, ParaformerVoiceEngine.TOKENS_FILE),
        )
        Mockito.`when`(assets.open("${VoiceModels.BUILTIN_DIR_NAME}/${ParaformerVoiceEngine.MODEL_FILE}"))
            .thenReturn(ZeroInputStream(ParaformerVoiceEngine.MODEL_FILE_SIZE))
        Mockito.`when`(assets.open("${VoiceModels.BUILTIN_DIR_NAME}/${ParaformerVoiceEngine.TOKENS_FILE}"))
            .thenReturn(ZeroInputStream(ParaformerVoiceEngine.TOKENS_FILE_SIZE))
        val ctx = Mockito.mock(Context::class.java)
        Mockito.`when`(ctx.filesDir).thenReturn(filesDir)
        Mockito.`when`(ctx.assets).thenReturn(assets)

        assertTrue(VoiceModelDownload.prepare(ctx), "prepare must succeed with exact-size assets")
        assertNull(VoiceModelDownload.progress.value, "progress must clear after prepare")
        // a second prepare is a no-op true (already installed)
        assertTrue(VoiceModelDownload.prepare(ctx), "second prepare must be a no-op true")

        // the files really landed where the recognizer config points
        val dir = VoiceModels.dir(ctx, VoiceModels.BUILTIN)
        assertEquals(File(filesDir, VoiceModels.BUILTIN_DIR_NAME), dir)
        assertTrue(ParaformerVoiceEngine.isModelInstalled(dir))
        assertEquals(ParaformerVoiceEngine.MODEL_FILE_SIZE, File(dir, ParaformerVoiceEngine.MODEL_FILE).length())
        assertEquals(ParaformerVoiceEngine.TOKENS_FILE_SIZE, File(dir, ParaformerVoiceEngine.TOKENS_FILE).length())
        assertTrue(VoiceModels.isInstalled(ctx, VoiceModels.BUILTIN))
    }

    @Test fun prepareReturnsFalseWithoutModelInAssets() {
        val filesDir = Files.createTempDirectory("voice-copy-empty-test").toFile()
        tempDir = filesDir
        val assets = Mockito.mock(AssetManager::class.java)
        Mockito.`when`(assets.list(VoiceModels.BUILTIN_DIR_NAME)).thenReturn(emptyArray<String>())
        val ctx = Mockito.mock(Context::class.java)
        Mockito.`when`(ctx.filesDir).thenReturn(filesDir)
        Mockito.`when`(ctx.assets).thenReturn(assets)

        assertTrue(!VoiceModelDownload.prepare(ctx), "prepare must fail when assets hold no model")
        assertNull(VoiceModelDownload.progress.value, "progress must clear after a failed prepare")
        assertTrue(!VoiceModels.isInstalled(ctx, VoiceModels.BUILTIN))
    }
}
