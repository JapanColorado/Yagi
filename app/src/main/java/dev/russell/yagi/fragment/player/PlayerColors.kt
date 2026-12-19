package dev.russell.yagi.fragment.player

import android.content.Context
import androidx.annotation.ColorInt
import dev.russell.yagi.common.extensions.resolveColor
import com.google.android.material.R as MaterialR

/**
 * The player's colours, which are the app's: Material 3 colour roles read from the theme (see
 * "Design system" in CLAUDE.md). Layouts use the same roles as attributes; this is for the places
 * that colour a view in code. Nothing is taken from the cover art.
 */
internal object PlayerColors {

    /** The one filled primary action of a screen: the play circle. */
    @ColorInt
    fun accent(context: Context): Int = context.resolveColor(androidx.appcompat.R.attr.colorPrimary)

    /** Text and icons drawn on top of [accent]. */
    @ColorInt
    fun onAccent(context: Context): Int = context.resolveColor(MaterialR.attr.colorOnPrimary)

    /** A panel raised a little above the surface: the control dock, the mini player, the bars. */
    @ColorInt
    fun panel(context: Context): Int = context.resolveColor(MaterialR.attr.colorSurfaceContainer)

    /** A filled control on the surface: the selected tab and the Playing page's tiles. */
    @ColorInt
    fun container(context: Context): Int = context.resolveColor(MaterialR.attr.colorSurfaceContainerHighest)
}
