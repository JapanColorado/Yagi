package dev.russell.yagi.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.discovery.CombinedSearcher
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.view.EmptyViewHandler

/**
 * The Queue page: the episodes the user asked to hear next. They play before anything else, and
 * leave the queue once they have been played. A top-level page; the playlists have their own
 * ([PlaylistsFragment]).
 */
class QueueFragment : OrderedEpisodesFragment() {
    override val listId: Long = Playlist.QUEUE_ID
    override val listTag: String = TAG

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? {
        val root = super.onCreateView(inflater, container, savedInstanceState)
        setTitle(getString(R.string.queue_label))
        return root
    }

    override fun setUpEmptyView(emptyView: EmptyViewHandler) {
        emptyView.setIcon(R.drawable.ic_queue)
        emptyView.setTitle(R.string.queue_empty_title)
        emptyView.setMessage(R.string.queue_empty_message)
        // The queue is filled from episodes the user already has, so browsing them comes first;
        // searching covers the user who has no subscriptions yet.
        emptyView.addAction(R.string.browse_episodes_label, R.drawable.ic_episodes) {
            (requireActivity() as MainActivity).loadFragment(EpisodesFragment.TAG, null)
        }
        emptyView.addAction(R.string.search_podcasts_label, R.drawable.ic_search) {
            (requireActivity() as MainActivity).loadChildFragment(
                OnlineSearchFragment.newInstance(CombinedSearcher::class.java, "")
            )
        }
    }

    companion object {
        const val TAG = "QueueFragment"
    }
}
