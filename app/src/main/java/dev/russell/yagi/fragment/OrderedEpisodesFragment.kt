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
import dev.russell.yagi.core.pref.PlaybackPreferences
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.service.download.DownloadService
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.core.util.FeedItemUtil
import dev.russell.yagi.core.util.download.AutoUpdateManager
import dev.russell.yagi.core.util.menuhandler.MenuItemUtils
import dev.russell.yagi.core.util.menuhandler.MenuItemUtils.UpdateRefreshMenuItemChecker
import dev.russell.yagi.core.view.TopAppBarLayout
import dev.russell.yagi.event.FeedItemEvent
import dev.russell.yagi.event.PlayerStatusEvent
import dev.russell.yagi.event.PlaylistsChangedEvent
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
import dev.russell.yagi.util.ListLength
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
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * A page that shows one ordered list of episodes and plays from it: the queue ([QueueFragment]) or
 * one playlist ([PlaylistFragment]). Under the top bar are the two ways to play it: the play button,
 * which starts the list or goes on where it was, and the shuffle switch. The rows can be dragged,
 * swiped and sorted; everything on the page acts on this list ([listId]) only.
 *
 * While the list is shuffled the page shows the order it plays in, and nothing can be moved: the
 * order the list is saved in stays as it was, and comes back with the switch.
 */
abstract class OrderedEpisodesFragment : Fragment(), Toolbar.OnMenuItemClickListener, OnSelectModeListener, DoubleClickBackToContentTopListener.IBackToContentTopView {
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
    private lateinit var playButton: MaterialButton
    private lateinit var shuffleButton: MaterialButton
    private var isShuffled = false
    private var playDisposable: Disposable? = null

    /** The list the page shows: the queue's id or a playlist's. */
    abstract val listId: Long

    /** The key of the page's swipe actions, and of its scroll position. */
    protected abstract val listTag: String

    protected abstract fun setUpEmptyView(emptyView: EmptyViewHandler)

    protected fun setTitle(title: String) {
        toolbar.title = title
    }

    private val showsQueue: Boolean
        get() = listId == Playlist.QUEUE_ID

