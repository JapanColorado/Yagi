package dev.russell.yagi.fragment

import android.content.res.ColorStateList
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.ViewPagerBottomSheetBehavior
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import dev.russell.yagi.R
import dev.russell.yagi.activity.LockScreenActivity
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.common.extensions.textColorPrimary
import dev.russell.yagi.common.extensions.textColorSecondary
import dev.russell.yagi.common.util.MenuIconUtil
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.service.playback.PlaybackService
import dev.russell.yagi.core.util.ChapterUtils
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.TimeSpeedConverter
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.AudioplayerFragmentBinding
import dev.russell.yagi.databinding.PlayerDockBinding
import dev.russell.yagi.event.BookmarksChangedEvent
import dev.russell.yagi.event.FavoritesEvent
import dev.russell.yagi.event.FeedItemEvent
import dev.russell.yagi.event.UnreadItemsUpdateEvent
import dev.russell.yagi.event.adskip.AdSegmentsChangedEvent
import dev.russell.yagi.event.adskip.AdSkipUndoEvent
import dev.russell.yagi.event.adskip.AdSkippedEvent
import dev.russell.yagi.event.adskip.AdSkipUndoneEvent
import dev.russell.yagi.event.playback.BufferUpdateEvent
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.event.playback.PlaybackServiceEvent
import dev.russell.yagi.event.playback.SleepTimerUpdatedEvent
import dev.russell.yagi.event.playback.SpeedChangedEvent
import dev.russell.yagi.event.settings.AdSkipChangedEvent
import dev.russell.yagi.fragment.player.PlayerColors
import dev.russell.yagi.fragment.player.PlayerDock
import dev.russell.yagi.fragment.player.PlayerPage
import dev.russell.yagi.fragment.player.PlayerPagerAdapter
import dev.russell.yagi.fragment.player.PlayerTools
import dev.russell.yagi.fragment.player.WatchVideoAction
import dev.russell.yagi.menuprocess.FeedItemMenuProcess
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.playback.MediaType
import dev.russell.yagi.model.playback.Playable
import io.reactivex.Maybe
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * The player sheet. Collapsed, only the [MiniPlayerFragment] at its top edge shows. Expanded it
 * has three parts:
 *
 * - a top bar: close, "Watch video" for a video episode that is listened to, favourite, and an
 *   overflow with what is rarely needed (mark an ad, download/delete, hide, website, share);
 * - the pages ([PlayerPage]): Playing, Chapters, Transcript, Notes, Bookmarks and Up next, as
 *   tabs that can also be swiped;
 * - the control dock ([PlayerDock] and [PlayerTools]), which stays where it is on every page:
 *   the chapter, the position bar, the transport row and the labelled tools.
 *
 * In landscape the dock sits beside the pages. All colours come from the app theme
 * ([PlayerColors]); there is one player, not a choice of styles.
 *
 * [LockScreenActivity] shows the same fragment as the lock screen player: only the Playing page
 * and the dock without the tools that change the library or settings (see [setupLockScreen]),
 * with a "swipe to unlock" hint.
 */
class AudioPlayerFragment : Fragment(), Toolbar.OnMenuItemClickListener {
    private var binding: AudioplayerFragmentBinding? = null
    private var dock: PlayerDock? = null
    private var tools: PlayerTools? = null
    private var watchVideo: WatchVideoAction? = null
    private var controller: PlaybackController? = null
    private var adSkippedSnackbar: Snackbar? = null
    private var disposable: Disposable? = null
    private var media: Playable? = null
    private var pages: List<PlayerPage> = emptyList()

    private val isLockScreen: Boolean
        get() = activity is LockScreenActivity

