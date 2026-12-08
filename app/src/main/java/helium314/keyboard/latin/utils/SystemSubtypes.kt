// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import androidx.core.content.edit
import helium314.keyboard.latin.settings.SettingsSubtype.Companion.toSettingsSubtype

/**
 * Fork: the enabled languages are managed by Android, like for the stock keyboard.
 *
 * Upstream hides its languages from the system behind a dummy subtype (res/xml/method_dummy.xml) and keeps the
 * enabled list only in its own settings. The fork exposes all languages of res/xml/method.xml instead, so they can
 * be chosen in Android's keyboard settings, appear in the system input method picker and work with the system
 * keyboard switch button. Android's list is the source of truth, HeliBoard's enabled list follows it ([pull]).
 * Changes made in HeliBoard's own language settings are written to Android ([push], Android 14+).
 *
 * Languages with customized layouts (additional subtypes) are represented in Android by the built-in subtype of the
 * same language and main layout, or the first one of that language.
 */
object SystemSubtypes {
    private const val TAG = "SystemSubtypes"
    private const val PREF_MIGRATED = "fork_system_subtypes_migrated"
    /** Upstream's dummy subtype, not part of method.xml. */
    private const val DUMMY_SUBTYPE_ID = 0x7000000f

    private fun imm(context: Context) = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager

    private fun ownImi(context: Context): InputMethodInfo? =
        runCatching { imm(context).inputMethodList.firstOrNull { it.packageName == context.packageName } }.getOrNull()

    /** The built-in subtype (as known to Android) that stands for [subtype]. */
    fun systemSubtypeFor(subtype: InputMethodSubtype): InputMethodSubtype? {
        val candidates = SubtypeSettings.getResourceSubtypesForLocale(subtype.locale())
        return candidates.firstOrNull { it == subtype }
            ?: candidates.firstOrNull { it.mainLayoutNameOrQwerty() == subtype.mainLayoutNameOrQwerty() }
            ?: candidates.firstOrNull()
    }

    /** HeliBoard's enabled subtype for a subtype Android reports (e.g. when switching with the system picker). */
    fun fromSystem(subtype: InputMethodSubtype): InputMethodSubtype {
        val enabled = SubtypeSettings.getEnabledSubtypes(false)
        if (subtype in enabled) return subtype
        return enabled.firstOrNull { systemSubtypeFor(it)?.hashCode() == subtype.hashCode() } ?: subtype
    }

    /** Called when the keyboard starts: the first time it hands the existing languages to Android, then follows Android. */
    fun onImeCreated(context: Context) {
        val prefs = context.prefs()
        if (!prefs.getBoolean(PREF_MIGRATED, false)) {
            val pushed = push(context)
            prefs.edit { putBoolean(PREF_MIGRATED, true) }
            if (pushed) return
        }
        pull(context)
    }

    /**
     * Makes HeliBoard's enabled languages follow Android's. Cheap enough to call whenever input starts.
     * @return whether the enabled languages changed
     */
    fun pull(context: Context): Boolean {
        val imi = ownImi(context) ?: return false
        val fromSystem = runCatching { imm(context).getEnabledInputMethodSubtypeList(imi, true) }.getOrNull() ?: return false
        val current = SubtypeSettings.getEnabledSubtypes(false)
        val wanted = fromSystem.filter { it.hashCode() != DUMMY_SUBTYPE_ID }.mapNotNull { system ->
            current.firstOrNull { systemSubtypeFor(it)?.hashCode() == system.hashCode() }
                ?: SubtypeSettings.getResourceSubtypesForLocale(system.locale()).firstOrNull { it.hashCode() == system.hashCode() }
        }.distinct()
        if (wanted.isEmpty() || wanted.toSet() == current.toSet()) return false
        Log.i(TAG, "enabled languages changed in Android settings: ${wanted.map { it.toSettingsSubtype().toPref() }}")
        SubtypeSettings.setEnabledSubtypes(context, wanted)
        return true
    }

    /**
     * Writes HeliBoard's enabled languages to Android (only possible on Android 14+).
     * @return whether Android's list was updated
     */
    fun push(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val imi = ownImi(context) ?: return false
        val hashes = SubtypeSettings.getEnabledSubtypes(false).mapNotNull { systemSubtypeFor(it)?.hashCode() }.distinct()
        if (hashes.isEmpty()) return false
        return runCatching { imm(context).setExplicitlyEnabledInputMethodSubtypes(imi.id, hashes.toIntArray()) }
            .onFailure { Log.w(TAG, "could not set enabled subtypes", it) }.isSuccess
    }

    /** Opens Android's language chooser for this keyboard. */
    fun openSystemSettings(context: Context) {
        val intent = android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SUBTYPE_SETTINGS)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        ownImi(context)?.let { intent.putExtra(android.provider.Settings.EXTRA_INPUT_METHOD_ID, it.id) }
        runCatching { context.startActivity(intent) }.onFailure { Log.w(TAG, "no system language settings", it) }
    }

    /** Tells Android about a language switch done inside the keyboard, so its picker and switch button agree. */
    fun onSwitchedInKeyboard(ime: InputMethodService, subtype: InputMethodSubtype) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val imi = ownImi(ime) ?: return
        val system = systemSubtypeFor(subtype) ?: return
        runCatching { ime.switchInputMethod(imi.id, system) }.onFailure { Log.w(TAG, "could not tell Android about $subtype", it) }
    }

}
