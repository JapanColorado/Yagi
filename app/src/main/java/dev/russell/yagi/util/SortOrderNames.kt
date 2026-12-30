package dev.russell.yagi.util

import android.content.Context
import androidx.annotation.StringRes
import dev.russell.yagi.R
import dev.russell.yagi.model.feed.SortOrder

/** What a podcast page's sort is called where it is shown: "Newest first", "Title A–Z". */
object SortOrderNames {

    /** [sortOrder] null: the page's own order, which is newest first. */
    fun of(context: Context, sortOrder: SortOrder?): String = context.getString(nameOf(sortOrder))

    @StringRes
    private fun nameOf(sortOrder: SortOrder?): Int = when (sortOrder) {
        SortOrder.DATE_OLD_NEW -> R.string.sort_oldest_first
        SortOrder.EPISODE_TITLE_A_Z -> R.string.sort_title_a_z
        SortOrder.EPISODE_TITLE_Z_A -> R.string.sort_title_z_a
        SortOrder.DURATION_SHORT_LONG -> R.string.sort_shortest_first
        SortOrder.DURATION_LONG_SHORT -> R.string.sort_longest_first
        SortOrder.TRACK_ORDER -> R.string.sort_track_order
        SortOrder.TRACK_ORDER_REVERSED -> R.string.sort_track_order_reversed
        SortOrder.RANDOM, SortOrder.RANDOM_FAKE -> R.string.random
        else -> R.string.sort_newest_first
    }
}
