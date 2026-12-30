/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package dev.russell.yagi.fragment.pref

import dev.russell.yagi.theme.constants.ThemeConstants.ACCENT_COLOR
import dev.russell.yagi.theme.constants.ThemeConstants.BLACK_THEME
import dev.russell.yagi.theme.constants.ThemeConstants.GENERAL_THEME
import dev.russell.yagi.theme.constants.ThemeConstants.LANGUAGE_NAME
import dev.russell.yagi.theme.constants.ThemeConstants.MATERIAL_YOU
import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import dev.russell.yagi.theme.ACCENT_COLORS
import dev.russell.yagi.theme.ACCENT_COLORS_SUB
import dev.russell.yagi.theme.ThemeStore
import dev.russell.yagi.common.theme.YagiTheme
import dev.russell.yagi.common.common.prefs.supportv7.ATEColorPreference
import dev.russell.yagi.common.common.prefs.supportv7.ATESwitchPreference
import dev.russell.yagi.theme.util.ColorUtil
import dev.russell.yagi.theme.util.VersionUtils
import dev.russell.yagi.theme.shortcut.DynamicShortcutManager
import dev.russell.yagi.common.extensions.materialDialog
import com.afollestad.materialdialogs.color.colorChooser
import dev.russell.yagi.BuildConfig
import dev.russell.yagi.R
import dev.russell.yagi.activity.SettingsActivity
import dev.russell.yagi.appshortcuts.ShortcutsDefaultList
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.dialog.SwipeActionsDialog
import dev.russell.yagi.event.PlayerStatusEvent
import dev.russell.yagi.event.UnreadItemsUpdateEvent
import dev.russell.yagi.fragment.EpisodesFragment
import dev.russell.yagi.fragment.FavoriteEpisodesFragment
import dev.russell.yagi.fragment.FeedItemlistFragment
import dev.russell.yagi.fragment.PlaylistFragment
import dev.russell.yagi.fragment.QueueFragment
import dev.russell.yagi.pref.AppLanguage
import org.greenrobot.eventbus.EventBus

/**
 * Everything about how the app looks: theme and colors, layout and navigation, episode lists,
 * the now-playing and lock screens, and the list swipe actions.
 */
class AppearancePrefFragment : AbsSettingsFragment(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_appearance)
        setupLayoutPreferences()
        setupNowPlayingPreferences()
        setupSwipeActions()
    }

    override fun onStart() {
        super.onStart()
        (requireActivity() as SettingsActivity).setTitle(R.string.appearance)
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .registerOnSharedPreferenceChangeListener(this)
    }

    override fun onStop() {
        super.onStop()
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
    }

    /** Preferences declared in `pref_appearance.xml`; a missing key is a programming error. */
    private fun requirePreference(key: String): Preference =
        checkNotNull(findPreference(key)) { "missing preference $key in pref_appearance.xml" }

    private fun setupLayoutPreferences() {
        //show remaining time or total duration on the player screen
        requirePreference(Prefs.PREF_SHOW_TIME_LEFT).onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _, newValue ->
                Prefs.setShowRemainTimeSetting(newValue as Boolean?)
                EventBus.getDefault().post(UnreadItemsUpdateEvent())
                EventBus.getDefault().post(PlayerStatusEvent())
                true
            }
        // Not persisted: the per-app locale is the source of truth, and it can also be changed in
        // the system's app language settings. AppCompat recreates the activities on a change.
        val language = requirePreference(LANGUAGE_NAME) as ListPreference
        language.value = AppLanguage.currentCode(language.entryValues)
        language.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _, newValue ->
                AppLanguage.apply(newValue.toString())
                true
            }
        requirePreference(Prefs.PREF_HOME_PAGE).onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _, _ ->
                restartActivity()
                true
            }
    }

    private fun setupNowPlayingPreferences() {
        //lock screen backgrounds are not supported from Android 11 on
        requirePreference(Prefs.PREF_LOCKSCREEN_BACKGROUND).isVisible =
            BuildConfig.DEBUG || !VersionUtils.hasR()
    }

    private fun setupSwipeActions() {
        bindSwipeActions(PREF_SWIPE_FEED, FeedItemlistFragment.TAG)
        bindSwipeActions(PREF_SWIPE_QUEUE, QueueFragment.TAG)
        bindSwipeActions(PREF_SWIPE_PLAYLISTS, PlaylistFragment.TAG)
        bindSwipeActions(PREF_SWIPE_EPISODES, EpisodesFragment.TAG)
        bindSwipeActions(PREF_SWIPE_FAVORITE, FavoriteEpisodesFragment.TAG)
    }

    private fun bindSwipeActions(key: String, listTag: String) {
        requirePreference(key).onPreferenceClickListener = Preference.OnPreferenceClickListener {
            SwipeActionsDialog(requireContext(), listTag).show(object : SwipeActionsDialog.Callback {
                override fun onCall() {
                    // the lists read the swipe actions when they are shown
                }
            })
            true
        }
    }

    /** Theme and color wiring; runs from [onViewCreated] through the base class. */
    @SuppressLint("CheckResult")
    override fun invalidateSettings() {
        val generalTheme: Preference? = findPreference(GENERAL_THEME)
        generalTheme?.let {
            setSummary(it)
            it.setOnPreferenceChangeListener { _, newValue ->
                setSummary(it, newValue)
                ThemeStore.markChanged(requireContext())

                if (VersionUtils.hasNougatMR()) {
                    DynamicShortcutManager(
                        requireContext(),
                        ShortcutsDefaultList(requireContext()).defaultShortcuts
                    ).updateDynamicShortcuts()
                }
                restartActivity()
                true
            }
        }

        // Where the palette comes from. Below Android 12 it is fixed, so neither choice is shown.
        val wallpaperColors: ATESwitchPreference? = findPreference(MATERIAL_YOU)
        wallpaperColors?.isVisible = YagiTheme.hasAdaptivePalette
        wallpaperColors?.setOnPreferenceChangeListener { _, _ ->
            restartActivity()
            true
        }

        val accentColorPref: ATEColorPreference? = findPreference(ACCENT_COLOR)
        val accentColor = ThemeStore.pickedAccentColor(requireContext())
        accentColorPref?.isVisible = YagiTheme.hasAdaptivePalette
        accentColorPref?.setColor(accentColor, ColorUtil.darkenColor(accentColor))
        accentColorPref?.setOnPreferenceClickListener {
            materialDialog().show {
                colorChooser(
                    initialSelection = accentColor,
                    showAlphaSelector = false,
                    colors = ACCENT_COLORS,
                    subColors = ACCENT_COLORS_SUB, allowCustomArgb = true
                ) { _, color ->
                    ThemeStore.editTheme(requireContext()).accentColor(color).commit()
                    restartActivity()
                }
            }
            return@setOnPreferenceClickListener true
        }

        val blackTheme: ATESwitchPreference? = findPreference(BLACK_THEME)
        blackTheme?.setOnPreferenceChangeListener { _, _ ->
            ThemeStore.markChanged(requireContext())
            restartActivity()
            true
        }
    }

    companion object {
        private const val PREF_SWIPE_FEED = "prefSwipeFeed"
        private const val PREF_SWIPE_QUEUE = "prefSwipeQueue"
        private const val PREF_SWIPE_PLAYLISTS = "pref_swipe_playlists"
        private const val PREF_SWIPE_EPISODES = "pref_swipe_episodes"
        private const val PREF_SWIPE_FAVORITE = "pref_swipe_favorite"
    }
}
