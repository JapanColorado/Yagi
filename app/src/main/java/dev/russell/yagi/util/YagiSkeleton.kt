package dev.russell.yagi.util

import android.view.View
import com.faltenreich.skeletonlayout.Skeleton
import com.google.android.material.color.MaterialColors
import dev.russell.yagi.R

/**
 * Colours a loading skeleton from the theme: blocks in the filled-control colour with the 8dp
 * corners of a row's cover, the shimmer in the panel colour. The library's own default is a
 * fixed light grey.
 */
object YagiSkeleton {
    @JvmStatic
    fun style(skeleton: Skeleton, view: View): Skeleton {
        skeleton.maskColor = MaterialColors.getColor(
            view, com.google.android.material.R.attr.colorSurfaceContainerHighest
        )
        skeleton.shimmerColor = MaterialColors.getColor(
            view, com.google.android.material.R.attr.colorSurfaceContainer
        )
        skeleton.maskCornerRadius = view.resources.getDimension(R.dimen.yagi_corner_cover_small)
        return skeleton
    }
}
