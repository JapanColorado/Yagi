package dev.russell.yagi.fragment.player

import android.content.Context
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import dev.russell.yagi.common.extensions.surfaceColor
import dev.russell.yagi.theme.ThemeStore
import dev.russell.yagi.theme.util.ColorUtil
import dev.russell.yagi.theme.util.MaterialValueHelper

/**
 * The player's colours. All of them come from the app theme: the surface colour and the accent
 * the user picked in Settings > Appearance (or the wallpaper colours with Material You). Nothing
 * is taken from the cover art.
 */
internal object PlayerColors {

    @ColorInt
    fun accent(context: Context): Int = ThemeStore.accentColor(context)

    /** Text and icons drawn on top of [accent]. */
    @ColorInt
    fun onAccent(context: Context): Int =
        MaterialValueHelper.getPrimaryTextColor(context, ColorUtil.isColorLight(accent(context)))

    /** A panel raised a little above the surface: the control dock and the mini player. */
    @ColorInt
    fun panel(context: Context): Int = tinted(context, PANEL_TINT)

    /** A filled control on the surface: the selected tab and the Playing page's tiles. */
    @ColorInt
    fun container(context: Context): Int = tinted(context, CONTAINER_TINT)

    @ColorInt
    private fun tinted(context: Context, amount: Float): Int =
        ColorUtils.blendARGB(context.surfaceColor(), accent(context), amount)

    private const val PANEL_TINT = 0.08f
    private const val CONTAINER_TINT = 0.16f
}
