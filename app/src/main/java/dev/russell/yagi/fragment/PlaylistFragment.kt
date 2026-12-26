package dev.russell.yagi.fragment

import dev.russell.yagi.common.util.DoubleClickBackToContentTopListener
import dev.russell.yagi.common.util.MenuIconUtil.showToolbarMenuIcon
import dev.russell.yagi.common.util.TopSnackbarUtil.showSnack
import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.common.views.ItemOffsetDecoration
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.adapter.MultiSelectAdapter
import dev.russell.yagi.adapter.MultiSelectAdapter.OnSelectModeListener
import dev.russell.yagi.adapter.PlaylistAdapter
import dev.russell.yagi.core.dialog.ConfirmationDialog
import dev.russell.yagi.core.event.DownloadEvent
import dev.russell.yagi.core.feed.util.PlaybackSpeedUtils
import dev.russell.yagi.core.pref.Prefs.isPlaylistKeepSorted
import dev.russell.yagi.core.pref.Prefs.isPlaylistLocked
import dev.russell.yagi.core.pref.Prefs.queueKeepSortedOrder
import dev.russell.yagi.core.pref.Prefs.timeRespectsSpeed
import dev.russell.yagi.core.service.download.DownloadService
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.FeedItemUtil
import dev.russell.yagi.core.util.download.AutoUpdateManager
import dev.russell.yagi.core.util.menuhandler.MenuItemUtils
import dev.russell.yagi.core.util.menuhandler.MenuItemUtils.UpdateRefreshMenuItemChecker
import dev.russell.yagi.core.view.TopAppBarLayout
import dev.russell.yagi.discovery.CombinedSearcher
import dev.russell.yagi.event.FeedItemEvent
import dev.russell.yagi.event.PlayerStatusEvent
import dev.russell.yagi.event.PlaylistsChangedEvent
import dev.russell.yagi.dialog.PlaylistDialogs
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.event.QueueEvent
import dev.russell.yagi.event.UnreadItemsUpdateEvent
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.fragment.actions.EpisodeMultiSelectActionHandler
import dev.russell.yagi.fragment.swipeactions.SwipeActions
import dev.russell.yagi.menuprocess.FeedItemMenuProcess
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.FeedItemFilter
import dev.russell.yagi.model.feed.SortOrder
import dev.russell.yagi.util.PlaylistPlayback
import dev.russell.yagi.util.SkeletonRecyclerDelay
import dev.russell.yagi.view.EmptyViewHandler
import dev.russell.yagi.view.StorePositionRecyclerView
import dev.russell.yagi.viewholder.EpisodeItemViewHolder
import android.content.Context
import android.content.DialogInterface
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.*
import android.view.ContextMenu.ContextMenuInfo
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import dev.russell.yagi.theme.util.scroll.ThemedFastScroller.create
import com.beloo.widget.chipslayoutmanager.ChipsLayoutManager
import com.faltenreich.skeletonlayout.Skeleton
import com.faltenreich.skeletonlayout.applySkeleton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import io.reactivex.Maybe
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import java.util.*

/**
 * The Playlist page: a chip for the queue and for each playlist, and the episodes of the one that
 * is picked ([shownPlaylistId]). Picking one only shows it. Playing starts from the play action or
 * a row, and an episode played out of a playlist makes that one current ([PlaylistPlayback]); the
 * current playlist's chip has a play icon. Everything else on the page (sorting, moving, removing,
 * clearing) acts on the list that is shown.
 */
class PlaylistFragment : Fragment(), Toolbar.OnMenuItemClickListener, OnSelectModeListener, DoubleClickBackToContentTopListener.IBackToContentTopView {
    private lateinit var recyclerView: StorePositionRecyclerView
    private var recyclerAdapter: PlaylistAdapter? = null
    private lateinit var emptyView: EmptyViewHandler
    private lateinit var toolbar: Toolbar
    private var displayUpArrow = false
    private var queue: MutableList<FeedItem>? = null
    private var isUpdatingFeeds = false
    private var disposable: Disposable? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private lateinit var swipeActions: SwipeActions
    private lateinit var prefs: SharedPreferences
    private lateinit var skeleton: Skeleton
    private lateinit var skeletonRecyclerDelay: SkeletonRecyclerDelay
    private lateinit var playlistChips: ChipGroup
    private var playlists: List<Playlist> = emptyList()
    private var playlistsDisposable: Disposable? = null
    private var playDisposable: Disposable? = null

