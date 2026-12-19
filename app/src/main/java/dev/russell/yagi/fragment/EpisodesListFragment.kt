package dev.russell.yagi.fragment

import dev.russell.yagi.core.view.TopAppBarLayout
import dev.russell.yagi.common.util.DoubleClickBackToContentTopListener
import dev.russell.yagi.common.util.MenuIconUtil.showToolbarMenuIcon
import dev.russell.yagi.common.util.TopSnackbarUtil.showSnack
import dev.russell.yagi.BuildConfig
import dev.russell.yagi.R
import dev.russell.yagi.view.EpisodeSections
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.adapter.EpisodeItemListAdapter
import dev.russell.yagi.adapter.MultiSelectAdapter
import dev.russell.yagi.adapter.MultiSelectAdapter.OnSelectModeListener
import dev.russell.yagi.core.dialog.ConfirmationDialog
import dev.russell.yagi.core.event.DownloadEvent
import dev.russell.yagi.core.service.download.DownloadService
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.util.FeedItemUtil
import dev.russell.yagi.core.util.download.AutoUpdateManager
import dev.russell.yagi.core.util.menuhandler.MenuItemUtils
import dev.russell.yagi.core.util.menuhandler.MenuItemUtils.UpdateRefreshMenuItemChecker
import dev.russell.yagi.event.FeedItemEvent
import dev.russell.yagi.event.FeedListUpdateEvent
import dev.russell.yagi.event.PlayerStatusEvent
import dev.russell.yagi.event.UnreadItemsUpdateEvent
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.fragment.LocalSearchFragment.Companion.newInstance
import dev.russell.yagi.fragment.actions.EpisodeMultiSelectActionHandler
import dev.russell.yagi.fragment.swipeactions.SwipeActions
import dev.russell.yagi.menuprocess.FeedItemMenuProcess
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.FeedItemFilter
import dev.russell.yagi.util.SkeletonRecyclerDelay
import dev.russell.yagi.view.EmptyViewHandler
import dev.russell.yagi.view.StorePositionRecyclerView
import dev.russell.yagi.viewholder.EpisodeItemViewHolder
import android.content.DialogInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.*
import android.view.ContextMenu.ContextMenuInfo
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import dev.russell.yagi.theme.util.scroll.ThemedFastScroller.create
import com.faltenreich.skeletonlayout.Skeleton
import com.faltenreich.skeletonlayout.applySkeleton
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * Shows unread or recently published episodes
 */
abstract class EpisodesListFragment : Fragment(), OnSelectModeListener, DoubleClickBackToContentTopListener.IBackToContentTopView {
    @JvmField
    protected var page = 1
    protected var isLoadingMore = false
    protected var hasMoreItems = true
    lateinit var recyclerView: StorePositionRecyclerView
    var listAdapter: EpisodeItemListAdapter? = null
    var progLoading: ProgressBar? = null
    var loadingMoreView: View? = null
    lateinit var emptyView: EmptyViewHandler
    private lateinit var swipeActions: SwipeActions
    protected lateinit var toolbar: Toolbar
    private var displayUpArrow = false
    private lateinit var skeleton: Skeleton
    private lateinit var skeletonRecyclerDelay: SkeletonRecyclerDelay
    var episodes: MutableList<FeedItem> = ArrayList()

    @Volatile
    private var isUpdatingFeeds = false
    protected var disposable: Disposable? = null
    private var loadMoreDisposable: Disposable? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    @JvmField
    protected var txtvInformation: TextView? = null
    open val prefName: String
        get() = PREF_NAME
    abstract val swipeTag: String
    override fun onStart() {
        super.onStart()
        EventBus.getDefault().register(this)
        loadItems()
    }

    override fun onResume() {
        super.onResume()
        registerForContextMenu(recyclerView)
    }

    override fun onPause() {
        super.onPause()
        recyclerView.saveScrollPosition(prefName)
        unregisterForContextMenu(recyclerView)
    }

    override fun onStop() {
        super.onStop()
        EventBus.getDefault().unregister(this)
        disposable?.dispose()
        loadMoreDisposable?.dispose()
    }

    private val updateRefreshMenuItemChecker =
        UpdateRefreshMenuItemChecker { DownloadService.isRunning() && DownloadService.isDownloadingFeeds() }

