package dev.russell.yagi.common.theme

import android.app.Activity
import androidx.annotation.StyleRes
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import dev.russell.yagi.common.R
import dev.russell.yagi.common.extensions.generalThemeValue
import dev.russell.yagi.common.util.BasePreferenceUtil
import dev.russell.yagi.theme.ThemeStore

/**
 * Gives an activity the app's look. There is one theme; what the user chooses in Settings >
 * Appearance only decides its inputs: light or dark, whether dark is black, and where the palette
 * comes from (the wallpaper, or the accent they picked). Every screen then reads Material 3 colour
 * roles from the theme and nothing else.
 */
object YagiTheme {

    /** True where the palette can follow the wallpaper or a picked accent (Android 12 and later). */
    @JvmStatic
    val hasAdaptivePalette: Boolean
        get() = DynamicColors.isDynamicColorAvailable()

    /**
     * Call before `super.onCreate`. [theme] is the app theme to set; leave it out for an activity
     * that keeps the theme of its manifest entry (the dialog activities), which then only gets
     * the palette.
     */
    @JvmStatic
    @JvmOverloads
    fun apply(activity: Activity, @StyleRes theme: Int = 0) {
        AppCompatDelegate.setDefaultNightMode(ThemeManager.getNightMode(activity.application))
        if (theme != 0) {
            activity.setTheme(theme)
        }
        if (hasAdaptivePalette) {
            if (!BasePreferenceUtil.useWallpaperColors) {
                DynamicColors.applyToActivityIfAvailable(
                    activity,
                    DynamicColorsOptions.Builder()
                        .setContentBasedSource(ThemeStore.pickedAccentColor(activity))
                        .build()
                )
            } else if (theme == 0) {
                // The app theme already follows the wallpaper; a manifest theme does not.
                DynamicColors.applyToActivityIfAvailable(activity)
            }
        }
        if (activity.generalThemeValue == ThemeMode.BLACK) {
            activity.theme.applyStyle(R.style.ThemeOverlay_Yagi_Black, true)
        }
    }
}
