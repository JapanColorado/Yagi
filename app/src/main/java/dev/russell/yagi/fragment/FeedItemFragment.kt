package dev.russell.yagi.fragment

import dev.russell.yagi.common.util.TopSnackbarUtil.showSnack
import dev.russell.yagi.R
import dev.russell.yagi.actionbuttons.*
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.core.event.DownloadEvent
import dev.russell.yagi.core.feed.util.ImageResourceUtils
import dev.russell.yagi.core.glide.ApGlideSettings
import dev.russell.yagi.core.service.download.DownloadService
import dev.russell.yagi.core.service.download.Downloader
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.DateFormatter
import dev.russell.yagi.core.util.FeedItemUtil
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.core.util.playback.Timeline
import dev.russell.yagi.databinding.FeeditemFragmentBinding
import dev.russell.yagi.event.FeedItemEvent
import dev.russell.yagi.event.PlayerStatusEvent
import dev.russell.yagi.event.UnreadItemsUpdateEvent
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.util.PlaylistPlayback
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.feed.Person
import dev.russell.yagi.model.feed.Soundbite
import dev.russell.yagi.util.PlayAtPosition
import dev.russell.yagi.view.PodcastingViews
import dev.russell.yagi.viewholder.EpisodeItemViewHolder
import android.os.Build
import android.os.Bundle
import android.text.Layout
import android.util.Log
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.core.util.Consumer
import androidx.fragment.app.Fragment
import dev.russell.yagi.theme.util.scroll.ThemedFastScroller
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import com.google.android.material.button.MaterialButton
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.apache.commons.lang3.ArrayUtils
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode


/**
 * Displays information about a FeedItem and actions: the cover, the podcast's name (opens the
 * podcast), the title and a meta line (date, duration, size, favourite, in the playlist,
 * transcript); the primary and secondary [ItemActionButton]s as one filled and one tonal button;
 * the progress; people and highlights; and the show notes. The rest of the episode's actions
 * (favourite, playlist, played state, share, ...) are in the pager's top bar.
 */
class FeedItemFragment : Fragment() {
    private var itemsLoaded = false
    private var itemId: Long = 0
    private var item: FeedItem? = null
    @Volatile
    private var webviewData: String? = null
    private var downloaderList: List<Downloader>? = null
    private var actionButton1: ItemActionButton? = null
    private var actionButton2: ItemActionButton? = null
    private var disposable: Disposable? = null
    private var sizeDisposable: Disposable? = null
    private var controller: PlaybackController? = null
    private val playDisposables = CompositeDisposable()
    /** What the people row and highlights list currently show, so a reload only rebuilds on change. */
    private var boundPersons: List<Person>? = null
    private var boundSoundbites: List<Soundbite>? = null