    /** Each list keeps its own scroll position. */
    private val scrollTag: String
        get() = if (showsQueue) listTag else "$listTag.$listId"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        retainInstance = true
        prefs = requireActivity().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    override fun onStart() {
        super.onStart()
        if (queue != null) {
            onFragmentLoaded(true)
        }
        loadItems(true)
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
        playDisposable?.dispose()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    open fun onPlaylistsChanged(event: PlaylistsChangedEvent) {
        if (!showsQueue) {
            loadItems(false)
        }
    }

    /** Adding to the queue takes a row off the queue's own list, but not off a playlist. */
    private fun updateSwipeFilter() {
        swipeActions.setFilter(FeedItemFilter(if (showsQueue) FeedItemFilter.QUEUED else ""))
    }

    private fun showPlayButtons(goesOn: Boolean) {
        val canPlay = !queue.isNullOrEmpty()
        playButton.isEnabled = canPlay
        playButton.setText(if (goesOn) R.string.continue_label else R.string.play_label)
        shuffleButton.isEnabled = canPlay || isShuffled
        shuffleButton.isChecked = isShuffled
        toolbar.menu.findItem(R.id.clear_queue)?.isEnabled = canPlay
    }

    private fun toggleShuffle() {
        // the button follows the list, which answers with an event
        shuffleButton.isChecked = isShuffled
        val shuffle = !isShuffled
        DBWriter.setShuffled(listId, shuffle)
        showSnack(
            activity, if (shuffle) R.string.shuffle_on_message else R.string.shuffle_off_message,
            Toast.LENGTH_SHORT
        )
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
        if (isShuffled || PlaybackOrder.isShuffled(listId) || event.action == QueueEvent.Action.SORTED) {
            // events speak of the saved order, not of the one shown
            loadItems(false)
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
        } else if (itemId == R.id.clear_queue) {
            // make sure the user really wants to clear it
            val clearedId = listId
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
        } else if (itemId == R.id.queue_sort) {
            EditSortDialog().openDialog()
            return true
        }
        return false
    }

    private fun setQueueLocked(locked: Boolean) {
        Prefs.setListLocked(listId, locked)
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
        Prefs.setListSortOrder(listId, sortOrder)
        DBWriter.reorderPlaylist(listId, sortOrder)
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
            DBWriter.moveToTop(listId, selectedItem.id)
            return true
        } else if (itemId == R.id.move_to_bottom_item) {
            queue.add(queue.size - 1, queue.removeAt(position))
            adapter.notifyItemMoved(position, queue.size - 1)
            DBWriter.moveToBottom(listId, selectedItem.id)
            return true
        } else if (itemId == R.id.remove_from_playlist_item) {
            DBWriter.removeFromPlaylist(requireContext(), listId, true, selectedItem.id)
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
        val root = inflater.inflate(R.layout.ordered_episodes_fragment, container, false)
        toolbar = root.findViewById<TopAppBarLayout>(R.id.appBarLayout).toolbar
        toolbar.setOnMenuItemClickListener(this)
        displayUpArrow = parentFragmentManager.backStackEntryCount != 0
        if (savedInstanceState != null) {
            displayUpArrow = savedInstanceState.getBoolean(KEY_UP_ARROW)
        }
        (requireActivity() as MainActivity).setupToolbarToggle(toolbar, displayUpArrow)
        toolbar.inflateMenu(R.menu.ordered_episodes_menu)
        toolbar.menu.findItem(R.id.rename_playlist)?.isVisible = !showsQueue
        toolbar.menu.findItem(R.id.delete_playlist)?.isVisible = !showsQueue
        toolbar.menu.findItem(R.id.clear_queue)?.setTitle(
            if (showsQueue) R.string.clear_queue_label else R.string.clear_playlist_label
        )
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
        setUpEmptyView(emptyView)
        playButton = root.findViewById(R.id.butPlayList)
        playButton.setOnClickListener {
            playDisposable?.dispose()
            playDisposable = PlaylistPlayback.playList(requireActivity(), listId)
        }
        shuffleButton = root.findViewById(R.id.butShuffle)
        shuffleButton.setOnClickListener { toggleShuffle() }
        showPlayButtons(false)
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
                adapter = object : PlaylistAdapter(activity, swipeActions, listId) {
                    override fun onCreateContextMenu(
                        menu: ContextMenu,
                        v: View,
                        menuInfo: ContextMenuInfo?
                    ) {
                        super.onCreateContextMenu(menu, v, menuInfo)
                        MenuItemUtils.setOnClickListeners(menu) { item: MenuItem ->
                            this@OrderedEpisodesFragment.onContextItemSelected(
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
                            listId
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
        refreshInfoBar()
    }

    private fun refreshInfoBar() {
        val queue = this.queue ?: return
        //no subtitle when the list is empty
        toolbar.subtitle = if (queue.isEmpty()) "" else ListLength.describe(requireContext(), queue)
    }

    /** The list in the order it plays, whether that is a shuffled one, and whether it was started. */
    private class Content(val items: List<FeedItem>, val isShuffled: Boolean, val goesOn: Boolean)

    private fun loadItems(restoreScrollPosition: Boolean) {
        disposable?.dispose()
        if (queue == null) {
            emptyView.hide()
            skeletonRecyclerDelay.showSkeleton()
        }
        val shownId = listId
        disposable = Observable.fromCallable {
            val items = PlaybackOrder.itemsInPlayOrder(shownId)
            val place = if (shownId == Playlist.QUEUE_ID) 0L else PlaybackPreferences.getPlaylistResume(shownId)
            Content(items, PlaybackOrder.isShuffled(shownId), items.any { it.id == place })
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ content ->
                queue = content.items.toMutableList()
                isShuffled = content.isShuffled
                showPlayButtons(content.goesOn)
                onFragmentLoaded(restoreScrollPosition)
                if (skeleton.isSkeleton()) {
                    skeletonRecyclerDelay.showOriginal()
                }
                recyclerAdapter?.updateDragDropEnabled()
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
        SwipeActions(ItemTouchHelper.UP or ItemTouchHelper.DOWN, this@OrderedEpisodesFragment, listTag) {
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
            val queue = this@OrderedEpisodesFragment.queue ?: return false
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

        /** A locked list is not changed by a stray swipe either. */
        override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int =
            if (Prefs.isListLocked(listId)) makeMovementFlags(0, 0)
            else super.getMovementFlags(recyclerView, viewHolder)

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
            DBWriter.movePlaylistItem(listId, from, to)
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

        /** Whether a sort was picked here: opening the dialog to lock the list must not sort it. */
        private var sortPicked = false
        fun openDialog() {
            val lastSortOrder = Prefs.getListSortOrder(listId)
            selectedIndex = lastSortOrder.groupIndex
            isDesc = lastSortOrder.code - lastSortOrder.ascBaseCode == DESC_INDEX
            if (selectedIndex == SortOrder.RANDOM.groupIndex) {
                // chosen before there was a shuffle switch, which is what random is now
                selectedIndex = SortOrder.DATE_NEW_OLD.groupIndex
            }
            lastIsQueueKeepSorted = Prefs.isListKeepSorted(listId)
            lastIsLocked = Prefs.isListLocked(listId)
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
            orderGroup.check(if (!isDesc) R.id.asc_button else R.id.desc_button)
            orderGroup.addOnButtonCheckedListener { _, _, _ -> sortPicked = true }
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
                val sort = sortPicked || (keepSortS.isChecked && !lastIsQueueKeepSorted)
                updateKeepSort()
                toggleQueueLock()
                if (sort) {
                    val baseIndex =
                        if (orderGroup.getCheckedButtonId() == R.id.asc_button) ASC_INDEX else DESC_INDEX
                    setSortOrder(sortValues[selectedIndex * 2 + baseIndex])
                }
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
            // turning it on also sorts, right after this
            Prefs.setListKeepSorted(listId, keepSortedNew)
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

        internal inner class OrderSelectionAdapter :
            RecyclerView.Adapter<OrderSelectionAdapter.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
                val inflater = LayoutInflater.from(parent.context)
                val entryView = inflater.inflate(R.layout.single_tag_chip, parent, false)
                return ViewHolder(entryView as Chip)
            }

            override fun onBindViewHolder(holder: ViewHolder, position: Int) {
                val index = CHOICES[position]
                holder.chip.text = sortItems[index]
                holder.chip.isChecked = selectedIndex == index
                holder.chip.isCheckedIconVisible = holder.chip.isChecked
                holder.chip.setOnClickListener {
                    // the row can be detached by the time the tap lands
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION || pos >= CHOICES.size) {
                        return@setOnClickListener
                    }
                    selectedIndex = CHOICES[pos]
                    sortPicked = true
                    adapter.notifyDataSetChanged()
                }
            }

            override fun getItemCount(): Int {
                return CHOICES.size
            }

            override fun getItemId(position: Int): Long {
                return CHOICES[position].toLong()
            }

            inner class ViewHolder internal constructor(var chip: Chip) : RecyclerView.ViewHolder(
                chip
            )
        }
    }

    private companion object {
        private const val TAG = "OrderedEpisodesFragment"
        private const val KEY_UP_ARROW = "up_arrow"
        private const val PREFS = "pref_playlist_fragment"
        private const val PREF_SHOW_LOCK_WARNING = "show_lock_warning"

        /**
         * The sorts the dialog offers, by their place in R.array.queue_sort_options: all but
         * random, which would lose the order that shuffling keeps.
         */
        private val CHOICES = listOf(
            SortOrder.DATE_NEW_OLD, SortOrder.EPISODE_TITLE_Z_A, SortOrder.DURATION_LONG_SHORT,
            SortOrder.FEED_TITLE_Z_A, SortOrder.SMART_SHUFFLE_NEW_OLD
        ).map { it.groupIndex }
    }

    override fun backToContentTop() {
        recyclerView.scrollToPosition(5)
        recyclerView.post { recyclerView.smoothScrollToPosition(0) }
    }
}