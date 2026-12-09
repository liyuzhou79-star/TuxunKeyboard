// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.dialogs

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.window.DialogProperties
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.latin.utils.previewDark

// taken from StreetComplete
/** Slight specialization of an alert dialog: AlertDialog with OK and Cancel button. Both buttons
 *  call [onDismissRequest] and the OK button additionally calls [onConfirmed]. */
@Composable
fun ConfirmationDialog(
    onDismissRequest: () -> Unit,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    title: @Composable (() -> Unit)? = null,
    content: @Composable (() -> Unit)? = null,
    confirmButtonText: String = stringResource(android.R.string.ok),
    cancelButtonText: String = stringResource(android.R.string.cancel),
    neutralButtonText: String? = null,
    onNeutral: () -> Unit = { },
    // M3E (v1.0.9, S19): the download confirmation is the one dialog that
    // cannot be dismissed by tapping outside or pressing back; pass a
    // non-dismissible DialogProperties for it. Default keeps every existing
    // caller dismissible, as before.
    properties: DialogProperties = DialogProperties(),
) {
    ThreeButtonAlertDialog(
        onDismissRequest = onDismissRequest,
        onConfirmed = onConfirmed,
        confirmButtonText = confirmButtonText,
        cancelButtonText = cancelButtonText,
        neutralButtonText = neutralButtonText,
        onNeutral = onNeutral,
        properties = properties,
        modifier = modifier,
        title = title,
        content = content,
    )
}

@Preview
@Composable
private fun PreviewConfirmDialog() {
    Theme(previewDark) {
        ConfirmationDialog(
            onDismissRequest = { },
            onConfirmed = {},
            neutralButtonText = "hi",
            confirmButtonText = "I don't care",
            content = { Text(stringResource(R.string.disable_personalized_dicts_message)) }
        )
    }
}
