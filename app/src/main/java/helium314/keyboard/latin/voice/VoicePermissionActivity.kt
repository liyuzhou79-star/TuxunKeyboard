// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import helium314.keyboard.latin.permissions.PermissionsUtil

/**
 * Transparent activity that asks for the microphone permission on behalf of
 * the offline voice input. An InputMethodService cannot show the runtime
 * permission dialog itself, so the voice key launches this activity (which
 * shows nothing of its own) and it reports the result back to
 * [OfflineVoiceInput] before finishing.
 *
 * The permission is only ever asked for when the user taps the microphone
 * key and a voice model is installed; audio is recognized on-device and
 * never leaves the phone.
 */
class VoicePermissionActivity : ComponentActivity() {
    private val requestPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            OfflineVoiceInput.onMicrophonePermissionResult(granted)
            finish()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (PermissionsUtil.checkAllPermissionsGranted(this, Manifest.permission.RECORD_AUDIO)) {
            OfflineVoiceInput.onMicrophonePermissionResult(true)
            finish()
        } else {
            requestPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
