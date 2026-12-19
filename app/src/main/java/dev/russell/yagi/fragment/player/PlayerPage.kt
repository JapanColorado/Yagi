package dev.russell.yagi.fragment.player

import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import dev.russell.yagi.R
import dev.russell.yagi.fragment.ChaptersFragment
import dev.russell.yagi.fragment.EpisodeBookmarksFragment
import dev.russell.yagi.fragment.FeedItemDescriptionFragment
import dev.russell.yagi.fragment.TranscriptFragment

/**
 * The pages of the player sheet, in tab order. Every page shows whatever is playing and finds it
 * by itself through its own PlaybackController, so none of them takes arguments.
 */
internal enum class PlayerPage(@StringRes val title: Int, val create: () -> Fragment) {
    PLAYING(R.string.player_tab_playing, { NowPlayingPageFragment() }),
    CHAPTERS(R.string.chapters_label, { ChaptersFragment() }),
    TRANSCRIPT(R.string.transcript_label, { TranscriptFragment() }),
    NOTES(R.string.player_tab_notes, { FeedItemDescriptionFragment() }),
    BOOKMARKS(R.string.bookmarks_label, { EpisodeBookmarksFragment() }),
    UP_NEXT(R.string.player_tab_up_next, { QueuePageFragment() }),
}

internal class PlayerPagerAdapter(host: Fragment, private val pages: List<PlayerPage>) :
    FragmentStateAdapter(host) {

    override fun getItemCount(): Int = pages.size

    override fun createFragment(position: Int): Fragment = pages[position].create()

    override fun getItemId(position: Int): Long = pages[position].ordinal.toLong()

    override fun containsItem(itemId: Long): Boolean = pages.any { it.ordinal.toLong() == itemId }
}