    /** Kept so the pending post can be cancelled when the view goes away. */
    private val hideSkeleton = Runnable {
        _binding?.skeletonLayout?.visibility = View.GONE
    }
    private var _binding: FeeditemFragmentBinding? = null
    private val feedItemListFragmentBinding: FeeditemFragmentBinding
        get() = _binding ?: error("binding accessed outside of view lifecycle")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        itemId = requireArguments().getLong(ARG_FEEDITEM)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        super.onCreateView(inflater, container, savedInstanceState)
        val layout = inflater.inflate(R.layout.feeditem_fragment, container, false)
        val binding = FeeditemFragmentBinding.bind(layout)
        _binding = binding
        binding.txtvPodcastL.setOnClickListener { v: View? -> openPodcast() }
        if (Build.VERSION.SDK_INT >= 23) {
            binding.txtvTitle.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_FULL)
        }
        ThemedFastScroller.create(binding.scrollView)
        binding.webvDescription.setTimecodeSelectedListener(Consumer { time: Int? ->
            val playbackController = controller
            val itemMedia = item?.media
            val controllerMedia = playbackController?.media
            if (time != null && itemMedia != null && controllerMedia != null
                && itemMedia.identifier == controllerMedia.identifier
            ) {
                playbackController.seekTo(time)
            } else {
                showSnack(activity, R.string.play_this_to_seek_position, Toast.LENGTH_LONG)
            }
        })
        registerForContextMenu(binding.webvDescription)
        binding.imgvCover.setOnClickListener(View.OnClickListener { v: View? -> openPodcast() })
        binding.butAction1.setOnClickListener {
            val action = actionButton1
            if (action is PlayActionButton || action is StreamActionButton || action is PlayLocalActionButton) {
                item?.let { PlaylistPlayback.onStart(requireArguments().getLong(ARG_PLAYLIST_ID), it) }
            }
            action?.onClick(activity)
        }
        binding.butAction2.setOnClickListener { actionButton2?.onClick(activity) }
        binding.skeletonLayout.showSkeleton()

        binding.webvDescription.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if (newProgress == 100) {
                    //the ScrollView nests other layouts, so the WebView takes a while to actually appear
                    _binding?.skeletonLayout?.postDelayed(hideSkeleton, 350)
                }
            }
        }
        return layout
    }

    override fun onStart() {
        super.onStart()
        EventBus.getDefault().register(this)
        val playbackController = object : PlaybackController(requireActivity()) {
            override fun loadMediaInfo() {
                // Do nothing
            }
        }
        controller = playbackController
        playbackController.init()
        load()
    }

    override fun onResume() {
        super.onResume()
        if (itemsLoaded) {
            feedItemListFragmentBinding.skeletonLayout.visibility = View.GONE
            updateAppearance()
        }
    }

    override fun onStop() {
        super.onStop()
        EventBus.getDefault().unregister(this)
        controller?.release()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        val binding = _binding
        binding?.skeletonLayout?.removeCallbacks(hideSkeleton)
        sizeDisposable?.dispose()
        disposable?.dispose()
        if (binding != null) {
            (binding.webvDescription.parent as? ViewGroup)?.removeView(binding.webvDescription)
            binding.webvDescription.destroy()
        }
        _binding = null
        boundPersons = null
        boundSoundbites = null
    }

    override fun onDestroy() {
        super.onDestroy()
        playDisposables.dispose()
    }

    private fun onFragmentLoaded() {
        val data = webviewData
        if (data != null && !itemsLoaded) {
            feedItemListFragmentBinding.webvDescription.loadDataWithBaseURL(
                "https://127.0.0.1",
                data,
                "text/html",
                "utf-8",
                "about:blank"
            )
        }
        updateAppearance()
    }

    private fun updateAppearance() {
        val item = this.item
        if (item == null) {
            Log.d(TAG, "update appearance item is null")
            return
        }
        val binding = feedItemListFragmentBinding
        binding.txtvPodcast.text = item.feed.title
        binding.txtvTitle.text = item.title
        if (item.pubDate != null) {
            val pubDateStr = DateFormatter.formatAbbrev(activity, item.pubDate)
            binding.txtvPublished.text = pubDateStr
            binding.txtvPublished.contentDescription = DateFormatter.formatForAccessibility(
                item.pubDate
            )
        }
        val duration = item.media?.duration ?: 0
        if (duration > 0) {
            binding.txtvDuration.text = Converter.getDurationStringLong(duration)
            binding.txtvDuration.contentDescription =
                Converter.getDurationStringLocalized(context, duration.toLong())
            binding.txtvDuration.visibility = View.VISIBLE
            binding.separatorDuration.visibility =
                if (binding.txtvPublished.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        } else {
            binding.txtvDuration.visibility = View.GONE
            binding.separatorDuration.visibility = View.GONE
        }
        binding.ivTranscript.visibility = if (item.hasTranscript()) View.VISIBLE else View.GONE
        bindPodcastingExtras(item)
        val options = RequestOptions()
            .error(R.drawable.ic_podcast_background_round)
            .diskCacheStrategy(ApGlideSettings.AP_DISK_CACHE_STRATEGY)
            .dontAnimate()
        Glide.with(this)
            .load(item.imageLocation)
            .error(
                Glide.with(this)
                    .load(ImageResourceUtils.getFallbackImageLocation(item))
                    .apply(options)
            )
            .apply(options)
            .centerCrop()
            .into(binding.imgvCover)
        updateButtons()
    }

    /** The people chips (the episode's own, else the podcast's) and the highlights. */
    private fun bindPodcastingExtras(item: FeedItem) {
        val binding = feedItemListFragmentBinding
        val persons = item.effectivePersons
        if (persons != boundPersons) {
            boundPersons = persons
            binding.peopleSection.visibility = if (persons.isEmpty()) View.GONE else View.VISIBLE
            PodcastingViews.bindPeople(binding.peopleRow, persons)
        }
        val soundbites = item.soundbites.orEmpty()
        if (soundbites != boundSoundbites) {
            boundSoundbites = soundbites
            binding.highlightsSection.visibility =
                if (soundbites.isEmpty() || item.media == null) View.GONE else View.VISIBLE
            PodcastingViews.bindHighlights(binding.highlightsList, soundbites) { playHighlight(it) }
        }
    }

    private fun playHighlight(soundbite: Soundbite) {
        val item = this.item ?: return
        PlayAtPosition.play({ activity }, controller, item, soundbite.startMs)
            ?.let { playDisposables.add(it) }
    }

    private var lastPosition: Int = 0

    private fun updateButtons() {
        val item = this.item ?: return // load() has not delivered yet
        val binding = feedItemListFragmentBinding
        val media = item.media
        var downloadProgress = -1
        val downloaders = downloaderList
        if (media != null && downloaders != null) {
            for (downloader in downloaders) {
                if (downloader.downloadRequest.feedfileType == FeedMedia.FEEDFILETYPE_FEEDMEDIA
                    && downloader.downloadRequest.feedfileId == media.id
                ) {
                    downloadProgress = downloader.downloadRequest.progressPercent
                }
            }
        }

        sizeDisposable?.dispose()
        sizeDisposable = EpisodeItemViewHolder.setSizeTextView(
            media, context, binding.tvItemSize, binding.separatorSize
        )
        if (media == null) {
            actionButton1 = MarkAsPlayedActionButton(item)
            actionButton2 = VisitWebsiteActionButton(item)
            binding.progbarPlayed.setVisibility(View.GONE)
        } else {
            actionButton1 = if (FeedItemUtil.isCurrentlyPlaying(media)) {
                PauseActionButton(item)
            } else if (item.feed.isLocalFeed) {
                PlayLocalActionButton(item)
            } else if (media.isDownloaded) {
                PlayActionButton(item)
            } else {
                StreamActionButton(item)
            }
            actionButton2 = if (DownloadService.isDownloadingFile(media.download_url)) {
                CancelDownloadActionButton(item)
            } else if (!media.isDownloaded) {
                DownloadActionButton(item)
            } else {
                DeleteActionButton(item)
            }

            if (FeedItemUtil.isPlaying(media) || item.isInProgress) {
                if (lastPosition == 0) {
                    //use the most recent position; after a pause, re-reading it from the item gives a stale value
                    lastPosition = media.getPosition()
                }
                val progress: Int = (100.0 * lastPosition / media.getDuration()).toInt()
                binding.progbarPlayed.setProgress(progress)
                binding.progbarPlayed.setVisibility(View.VISIBLE)
            } else {
                binding.progbarPlayed.setVisibility(View.GONE)
            }
        }

        val secondary = actionButton2
        bindActionButton(binding.butAction1, actionButton1, -1)
        bindActionButton(
            binding.butAction2, secondary,
            if (secondary is CancelDownloadActionButton) downloadProgress else -1
        )
        binding.actions.visibility =
            if (binding.butAction1.visibility == View.GONE && binding.butAction2.visibility == View.GONE) {
                View.GONE
            } else {
                View.VISIBLE
            }

        binding.ivInPlaylist.visibility =
            if (item.isTagged(FeedItem.TAG_QUEUE)) View.VISIBLE else View.GONE
        binding.ivFavorite.visibility =
            if (item.isTagged(FeedItem.TAG_FAVORITE)) View.VISIBLE else View.GONE
    }

    /**
     * Shows [action] on [button] (its label and icon), or hides the button when the action does
     * not apply. [progressPercent] (0 to 100, -1 for none) follows the label of a running download.
     */
    private fun bindActionButton(button: MaterialButton, action: ItemActionButton?, progressPercent: Int) {
        if (action == null || action.isVisibility != View.VISIBLE) {
            button.visibility = View.GONE
            return
        }
        val label = getString(action.label)
        button.text = if (progressPercent >= 0) "$label · $progressPercent%" else label
        button.contentDescription = label
        // the delete action's own icon is the "downloaded" tick of the list rows
        button.setIconResource(if (action is DeleteActionButton) R.drawable.ic_delete else action.drawable)
        button.visibility = View.VISIBLE
    }

    override fun onContextItemSelected(item: MenuItem): Boolean {
        val binding = _binding ?: return false
        return binding.webvDescription.onContextItemSelected(item)
    }

    private fun openPodcast() {
        val item = this.item ?: return

        val fragment: Fragment = FeedItemlistFragment.newInstance(item.feedId)
        (requireActivity() as MainActivity).loadChildFragment(fragment)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: FeedItemEvent) {
        val currentId = this.item?.id ?: return
        for (item in event.items) {
            if (currentId == item.id) {
                load()
                return
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: PlaybackPositionEvent) {
        if (FeedItemUtil.isCurrentlyPlaying(item?.getMedia())) {
            lastPosition = event.position
            _binding?.progbarPlayed?.setProgress(
                (100.0 * lastPosition / event.duration).toInt()
            )
        }
    }

    @Subscribe(sticky = true, threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: DownloadEvent) {
        val update = event.update
        downloaderList = update.downloaders
        val mediaId = item?.media?.id ?: return
        if (ArrayUtils.contains(update.mediaIds, mediaId)) {
            if (itemsLoaded && activity != null) {
                updateButtons()
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPlayerStatusChanged(event: PlayerStatusEvent?) {
        updateButtons()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onUnreadItemsChanged(event: UnreadItemsUpdateEvent?) {
        load()
    }

    private fun load() {
        disposable?.dispose()
        if (!itemsLoaded) {
            _binding?.skeletonLayout?.showSkeleton()
        }
        disposable = Observable.fromCallable { loadInBackground() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ result: FeedItem? ->
                item = result
                onFragmentLoaded()
                itemsLoaded = true
            }) { error: Throwable? -> Log.e(TAG, Log.getStackTraceString(error)) }
    }

    private fun loadInBackground(): FeedItem? {
        val feedItem = DBReader.getFeedItem(itemId)
        val context = context
        if (feedItem != null && context != null) {
            val duration = feedItem.media?.duration ?: Int.MAX_VALUE
            DBReader.loadDescriptionOfFeedItem(feedItem)
            DBReader.loadPodcastingExtrasOfFeedItem(feedItem)
            if (webviewData == null) {
                // Only the first load shows the notes (see onFragmentLoaded). Every played-state
                // change anywhere reloads this page, and re-rendering the HTML each time was
                // work thrown away.
                val t = Timeline(context, feedItem.description, duration)
                webviewData = t.processShownotes()
            }
        }
        return feedItem
    }

    companion object {
        private const val TAG = "ItemFragment"
        private const val ARG_FEEDITEM = "feeditem"
        private const val ARG_PLAYLIST_ID = "playlist_id"

        /**
         * Creates a new instance of an ItemFragment
         *
         * @param feeditem   The ID of the FeedItem to show
         * @param playlistId The playlist it was opened from, if any
         * @return The ItemFragment instance
         */
        @JvmStatic
        fun newInstance(feeditem: Long, playlistId: Long): FeedItemFragment {
            val fragment = FeedItemFragment()
            val args = Bundle()
            args.putLong(ARG_FEEDITEM, feeditem)
            args.putLong(ARG_PLAYLIST_ID, playlistId)
            fragment.arguments = args
            return fragment
        }
    }
}