    /** The queue's id, or that of the playlist whose episodes the page shows. */
    var shownPlaylistId: Long = Playlist.QUEUE_ID
        private set

    private val showsQueue: Boolean
        get() = shownPlaylistId == Playlist.QUEUE_ID

    /** Each list keeps its own scroll position. */
    private val scrollTag: String
        get() = if (showsQueue) TAG else "$TAG.$shownPlaylistId"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        retainInstance = true
        prefs = requireActivity().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        shownPlaylistId = prefs.getLong(PREF_SHOWN_PLAYLIST, Playlist.QUEUE_ID)
    }

    override fun onStart() {
        super.onStart()
        if (queue != null) {
            onFragmentLoaded(true)
        }
        loadItems(true)
        loadPlaylists()
        EventBus.getDefault().register(this)
    }

    override fun onPause() {
        super.onPause()
        recyclerView.saveScrollPosition(scrollTag)
    }

    override fun onStop() {
        super.onStop()
        EventBus.getDefault().unregister(this)
        disposable?.dispose()
        playlistsDisposable?.dispose()
        playDisposable?.dispose()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPlaylistsChanged(event: PlaylistsChangedEvent?) {
        loadPlaylists()
        if (!showsQueue) {
            loadItems(false)
        }
    }

    private val shownPlaylist: Playlist?
        get() = Playlist.withId(playlists, shownPlaylistId)

    /** Shows the episodes of the queue or of another playlist. */
    private fun showPlaylist(id: Long) {
        if (id == shownPlaylistId) {
            return
        }
        recyclerAdapter?.endSelectMode()
        recyclerView.saveScrollPosition(scrollTag)
        shownPlaylistId = id
        prefs.edit().putLong(PREF_SHOWN_PLAYLIST, id).apply()
        updateSwipeFilter()
        updateMenu()
        // a list that has no position of its own yet starts at its top
        recyclerView.scrollToPosition(0)
        loadItems(true)
    }

    /** Adding to the queue takes a row off the queue's own list, but not off a playlist. */
    private fun updateSwipeFilter() {
        swipeActions.setFilter(FeedItemFilter(if (showsQueue) FeedItemFilter.QUEUED else ""))
    }

    private fun updateMenu() {
        val menu = toolbar.menu
        menu.findItem(R.id.rename_playlist)?.isVisible = !showsQueue
        menu.findItem(R.id.delete_playlist)?.isVisible = !showsQueue
        menu.findItem(R.id.clear_queue)?.setTitle(
            if (showsQueue) R.string.clear_queue_label else R.string.clear_playlist_label
        )
        menu.findItem(R.id.play_playlist)?.isVisible = !queue.isNullOrEmpty()
    }

    /** The play action: the queue's first episode, or the playlist from where it was. */
    private fun playShown() {
        val id = shownPlaylistId
        playDisposable?.dispose()
        playDisposable = Maybe.fromCallable<FeedItem> { PlaybackOrder.startOf(id) }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ item ->
                val activity = activity ?: return@subscribe
                if (FeedItemUtil.isCurrentlyPlaying(item.media)) {
                    PlaylistPlayback.onStart(id, item)
                } else {
                    PlaylistPlayback.play(activity, item, id)
                }
            }) { error -> Log.e(TAG, "could not play the playlist", error) }
    }

    /** Reads the playlists and shows them: the chip row and the playlist menu items. */
    private fun loadPlaylists() {
        playlistsDisposable?.dispose()
        playlistsDisposable = Observable.fromCallable { DBReader.getPlaylists() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ loaded ->
                playlists = loaded
                if (shownPlaylist == null) {
                    // it was deleted
                    showPlaylist(Playlist.QUEUE_ID)
                }
                showPlaylists()
            }) { error: Throwable? -> Log.e(TAG, Log.getStackTraceString(error)) }
    }

    private fun showPlaylists() {
        if (view == null) {
            return
        }
        val activity = requireActivity()
        playlistChips.setOnCheckedStateChangeListener(null)
        playlistChips.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        for (playlist in playlists) {
            val chip = inflater.inflate(R.layout.playlist_chip, playlistChips, false) as Chip
            chip.id = View.generateViewId()
            chip.text = PlaylistDialogs.displayName(activity, playlist)
            chip.isChecked = playlist.id == shownPlaylistId
            if (playlist.isCurrent) {
                chip.setChipIconResource(R.drawable.ic_play_24dp)
                chip.isChipIconVisible = true
                chip.chipIconTint = chip.textColors
                chip.contentDescription = getString(R.string.current_playlist_description, chip.text)
            }
            chip.tag = playlist.id
            playlistChips.addView(chip)
        }
        // "+ New" ends the row; it is an action, never the checked chip
        val newChip = inflater.inflate(R.layout.playlist_chip, playlistChips, false) as Chip
        newChip.id = View.generateViewId()
        newChip.isCheckable = false
        newChip.setText(R.string.new_label)
        newChip.contentDescription = getString(R.string.playlist_new)
        newChip.setChipIconResource(R.drawable.ic_add)
        newChip.isChipIconVisible = true
        newChip.chipIconTint = newChip.textColors
        newChip.setOnClickListener {
            PlaylistDialogs.create(requireActivity(), playlists) { id ->
                if (isAdded && view != null) {
                    showPlaylist(id)
                    loadPlaylists()
                }
            }
        }
        playlistChips.addView(newChip)
        playlistChips.setOnCheckedStateChangeListener { group, checkedIds ->
            val chip = checkedIds.firstOrNull()?.let { group.findViewById<Chip>(it) } ?: return@setOnCheckedStateChangeListener
            val id = chip.tag as? Long ?: return@setOnCheckedStateChangeListener
            showPlaylist(id)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: QueueEvent) {
        if (!showsQueue) {
            return
        }
        val queue = this.queue ?: return
        val adapter = recyclerAdapter
        if (adapter == null) {
            loadItems(true)
            return
        }
        when (event.action) {
            QueueEvent.Action.ADDED -> {
                if (event.position !in 0..queue.size) {
                    // this copy of the queue has fallen behind the database: start over from it
                    loadItems(false)
                    return
                }
                queue.add(event.position, event.item)
                adapter.notifyItemInserted(event.position)
            }
            QueueEvent.Action.SORTED -> {
                this.queue = event.items
                adapter.notifyDataSetChanged()
            }
            QueueEvent.Action.REMOVED, QueueEvent.Action.IRREVERSIBLE_REMOVED -> {
                val position = FeedItemUtil.indexOfItemWithId(queue, event.item.id)
                if (position >= 0) {
                    queue.removeAt(position)
                    adapter.notifyItemRemoved(position)
                }
            }
            QueueEvent.Action.CLEARED -> {
                queue.clear()
                adapter.notifyDataSetChanged()
            }
            QueueEvent.Action.MOVED -> return
            else -> return
        }
        recyclerView.saveScrollPosition(scrollTag)
        onFragmentLoaded(false)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: FeedItemEvent) {
        val queue = this.queue ?: return
        val adapter = recyclerAdapter
        if (adapter == null) {
            loadItems(true)
            return
        }
        var i = 0
        val size = event.items.size
        while (i < size) {
            val item = event.items[i]
            val pos = FeedItemUtil.indexOfItemWithId(queue, item.id)
            if (pos >= 0) {
                queue.removeAt(pos)
                queue.add(pos, item)
                adapter.notifyItemChangedCompat(pos)
                refreshInfoBar()
            }
            i++
        }
    }

    @Subscribe(sticky = true, threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: DownloadEvent) {
        val update = event.update
        if (event.hasChangedFeedUpdateStatus(isUpdatingFeeds)) {
            refreshToolbarState()
        }
        val adapter = recyclerAdapter
        if (adapter != null && update.mediaIds.size > 0) {
            for (mediaId in update.mediaIds) {
                val pos = FeedItemUtil.indexOfItemWithMediaId(queue, mediaId)
                if (pos >= 0) {
                    adapter.notifyItemChangedCompat(pos)
                }
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: PlaybackPositionEvent) {
        recyclerAdapter ?: return
        // only the rows on screen can show the position; walking every adapter position each
        // second searched the whole list
        for (i in 0 until recyclerView.childCount) {
            val holder =
                recyclerView.getChildViewHolder(recyclerView.getChildAt(i)) as? EpisodeItemViewHolder
            if (holder != null && holder.isCurrentlyPlayingItem) {
                holder.notifyPlaybackPositionUpdated(event)
                break
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPlayerStatusChanged(event: PlayerStatusEvent?) {
        loadItems(false)
        if (isUpdatingFeeds != updateRefreshMenuItemChecker.isRefreshing) {
            refreshToolbarState()
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onUnreadItemsChanged(event: UnreadItemsUpdateEvent?) {
        // Sent when playback position is reset
        loadItems(false)
        if (isUpdatingFeeds != updateRefreshMenuItemChecker.isRefreshing) {
            refreshToolbarState()
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onKeyUp(event: KeyEvent) {
        if (!isAdded || !isVisible || !isMenuVisible) {
            return
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_T -> recyclerView.smoothScrollToPosition(0)
            KeyEvent.KEYCODE_B -> recyclerAdapter?.let {
                recyclerView.smoothScrollToPosition(it.itemCount - 1)
            }
            else -> {}
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        uiHandler.removeCallbacksAndMessages(null)
        recyclerAdapter?.endSelectMode()
        recyclerAdapter = null
        // retained fragment: the view goes, the fragment stays, so release the swipe handler here
        if (::swipeActions.isInitialized) {
            swipeActions.onFragmentDestroyed()
        }
        toolbar.setOnMenuItemClickListener(null)
        toolbar.setOnLongClickListener(null)
    }

    private val updateRefreshMenuItemChecker =
        UpdateRefreshMenuItemChecker { DownloadService.isRunning() && DownloadService.isDownloadingFeeds() }

    private fun refreshToolbarState() {
        isUpdatingFeeds = MenuItemUtils.updateRefreshMenuItem(
            toolbar.menu,
            R.id.refresh_item, updateRefreshMenuItemChecker
        )
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        val itemId = item.itemId
        if (itemId == R.id.refresh_item) {
            AutoUpdateManager.runImmediate(requireContext())
            return true
        } else if (itemId == R.id.rename_playlist) {
            val shown = shownPlaylist?.takeUnless { it.isQueue } ?: return true
            PlaylistDialogs.askName(
                requireActivity(), R.string.playlist_rename,
                PlaylistDialogs.displayName(requireActivity(), shown), playlists, shown.id
            ) { name -> DBWriter.renamePlaylist(shown.id, name) }
            return true
        } else if (itemId == R.id.delete_playlist) {
            val shown = shownPlaylist?.takeUnless { it.isQueue } ?: return true
            AccentMaterialDialog(requireContext(), R.style.MaterialAlertDialogTheme)
                .setTitle(R.string.playlist_delete)
                .setMessage(
                    getString(
                        R.string.playlist_delete_confirmation,
                        PlaylistDialogs.displayName(requireActivity(), shown)
                    )
                )
                .setPositiveButton(R.string.playlist_delete) { _, _ ->
                    DBWriter.deletePlaylist(shown.id)
                }
                .setNegativeButton(R.string.cancel_label, null)
                .show()
            return true
        } else if (itemId == R.id.clear_queue) {
            // make sure the user really wants to clear it
            val clearedId = shownPlaylistId
            val conDialog: ConfirmationDialog = object : ConfirmationDialog(
                activity,
                if (showsQueue) R.string.clear_queue_label else R.string.clear_playlist_label,
                if (showsQueue) R.string.clear_queue_confirmation_msg
                else R.string.clear_playlist_confirmation_msg
            ) {
                override fun onConfirmButtonPressed(
                    dialog: DialogInterface
                ) {
                    dialog.dismiss()
                    DBWriter.clearPlaylist(clearedId)
                }
            }
            conDialog.createNewDialog().show()
            return true
        } else if (itemId == R.id.action_search) {
            (requireActivity() as MainActivity).loadChildFragment(LocalSearchFragment.Companion.newInstance())
            return true
        } else if (itemId == R.id.play_playlist) {
            playShown()
            return true
        } else if (itemId == R.id.queue_sort) {
            EditSortDialog().openDialog()
            return true
        }
        return false
    }

    private fun setQueueLocked(locked: Boolean) {
        isPlaylistLocked = locked
        refreshToolbarState()
        recyclerAdapter?.updateDragDropEnabled()
        if (locked) {
            showSnack(activity, R.string.queue_locked, Toast.LENGTH_SHORT)
        } else {
            showSnack(activity, R.string.queue_unlocked, Toast.LENGTH_SHORT)
        }
    }

    /**
     * This method is called if the user clicks on a sort order menu item.
     *
     * @param sortOrder New sort order.
     */
    private fun setSortOrder(sortOrder: SortOrder) {
        queueKeepSortedOrder = sortOrder
        DBWriter.reorderPlaylist(shownPlaylistId, sortOrder)
    }

    override fun onContextItemSelected(item: MenuItem): Boolean {
        val adapter = recyclerAdapter
        if (!isVisible || adapter == null) {
            return false
        }
        val selectedItem = adapter.longPressedItem
        if (selectedItem == null) {
            Log.i(TAG, "Selected item was null, ignoring selection")
            return super.onContextItemSelected(item)
        }
        val queue = this.queue ?: return super.onContextItemSelected(item)
        val position = FeedItemUtil.indexOfItemWithId(queue, selectedItem.id)
        if (position < 0) {
            Log.i(TAG, "Selected item no longer exist, ignoring selection")
            return super.onContextItemSelected(item)
        }
        if (adapter.onContextItemSelected(item)) {
            return true
        }
        val itemId = item.itemId
        if (itemId == R.id.move_to_top_item) {
            queue.add(0, queue.removeAt(position))
            adapter.notifyItemMoved(position, 0)
            DBWriter.moveToTop(shownPlaylistId, selectedItem.id)
            return true
        } else if (itemId == R.id.move_to_bottom_item) {
            queue.add(queue.size - 1, queue.removeAt(position))
            adapter.notifyItemMoved(position, queue.size - 1)
            DBWriter.moveToBottom(shownPlaylistId, selectedItem.id)
            return true
        } else if (itemId == R.id.remove_from_playlist_item) {
            DBWriter.removeFromPlaylist(requireContext(), shownPlaylistId, true, selectedItem.id)
            return true
        }
        return FeedItemMenuProcess.onMenuItemClicked(this, item.itemId, selectedItem)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        super.onCreateView(inflater, container, savedInstanceState)
        val root = inflater.inflate(R.layout.queue_fragment, container, false)
        toolbar = root.findViewById<TopAppBarLayout>(R.id.appBarLayout).toolbar
        toolbar.setOnMenuItemClickListener(this)
        displayUpArrow = parentFragmentManager.backStackEntryCount != 0
        if (savedInstanceState != null) {
            displayUpArrow = savedInstanceState.getBoolean(KEY_UP_ARROW)
        }
        (requireActivity() as MainActivity).setupToolbarToggle(toolbar, displayUpArrow)
        toolbar.inflateMenu(R.menu.playlist_menu)
        toolbar.setOnClickListener(DoubleClickBackToContentTopListener(this) )
        showToolbarMenuIcon(toolbar)
        refreshToolbarState()
        recyclerView = root.findViewById(R.id.recyclerView)
        create(recyclerView)
        val animator = recyclerView.getItemAnimator()
        if (animator is SimpleItemAnimator) {
            animator.supportsChangeAnimations = false
        }
        recyclerView.setRecycledViewPool((requireActivity() as MainActivity).recycledViewPool)
        registerForContextMenu(recyclerView)
        val swipeRefreshLayout = root.findViewById<SwipeRefreshLayout>(R.id.swipeRefresh)
        swipeRefreshLayout.setDistanceToTriggerSync(resources.getInteger(R.integer.swipe_refresh_distance))
        swipeRefreshLayout.setOnRefreshListener {
            AutoUpdateManager.runImmediate(requireContext())
            uiHandler.postDelayed(
                { swipeRefreshLayout.isRefreshing = false },
                resources.getInteger(R.integer.swipe_to_refresh_duration_in_ms).toLong()
            )
        }
        swipeActions = QueueSwipeActions()
        updateSwipeFilter()
        swipeActions.attachTo(recyclerView)
        emptyView = EmptyViewHandler(context)
        emptyView.attachToRecyclerView(recyclerView)
        emptyView.setIcon(R.drawable.ic_playlist)
        emptyView.setTitle(R.string.no_items_header_label)
        // An empty playlist is filled from episodes the user already has, so browsing them comes
        // first; searching covers the user who has no subscriptions yet.
        emptyView.addAction(R.string.browse_episodes_label, R.drawable.ic_episodes) {
            (requireActivity() as MainActivity).loadFragment(EpisodesFragment.TAG, null)
        }
        emptyView.addAction(R.string.search_podcasts_label, R.drawable.ic_search) {
            (requireActivity() as MainActivity).loadChildFragment(
                OnlineSearchFragment.newInstance(CombinedSearcher::class.java, "")
            )
        }
        playlistChips = root.findViewById(R.id.playlistChips)
        toolbar.setTitle(getString(R.string.playlist_label))
        skeleton = recyclerView.applySkeleton(R.layout.item_small_recyclerview_skeleton, 15)
        skeletonRecyclerDelay = SkeletonRecyclerDelay(skeleton,recyclerView)
        return root
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(KEY_UP_ARROW, displayUpArrow)
        super.onSaveInstanceState(outState)
    }

    private fun onFragmentLoaded(restoreScrollPosition: Boolean) {
        val queue = this.queue
        if (queue != null) {
            var adapter = recyclerAdapter
            if (adapter == null) {
                val activity = requireActivity() as MainActivity
                adapter = object : PlaylistAdapter(activity, swipeActions, { shownPlaylistId }) {
                    override fun onCreateContextMenu(
                        menu: ContextMenu,
                        v: View,
                        menuInfo: ContextMenuInfo?
                    ) {
                        super.onCreateContextMenu(menu, v, menuInfo)
                        MenuItemUtils.setOnClickListeners(menu) { item: MenuItem ->
                            this@PlaylistFragment.onContextItemSelected(
                                item
                            )
                        }
                    }
                }
                recyclerAdapter = adapter
                adapter.setOnMenuItemClickListener(object :
                    MultiSelectAdapter.OnMenuItemClickListener {
                    override fun onMenuItemClick(item: MenuItem?) {
                        val menuItem = item ?: return
                        val currentAdapter = recyclerAdapter ?: return
                        EpisodeMultiSelectActionHandler(
                            requireActivity() as MainActivity,
                            currentAdapter.selectedItems,
                            shownPlaylistId
                        )
                            .handleAction(menuItem.itemId)
                        currentAdapter.endSelectMode()
                    }
                })
                adapter.setonPrepareActionListener(object :
                    MultiSelectAdapter.OnPrepareActionModeListener {
                    override fun onPrepareActionMode(
                        mode: androidx.appcompat.view.ActionMode?,
                        item: Menu?
                    ) {
                        // a sorted queue puts the episodes back where they were
                        item?.findItem(R.id.play_next_batch)?.isVisible =
                            !DBWriter.isQueueOrderAutomatic()
                        item?.findItem(R.id.remove_from_queue_batch)?.setTitle(
                            if (showsQueue) R.string.remove_from_queue_label
                            else R.string.remove_from_playlist_label
                        )
                    }
                })
                adapter.setOnSelectModeListener(this)
                recyclerView.adapter = adapter
                emptyView.updateAdapter(adapter)
                skeleton =
                    recyclerView.applySkeleton(R.layout.item_small_recyclerview_skeleton, 15)
                skeletonRecyclerDelay = SkeletonRecyclerDelay(skeleton,recyclerView)
                skeletonRecyclerDelay.showSkeleton()
            }
            adapter.updateItems(queue)
        } else {
            recyclerAdapter = null
            emptyView.updateAdapter(null)
        }
        if (restoreScrollPosition) {
            recyclerView.restoreScrollPosition(scrollTag)
        }

        // we need to refresh the options menu because it sometimes
        // needs data that may have just been loaded.
        refreshToolbarState()
        updateMenu()
        refreshInfoBar()
    }

    private fun refreshInfoBar() {
        val queue = this.queue ?: return
        var info: String? = String.format(
            Locale.getDefault(), "%d%s",
            queue.size, getString(R.string.episodes_suffix)
        )
        if (queue.size > 0) {
            var timeLeft: Long = 0
            for (item in queue) {
                val media = item.media ?: continue
                var playbackSpeed = 1f
                if (timeRespectsSpeed()) {
                    playbackSpeed = PlaybackSpeedUtils.getCurrentPlaybackSpeed(media)
                }
                val itemTimeLeft = (media.duration - media.position).toLong()
                timeLeft += (itemTimeLeft / playbackSpeed).toLong()
            }
            info += " ("
            info += Converter.getDurationStringLocalized(activity, timeLeft)
            info += ")"
            toolbar.subtitle = info
        } else {
            //no subtitle when the playlist is empty
            toolbar.subtitle = ""
        }
    }

    private fun loadItems(restoreScrollPosition: Boolean) {
        disposable?.dispose()
        if (queue == null) {
            emptyView.hide()
            skeletonRecyclerDelay.showSkeleton()
        }
        val playlistId = shownPlaylistId
        disposable = Observable.fromCallable { DBReader.getPlaylistItems(playlistId) }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ items: MutableList<FeedItem>? ->
                queue = items
                onFragmentLoaded(restoreScrollPosition)
                if (skeleton.isSkeleton()) {
                    skeletonRecyclerDelay.showOriginal()
                }
                recyclerAdapter?.notifyDataSetChanged()
            }) { error: Throwable? -> Log.e(TAG, Log.getStackTraceString(error)) }
    }

    override fun onStartSelectMode() {
        swipeActions.detach()
        refreshToolbarState()
        toolbar.visibility = View.GONE
    }

    override fun onEndSelectMode() {
        swipeActions.attachTo(recyclerView)
        toolbar.visibility = View.VISIBLE
    }

    private inner class QueueSwipeActions :
        SwipeActions(ItemTouchHelper.UP or ItemTouchHelper.DOWN, this@PlaylistFragment, TAG) {
        // Position tracking whilst dragging
        var dragFrom = -1
        var dragTo = -1
        override fun onMove(
            recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val fromPosition = viewHolder.bindingAdapterPosition
            val toPosition = target.bindingAdapterPosition

            // Update tracked position
            if (dragFrom == -1) {
                dragFrom = fromPosition
            }
            dragTo = toPosition
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            val queue = this@PlaylistFragment.queue ?: return false
            val adapter = recyclerAdapter ?: return false
            if (from >= queue.size || to >= queue.size || from < 0 || to < 0) {
                return false
            }
            queue.add(to, queue.removeAt(from))
            adapter.notifyItemMoved(from, to)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
            disposable?.dispose()

            //SwipeActions
            super.onSwiped(viewHolder, direction)
        }

        override fun isLongPressDragEnabled(): Boolean {
            return false
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            // Check if drag finished
            if (dragFrom != -1 && dragTo != -1 && dragFrom != dragTo) {
                reallyMoved(dragFrom, dragTo)
            }
            dragTo = -1
            dragFrom = dragTo
        }

        private fun reallyMoved(from: Int, to: Int) {
            // Write drag operation to database
            DBWriter.movePlaylistItem(shownPlaylistId, from, to)
        }
    }

    internal inner class EditSortDialog {
        var sortItems = arrayOf<String>()
        var sortValues = arrayOf<SortOrder>()
        var selectedIndex = 0
        var ASC_INDEX = 1
        var DESC_INDEX = 0
        var isDesc = true
        private lateinit var adapter: OrderSelectionAdapter
        lateinit var orderGroup: MaterialButtonToggleGroup
        lateinit var keepSortS: SwitchCompat
        lateinit var lockS: SwitchCompat
        var lastIsLocked = false
        var lastIsQueueKeepSorted = false
        fun openDialog() {
            val lastSortOrder = queueKeepSortedOrder
            if (lastSortOrder != null) {
                selectedIndex = lastSortOrder.groupIndex
                isDesc = lastSortOrder.code - lastSortOrder.ascBaseCode == DESC_INDEX
            }
            lastIsQueueKeepSorted = isPlaylistKeepSorted
            lastIsLocked = isPlaylistLocked
            sortItems = requireContext().resources.getStringArray(R.array.queue_sort_options)
            val commonSortStringValues =
                requireContext().resources.getStringArray(R.array.queue_sort_values)
            sortValues = SortOrder.valuesOf(commonSortStringValues)
            val inflater = LayoutInflater.from(context)
            val layout = inflater.inflate(R.layout.edit_feed_sort_dialog_layout, null, false)
            layout.findViewById<View>(R.id.keep_sort_l).visibility = View.VISIBLE
            keepSortS = layout.findViewById(R.id.keep_sort_s)
            lockS = layout.findViewById(R.id.lock_s)
            //keep sorted
            keepSortS.setChecked(lastIsQueueKeepSorted)
            keepSortS.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { buttonView, isChecked ->
                lockS.setEnabled(!isChecked)
                adapter.notifyDataSetChanged()
            })

            //lock
            lockS.setChecked(lastIsLocked)
            lockS.setEnabled(!keepSortS.isChecked())
            lockS.setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { buttonView, isChecked -> })
            orderGroup = layout.findViewById(R.id.order_group)
            setOrderGroupVisibility()
            orderGroup.check(if (!isDesc) R.id.asc_button else R.id.desc_button)
            val recyclerView = layout.findViewById<RecyclerView>(R.id.orders)
            //https://github.com/BelooS/ChipsLayoutManager
            val chipsLayoutManager = ChipsLayoutManager.newBuilder(context).build()
            recyclerView.layoutManager = chipsLayoutManager
            recyclerView.addItemDecoration(ItemOffsetDecoration(requireContext(), 4))
            adapter = OrderSelectionAdapter()
            adapter.setHasStableIds(true)
            recyclerView.adapter = adapter
            val dialog: AlertDialog.Builder = AccentMaterialDialog(
                requireContext(),
                R.style.MaterialAlertDialogTheme
            )
            dialog.setView(layout)
            dialog.setTitle(R.string.sort)
            dialog.setPositiveButton(android.R.string.ok) { dialog, which ->
                updateKeepSort()
                toggleQueueLock()
                val baseIndex =
                    if (orderGroup.getCheckedButtonId() == R.id.asc_button) ASC_INDEX else DESC_INDEX
                setSortOrder(sortValues[selectedIndex * 2 + baseIndex])
                recyclerAdapter?.updateDragDropEnabled()
            }
            dialog.setNegativeButton(R.string.cancel_label, null)
                .show()
        }

        private fun updateKeepSort() {
            if (lastIsQueueKeepSorted == keepSortS.isChecked) {
                //nothing to do if it matches the last saved value
                return
            }
            val keepSortedNew = keepSortS.isChecked
            isPlaylistKeepSorted = keepSortedNew
            recyclerAdapter?.updateDragDropEnabled()
            if (keepSortedNew) {
                val sortOrder = queueKeepSortedOrder
                DBWriter.reorderPlaylist(shownPlaylistId, sortOrder)
            }
        }

        private fun toggleQueueLock() {
            if (lastIsLocked == lockS.isChecked) {
                //nothing to do if it matches the last saved value
                return
            }
            if (!lockS.isChecked) {
                setQueueLocked(false)
            } else {
                val shouldShowLockWarning = prefs.getBoolean(PREF_SHOW_LOCK_WARNING, true)
                if (!shouldShowLockWarning) {
                    setQueueLocked(true)
                } else {
                    val builder: AlertDialog.Builder = AccentMaterialDialog(
                        requireContext(),
                        R.style.MaterialAlertDialogTheme
                    )
                    builder.setTitle(R.string.lock_queue)
                    builder.setMessage(R.string.queue_lock_warning)
                    val view = View.inflate(context, R.layout.checkbox_do_not_show_again, null)
                    val checkDoNotShowAgain =
                        view.findViewById<CheckBox>(R.id.checkbox_do_not_show_again)
                    builder.setView(view)
                    builder.setPositiveButton(R.string.lock_queue) { dialog: DialogInterface?, which: Int ->
                        prefs.edit().putBoolean(
                            PREF_SHOW_LOCK_WARNING, !checkDoNotShowAgain.isChecked
                        ).apply()
                        setQueueLocked(true)
                    }
                    builder.setNegativeButton(R.string.cancel_label, null)
                    builder.show()
                }
            }
        }

        /**
         * Whether the current selection is random; if so, the sort group is hidden.
         *
         * @return
         */
        private val isRandomSelected: Boolean
            private get() = selectedIndex == SortOrder.RANDOM.groupIndex

        fun setOrderGroupVisibility() {
            orderGroup.visibility =
                if (isRandomSelected) View.GONE else View.VISIBLE
        }

        internal inner class OrderSelectionAdapter :
            RecyclerView.Adapter<OrderSelectionAdapter.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
                val inflater = LayoutInflater.from(parent.context)
                val entryView = inflater.inflate(R.layout.single_tag_chip, parent, false)
                return ViewHolder(entryView as Chip)
            }

            override fun onBindViewHolder(holder: ViewHolder, position: Int) {
                holder.chip.text = sortItems[position]
                holder.chip.isChecked = selectedIndex == position
                holder.chip.isCheckedIconVisible = holder.chip.isChecked
                holder.chip.setOnClickListener {
                    // the row can be detached by the time the tap lands
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION || pos >= sortItems.size) {
                        return@setOnClickListener
                    }
                    selectedIndex = pos
                    setOrderGroupVisibility()
                    adapter.notifyDataSetChanged()
                }
            }

            override fun getItemCount(): Int {
                return sortItems.size
            }

            override fun getItemId(position: Int): Long {
                return sortItems[position].hashCode().toLong()
            }

            inner class ViewHolder internal constructor(var chip: Chip) : RecyclerView.ViewHolder(
                chip
            )
        }
    }

    companion object {
        const val TAG = "PlaylistFragment"
        private const val KEY_UP_ARROW = "up_arrow"
        private const val PREFS = "pref_playlist_fragment"
        private const val PREF_SHOWN_PLAYLIST = "shown_playlist"
        private const val PREF_SHOW_LOCK_WARNING = "show_lock_warning"
    }

    override fun backToContentTop() {
        recyclerView.scrollToPosition(5)
        recyclerView.post { recyclerView.smoothScrollToPosition(0) }
    }
}