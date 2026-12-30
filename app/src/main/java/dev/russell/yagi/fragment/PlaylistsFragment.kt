package dev.russell.yagi.fragment

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.adapter.PlaylistsAdapter
import dev.russell.yagi.common.util.DoubleClickBackToContentTopListener
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.databinding.PlaylistsFragmentBinding
import dev.russell.yagi.dialog.PlaylistDialogs
import dev.russell.yagi.event.PlaylistsChangedEvent
import dev.russell.yagi.event.UnreadItemsUpdateEvent
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.util.ListLength
import dev.russell.yagi.util.PlaylistPlayback
import dev.russell.yagi.view.EmptyViewHandler
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * The Playlists page: every playlist the user made, each with a button that plays it from where
 * it was. A tap opens the playlist ([PlaylistFragment]); the top bar makes a new one. A top-level
 * page. The queue is no playlist and has its own page ([QueueFragment]).
 */
class PlaylistsFragment : Fragment(), Toolbar.OnMenuItemClickListener, PlaylistsAdapter.Listener,
    DoubleClickBackToContentTopListener.IBackToContentTopView {

    private var binding: PlaylistsFragmentBinding? = null
    private val adapter = PlaylistsAdapter(this)
    private lateinit var emptyView: EmptyViewHandler
    private var displayUpArrow = false
    private var loadDisposable: Disposable? = null
    private var playDisposable: Disposable? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val binding = PlaylistsFragmentBinding.inflate(inflater, container, false)
        this.binding = binding
        val toolbar = binding.appBarLayout.toolbar
        toolbar.setTitle(R.string.playlists_label)
        toolbar.inflateMenu(R.menu.playlists_menu)
        toolbar.setOnMenuItemClickListener(this)
        displayUpArrow = savedInstanceState?.getBoolean(KEY_UP_ARROW)
            ?: (parentFragmentManager.backStackEntryCount != 0)
        (requireActivity() as MainActivity).setupToolbarToggle(toolbar, displayUpArrow)
        toolbar.setOnClickListener(DoubleClickBackToContentTopListener(this))

        binding.playlistList.layoutManager = LinearLayoutManager(requireContext())
        binding.playlistList.adapter = adapter

        emptyView = EmptyViewHandler(context)
        emptyView.setIcon(R.drawable.ic_playlist)
        emptyView.setTitle(R.string.playlists_empty_title)
        emptyView.setMessage(R.string.playlists_empty_message)
        emptyView.addAction(R.string.playlist_new, R.drawable.ic_add) { newPlaylist() }
        emptyView.attachToRecyclerView(binding.playlistList)
        emptyView.hide()
        return binding.root
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // what the page was created as: the live back stack may hold a child page by now
        outState.putBoolean(KEY_UP_ARROW, displayUpArrow)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        EventBus.getDefault().register(this)
        load()
    }

    override fun onStop() {
        super.onStop()
        EventBus.getDefault().unregister(this)
        loadDisposable?.dispose()
        playDisposable?.dispose()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding?.playlistList?.adapter = null
        binding = null
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPlaylistsChanged(@Suppress("UNUSED_PARAMETER") event: PlaylistsChangedEvent) {
        load()
    }

    /** Positions and played marks: they change the time left. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onUnreadItemsChanged(@Suppress("UNUSED_PARAMETER") event: UnreadItemsUpdateEvent) {
        load()
    }

    private fun load() {
        val context = requireContext().applicationContext
        loadDisposable?.dispose()
        loadDisposable = Single.fromCallable {
            DBReader.getPlaylists().map { playlist ->
                val items = PlaybackOrder.itemsInPlayOrder(playlist.id)
                PlaylistsAdapter.Row(playlist, PlaybackOrder.startOf(playlist.id), ListLength.describe(context, items))
            }
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ rows ->
                adapter.show(rows)
                emptyView.updateVisibility()
            }) { error -> Log.e(TAG, "could not load the playlists", error) }
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (item.itemId == R.id.new_playlist) {
            newPlaylist()
            return true
        }
        return false
    }

    private fun newPlaylist() {
        PlaylistDialogs.withPlaylists(requireActivity()) { playlists ->
            // the reply can come after the page is gone
            val activity = activity
            if (activity != null) {
                // the new playlist shows up in the list, which hears that it was made
                PlaylistDialogs.create(activity, playlists) { }
            }
        }
    }

    override fun onPlaylistClicked(playlist: Playlist) {
        val activity = requireActivity() as MainActivity
        activity.loadChildFragment(
            PlaylistFragment.newInstance(playlist.id, PlaylistDialogs.displayName(activity, playlist))
        )
    }

    override fun onPlayClicked(playlist: Playlist) {
        playDisposable?.dispose()
        playDisposable = PlaylistPlayback.playList(requireActivity(), playlist.id)
    }

    override fun backToContentTop() {
        binding?.playlistList?.smoothScrollToPosition(0)
    }

    companion object {
        const val TAG = "PlaylistsFragment"
        private const val KEY_UP_ARROW = "up_arrow"
    }
}