    private val pageLifecycle = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
            if (f is DialogFragment || f is MiniPlayerFragment) {
                return
            }
            // ViewPager2 resumes exactly the page that is shown.
            adoptScrollingChild(f.view)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val binding = AudioplayerFragmentBinding.inflate(inflater, container, false)
        this.binding = binding
        val root = binding.root
        val dockBinding = PlayerDockBinding.bind(root.findViewById(R.id.player_dock))
        val tools = PlayerTools(this, dockBinding, { controller }) { showMarkAdMenuItem() }
        tools.restoreState(savedInstanceState)
        this.tools = tools
        dock = PlayerDock(
            this, dockBinding, root.findViewById(R.id.cardViewSeek), root.findViewById(R.id.txtvSeek),
            { controller }, { showPage(PlayerPage.CHAPTERS) }, tools::showAdSegmentCount
        )
        watchVideo = WatchVideoAction(this) { controller }

        binding.toolbar.setNavigationOnClickListener { collapseSheet() }
        binding.toolbar.inflateMenu(R.menu.audioplayer)
        binding.toolbar.setOnMenuItemClickListener(this)
        MenuIconUtil.showToolbarMenuIcon(binding.toolbar)

        setupPages(binding)
        applyColorsAndInsets(binding, dockBinding.root)
        if (isLockScreen) {
            setupLockScreen(binding, dockBinding, root)
        } else {
            childFragmentManager.beginTransaction()
                .replace(R.id.playerFragment, MiniPlayerFragment(), MiniPlayerFragment.TAG)
                .commit()
        }
        childFragmentManager.registerFragmentLifecycleCallbacks(pageLifecycle, false)
        return root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        childFragmentManager.unregisterFragmentLifecycleCallbacks(pageLifecycle)
        binding?.pager?.adapter = null
        binding = null
        dock = null
        tools = null
        watchVideo = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        tools?.saveState(outState)
    }

    /**
     * The sheet draws behind the system bars. Closed, what shows of it below the mini player has
     * the mini player's colour; open, the dock's panel runs down behind the navigation bar and
     * its controls stay above it. In landscape the dock is a panel of its own beside the pages.
     */
    private fun applyColorsAndInsets(binding: AudioplayerFragmentBinding, dock: View) {
        val panel = PlayerColors.panel(requireContext())
        binding.root.setBackgroundColor(panel)
        val dockPanel = binding.dockPanel
        dockPanel?.setBackgroundColor(panel)
        val dockPadding = dock.paddingBottom
        val applyInsets = { insets: WindowInsetsCompat? ->
            val navigationBar = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            when {
                // the "swipe to unlock" hint is the last thing on the lock screen
                isLockScreen -> binding.playerContent.updatePadding(bottom = navigationBar)
                dockPanel != null -> {
                    // beside the dock, the pages have to stay clear of the navigation bar as well
                    dockPanel.updatePadding(bottom = navigationBar)
                    binding.pager.updatePadding(bottom = navigationBar)
                }
                else -> dock.updatePadding(bottom = dockPadding + navigationBar)
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            // a parent may have consumed them on the way down, the window still has them
            applyInsets(ViewCompat.getRootWindowInsets(view) ?: insets)
            insets
        }
        binding.root.doOnAttach {
            applyInsets(ViewCompat.getRootWindowInsets(it))
            ViewCompat.requestApplyInsets(it)
        }
    }

    // ----- pages -----

    private fun setupPages(binding: AudioplayerFragmentBinding) {
        val context = requireContext()
        // The lock screen only plays, pauses and seeks: lists and their actions stay behind the lock.
        pages = if (isLockScreen) listOf(PlayerPage.PLAYING) else PlayerPage.values().toList()
        binding.pager.adapter = PlayerPagerAdapter(this, pages)
        binding.pager.offscreenPageLimit = 1

        val tabs = binding.playerTabs
        AppCompatResources.getDrawable(context, R.drawable.player_tab_indicator)?.let {
            tabs.setSelectedTabIndicator(it)
        }
        tabs.setSelectedTabIndicatorColor(PlayerColors.container(context))
        tabs.setTabTextColors(context.textColorSecondary(), context.textColorPrimary())
        tabs.tabRippleColor = ColorStateList.valueOf(PlayerColors.container(context))
        TabLayoutMediator(tabs, binding.pager) { tab, position ->
            tab.setText(pages[position].title)
        }.attach()
        tabs.visibility = if (pages.size > 1) View.VISIBLE else View.GONE
    }

    internal fun showPage(page: PlayerPage, smooth: Boolean = true) {
        val index = pages.indexOf(page)
        if (index >= 0) {
            binding?.pager?.setCurrentItem(index, smooth)
        }
    }

    /**
     * Makes the list of the page that is shown the one the sheet listens to: while it can scroll
     * up it scrolls, and only from its top a downward drag closes the sheet. The pages were made
     * for a dialog and switch nested scrolling off themselves, so it is switched on here.
     */
    private fun adoptScrollingChild(page: View?) {
        findScrollable(page)?.let { ViewCompat.setNestedScrollingEnabled(it, true) }
        ((activity as? MainActivity)?.bottomSheet as? ViewPagerBottomSheetBehavior<*>)?.updateScrollingChild()
    }

    private fun findScrollable(view: View?): View? {
        if (view is RecyclerView || view is NestedScrollView) {
            return view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findScrollable(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    // ----- the sheet -----

    /**
     * The sheet moved: 0 is collapsed (only the mini player shows), 1 is fully open. Called by
     * [dev.russell.yagi.activity.main.MainPlayerSheet]; the mini player fades out on the way up.
     */
    fun onSheetSlide(slideOffset: Float) {
        val binding = this.binding ?: return
        if (slideOffset <= 0f) {
            // closed: the next time it opens it starts on the Playing page
            showPage(PlayerPage.PLAYING, smooth = false)
        }
        // Hidden behind the mini player while closed, so it must not be reachable by TalkBack either.
        binding.playerContent.visibility = if (slideOffset <= 0f) View.INVISIBLE else View.VISIBLE
        val fade = ((slideOffset - MINI_FADE_START) / MINI_FADE_LENGTH).coerceIn(0f, 1f)
        binding.playerFragment.alpha = 1 - fade
        binding.playerFragment.visibility = if (fade > MINI_GONE_AT) View.GONE else View.VISIBLE
    }

    private fun collapseSheet() {
        (activity as? MainActivity)?.bottomSheet?.setState(BottomSheetBehavior.STATE_COLLAPSED)
    }

    private fun setupLockScreen(binding: AudioplayerFragmentBinding, dock: PlayerDockBinding, root: View) {
        binding.toolbar.visibility = View.GONE
        binding.playerFragment.visibility = View.GONE
        // Behind the lock nothing changes the library or the settings: no episode switching
        // (invisible, so the transport row stays centred), no effects, bookmarks or ad marking.
        // Speed and the sleep timer stay; the chapter name does not open the (absent) Chapters page.
        dock.butPrev.visibility = View.INVISIBLE
        dock.butSkip.visibility = View.INVISIBLE
        dock.toolEffects.visibility = View.GONE
        dock.toolBookmark.visibility = View.GONE
        dock.toolAds.visibility = View.GONE
        dock.txtvChapter.setOnClickListener(null)
        dock.txtvChapter.isClickable = false
        val hint = root.findViewById<View>(R.id.slide)
        hint.visibility = View.VISIBLE
        hint.translationY = UNLOCK_HINT_OFFSET
        hint.alpha = 0f
        hint.animate().translationY(0f).alpha(1f).setDuration(UNLOCK_HINT_ANIMATION_MS).start()
    }

    // ----- playback -----

    override fun onStart() {
        super.onStart()
        val controller = newPlaybackController()
        this.controller = controller
        controller.init()
        loadMediaInfo(includingChapters = false, forceReload = false)
        EventBus.getDefault().register(this)
        dock?.showSkipLengths()
    }

    override fun onStop() {
        super.onStop()
        controller?.release()
        controller = null
        dock?.stop()
        watchVideo?.dispose()
        EventBus.getDefault().unregister(this)
        disposable?.dispose()
    }

    private fun newPlaybackController(): PlaybackController {
        return object : PlaybackController(requireActivity()) {
            override fun updatePlayButtonShowsPlay(showPlay: Boolean) {
                dock?.showPlayButton(showPlay)
            }

            override fun loadMediaInfo() {
                // from the database: the service's copy of the episode keeps the favourite, rating
                // and hidden state it had when the episode started
                this@AudioPlayerFragment.loadMediaInfo(includingChapters = false, forceReload = true)
            }

            override fun onPlaybackEnd() {
                collapseSheet()
            }
        }
    }

    private fun loadMediaInfo(includingChapters: Boolean, forceReload: Boolean) {
        val controller = this.controller ?: return
        val context = context ?: return
        disposable?.dispose()
        disposable = Maybe.create<Playable> { emitter ->
            val media = controller.getMedia(forceReload)
            if (media != null) {
                if (includingChapters) {
                    ChapterUtils.loadChapters(media, context)
                }
                emitter.onSuccess(media)
            } else {
                emitter.onComplete()
            }
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ media ->
                show(media)
                if (media.chapters == null && !includingChapters) {
                    loadMediaInfo(true, forceReload)
                }
            }, { error -> Log.e(TAG, Log.getStackTraceString(error)) })
    }

    private fun show(media: Playable) {
        if (controller == null) {
            return
        }
        this.media = media
        dock?.show(media)
        tools?.show(media)
        setupOptionsMenu(media)
    }

    private fun shownItem(): FeedItem? = (media as? FeedMedia)?.item

    // ----- the top bar -----

    private fun setupOptionsMenu(media: Playable) {
        val menu = binding?.toolbar?.menu ?: return
        val item = shownItem()
        if (item != null) {
            FeedItemMenuProcess.onPrepareMenu(menu, item)
        } else {
            // A file opened from outside the library has no episode to act on.
            for (id in EPISODE_MENU_ITEMS) {
                menu.findItem(id)?.isVisible = false
            }
        }
        menu.findItem(R.id.mark_ad_item)?.isVisible = item != null
        // A video episode shows here only while it is listened to as audio only.
        menu.findItem(R.id.watch_video_item)?.isVisible =
            media.mediaType == MediaType.VIDEO && !PlaybackService.isCasting()
        showMarkAdMenuItem()
    }

    /** "Mark ad start", or "Mark ad end" once a start is set. */
    private fun showMarkAdMenuItem() {
        val item = binding?.toolbar?.menu?.findItem(R.id.mark_ad_item) ?: return
        val pending = tools?.isAdMarkPending == true
        item.setTitle(if (pending) R.string.mark_ad_end_label else R.string.mark_ad_start_label)
        item.setIcon(if (pending) R.drawable.ic_flag else R.drawable.ic_flag_outline)
    }

    override fun onMenuItemClick(menuItem: MenuItem): Boolean {
        val media = controller?.media ?: return false
        val feedItem = (media as? FeedMedia)?.item
        if (feedItem != null && FeedItemMenuProcess.onMenuItemClicked(this, menuItem.itemId, feedItem)) {
            return true
        }
        return when (menuItem.itemId) {
            R.id.watch_video_item -> {
                watchVideo?.start(media)
                true
            }
            R.id.mark_ad_item -> {
                tools?.markAd()
                true
            }
            else -> false
        }
    }

    // ----- events -----

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPositionChanged(event: PlaybackPositionEvent) {
        dock?.showPosition(event)
    }

    /** Also posted when "show time left" or "time respects speed" changes in the settings. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onUnreadItemsUpdate(@Suppress("UNUSED_PARAMETER") event: UnreadItemsUpdateEvent) {
        val controller = this.controller ?: return
        dock?.showPosition(PlaybackPositionEvent(controller.position, controller.duration))
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPlaybackServiceChanged(event: PlaybackServiceEvent) {
        if (event.action == PlaybackServiceEvent.Action.SERVICE_SHUT_DOWN) {
            collapseSheet()
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onSpeedChanged(event: SpeedChangedEvent) {
        tools?.showSpeed(event.newSpeed)
        val controller = this.controller ?: return
        dock?.showPosition(PlaybackPositionEvent(controller.position, controller.duration))
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onSleepTimerUpdate(event: SleepTimerUpdatedEvent) {
        if (event.isCancelled || event.wasJustEnabled()) {
            loadMediaInfo(includingChapters = false, forceReload = true)
        }
        tools?.onSleepTimerUpdate(event)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onBufferUpdate(event: BufferUpdateEvent) {
        dock?.showBuffering(event)
    }

    /** The favourite star shows the state in the database, which another screen may have changed. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onFavoritesChanged(@Suppress("UNUSED_PARAMETER") event: FavoritesEvent) {
        loadMediaInfo(includingChapters = false, forceReload = true)
    }

    /**
     * An episode changed in the database (download, hidden, ...): when it is the one shown,
     * re-read it so the menu shows its new state.
     */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onFeedItemEvent(event: FeedItemEvent) {
        val shown = shownItem() ?: return
        if (event.items.any { it.id == shown.id }) {
            loadMediaInfo(includingChapters = false, forceReload = true)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onAdSegmentsChanged(event: AdSegmentsChangedEvent) {
        val media = controller?.media ?: return
        val markers = dock?.markers ?: return
        if (event.feedItemId == markers.adSegmentsItemId) {
            markers.loadAdSegments(media)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onBookmarksChanged(event: BookmarksChangedEvent) {
        val media = controller?.media ?: return
        val markers = dock?.markers ?: return
        if (event.feedItemId == markers.bookmarksItemId) {
            markers.loadBookmarks(media)
        }
    }

    /** Ad skipping was switched on or off, globally or for a feed: redraw or clear the bands. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onAdSkipChanged(@Suppress("UNUSED_PARAMETER") event: AdSkipChangedEvent) {
        val media = controller?.media ?: return
        val markers = dock?.markers ?: return
        if (markers.adSegmentsItemId != 0L) {
            markers.loadAdSegments(media)
        }
    }

    /**
     * Tells the user what the service just skipped and offers to take it back. The service does
     * the seeking; this only posts the undo event so the same segment is not skipped again.
     */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onAdSkipped(event: AdSkippedEvent) {
        if (!Prefs.isAdSkipShowSnackbar) {
            return
        }
        val shownMs = TimeSpeedConverter(controller?.currentPlaybackSpeedMultiplier ?: 1f)
            .convert(event.skippedMs.toInt())
        val skipped = Converter.getDurationStringShort(shownMs, false)
        val snackbar = PlayerTools.showPlayerSnackbar(this, getString(R.string.ad_skipped_snackbar, skipped),
            PlayerTools.AD_SKIPPED_SNACKBAR_MS) ?: return
        snackbar.setAction(getString(R.string.undo)) {
            EventBus.getDefault().post(AdSkipUndoEvent(event.feedItemId, event.segmentId, event.fromMs))
        }
        adSkippedSnackbar = snackbar
    }

    /** The listener undid the skip by rewinding; the Undo offer is moot. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onAdSkipUndone(event: AdSkipUndoneEvent) {
        adSkippedSnackbar?.dismiss()
        adSkippedSnackbar = null
    }

    companion object {
        const val TAG = "AudioPlayerFragment"

        /** The mini player fades out while the sheet travels from 20 % to 40 % open. */
        private const val MINI_FADE_START = 0.2f
        private const val MINI_FADE_LENGTH = 0.2f
        private const val MINI_GONE_AT = 0.99f
        private const val UNLOCK_HINT_OFFSET = 250f
        private const val UNLOCK_HINT_ANIMATION_MS = 1500L

        /** Menu entries that need an episode of the library. */
        private val EPISODE_MENU_ITEMS = intArrayOf(
            R.id.add_to_favorites_item, R.id.remove_from_favorites_item, R.id.download, R.id.remove_item,
            R.id.hide_item, R.id.unhide_item, R.id.visit_website_item, R.id.share_item
        )
    }
}
