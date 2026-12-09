// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.FileUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.settings.dialogs.DictionaryImportProgressDialog
import helium314.keyboard.settings.dialogs.InfoDialog
import helium314.keyboard.settings.dialogs.NewDictionaryDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

val layoutIntent = Intent(Intent.ACTION_OPEN_DOCUMENT)
    .addCategory(Intent.CATEGORY_OPENABLE)
    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/octet-stream", "application/json"))
    .setType("*/*")

@Composable
fun filePicker(onUri: (Uri) -> Unit) =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = it.data?.data ?: return@rememberLauncherForActivityResult
        onUri(uri)
    }

@Composable
fun layoutFilePicker(
    onSuccess: (content: String, name: String?) -> Unit
): ManagedActivityResultLauncher<Intent, ActivityResult> {
    val ctx = LocalContext.current
    var errorDialog by remember { mutableStateOf(false) }
    val loadFilePicker = filePicker { uri ->
        val cr = ctx.getActivity()?.contentResolver ?: return@filePicker
        val name = cr.query(uri, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val index = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index < 0) null
            else c.getString(index)
        }
        cr.openInputStream(uri)?.use {
            val content = it.reader().readText()
            errorDialog = !LayoutUtilsCustom.checkLayout(content, ctx)
            if (!errorDialog)
                onSuccess(content, name)
        }
    }
    if (errorDialog)
        InfoDialog(stringResource(R.string.file_read_error)) { errorDialog = false }
    return loadFilePicker
}

@Composable
fun dictionaryFilePicker(
    mainLocale: Locale?,
    // v1.0.4 opt: called after a dictionary file was actually installed
    // (NewDictionaryDialog confirmed), so the calling screen can rescan
    // the dictionary directories once instead of on every recomposition.
    // Not called on cancel or on a failed import.
    onDictChanged: (() -> Unit)? = null,
    // M3E (v1.0.2, S21): import failures are reported to this callback
    // (error string res) so the calling screen can show a Snackbar with a
    // retry action; when null, the error dialog below is used as before.
    onImportError: ((Int) -> Unit)? = null,
): ManagedActivityResultLauncher<Intent, ActivityResult> {
    val ctx = LocalContext.current
    val cachedDictionaryFile = File(ctx.cacheDir?.path + File.separator + "temp_dict")
    var done by remember { mutableStateOf(false) }
    // M3E (v1.0.2, S15): the file copy runs off the main thread, with an
    // indeterminate progress dialog while it runs (the copy itself reports
    // no fractions, and dict files can be large).
    var copying by remember { mutableStateOf(false) }
    var copyError by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = filePicker { uri ->
        copying = true
        scope.launch {
            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    cachedDictionaryFile.delete()
                    FileUtils.copyContentUriToNewFile(uri, ctx, cachedDictionaryFile)
                }.isSuccess
            }
            copying = false
            if (copied) {
                done = true
            } else {
                cachedDictionaryFile.delete()
                if (onImportError != null) onImportError(R.string.dictionary_file_error)
                else copyError = true
            }
        }
    }
    if (copying)
        DictionaryImportProgressDialog(
            message = stringResource(R.string.dictionary_importing),
            onDismissRequest = { copying = false },
        )
    if (copyError)
        InfoDialog(stringResource(R.string.dictionary_file_error)) { copyError = false }
    if (done)
        NewDictionaryDialog(
            onDismissRequest = { done = false },
            cachedDictionaryFile,
            mainLocale,
            onError = onImportError,
            onImported = onDictChanged,
        )

    return picker
}
