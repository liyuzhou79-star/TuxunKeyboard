// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.app.Activity
import android.os.Bundle
import android.widget.EditText

/**
 * Bare test activity for the v1.0.45 voice full-flow test: one EditText for
 * the system-bound LatinIME to commit recognized text into. Instrumented
 * tests only — declared in app/src/androidTest/AndroidManifest.xml, never
 * in the shipping APK.
 */
class VoiceTestActivity : Activity() {
    lateinit var editText: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        editText = EditText(this).apply {
            hint = "voice e2e"
            textSize = 18f
        }
        setContentView(editText)
    }
}
