package dev.russell.yagi.activity.main

import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.fragment.BookmarksFragment
import dev.russell.yagi.fragment.DownloadPagerFragment
import dev.russell.yagi.fragment.EpisodesFragment
import dev.russell.yagi.fragment.FavoriteEpisodesFragment
import dev.russell.yagi.fragment.FeedItemlistFragment
import dev.russell.yagi.fragment.PlaybackHistoryFragment
import dev.russell.yagi.fragment.PlaylistFragment
import dev.russell.yagi.fragment.PlaylistsFragment
import dev.russell.yagi.fragment.QueueFragment
import dev.russell.yagi.fragment.SubFeedsFragment
import dev.russell.yagi.fragment.TransitionEffect
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import org.apache.commons.lang3.Validate

/**
 * Owns MainActivity's fragment navigation: turning a page tag or a feed id into a fragment,
 * replacing the single "main" fragment (clearing the back stack on the way), and pushing child
 * fragments with their transition animations. [onPageShown] hears the tag of every top-level
 * page it opens, so the navigation bar can follow.
 */
internal class MainFragmentNavigator(
    private val activity: AppCompatActivity,
    private val onPageShown: (tag: String?) -> Unit
) {
    /**
     * Load a fragment by tag. This replaces, so the stack only ever holds one fragment.
     * @param tag
     * @param args
     */
    fun loadFragment(tag: String?, args: Bundle?) {
        // PlaylistFragment was the page of the queue and the playlists together: a pinned launcher
        // shortcut and the last page opened may still name it
        var tag = if (tag == PlaylistFragment.TAG) QueueFragment.TAG else tag
        var args = args
        Log.d(TAG, "loadFragment -> tag: $tag args: $args")
        val fragment: Fragment
        when (tag) {
            QueueFragment.TAG -> fragment = QueueFragment()
            PlaylistsFragment.TAG -> fragment = PlaylistsFragment()
            EpisodesFragment.TAG -> fragment = EpisodesFragment()
            DownloadPagerFragment.TAG -> fragment = DownloadPagerFragment()
            SubFeedsFragment.TAG -> fragment =
                SubFeedsFragment()
            FavoriteEpisodesFragment.TAG -> fragment = FavoriteEpisodesFragment()
            PlaybackHistoryFragment.TAG -> fragment = PlaybackHistoryFragment()
            BookmarksFragment.TAG -> fragment = BookmarksFragment()
            else -> {
                // default to the Library
                fragment = SubFeedsFragment()
                tag = SubFeedsFragment.TAG
                args = null
            }
        }
        if (args != null) {
            fragment.arguments = args
        }
        MainNavBar.saveLastPage(activity, tag)
        onPageShown(tag)
        loadFragmentInner(fragment)
    }

    /**
     * Load a subscription item fragment by feedId. This replaces, so the stack only ever holds one fragment.
     * @param feedId
     * @param args
     */
    fun loadFeedFragmentById(feedId: Long, args: Bundle?) {
        val fragment: Fragment = FeedItemlistFragment.newInstance(feedId)
        if (args != null) {
            fragment.arguments = args
        }
        MainNavBar.saveLastPage(activity, feedId.toString())
        onPageShown(SubFeedsFragment.TAG)
        loadFragmentInner(fragment)
    }

    private fun loadFragmentInner(fragment: Fragment) {
        val fragmentManager = activity.supportFragmentManager
        // clear back stack
        repeat(fragmentManager.backStackEntryCount) {
            fragmentManager.popBackStack()
        }
        val t = fragmentManager.beginTransaction()
        //without this animation, tapping a feed flickers
        t.setCustomAnimations(
            R.anim.retro_fragment_open_enter,
            R.anim.retro_fragment_open_exit,
            R.anim.retro_fragment_close_enter,
            R.anim.retro_fragment_close_exit
        ).replace(R.id.main_view, fragment, MainActivity.MAIN_FRAGMENT_TAG)
        fragmentManager.popBackStack()
        // TODO: we have to allow state loss here
        // since this function can get called from an AsyncTask which
        // could be finishing after our app has already committed state
        // and is about to get shutdown.  What we *should* do is
        // not commit anything in an AsyncTask, but that's a bigger
        // change than we want now.
        t.commitAllowingStateLoss()
    }

    /**
     * The only difference found so far is that this adds to the back stack, so it can be popped.
     * @param fragment
     * @param transition
     */
    fun loadChildFragment(fragment: Fragment, transition: TransitionEffect?) {
        Validate.notNull(fragment)
        val fragmentManager = activity.supportFragmentManager
        // A page replaced just before (first launch, deep links) may still be queued: run it, so
        // the page hidden below is the one actually shown rather than the one it replaces.
        if (!fragmentManager.isStateSaved) {
            fragmentManager.executePendingTransactions()
        }
        val transaction = fragmentManager.beginTransaction()
        when (transition) {
            TransitionEffect.FADE -> transaction.setCustomAnimations(
                R.anim.fade_in,
                R.anim.fade_out
            )
            TransitionEffect.SLIDE -> transaction.setCustomAnimations(
                R.anim.slide_right_in,
                R.anim.slide_left_out,
                R.anim.slide_left_in,
                R.anim.slide_right_out
            )
            TransitionEffect.FADE_AND_SCALE -> transaction.setCustomAnimations(
                R.anim.retro_fragment_open_enter,
                R.anim.retro_fragment_open_exit,
                R.anim.retro_fragment_close_enter,
                R.anim.retro_fragment_close_exit
            )
            else -> transaction.setCustomAnimations(
                R.anim.fade_in,
                R.anim.fade_out
            )
        }
        fragmentManager.findFragmentByTag(MainActivity.MAIN_FRAGMENT_TAG)
            ?.let { transaction.hide(it) }
        transaction
            .add(R.id.main_view, fragment, MainActivity.MAIN_FRAGMENT_TAG)
            .addToBackStack(null)
            .commit()
    }

    private companion object {
        private const val TAG = "MainActivity"
    }
}
