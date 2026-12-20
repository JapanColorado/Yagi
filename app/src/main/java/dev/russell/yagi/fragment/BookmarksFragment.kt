package dev.russell.yagi.fragment

import dev.russell.yagi.R
import dev.russell.yagi.view.EpisodeSections
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.adapter.BookmarkAdapter
import dev.russell.yagi.common.util.DoubleClickBackToContentTopListener
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.BookmarksFragmentBinding
import dev.russell.yagi.event.BookmarksChangedEvent
import dev.russell.yagi.event.FeedListUpdateEvent
import dev.russell.yagi.model.feed.Bookmark
import dev.russell.yagi.util.BookmarkActions
import dev.russell.yagi.util.PlayAtPosition
import dev.russell.yagi.view.EmptyViewHandler
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * Every bookmark, most recently made first, with its episode's cover and title. Tapping one plays
 * its episode from the bookmarked position; the overflow menu edits the note, shares or deletes
 * it (with undo). A navigation drawer page.
 */
class BookmarksFragment : Fragment(), BookmarkAdapter.Listener,
    DoubleClickBackToContentTopListener.IBackToContentTopView {

    private var _binding: BookmarksFragmentBinding? = null
    private val adapter = BookmarkAdapter(true, this)
    private lateinit var emptyView: EmptyViewHandler
    private var controller: PlaybackController? = null
    private var displayUpArrow = false
    private var loadDisposable: Disposable? = null
    private val playDisposables = CompositeDisposable()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val binding = BookmarksFragmentBinding.inflate(inflater, container, false)
        _binding = binding
        val toolbar = binding.appBarLayout.toolbar
        toolbar.setTitle(R.string.bookmarks_label)
        displayUpArrow = parentFragmentManager.backStackEntryCount != 0
        if (savedInstanceState != null) {
            displayUpArrow = savedInstanceState.getBoolean(KEY_UP_ARROW)
        }
        (requireActivity() as MainActivity).setupToolbarToggle(toolbar, displayUpArrow)
        EpisodeSections.bind(binding.root, toolbar, this, !displayUpArrow)
        toolbar.setOnClickListener(DoubleClickBackToContentTopListener(this))

        binding.bookmarkList.layoutManager = LinearLayoutManager(requireContext())
        binding.bookmarkList.adapter = adapter

        emptyView = EmptyViewHandler(context)
        emptyView.setIcon(R.drawable.ic_bookmark)
        emptyView.setTitle(R.string.no_bookmarks_head_label)
        emptyView.setMessage(R.string.no_bookmarks_label)
        emptyView.attachToRecyclerView(binding.bookmarkList)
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
        val controller = object : PlaybackController(requireActivity()) {
            override fun loadMediaInfo() {}
        }
        this.controller = controller
        controller.init()
        EventBus.getDefault().register(this)
        loadBookmarks()
    }

    override fun onStop() {
        super.onStop()
        EventBus.getDefault().unregister(this)
        loadDisposable?.dispose()
        controller?.release()
        controller = null
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onDestroy() {
        super.onDestroy()
        playDisposables.dispose()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onBookmarksChanged(event: BookmarksChangedEvent) {
        loadBookmarks()
    }

    /** A feed was removed (and its bookmarks with it) or renamed. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onFeedListChanged(event: FeedListUpdateEvent) {
        loadBookmarks()
    }

    private fun loadBookmarks() {
        loadDisposable?.dispose()
        loadDisposable = Single.fromCallable { DBReader.getAllBookmarksWithItems() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { bookmarks: List<Bookmark> ->
                    adapter.setBookmarks(bookmarks)
                    emptyView.updateVisibility()
                },
                { error: Throwable -> Log.e(TAG, "could not load the bookmarks", error) }
            )
    }

    /** Plays the bookmark's episode from the bookmarked position (see [PlayAtPosition]). */
    override fun onBookmarkClicked(bookmark: Bookmark) {
        val item = bookmark.item ?: return
        PlayAtPosition.play({ activity }, controller, item, bookmark.positionMs)
            ?.let { playDisposables.add(it) }
    }

    override fun onBookmarkMenu(bookmark: Bookmark, anchor: View) {
        BookmarkActions.showMenu(anchor, bookmark, bookmark.item) { text ->
            (activity as? MainActivity)?.showSnackbarAbovePlayer(text, Snackbar.LENGTH_LONG)
        }
    }

    override fun backToContentTop() {
        val list = _binding?.bookmarkList ?: return
        list.scrollToPosition(5)
        list.post { list.smoothScrollToPosition(0) }
    }

    companion object {
        const val TAG = "BookmarksFragment"
        private const val KEY_UP_ARROW = "up_arrow"
    }
}
