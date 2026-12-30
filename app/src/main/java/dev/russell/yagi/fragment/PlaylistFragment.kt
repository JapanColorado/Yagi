package dev.russell.yagi.fragment

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.dialog.PlaylistDialogs
import dev.russell.yagi.event.PlaylistsChangedEvent
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.view.EmptyViewHandler
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * The page of one playlist, opened from the Playlists page: its episodes in the order they play,
 * and what can be done to the playlist itself. It closes when the playlist is deleted.
 */
class PlaylistFragment : OrderedEpisodesFragment() {
    private var playlists: List<Playlist> = emptyList()
    private var playlistsDisposable: Disposable? = null

    override val listId: Long
        get() = requireArguments().getLong(ARG_PLAYLIST_ID)
    override val listTag: String = TAG

    private val playlist: Playlist?
        get() = Playlist.withId(playlists, listId)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? {
        val root = super.onCreateView(inflater, container, savedInstanceState)
        setTitle(playlist?.let { nameOf(it) } ?: requireArguments().getString(ARG_NAME).orEmpty())
        return root
    }

    override fun onStart() {
        super.onStart()
        loadPlaylists()
    }

    override fun onStop() {
        super.onStop()
        playlistsDisposable?.dispose()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    override fun onPlaylistsChanged(event: PlaylistsChangedEvent) {
        super.onPlaylistsChanged(event)
        loadPlaylists()
    }

    private fun nameOf(playlist: Playlist): String = PlaylistDialogs.displayName(requireActivity(), playlist)

    private fun loadPlaylists() {
        playlistsDisposable?.dispose()
        playlistsDisposable = Single.fromCallable { DBReader.getPlaylists() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ loaded ->
                playlists = loaded
                val shown = playlist
                if (shown != null) {
                    setTitle(nameOf(shown))
                } else if (!parentFragmentManager.isStateSaved) {
                    // it was deleted
                    parentFragmentManager.popBackStack()
                }
            }) { error -> Log.e(TAG, "could not load the playlists", error) }
    }

    override fun setUpEmptyView(emptyView: EmptyViewHandler) {
        emptyView.setIcon(R.drawable.ic_playlist)
        emptyView.setTitle(R.string.playlist_empty_title)
        emptyView.setMessage(R.string.playlist_empty_message)
        emptyView.addAction(R.string.browse_episodes_label, R.drawable.ic_episodes) {
            (requireActivity() as MainActivity).loadFragment(EpisodesFragment.TAG, null)
        }
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.rename_playlist -> playlist?.let { shown ->
                PlaylistDialogs.askName(
                    requireActivity(), R.string.playlist_rename, nameOf(shown), playlists, shown.id
                ) { name -> DBWriter.renamePlaylist(shown.id, name) }
            }
            R.id.delete_playlist -> playlist?.let { confirmDelete(it) }
            else -> return super.onMenuItemClick(item)
        }
        return true
    }

    private fun confirmDelete(playlist: Playlist) {
        AccentMaterialDialog(requireContext(), R.style.MaterialAlertDialogTheme)
            .setTitle(R.string.playlist_delete)
            .setMessage(getString(R.string.playlist_delete_confirmation, nameOf(playlist)))
            .setPositiveButton(R.string.playlist_delete) { _, _ -> DBWriter.deletePlaylist(playlist.id) }
            .setNegativeButton(R.string.cancel_label, null)
            .show()
    }

    companion object {
        const val TAG = "PlaylistFragment"
        private const val ARG_PLAYLIST_ID = "playlist_id"
        private const val ARG_NAME = "name"

        /** [name] is shown until the playlist has been read. */
        fun newInstance(playlistId: Long, name: String): PlaylistFragment {
            val fragment = PlaylistFragment()
            fragment.arguments = Bundle().apply {
                putLong(ARG_PLAYLIST_ID, playlistId)
                putString(ARG_NAME, name)
            }
            return fragment
        }
    }
}
