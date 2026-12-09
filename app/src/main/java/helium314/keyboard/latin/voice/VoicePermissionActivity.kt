// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.Manifest
import android.os.Bundle
import android.view.WindowManager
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
        // 鯨魚鍵盤 v1.0.20-3: 不搶焦點——權限對話框出現時輸入法窗口保持彈著。
        // 以前起這個 Activity 會把焦點從輸入框搶走，輸入法整個退下去，錄音根本沒開始。
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        if (PermissionsUtil.checkAllPermissionsGranted(this, Manifest.permission.RECORD_AUDIO)) {
            OfflineVoiceInput.onMicrophonePermissionResult(true)
            finish()
        } else {
            requestPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