    override fun onPrepareOptionsMenu(menu: Menu) {
        isUpdatingFeeds = MenuItemUtils.updateRefreshMenuItem(
            menu,
            R.id.refresh_item,
            updateRefreshMenuItemChecker
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (super.onOptionsItemSelected(item)) {
            return true
        }
        val itemId = item.itemId
        if (itemId == R.id.refresh_item) {
            AutoUpdateManager.runImmediate(requireContext())
            return true
        } else if (itemId == R.id.mark_all_read_item) {
            val markAllReadConfirmationDialog: ConfirmationDialog = object : ConfirmationDialog(
                activity,
                R.string.mark_all_read_label,
                R.string.mark_all_read_confirmation_msg
            ) {
                override fun onConfirmButtonPressed(dialog: DialogInterface) {
                    dialog.dismiss()
                    DBWriter.markAllItemsRead()
                    showSnack(activity, R.string.mark_all_read_msg, Toast.LENGTH_LONG)
                }
            }
            markAllReadConfirmationDialog.createNewDialog().show()
            return true
        }  else if (itemId == R.id.action_search) {
            (requireActivity() as MainActivity).loadChildFragment(newInstance())
            return true
        }
        return false
    }

    override fun onContextItemSelected(item: MenuItem): Boolean {
        val adapter = listAdapter
        if (!userVisibleHint || !isVisible || !isMenuVisible || adapter == null) {
            // The method is called on all fragments in a ViewPager, so this needs to be ignored in invisible ones.
            // Apparently, none of the visibility check method works reliably on its own, so we just use all.
            return false
        }
        val selectedItem = adapter.longPressedItem
        if (selectedItem == null) {
            Log.i(TAG, "selected item was null")
            return super.onContextItemSelected(item)
        } else if (adapter.onContextItemSelected(item)) {
            return true
        }
        return FeedItemMenuProcess.onMenuItemClicked(this, item.itemId, selectedItem)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        retainInstance = true
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // after the subclass named its toolbar: as a section of Episodes the page is "Episodes"
        EpisodeSections.bind(view, toolbar, this, !displayUpArrow)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        super.onCreateView(inflater, container, savedInstanceState)
        val root = inflater.inflate(R.layout.all_episodes_fragment, container, false)
        txtvInformation = root.findViewById(R.id.txtvInformation)
        toolbar = root.findViewById<TopAppBarLayout>(R.id.appBarLayout).toolbar
        toolbar.inflateMenu(R.menu.episodes)
        showToolbarMenuIcon(toolbar)
        toolbar.setOnMenuItemClickListener(Toolbar.OnMenuItemClickListener { item: MenuItem ->
            onOptionsItemSelected(
                item
            )
        })
        toolbar.setOnClickListener(DoubleClickBackToContentTopListener(this))
        onPrepareOptionsMenu(toolbar.getMenu())
        displayUpArrow = parentFragmentManager.backStackEntryCount != 0
        if (savedInstanceState != null) {
            displayUpArrow = savedInstanceState.getBoolean(KEY_UP_ARROW)
        }
        val mainActivity = requireActivity() as MainActivity
        mainActivity.setupToolbarToggle(toolbar, displayUpArrow)
        recyclerView = root.findViewById(android.R.id.list)
        recyclerView.setRecycledViewPool(mainActivity.recycledViewPool)
        create(recyclerView)
        setupLoadMoreScrollListener()
        val animator = recyclerView.getItemAnimator()
        if (animator is SimpleItemAnimator) {
            animator.supportsChangeAnimations = false
        }
        val swipeRefreshLayout = root.findViewById<SwipeRefreshLayout>(R.id.swipeRefresh)
        swipeRefreshLayout.setDistanceToTriggerSync(resources.getInteger(R.integer.swipe_refresh_distance))
        swipeRefreshLayout.setOnRefreshListener {
            AutoUpdateManager.runImmediate(requireContext())
            uiHandler.postDelayed(
                { swipeRefreshLayout.isRefreshing = false },
                resources.getInteger(R.integer.swipe_to_refresh_duration_in_ms).toLong()
            )
        }
        progLoading = root.findViewById(R.id.progLoading)
        loadingMoreView = root.findViewById(R.id.loadingMore)
        emptyView = EmptyViewHandler(context)
        emptyView.attachToRecyclerView(recyclerView)
        emptyView.setIcon(R.drawable.ic_episodes)
        emptyView.setTitle(R.string.no_all_episodes_head_label)
        createRecycleAdapter(recyclerView, emptyView)
        emptyView.hide()
        skeleton = recyclerView.applySkeleton(R.layout.item_small_recyclerview_skeleton, 15)
        skeletonRecyclerDelay = SkeletonRecyclerDelay(skeleton, recyclerView)
        skeletonRecyclerDelay.showSkeleton()
        return root
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(KEY_UP_ARROW, displayUpArrow)
        super.onSaveInstanceState(outState)
    }

    private fun setupLoadMoreScrollListener() {
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(view: RecyclerView, deltaX: Int, deltaY: Int) {
                super.onScrolled(view, deltaX, deltaY)
                if (!isLoadingMore && hasMoreItems && recyclerView.isScrolledToBottom) {
                    /* The end of the list has been reached. Load more data. */
                    page++
                    loadMoreItems()
                    isLoadingMore = true
                }
            }
        })
    }

    private fun loadMoreItems() {
        // Separate from `disposable`: if loadItems() disposed an in-flight page load, the
        // completion block below would be skipped and isLoadingMore would stay true forever.
        loadMoreDisposable?.dispose()
        isLoadingMore = true
        loadingMoreView?.visibility = View.VISIBLE
        loadMoreDisposable = Observable.fromCallable { loadMoreData() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .doFinally {
                isLoadingMore = false
                loadingMoreView?.visibility = View.GONE
            }
            .subscribe({ data: List<FeedItem> ->
                if (data.size < EPISODES_PER_PAGE) {
                    hasMoreItems = false
                }
                episodes.addAll(data)
                onFragmentLoaded(episodes)
            }, { error: Throwable? -> Log.e(TAG, Log.getStackTraceString(error)) }
            ) {
                recyclerView.post {
                    isLoadingMore = false
                } // Make sure to not always load 2 pages at once
                if (skeleton.isSkeleton()) {
                    skeletonRecyclerDelay.showOriginal()
                }
                loadingMoreView?.visibility = View.GONE
            }
    }

    protected open fun onFragmentLoaded(episodes: List<FeedItem>) {
        val adapter = listAdapter ?: return
        val restoreScrollPosition = adapter.itemCount == 0
        if (episodes.size == 0) {
            createRecycleAdapter(recyclerView, emptyView)
        } else {
            adapter.updateItems(episodes)
        }
        if (restoreScrollPosition) {
            recyclerView.restoreScrollPosition(prefName)
        }
        if (isUpdatingFeeds != updateRefreshMenuItemChecker.isRefreshing) {
            onPrepareOptionsMenu(toolbar.menu)
        }
    }

    /**
     * Override to provide a different multi-select menu.
     */
    open fun getMultiMenu():Int{
        return R.menu.episodes_multi_menu
    }

    /**
     * Adjusts the multi-select menu. By default it offers Hide only; a list that can show hidden
     * episodes offers Unhide there instead.
     */
    protected open fun onPrepareMultiSelectMenu(menu: Menu) {
        menu.findItem(R.id.unhide_batch)?.isVisible = false
    }
    /**
     * Currently, we need to recreate the list adapter in order to be able to undo last item via the
     * snackbar. See #3084 for details.
     */
    private fun createRecycleAdapter(
        recyclerView: RecyclerView,
        emptyViewHandler: EmptyViewHandler
    ) {
        val mainActivity = requireActivity() as MainActivity
        val listAdapter = object :
            EpisodeItemListAdapter(mainActivity, getMultiMenu()) {
            override fun onCreateContextMenu(
                menu: ContextMenu,
                v: View,
                menuInfo: ContextMenuInfo?
            ) {
                super.onCreateContextMenu(menu, v, menuInfo)
                if (!inActionMode()) {
                    menu.findItem(R.id.multi_select).isVisible = true
                }
                MenuItemUtils.setOnClickListeners(menu) { item: MenuItem ->
                    this@EpisodesListFragment.onContextItemSelected(
                        item
                    )
                }
            }
        }
        this.listAdapter = listAdapter
        listAdapter.setOnSelectModeListener(this)
        listAdapter.setonPrepareActionListener(object : MultiSelectAdapter.OnPrepareActionModeListener {
            override fun onPrepareActionMode(mode: androidx.appcompat.view.ActionMode?, item: Menu?) {
                item?.let { onPrepareMultiSelectMenu(it) }
            }
        })
        listAdapter.setOnMenuItemClickListener(object : MultiSelectAdapter.OnMenuItemClickListener {
            override fun onMenuItemClick(item: MenuItem?) {
                val menuItem = item ?: return
                EpisodeMultiSelectActionHandler(
                    requireActivity() as MainActivity,
                    listAdapter.selectedItems
                )
                    .handleAction(menuItem.itemId)
                listAdapter.endSelectMode()
            }
        })
        listAdapter.updateItems(episodes)
        recyclerView.adapter = listAdapter
        emptyViewHandler.updateAdapter(listAdapter)
        // This runs again for every load that comes back empty; the handler it replaces must let
        // go of the list first, or the handlers pile up and all keep answering swipes.
        if (::swipeActions.isInitialized) {
            swipeActions.onFragmentDestroyed()
        }
        swipeActions = SwipeActions(this, swipeTag).attachTo(recyclerView)
        swipeActions.setFilter(FeedItemFilter.unfiltered())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        uiHandler.removeCallbacksAndMessages(null)
        listAdapter?.endSelectMode()
        listAdapter = null
        // The fragment is retained, so it is not destroyed with its view: release the handler
        // here, or it stays attached to the old list (and through it the old activity).
        if (::swipeActions.isInitialized) {
            swipeActions.onFragmentDestroyed()
        }
    }

    override fun onStartSelectMode() {
        toolbar.visibility = View.GONE
        swipeActions.detach()
    }

    override fun onEndSelectMode() {
        toolbar.visibility = View.VISIBLE
        swipeActions.attachTo(recyclerView)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: FeedItemEvent) {
        val adapter = listAdapter ?: return
        for (item in event.items) {
            val pos = FeedItemUtil.indexOfItemWithId(episodes, item.id)
            if (pos >= 0) {
                episodes.removeAt(pos)
                if (shouldUpdatedItemRemainInList(item)) {
                    episodes.add(pos, item)
                    adapter.notifyItemChangedCompat(pos)
                } else {
                    adapter.notifyItemRemoved(pos)
                }
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: PlaybackPositionEvent) {
        listAdapter ?: return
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
    fun onKeyUp(event: KeyEvent) {
        if (!isAdded || !isVisible || !isMenuVisible) {
            return
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_T -> recyclerView.smoothScrollToPosition(0)
            KeyEvent.KEYCODE_B -> listAdapter?.let {
                recyclerView.smoothScrollToPosition(it.itemCount - 1)
            }
            else -> {}
        }
    }

    protected open fun shouldUpdatedItemRemainInList(item: FeedItem): Boolean {
        return true
    }

    @Subscribe(sticky = true, threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: DownloadEvent) {
        val update = event.update
        if (event.hasChangedFeedUpdateStatus(isUpdatingFeeds)) {
            onPrepareOptionsMenu(toolbar.menu)
        }
        val adapter = listAdapter
        if (adapter != null && update.mediaIds.size > 0) {
            for (mediaId in update.mediaIds) {
                val pos = FeedItemUtil.indexOfItemWithMediaId(episodes, mediaId)
                if (pos >= 0) {
                    adapter.notifyItemChangedCompat(pos)
                }
            }
        }
    }

    private fun updateUi() {
        loadItems()
        if (isUpdatingFeeds != updateRefreshMenuItemChecker.isRefreshing) {
            onPrepareOptionsMenu(toolbar.menu)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    open fun onPlayerStatusChanged(event: PlayerStatusEvent) {
        updateUi()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    open fun onUnreadItemsChanged(event: UnreadItemsUpdateEvent) {
        updateUi()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onFeedListChanged(event: FeedListUpdateEvent) {
        updateUi()
    }

    fun loadItems() {
        disposable?.dispose()
        disposable = Observable.fromCallable(
            { loadData() })
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ data: MutableList<FeedItem> ->
                if (skeleton.isSkeleton()) {
                    skeletonRecyclerDelay.showOriginal()
                }
                loadingMoreView?.visibility = View.GONE
                hasMoreItems = true
                episodes = data
                onFragmentLoaded(episodes)
                onPrepareOptionsMenu(toolbar.menu)
            }) { error: Throwable? -> Log.e(TAG, Log.getStackTraceString(error)) }
    }

    override fun backToContentTop() {
        recyclerView.scrollToPosition(5)
        recyclerView.post { recyclerView.smoothScrollToPosition(0) }
    }

    protected abstract fun loadData(): MutableList<FeedItem>

    /**
     * Load a new page of data as defined by [.page] and [.EPISODES_PER_PAGE].
     * If the number of items returned is less than [.EPISODES_PER_PAGE],
     * it will be assumed that the underlying data is exhausted
     * and this method will not be called again.
     *
     * @return The items from the next page of data
     */
    protected abstract fun loadMoreData(): MutableList<FeedItem>

    companion object {
        const val TAG = "EpisodesListFragment"
        const val PREF_NAME = "pref_episodes_listFragment"
        @JvmStatic
        protected val EPISODES_PER_PAGE = if (BuildConfig.DEBUG) 20 else 150
        private const val KEY_UP_ARROW = "up_arrow"
    }
}