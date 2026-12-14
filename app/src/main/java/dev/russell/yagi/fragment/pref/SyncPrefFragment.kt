package dev.russell.yagi.fragment.pref

import dev.russell.yagi.common.util.TopSnackbarUtil.showSnack
import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.R
import dev.russell.yagi.activity.SettingsActivity
import dev.russell.yagi.core.appsync.AppSync
import dev.russell.yagi.core.appsync.AppSyncClient
import dev.russell.yagi.core.appsync.AppSyncSettings
import dev.russell.yagi.databinding.AppsyncServerDialogBinding
import dev.russell.yagi.event.AppSyncEvent
import dev.russell.yagi.core.sync.SyncService
import dev.russell.yagi.core.sync.SynchronizationCredentials
import dev.russell.yagi.core.sync.SynchronizationProviderViewData
import dev.russell.yagi.core.sync.SynchronizationSettings
import dev.russell.yagi.dialog.AuthenticationDialog
import dev.russell.yagi.event.SyncServiceEvent
import android.app.Activity
import android.content.DialogInterface
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.graphics.BlendModeColorFilterCompat
import androidx.core.graphics.BlendModeCompat
import androidx.core.text.HtmlCompat
import androidx.preference.Preference
import dev.russell.yagi.theme.ThemeStore.Companion.accentColor
import java.util.Locale
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * Claude sync (see `core/appsync`), episode sync with gpodder.net or Nextcloud, plus database
 * backup and OPML import/export.
 */
