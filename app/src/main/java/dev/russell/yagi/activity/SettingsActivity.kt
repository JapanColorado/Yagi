package dev.russell.yagi.activity

import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.R
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.databinding.SettingsActivityBinding
import dev.russell.yagi.fragment.pref.*
import dev.russell.yagi.fragment.storage.StorageFragment
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.annotation.StringRes
import androidx.annotation.XmlRes
import androidx.preference.PreferenceFragmentCompat
import dev.russell.yagi.searchpreference.SearchConfiguration
import dev.russell.yagi.searchpreference.SearchPreferenceResult
import dev.russell.yagi.searchpreference.SearchPreferenceResultListener

/**
 * Hosts the settings screens. Which fragment shows which preference XML, the page titles and the
 * search breadcrumbs all come from [SettingsScreen].
 */
open class SettingsActivity : SimpleToolbarActivity(), SearchPreferenceResultListener {
    lateinit var binding: SettingsActivityBinding
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = SettingsActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val toolbar = binding.appBarLayout.toolbar
        toolbar.setNavigationOnClickListener { onOptionsItemSelected() }
        toolbar.inflateMenu(R.menu.settings_top_bar)
        toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.settings_search) {
                (supportFragmentManager.findFragmentById(R.id.settingsContainer) as? MainPrefFragment)?.openSearch()
                true
            } else {
                false
            }
        }
        supportFragmentManager.addOnBackStackChangedListener { updateSearchAction() }
        if (supportFragmentManager.findFragmentByTag(FRAGMENT_TAG) == null) {
            // Opened straight onto Storage usage (from the Downloads screen), back leaves settings.
            val root = if (intent.getBooleanExtra(OPEN_STORAGE, false)) StorageFragment() else MainPrefFragment()
            supportFragmentManager.beginTransaction()
                .replace(R.id.settingsContainer, root, FRAGMENT_TAG)
                .commit()
        }
        // Only on a fresh start: after a recreate (theme, language) the back stack is restored.
        if (savedInstanceState == null && intent.getBooleanExtra(OPEN_AUTO_DOWNLOAD_SETTINGS, false)) {
            openScreen(R.xml.pref_downloads)?.scrollToPreference(Prefs.PREF_ENABLE_AUTODL)
        }
    }

    /** Every settings page calls this from onStart, so it also refreshes the search action. */
    override fun setTitle(titleId: Int) {
        binding.appBarLayout.title = getString(titleId)
        binding.appBarLayout.toolbar.subtitle = null
        updateSearchAction()
    }

    open fun setSubtitle(titleId: Int) {
        binding.appBarLayout.toolbar.subtitle = getString(titleId)
    }

    open fun setSubtitle(title: String) {
        binding.appBarLayout.toolbar.subtitle = title.ifEmpty { null }
    }

    /** Search is offered on the settings home only (not over its own results or a sub-page). */
    private fun updateSearchAction() {
        val onHome = supportFragmentManager.findFragmentById(R.id.settingsContainer) is MainPrefFragment
        binding.appBarLayout.toolbar.menu.findItem(R.id.settings_search)?.isVisible = onHome
    }

    fun openScreen(screen: Int): PreferenceFragmentCompat? {
        val fragment = SettingsScreen.fromXml(screen)?.factory?.invoke()
        if (fragment != null) {
            supportFragmentManager.beginTransaction().setCustomAnimations(
                    R.anim.retro_fragment_open_enter,
            R.anim.retro_fragment_open_exit,
            R.anim.retro_fragment_close_enter,
            R.anim.retro_fragment_close_exit).replace(R.id.settingsContainer, fragment)
                .addToBackStack(getString(getTitleOfPage(screen))).commit()
        }
        return fragment
    }

    /** Settings > Downloads > Storage usage, on top of the current page. */
    fun openStorage() {
        supportFragmentManager.beginTransaction().setCustomAnimations(
                R.anim.retro_fragment_open_enter,
                R.anim.retro_fragment_open_exit,
                R.anim.retro_fragment_close_enter,
                R.anim.retro_fragment_close_exit).replace(R.id.settingsContainer, StorageFragment())
            .addToBackStack(getString(R.string.storage_usage_title)).commit()
    }

    fun onOptionsItemSelected(): Boolean {
        if (supportFragmentManager.backStackEntryCount == 0) {
            finish()
        } else {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            var view = currentFocus
            //If no view currently has focus, create a new one, just so we can grab a window token from it
            if (view == null) {
                view = View(this)
            }
            imm.hideSoftInputFromWindow(view.windowToken, 0)
            supportFragmentManager.popBackStack()
        }
        return true
    }

    override fun onSearchResultClicked(result: SearchPreferenceResult) {
        val screen = result.resourceFile
        if (SettingsScreen.fromXml(screen)?.factory == null) {
            // Per-podcast settings are indexed so users can find them, but live on each podcast.
            val builder = AccentMaterialDialog(
                this,
                R.style.MaterialAlertDialogTheme
            )
            builder.setTitle(R.string.feed_settings_label)
            builder.setMessage(R.string.pref_feed_settings_dialog_msg)
            builder.setPositiveButton(android.R.string.ok, null)
            builder.show()
        } else {
            val fragment = openScreen(result.resourceFile)
            result.highlight(fragment)
        }
    }

    companion object {
        private const val FRAGMENT_TAG = "tag_preferences"
        const val OPEN_AUTO_DOWNLOAD_SETTINGS = "OpenAutoDownloadSettings"
        const val OPEN_STORAGE = "OpenStorage"

        @JvmStatic
        fun getTitleOfPage(preferences: Int): Int =
            SettingsScreen.fromXml(preferences)?.titleRes ?: R.string.settings_label
    }
    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.anim_activity_stay, R.anim.retro_fragment_close_exit)
    }
}

