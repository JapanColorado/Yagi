package dev.russell.yagi.activity.main

import android.content.Context
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import com.google.android.material.navigation.NavigationBarView
import dev.russell.yagi.R
import dev.russell.yagi.fragment.BookmarksFragment
import dev.russell.yagi.fragment.DownloadPagerFragment
import dev.russell.yagi.fragment.EpisodesFragment
import dev.russell.yagi.fragment.FavoriteEpisodesFragment
import dev.russell.yagi.fragment.PlaybackHistoryFragment
import dev.russell.yagi.fragment.PlaylistsFragment
import dev.russell.yagi.fragment.QueueFragment
import dev.russell.yagi.fragment.SubFeedsFragment

/**
 * MainActivity's navigation: the bar along the bottom (a rail at the side in the landscape
 * layout) with the five top-level pages, Library, Episodes, Queue, Playlists and Downloads. Favorites,
 * History and Bookmarks are sections of Episodes ([dev.russell.yagi.view.EpisodeSections]), so
 * the bar shows Episodes for them. It also gives every fragment's toolbar its navigation icon:
 * none on a top-level page, the back arrow on a page opened from one.
 *
 * It performs no fragment transactions: a tap is reported through [onPageSelected] with the
 * page's fragment tag.
 */
internal class MainNavBar(
    private val activity: AppCompatActivity,
    private val onPageSelected: (tag: String) -> Unit
) {
    /** The bar or the rail. */
    val view: NavigationBarView = activity.findViewById(R.id.main_nav)

    /** True for the bottom bar, which the player sheet slides over; false for the rail. */
    val isBottomBar: Boolean = view.layoutParams.width == android.view.ViewGroup.LayoutParams.MATCH_PARENT

    private var syncing = false

    init {
        view.setOnItemSelectedListener { item ->
            if (!syncing) {
                TAG_OF_ITEM[item.itemId]?.let(onPageSelected)
            }
            true
        }
        view.setOnItemReselectedListener { item ->
            // a second tap goes back to the top of the page's own stack
            TAG_OF_ITEM[item.itemId]?.let(onPageSelected)
        }
    }

    /** Show [tag]'s page as the current one, without reporting a tap. */
    fun select(tag: String?) {
        val item = itemOf(tag) ?: return
        if (view.selectedItemId != item) {
            syncing = true
            view.selectedItemId = item
            syncing = false
        }
    }

    /** Every fragment has its own toolbar; this gives it the right navigation icon. */
    fun setupToolbar(toolbar: Toolbar, displayUpArrow: Boolean) {
        if (displayUpArrow) {
            toolbar.setNavigationIcon(R.drawable.ic_keyboard_backspace_black)
            toolbar.setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
            toolbar.setNavigationOnClickListener { _: View? -> activity.supportFragmentManager.popBackStack() }
        } else {
            toolbar.navigationIcon = null
        }
    }

    companion object {
        private val TAG_OF_ITEM = mapOf(
            R.id.nav_library to SubFeedsFragment.TAG,
            R.id.nav_episodes to EpisodesFragment.TAG,
            R.id.nav_queue to QueueFragment.TAG,
            R.id.nav_playlists to PlaylistsFragment.TAG,
            R.id.nav_downloads to DownloadPagerFragment.TAG
        )

        /** Every tag [MainFragmentNavigator.loadFragment] opens as a top-level page. */
        @JvmField
        val PAGE_TAGS = arrayOf(
            SubFeedsFragment.TAG,
            EpisodesFragment.TAG,
            FavoriteEpisodesFragment.TAG,
            PlaybackHistoryFragment.TAG,
            BookmarksFragment.TAG,
            QueueFragment.TAG,
            PlaylistsFragment.TAG,
            DownloadPagerFragment.TAG
        )

        private const val PREF_NAME = "pref_navigation_drawer"
        private const val PREF_LAST_FRAGMENT_TAG = "pref_last_fragment_tag"

        private fun itemOf(tag: String?): Int? = when (tag) {
            SubFeedsFragment.TAG -> R.id.nav_library
            EpisodesFragment.TAG, FavoriteEpisodesFragment.TAG, PlaybackHistoryFragment.TAG,
            BookmarksFragment.TAG -> R.id.nav_episodes
            QueueFragment.TAG -> R.id.nav_queue
            PlaylistsFragment.TAG -> R.id.nav_playlists
            DownloadPagerFragment.TAG -> R.id.nav_downloads
            else -> null
        }

        /** Remembers the page that is open, for "Show the last page opened". */
        @JvmStatic
        fun saveLastPage(context: Context, tag: String?) {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                .putString(PREF_LAST_FRAGMENT_TAG, tag)
                .apply()
        }

        @JvmStatic
        fun getLastPage(context: Context): String? =
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getString(PREF_LAST_FRAGMENT_TAG, SubFeedsFragment.TAG)
    }
}
