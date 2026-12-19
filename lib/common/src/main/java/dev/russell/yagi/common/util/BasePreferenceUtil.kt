package dev.russell.yagi.common.util

import dev.russell.yagi.common.extensions.getStringOrDefault
import dev.russell.yagi.common.model.CategoryInfo
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import dev.russell.yagi.theme.constants.ThemeConstants.APP_OPEN_COUNT
import dev.russell.yagi.theme.constants.ThemeConstants.BLACK_THEME
import dev.russell.yagi.theme.constants.ThemeConstants.FIRST_INSTALL_AND_LAUNCH
import dev.russell.yagi.theme.constants.ThemeConstants.GENERAL_THEME
import dev.russell.yagi.theme.constants.ThemeConstants.INTERSTITIAL_AD_TIME
import dev.russell.yagi.theme.constants.ThemeConstants.KEEP_SCREEN_ON
import dev.russell.yagi.theme.constants.ThemeConstants.LIBRARY_CATEGORIES
import dev.russell.yagi.theme.constants.ThemeConstants.MATERIAL_YOU
import dev.russell.yagi.theme.constants.ThemeConstants.TAB_TEXT_MODE
import dev.russell.yagi.theme.constants.ThemeConstants.THEME_AUTO_VALUE
import dev.russell.yagi.theme.constants.ThemeConstants.THEME_DARK_VALUE
import dev.russell.yagi.theme.constants.ThemeConstants.THEME_LIGHT_VALUE
import dev.russell.yagi.theme.constants.ThemeConstants.TOGGLE_FULL_SCREEN
import dev.russell.yagi.theme.constants.ThemeConstants.WEBDEV_SERVER_PASS
import dev.russell.yagi.theme.constants.ThemeConstants.WEBDEV_SERVER_URL
import dev.russell.yagi.theme.constants.ThemeConstants.WEBDEV_SERVER_USER
import dev.russell.yagi.common.theme.ThemeMode
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.google.gson.reflect.TypeToken


object BasePreferenceUtil {
    var sharedPreferences: SharedPreferences? = null

    /**
     * The shared preferences, which [instance] installs from the Application's onCreate before any
     * other code in the app can read a preference.
     */
    private val prefs: SharedPreferences
        get() = checkNotNull(sharedPreferences) {
            "BasePreferenceUtil.instance(context) has not been called yet"
        }

    @JvmStatic
    fun instance(context: Context): SharedPreferences {
        if (sharedPreferences == null) {
            sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        }
        return prefs
    }

    private val isBlackMode
        get() = prefs.getBoolean(
            BLACK_THEME, false
        )

    @JvmStatic
    val isScreenOnEnabled
        get() = prefs.getBoolean(KEEP_SCREEN_ON, false)

    @JvmStatic
    val isFullScreenMode
        get() = prefs.getBoolean(
            TOGGLE_FULL_SCREEN, false
        )

    /**
     * Always true: every colour comes from the Material 3 theme (see YagiTheme), so nothing tints
     * a view by hand any more. The tint helpers that ask this do nothing.
     */
    @JvmStatic
    val materialYou
        get() = true

    /**
     * "Use wallpaper colours" (Android 12 and later): off means the palette grows from the accent
     * the user picked instead.
     */
    @JvmStatic
    val useWallpaperColors
        get() = prefs.getBoolean(MATERIAL_YOU, true)

    @JvmStatic
    var appOpenCount
        get() = prefs.getInt(
            APP_OPEN_COUNT,
            0
        )
        set(value) = prefs.edit {
            putInt(APP_OPEN_COUNT, value)
        }

    @JvmStatic
    fun getGeneralThemeValue(isSystemDark: Boolean): ThemeMode {
        val themeMode: String =
            prefs.getStringOrDefault(GENERAL_THEME, THEME_AUTO_VALUE)
        return if (isBlackMode && isSystemDark && themeMode != THEME_LIGHT_VALUE) {
            ThemeMode.BLACK
        } else {
            if (isBlackMode && themeMode == THEME_DARK_VALUE) {
                ThemeMode.BLACK
            } else {
                when (themeMode) {
                    THEME_LIGHT_VALUE -> ThemeMode.LIGHT
                    THEME_DARK_VALUE -> ThemeMode.DARK
                    THEME_AUTO_VALUE -> if (isSystemDark) ThemeMode.DARK else ThemeMode.LIGHT
                    else -> ThemeMode.AUTO
                }
            }
        }
    }

    @JvmStatic
    fun getGeneralThemeValueOriginal(): String {
        return  prefs.getStringOrDefault(GENERAL_THEME, THEME_AUTO_VALUE)
    }

    @JvmStatic
    var interstitialAdTimeValid: Boolean = false
        get() {
            // Valid once more than 20 minutes have passed, i.e. the interstitial shows at most once per 20 minutes
            return System.currentTimeMillis() - prefs.getLong(
                INTERSTITIAL_AD_TIME,
                0
            ) > 20 * 60 * 1000
        }

    fun setInterstitialAdTime(time: Long) {
        prefs.edit()
            .putLong(INTERSTITIAL_AD_TIME, time)
            .commit()
    }

    @JvmStatic
    var firstInstallAndLaunch: Boolean
        get() {
            return prefs.getBoolean(FIRST_INSTALL_AND_LAUNCH, true)
        }
        set(value) {
            prefs.edit()
                .putBoolean(FIRST_INSTALL_AND_LAUNCH, value)
                .commit()
        }

    @JvmStatic
    var webDevUrl: String?
        get() {
            return prefs.getString(WEBDEV_SERVER_URL, "")
        }
        set(value) {
            prefs.edit()
                .putString(WEBDEV_SERVER_URL, value)
                .commit()
        }

    @JvmStatic
    var webDevUser: String?
        get() {
            return prefs.getString(WEBDEV_SERVER_USER, "")
        }
        set(value) {
            prefs.edit()
                .putString(WEBDEV_SERVER_USER, value)
                .commit()
        }

    @JvmStatic
    var webDevPass: String?
        get() {
            return prefs.getString(WEBDEV_SERVER_PASS, "")
        }
        set(value) {
            prefs.edit()
                .putString(WEBDEV_SERVER_PASS, value)
                .commit()
        }

    @JvmStatic
    fun setStringValue(key: String, value: String) {
        prefs.edit()
            .putString(key, value)
            .commit()
    }

    @JvmStatic
    val tabTitleMode: Int
        get() {
            return when (prefs.getStringOrDefault(
                TAB_TEXT_MODE, "0"
            ).toInt()) {
                0 -> BottomNavigationView.LABEL_VISIBILITY_AUTO
                1 -> BottomNavigationView.LABEL_VISIBILITY_LABELED
                2 -> BottomNavigationView.LABEL_VISIBILITY_SELECTED
                3 -> BottomNavigationView.LABEL_VISIBILITY_UNLABELED
                else -> BottomNavigationView.LABEL_VISIBILITY_LABELED
            }
        }

}
