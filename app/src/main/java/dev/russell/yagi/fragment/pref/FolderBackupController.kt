package dev.russell.yagi.fragment.pref

import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.DateUtils
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import dev.russell.yagi.R
import dev.russell.yagi.common.util.TopSnackbarUtil.showSnack
import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.core.backup.FolderBackup
import dev.russell.yagi.core.backup.FolderBackupSettings

/**
 * The "Automatic backup" preferences (see `core/backup/FolderBackup`) of the settings screen that
 * shows them. Create it as a field of that fragment, so that the folder picker is registered
 * before the fragment is created, call [bind] once its preferences are inflated, [update] when it
 * starts and [dispose] when it stops.
 */
class FolderBackupController(private val screen: PreferenceFragmentCompat) {
    private var running = false
    private var dialog: AlertDialog? = null

    private val folderLauncher =
        screen.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri != null) setFolder(uri)
        }

    fun bind() {
        requirePreference(PREF_FOLDER).setOnPreferenceClickListener {
            if (FolderBackupSettings.of(screen.requireContext()).folder == null) pickFolder() else showFolderDialog()
            true
        }
        requirePreference(PREF_NOW).setOnPreferenceClickListener {
            FolderBackup.backUpNow(screen.requireContext())
            true
        }
    }

    fun dispose() {
        dialog?.dismiss()
        dialog = null
        // the event that ends a backup is missed while the screen is stopped
        running = false
    }

    fun onRunningChanged(running: Boolean) {
        this.running = running
        update()
    }

    fun update() {
        val context = screen.context ?: return
        val settings = FolderBackupSettings.of(context)
        val on = settings.folder != null
        requirePreference(PREF_FOLDER).summary =
            if (on) context.getString(R.string.folder_backup_on, settings.folderName)
            else context.getString(R.string.folder_backup_off)
        val now = requirePreference(PREF_NOW)
        now.isEnabled = on && !running
        val lines = ArrayList<String>()
        if (running) {
            lines.add(context.getString(R.string.folder_backup_running))
        } else if (on && settings.lastSuccessAt > 0) {
            lines.add(context.getString(R.string.folder_backup_last, relativeTime(settings.lastSuccessAt)))
        } else {
            lines.add(context.getString(R.string.folder_backup_never))
        }
        val error = settings.lastError
        if (on && error != null) {
            lines.add(context.getString(R.string.folder_backup_last_error, relativeTime(settings.lastErrorAt), error))
        }
        now.summary = lines.joinToString("\n")
    }

    private fun showFolderDialog() {
        val context = screen.requireContext()
        dialog = AccentMaterialDialog(context, R.style.MaterialAlertDialogTheme)
            .setTitle(R.string.folder_backup_title)
            .setMessage(R.string.folder_backup_turn_off_message)
            .setPositiveButton(R.string.folder_backup_change_folder) { _, _ -> pickFolder() }
            .setNegativeButton(R.string.folder_backup_turn_off) { _, _ ->
                FolderBackup.turnOff(context)
                update()
            }
            .setNeutralButton(R.string.cancel_label, null)
            .show()
    }

    private fun pickFolder() {
        try {
            folderLauncher.launch(FolderBackupSettings.of(screen.requireContext()).folder)
        } catch (e: ActivityNotFoundException) {
            Log.e(TAG, "no file manager to pick a folder with", e)
            showSnack(screen.activity, R.string.unable_to_start_system_file_manager, Toast.LENGTH_LONG)
        }
    }

    private fun setFolder(uri: Uri) {
        try {
            FolderBackup.setFolder(screen.requireContext(), uri)
        } catch (e: SecurityException) {
            Log.e(TAG, "no lasting access to the picked folder", e)
            showSnack(screen.activity, e.localizedMessage, Toast.LENGTH_LONG)
        }
        update()
    }

    private fun relativeTime(time: Long): CharSequence = DateUtils.getRelativeDateTimeString(
        screen.context, time, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, DateUtils.FORMAT_SHOW_TIME
    )

    /** Preferences declared in `pref_sync.xml`; a missing key is a programming error. */
    private fun requirePreference(key: String): Preference =
        checkNotNull(screen.findPreference(key)) { "missing preference $key in pref_sync.xml" }

    private companion object {
        private const val TAG = "FolderBackupController"
        private const val PREF_FOLDER = "pref_folder_backup_folder"
        private const val PREF_NOW = "pref_folder_backup_now"
    }
}
