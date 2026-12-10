// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shared helpers for the v1.0.45 voice e2e tests (instrumented only).
 *
 * The wav files (tarball `test_wavs/0.wav` + `1.wav`, real recorded speech)
 * ride in the TEST apk's assets only — never in the repo, never in the
 * shipping APK (see app/build.gradle.kts `copyVoiceTestWav`).
 */
object VoiceTestUtil {
    const val SAMPLE_RATE = 16000
    const val MIN_CHARS = 10

    // Official expected output (sherpa-onnx docs for this model, int8),
    // human reference only — never an exact-match assertion (cross-ORT
    // builds may differ by one character).
    val EXPECTED = mapOf(
        "0.wav" to "对我做了介绍啊那么我想说的是呢大家如果对我的研究感兴趣呢",
        "1.wav" to "重点呢想谈三个问题首先呢就是这一轮全球金融动荡的表现",
    )
    val WAVS = listOf("0.wav", "1.wav")

    /** Reads a test-APK asset wav (16 kHz mono 16-bit) into float samples. */
    fun readWav(name: String): FloatArray {
        val testCtx = InstrumentationRegistry.getInstrumentation().context
        val bytes = testCtx.assets.open(name).use { it.readBytes() }
        require(bytes.size > 44) { "$name: too short (${bytes.size} bytes)" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF") { "$name: not a RIFF wav" }
        require(String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "$name: not a WAVE file" }
        // Walk chunks (fmt may not sit at a fixed offset).
        var offset = 12
        var sampleRate = -1
        var channels = -1
        var bitsPerSample = -1
        var dataOffset = -1
        var dataBytes = -1
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = buf.getInt(offset + 4)
            if (id == "fmt ") {
                val audioFormat = buf.getShort(offset + 8).toInt()
                channels = buf.getShort(offset + 10).toInt()
                sampleRate = buf.getInt(offset + 12)
                bitsPerSample = buf.getShort(offset + 22).toInt()
                require(audioFormat == 1) { "$name: not PCM (format=$audioFormat)" }
            } else if (id == "data") {
                dataOffset = offset + 8
                dataBytes = size
                break
            }
            offset += 8 + size + (size % 2)
        }
        require(sampleRate == SAMPLE_RATE) { "$name: sample rate $sampleRate, expected $SAMPLE_RATE" }
        require(channels == 1) { "$name: channels $channels, expected mono" }
        require(bitsPerSample == 16) { "$name: bits $bitsPerSample, expected 16" }
        require(dataOffset >= 0 && dataBytes > 0) { "$name: no data chunk" }
        val shorts = ShortArray(dataBytes / 2)
        ByteBuffer.wrap(bytes, dataOffset, dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer().get(shorts)
        // Same conversion the app uses (OfflineVoiceInput: shorts / 32768f).
        return FloatArray(shorts.size) { shorts[it] / 32768f }
    }
}
