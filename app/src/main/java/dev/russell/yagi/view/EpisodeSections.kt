package dev.russell.yagi.view

import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.fragment.BookmarksFragment
import dev.russell.yagi.fragment.EpisodesFragment
import dev.russell.yagi.fragment.FavoriteEpisodesFragment
import dev.russell.yagi.fragment.PlaybackHistoryFragment

/**
 * The pill row under the top bar of the Episodes page (layout/episode_sections.xml): All,
 * Favorites, History and Bookmarks. Each section is a top-level page of its own; a pill opens
 * the other one in its place, and the navigation bar shows Episodes for all four.
 */
object EpisodeSections {

    /**
     * Shows the row in [root] with [fragment]'s pill selected, and names the page "Episodes".
     * Does nothing when the list was opened from another page ([isTopLevel] false) or is not one
     * of the four sections: it then keeps its own title and back arrow.
     */
    @JvmStatic
    fun bind(root: View, toolbar: Toolbar, fragment: Fragment, isTopLevel: Boolean) {
        val row = root.findViewById<View>(R.id.episodeSections) ?: return
        val current = tagOf(fragment)
        if (!isTopLevel || current == null) {
            row.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE
        toolbar.setTitle(R.string.episodes_label)
        for ((id, tag) in SECTIONS) {
            val pill = row.findViewById<View>(id)
            pill.isSelected = tag == current
            pill.setOnClickListener {
                if (tag != current) {
                    (fragment.activity as? MainActivity)?.loadFragment(tag, null)
                }
            }
        }
    }

    private fun tagOf(fragment: Fragment): String? = when (fragment) {
        is EpisodesFragment -> EpisodesFragment.TAG
        is FavoriteEpisodesFragment -> FavoriteEpisodesFragment.TAG
        is PlaybackHistoryFragment -> PlaybackHistoryFragment.TAG
        is BookmarksFragment -> BookmarksFragment.TAG
        else -> null
    }

    private val SECTIONS = listOf(
        R.id.sectionAll to EpisodesFragment.TAG,
        R.id.sectionFavorites to FavoriteEpisodesFragment.TAG,
        R.id.sectionHistory to PlaybackHistoryFragment.TAG,
        R.id.sectionBookmarks to BookmarksFragment.TAG
    )
}