/**
 * Every preference XML the settings search indexes. Each one is shown by exactly one fragment
 * ([factory]), and no key may appear in two of them, because a search hit opens the fragment for
 * its XML and highlights the key there. [parent] is the screen it is reached from, which gives
 * the search breadcrumbs. A null [factory] marks XMLs that are indexed but shown elsewhere (the
 * per-podcast settings); order matters only in that a parent must be declared before its children.
 */
enum class SettingsScreen(
    @XmlRes val xml: Int,
    @StringRes val titleRes: Int,
    val parent: SettingsScreen?,
    val factory: (() -> PreferenceFragmentCompat)?,
) {
    APPEARANCE(R.xml.pref_appearance, R.string.appearance, null, { AppearancePrefFragment() }),
    PLAYBACK(R.xml.pref_playback, R.string.playback_pref, null, { PlaybackPrefFragment() }),
    AD_SKIP(R.xml.pref_ad_skip, R.string.pref_ad_skip_category, null, { AdSkipPrefFragment() }),
    SUBSCRIPTIONS(R.xml.pref_subscriptions, R.string.pref_subscriptions_updates_title, null, { SubscriptionsPrefFragment() }),
    DOWNLOADS(R.xml.pref_downloads, R.string.pref_downloads_storage_title, null, { DownloadsPrefFragment() }),
    NOTIFICATIONS(R.xml.pref_notifications, R.string.notification_pref_fragment, null, { NotificationPrefFragment() }),
    SYNC(R.xml.pref_sync, R.string.pref_sync_backup_title, null, { SyncPrefFragment() }),
    ABOUT(R.xml.pref_about, R.string.pref_about_support_title, null, { AboutSupportPrefFragment() }),
    FEED_SETTINGS(R.xml.feed_settings, R.string.feed_settings_label, null, null),
    AUDIO_EFFECT(R.xml.pref_audio_effect, R.string.audio_effects, FEED_SETTINGS, null);

    /** Page titles from the top-level entry down to this screen. */
    val breadcrumbs: List<Int>
        get() = (parent?.breadcrumbs ?: emptyList()) + titleRes

    companion object {
        @JvmStatic
        fun fromXml(@XmlRes xml: Int): SettingsScreen? = values().firstOrNull { it.xml == xml }

        /** Adds every screen to the settings search, with its breadcrumb trail. */
        @JvmStatic
        fun indexAll(config: SearchConfiguration) {
            for (screen in values()) {
                val item = config.index(screen.xml)
                screen.breadcrumbs.forEach { item.addBreadcrumb(it) }
            }
        }
    }
}
