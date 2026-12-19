package dev.russell.yagi.adapter

import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.faltenreich.skeletonlayout.Skeleton
import com.faltenreich.skeletonlayout.applySkeleton
import com.google.android.material.color.MaterialColors
import dev.russell.yagi.R
import dev.russell.yagi.util.SkeletonRecyclerDelay
import com.google.android.material.R as MaterialR

/*
 * The spacing of the cover grids (the Library's podcasts, the Audiobooks page) and of the
 * Library's audiobook row: covers keep the 16dp screen margin and 12dp between each other, and
 * are never edge to edge. Items that span the whole grid (the Library's shelf) get no offsets.
 */

private const val GAP_DP = 12f

private fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

/**
 * Spacing for a vertical [GridLayoutManager]: [edge] at the left and right of the grid, [gap]
 * between columns and below every row. Every column ends up the same width. The first row gets
 * [top] above it unless a full-width item (the Library's shelf, which brings its own heading)
 * comes first.
 */
class CoverGridSpacing(context: Context) : RecyclerView.ItemDecoration() {
    private val edge = context.resources.getDimensionPixelSize(R.dimen.yagi_screen_margin)
    private val gap = context.dp(GAP_DP)
    private val top = context.dp(8f)

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val layoutManager = parent.layoutManager as? GridLayoutManager ?: return
        val params = view.layoutParams as? GridLayoutManager.LayoutParams ?: return
        val spanCount = layoutManager.spanCount
        if (params.spanSize >= spanCount) {
            outRect.set(0, 0, 0, 0)
            return
        }
        // every item takes the same share of the horizontal space: two edges and the gaps
        val share = (2 * edge + (spanCount - 1) * gap) / spanCount
        val column = params.spanIndex
        val start = edge + column * (gap - share)
        val end = share - start
        if (parent.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            outRect.left = end
            outRect.right = start
        } else {
            outRect.left = start
            outRect.right = end
        }
        outRect.bottom = gap
        val position = parent.getChildAdapterPosition(view)
        val firstIsFullWidth = layoutManager.spanSizeLookup.getSpanSize(0) >= spanCount
        outRect.top = if (position in 0 until spanCount && !firstIsFullWidth) top else 0
    }
}

/** Spacing for a horizontal row of covers: [gap] between items (the row pads its own ends). */
class CoverRowSpacing(context: Context) : RecyclerView.ItemDecoration() {
    private val gap = context.dp(GAP_DP)

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val position = parent.getChildAdapterPosition(view)
        val count = parent.adapter?.itemCount ?: 0
        if (position == RecyclerView.NO_POSITION || position >= count - 1) {
            outRect.set(0, 0, 0, 0)
            return
        }
        if (parent.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            outRect.set(gap, 0, 0, 0)
        } else {
            outRect.set(0, 0, gap, 0)
        }
    }
}

/**
 * The loading state of a cover grid: [itemCount] blocks of `item_grid_recyclerview_skeleton` in
 * [recyclerView], rounded 12dp like the covers, in the cover placeholder tone with the shimmer in
 * the panel tone. Returns the delay helper that shows and hides it.
 */
fun coverGridSkeleton(recyclerView: RecyclerView, itemCount: Int): SkeletonRecyclerDelay {
    val skeleton = recyclerView.applySkeleton(R.layout.item_grid_recyclerview_skeleton, itemCount)
    val delay = SkeletonRecyclerDelay(skeleton, recyclerView)
    // styled after creating the delay helper, which may style every skeleton for list rows
    styleCoverSkeleton(skeleton, recyclerView.context)
    return delay
}

private fun styleCoverSkeleton(skeleton: Skeleton, context: Context) {
    skeleton.maskColor =
        MaterialColors.getColor(context, MaterialR.attr.colorSurfaceContainerHighest, skeleton.maskColor)
    skeleton.shimmerColor =
        MaterialColors.getColor(context, MaterialR.attr.colorSurfaceContainer, skeleton.shimmerColor)
    skeleton.maskCornerRadius = context.resources.getDimension(R.dimen.yagi_corner_cover)
}