class SyncPrefFragment : AbsSettingsFragment() {
    // A field, so its activity-result launchers are registered before the fragment is created.
    private val importExport = ImportExportController(this)
    private var appSyncDialog: AlertDialog? = null
    private var appSyncRunning = false

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_sync)
        importExport.bind(this)
        setupScreen()
        updateScreen()
    }

    override fun onStart() {
        super.onStart()
        (activity as? SettingsActivity)?.setTitle(R.string.pref_sync_backup_title)
        updateScreen()
        EventBus.getDefault().register(this)
    }

    override fun onStop() {
        super.onStop()
        importExport.dispose()
        appSyncDialog?.dismiss()
        appSyncDialog = null
        EventBus.getDefault().unregister(this)
        (activity as? SettingsActivity)?.setSubtitle("")
    }

    @Subscribe(threadMode = ThreadMode.MAIN, sticky = true)
    fun syncStatusChanged(event: SyncServiceEvent) {
        if (!SynchronizationSettings.isProviderConnected) {
            return
        }
        updateScreen()
        if (event.messageResId == R.string.sync_status_error
            || event.messageResId == R.string.sync_status_success
        ) {
            updateLastSyncReport(
                SynchronizationSettings.isLastSyncSuccessful,
                SynchronizationSettings.lastSyncAttempt
            )
        } else {
            (activity as? SettingsActivity)?.setSubtitle(event.messageResId)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun appSyncStatusChanged(event: AppSyncEvent) {
        appSyncRunning = event.isRunning
        updateAppSyncScreen()
    }

    /** Preferences declared in `pref_sync.xml`; a missing key is a programming error. */
    private fun requirePreference(key: String): Preference =
        checkNotNull(findPreference(key)) { "missing preference $key in pref_sync.xml" }

    private fun setupScreen() {
        val activity: Activity? = activity
        requirePreference(PREFERENCE_APPSYNC_SERVER).onPreferenceClickListener =
            Preference.OnPreferenceClickListener {
                showAppSyncDialog()
                true
            }
        requirePreference(PREFERENCE_APPSYNC_SYNC_NOW).onPreferenceClickListener =
            Preference.OnPreferenceClickListener {
                AppSync.syncNow(requireContext())
                true
            }
        findPreference<Preference>(PREFERENCE_GPODNET_SETLOGIN_INFORMATION)
            ?.setOnPreferenceClickListener(Preference.OnPreferenceClickListener { preference: Preference? ->
                val dialog: AuthenticationDialog = object : AuthenticationDialog(
                    activity,
                    R.string.pref_gpodnet_setlogin_information_title,
                    false, SynchronizationCredentials.getUsername(), null
                ) {
                    override fun onConfirmed(username: String?, password: String?) {
                        SynchronizationCredentials.setPassword(password)
                    }
                }
                dialog.show()
                true
            })
        requirePreference(PREFERENCE_SYNC).onPreferenceClickListener =
            Preference.OnPreferenceClickListener { preference: Preference? ->
                SyncService.syncImmediately(context)
                true
            }
        requirePreference(PREFERENCE_FORCE_FULL_SYNC).onPreferenceClickListener =
            Preference.OnPreferenceClickListener { preference: Preference? ->
                SyncService.fullSync(context)
                true
            }
        requirePreference(PREFERENCE_LOGOUT).onPreferenceClickListener =
            Preference.OnPreferenceClickListener { preference: Preference? ->
                SynchronizationCredentials.clear(context)
                showSnack(
                    getActivity(),
                    R.string.pref_synchronization_logout_toast,
                    Toast.LENGTH_LONG
                )
                SynchronizationSettings.setSelectedSyncProvider(null)
                updateScreen()
                true
            }
    }

    private fun updateScreen() {
        updateAppSyncScreen()
        val loggedIn = SynchronizationSettings.isProviderConnected
        val preferenceHeader = requirePreference(PREFERENCE_SYNCHRONIZATION_DESCRIPTION)
        if (loggedIn) {
            val selectedProvider = SynchronizationProviderViewData.fromIdentifier(
                selectedSyncProviderKey
            )
            preferenceHeader.title = ""
            preferenceHeader.setSummary(selectedProvider.summaryResource)
            preferenceHeader.setIcon(selectedProvider.iconResource)
            preferenceHeader.onPreferenceClickListener = null
        } else {
            preferenceHeader.setTitle(R.string.synchronization_choose_title)
            preferenceHeader.setSummary(R.string.synchronization_summary_unchoosen)
            val drawable = ContextCompat.getDrawable(requireContext(), R.drawable.ic_cloud)
            drawable?.colorFilter = BlendModeColorFilterCompat.createBlendModeColorFilterCompat(
                accentColor(requireContext()), BlendModeCompat.SRC_IN
            )
            preferenceHeader.icon = drawable
            preferenceHeader.onPreferenceClickListener =
                Preference.OnPreferenceClickListener { preference: Preference? ->
                    chooseProviderAndLogin()
                    true
                }
        }
        val gpodnetSetLoginPreference = requirePreference(
            PREFERENCE_GPODNET_SETLOGIN_INFORMATION
        )
        gpodnetSetLoginPreference.isVisible =
            isProviderSelected(SynchronizationProviderViewData.GPODDER_NET)
        gpodnetSetLoginPreference.isEnabled = loggedIn
        requirePreference(PREFERENCE_SYNC).isEnabled = loggedIn
        requirePreference(PREFERENCE_FORCE_FULL_SYNC).isEnabled = loggedIn
        requirePreference(PREFERENCE_LOGOUT).isEnabled = loggedIn
        if (loggedIn) {
            val summary = getString(
                R.string.synchronization_login_status,
                SynchronizationCredentials.getUsername(), SynchronizationCredentials.getHosturl()
            )
            val formattedSummary = HtmlCompat.fromHtml(summary, HtmlCompat.FROM_HTML_MODE_LEGACY)
            requirePreference(PREFERENCE_LOGOUT).summary = formattedSummary
            updateLastSyncReport(
                SynchronizationSettings.isLastSyncSuccessful,
                SynchronizationSettings.lastSyncAttempt
            )
        } else {
            findPreference<Preference>(PREFERENCE_LOGOUT)?.setSummary(null)
            (activity as? SettingsActivity)?.setSubtitle("")
        }
    }

    private fun updateAppSyncScreen() {
        val context = context ?: return
        val settings = AppSyncSettings.of(context)
        val configured = settings.isConfigured
        requirePreference(PREFERENCE_APPSYNC_SERVER).summary = if (configured) {
            getString(R.string.appsync_server_sum_set, settings.serverUrl)
        } else {
            getString(R.string.appsync_server_sum_unset)
        }
        val syncNow = requirePreference(PREFERENCE_APPSYNC_SYNC_NOW)
        syncNow.isEnabled = configured && !appSyncRunning
        val lines = ArrayList<String>()
        if (appSyncRunning) {
            lines.add(getString(R.string.appsync_syncing))
        } else if (settings.lastSuccessAt > 0) {
            lines.add(getString(R.string.appsync_last_sync, relativeTime(settings.lastSuccessAt)))
        } else {
            lines.add(getString(R.string.appsync_never_synced))
        }
        val error = settings.lastError
        if (configured && error != null) {
            lines.add(getString(R.string.appsync_last_error, relativeTime(settings.lastErrorAt), error))
        }
        syncNow.summary = lines.joinToString("\n")
    }

    private fun relativeTime(time: Long): CharSequence = DateUtils.getRelativeDateTimeString(
        context, time, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, DateUtils.FORMAT_SHOW_TIME
    )

    /**
     * Asks for the Claude sync server URL and token (both empty at first). Saving with a token
     * turns sync on and syncs at once; "Turn off" or an empty token turns it off.
     */
    private fun showAppSyncDialog() {
        val context = requireContext()
        val settings = AppSyncSettings.of(context)
        val wasOn = settings.isConfigured
        val builder = AccentMaterialDialog(context, R.style.MaterialAlertDialogTheme)
        // The explanation is in the layout, not setMessage, so it scrolls above the keyboard;
        // the builder's themed context gives it the dialog's body text style.
        val binding = AppsyncServerDialogBinding.inflate(LayoutInflater.from(builder.context))
        binding.appSyncUrl.setText(settings.serverUrl)
        settings.token?.let { binding.appSyncToken.setText(it) }
        builder.setTitle(R.string.appsync_title)
            .setView(binding.root)
            .setPositiveButton(R.string.save_label, null)
            .setNegativeButton(R.string.cancel_label, null)
        if (wasOn) {
            builder.setNeutralButton(R.string.appsync_turn_off) { _, _ ->
                settings.setServer(settings.serverUrl, null)
                onAppSyncSettingsChanged(R.string.appsync_turned_off)
            }
        }
        val dialog = builder.create()
        dialog.setOnDismissListener { if (appSyncDialog === it) appSyncDialog = null }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        appSyncDialog = dialog
        dialog.show()
        // Set after show() so that a rejected entry keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url = binding.appSyncUrl.text?.toString()?.trim().orEmpty()
            val token = binding.appSyncToken.text?.toString()?.trim().orEmpty()
            binding.appSyncUrlLayout.error = null
            binding.appSyncTokenLayout.error = null
            if (url.isEmpty() && token.isNotEmpty()) {
                binding.appSyncUrlLayout.error = getString(R.string.appsync_url_missing)
                return@setOnClickListener
            }
            if (url.isNotEmpty() && AppSyncClient.parseServerUrl(url) == null) {
                binding.appSyncUrlLayout.error = getString(R.string.appsync_url_invalid)
                return@setOnClickListener
            }
            if (token.isEmpty() && !wasOn) {
                binding.appSyncTokenLayout.error = getString(R.string.appsync_token_missing)
                return@setOnClickListener
            }
            settings.setServer(url, token)
            onAppSyncSettingsChanged(
                if (settings.isConfigured) R.string.appsync_turned_on else R.string.appsync_turned_off
            )
            dialog.dismiss()
        }
    }

    private fun onAppSyncSettingsChanged(messageResId: Int) {
        val context = context ?: return
        AppSync.schedulePeriodic(context)
        AppSync.syncNow(context)
        showSnack(activity, messageResId, Toast.LENGTH_SHORT)
        updateAppSyncScreen()
    }

    private fun chooseProviderAndLogin() {
        val builder: AlertDialog.Builder = AccentMaterialDialog(
            requireContext(),
            R.style.MaterialAlertDialogTheme
        )
        builder.setTitle(R.string.dialog_choose_sync_service_title)
        val providers = SynchronizationProviderViewData.values()
        val adapter: ListAdapter = object : ArrayAdapter<SynchronizationProviderViewData?>(
            requireContext(), R.layout.alertdialog_sync_provider_chooser, providers
        ) {
            inner class ViewHolder(val icon: ImageView, val title: TextView)

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view: View
                val holder: ViewHolder
                if (convertView == null) {
                    val inflater = LayoutInflater.from(context)
                    view = inflater.inflate(R.layout.alertdialog_sync_provider_chooser, null)
                    holder = ViewHolder(
                        view.findViewById<View>(R.id.icon) as ImageView,
                        view.findViewById<View>(R.id.title) as TextView
                    )
                    view.tag = holder
                } else {
                    view = convertView
                    holder = convertView.tag as ViewHolder
                }
                val synchronizationProviderViewData = getItem(position)
                if (synchronizationProviderViewData != null) {
                    holder.title.setText(synchronizationProviderViewData.summaryResource)
                    holder.icon.setImageResource(synchronizationProviderViewData.iconResource)
                }
                return view
            }
        }
        builder.setAdapter(adapter) { dialog: DialogInterface?, which: Int ->
            when (providers[which]) {
                SynchronizationProviderViewData.GPODDER_NET -> GpodderAuthFragment()
                    .show(childFragmentManager, GpodderAuthFragment.TAG)
                SynchronizationProviderViewData.NEXTCLOUD_GPODDER -> NextcloudAuthFragment()
                    .show(childFragmentManager, NextcloudAuthFragment.TAG)
                else -> {}
            }
            updateScreen()
        }
        val dialog = builder.create()
        dialog.show()
    }

    private fun isProviderSelected(provider: SynchronizationProviderViewData): Boolean {
        val selectedSyncProviderKey = selectedSyncProviderKey
        return provider.identifier == selectedSyncProviderKey
    }

    private val selectedSyncProviderKey: String?
        private get() = SynchronizationSettings.selectedSyncProviderKey

    private fun updateLastSyncReport(successful: Boolean, lastTime: Long) {
        val status = String.format(
            Locale.getDefault(),
            "%1\$s - %2\$s",
            getString(if (successful) R.string.gpodnetsync_pref_report_successful else R.string.gpodnetsync_pref_report_failed),
            DateUtils.getRelativeDateTimeString(
                context,
                lastTime,
                DateUtils.MINUTE_IN_MILLIS,
                DateUtils.WEEK_IN_MILLIS,
                DateUtils.FORMAT_SHOW_TIME
            )
        )
        (activity as? SettingsActivity)?.setSubtitle(status)
    }

    override fun invalidateSettings() {}

    companion object {
        private const val PREFERENCE_SYNCHRONIZATION_DESCRIPTION =
            "preference_synchronization_description"
        private const val PREFERENCE_GPODNET_SETLOGIN_INFORMATION =
            "pref_gpodnet_setlogin_information"
        private const val PREFERENCE_SYNC = "pref_synchronization_sync"
        private const val PREFERENCE_FORCE_FULL_SYNC = "pref_synchronization_force_full_sync"
        private const val PREFERENCE_LOGOUT = "pref_synchronization_logout"
        private const val PREFERENCE_APPSYNC_SERVER = "pref_appsync_server"
        private const val PREFERENCE_APPSYNC_SYNC_NOW = "pref_appsync_sync_now"
    }
}