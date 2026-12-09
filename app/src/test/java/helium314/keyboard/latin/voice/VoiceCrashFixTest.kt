// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import helium314.keyboard.settings.SettingsRoutes
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Crash-fix tests (v1.0.9): the voice-model install check, the download
 * hash, and the settings-route validation. Pure JVM — no Android runtime.
 */
class VoiceCrashFixTest {

    private fun sparseFile(dir: File, name: String, size: Long): File {
        val file = File(dir, name)
        RandomAccessFile(file, "rw").use { it.setLength(size) }
        return file
    }

    @Test fun builtinModelInstalledNeedsExactSizes() {
        val dir = Files.createTempDirectory("voice-model-test").toFile()
        try {
            // nothing there: not installed
            assertFalse(ParaformerVoiceEngine.isModelInstalled(dir))
            // both files present at the exact pinned sizes: installed
            sparseFile(dir, ParaformerVoiceEngine.MODEL_FILE, ParaformerVoiceEngine.MODEL_FILE_SIZE)
            sparseFile(dir, ParaformerVoiceEngine.TOKENS_FILE, ParaformerVoiceEngine.TOKENS_FILE_SIZE)
            assertTrue(ParaformerVoiceEngine.isModelInstalled(dir))
            // model truncated by one byte (a copy killed mid-copy in v1.0.8
            // left exactly this behind, and it used to count as installed)
            sparseFile(dir, ParaformerVoiceEngine.MODEL_FILE, ParaformerVoiceEngine.MODEL_FILE_SIZE - 1)
            assertFalse(ParaformerVoiceEngine.isModelInstalled(dir))
            // empty model file: not installed
            sparseFile(dir, ParaformerVoiceEngine.MODEL_FILE, 0L)
            assertFalse(ParaformerVoiceEngine.isModelInstalled(dir))
            // tokens missing: not installed
            sparseFile(dir, ParaformerVoiceEngine.MODEL_FILE, ParaformerVoiceEngine.MODEL_FILE_SIZE)
            File(dir, ParaformerVoiceEngine.TOKENS_FILE).delete()
            assertFalse(ParaformerVoiceEngine.isModelInstalled(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun sha256KnownVector() {
        val dir = Files.createTempDirectory("sha256-test").toFile()
        try {
            val file = File(dir, "abc.txt")
            file.writeText("abc")
            assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                VoiceModelDownloader.sha256(file),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun settingsRoutesValidation() {
        // every route the NavHost knows, exact and prefixed
        assertTrue(SettingsRoutes.isKnown("settings"))
        assertTrue(SettingsRoutes.isKnown("appearance"))
        assertTrue(SettingsRoutes.isKnown("voice_models"))
        assertTrue(SettingsRoutes.isKnown("about"))
        assertTrue(SettingsRoutes.isKnown("colors/dark"))
        assertTrue(SettingsRoutes.isKnown("colors_night/dark"))
        assertTrue(SettingsRoutes.isKnown("personal_dictionary/en"))
        assertTrue(SettingsRoutes.isKnown("subtype/abc"))
        // unknown or argument-less prefix routes must not pass: NavHost
        // would throw on them and crash settings on launch
        assertFalse(SettingsRoutes.isKnown("bogus"))
        assertFalse(SettingsRoutes.isKnown(""))
        assertFalse(SettingsRoutes.isKnown("appearance/extra"))
        assertFalse(SettingsRoutes.isKnown("subtype/"))
        assertFalse(SettingsRoutes.isKnown("colors/"))
        assertFalse(SettingsRoutes.isKnown("voice_model"))
    }
}
