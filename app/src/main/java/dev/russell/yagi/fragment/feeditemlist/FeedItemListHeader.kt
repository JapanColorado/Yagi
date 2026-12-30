package dev.russell.yagi.fragment.feeditemlist

import dev.russell.yagi.common.util.Timber
import dev.russell.yagi.MyApp.Companion.runOnUiThread
import dev.russell.yagi.R
import dev.russell.yagi.core.glide.ApGlideSettings
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.DBTasks
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.dialog.RemoveFeedDialog.OnFeedRemovedListener
import dev.russell.yagi.dialog.RemoveFeedDialog.show
import dev.russell.yagi.menuprocess.FeedMenuProcess
import dev.russell.yagi.model.feed.Feed
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.view.SeriesDetailInfoView
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import dev.russell.yagi.util.PlayAtPosition
import dev.russell.yagi.util.PlaylistPlayback
import dev.russell.yagi.util.SortOrderNames
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import com.google.android.material.button.MaterialButton
import io.reactivex.Maybe
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers

/**
 * Owns the header of [dev.russell.yagi.fragment.FeedItemlistFragment] (layout/feeditemlist_header):
 * the cover, title and author; the tiles (Subscribe/Subscribed with the remove confirmation,
 * About, Filter, Settings); the [SeriesDetailInfoView] with the description, which a preview shows
 * collapsed and "About" opens in full; and the information banner, which shows one notice at a
 * time: the last refresh failed (with Retry), the episodes are filtered (with Clear filter), or
 * updates are off; the continue button, which plays the podcast from where the listener left it;
 * and the sort button, which names the order the page shows and the podcast plays in. It never
 * reads the fragment's state directly: the feed it renders is supplied through the `currentFeed`
 * provider, and it hands back only the actions that belong to the page (filter, settings, sort)
 * and the navigation after a feed was removed.
 */
internal class FeedItemListHeader(
    private val fragment: Fragment,
    root: View,
    private val currentFeed: () -> Feed?,
    private val onFilter: () -> Unit,
    private val onSettings: () -> Unit,
    private val onSort: () -> Unit,
    private val onFeedRemoved: () -> Unit
) {
    private val txtvTitle: TextView = root.findViewById(R.id.txtvTitle)
    private val txtvAuthor: TextView = root.findViewById(R.id.txtvAuthor)
    private val imgvCover: ImageView = root.findViewById(R.id.imgvCover)

    /** The cover row; once it has scrolled away the top bar shows the podcast's name. */
    val coverRow: View = root.findViewById(R.id.headerTop)

    private val tileSubscribe: View = root.findViewById(R.id.tileSubscribe)
    private val imgSubscribe: ImageView = root.findViewById(R.id.imgSubscribe)
    private val txtvSubscribe: TextView = root.findViewById(R.id.txtvSubscribe)
    private val tileAbout: View = root.findViewById(R.id.tileAbout)
    private val tileFilter: View = root.findViewById(R.id.tileFilter)
    private val imgFilter: ImageView = root.findViewById(R.id.imgFilter)
    private val tileSettings: View = root.findViewById(R.id.tileSettings)

    private val detailInfoView: SeriesDetailInfoView = root.findViewById(R.id.detailInfoView)

    private val butContinue: MaterialButton = root.findViewById(R.id.butContinue)
    private val butSort: MaterialButton = root.findViewById(R.id.butSort)
    private var continueDisposable: Disposable? = null

    private val infoBanner: View = root.findViewById(R.id.infoBanner)
    private val infoBannerIcon: ImageView = root.findViewById(R.id.infoBannerIcon)
    private val infoBannerText: TextView = root.findViewById(R.id.infoBannerText)
    private val infoBannerButton: TextView = root.findViewById(R.id.infoBannerButton)

    /** Set when the podcast address could not be found; shown in place of "last refresh failed". */
    private var feedUrlFailure = false

    /** The subscription state the about panel was last set up for; null before the first load. */
    private var aboutSetUpForSubscribed: Boolean? = null

    private var highlightDisposable: Disposable? = null
    private val playDisposables = CompositeDisposable()

    init {
        imgvCover.setOnClickListener { openAbout() }
        tileAbout.setOnClickListener { openAbout() }
        tileFilter.setOnClickListener { onFilter() }
        tileSettings.setOnClickListener { onSettings() }
        butSort.setOnClickListener { onSort() }
        butContinue.setOnClickListener {
            val activity = fragment.activity ?: return@setOnClickListener
            currentFeed()?.let { playDisposables.add(PlaylistPlayback.playPodcast(activity, it.id)) }
        }
        tileSubscribe.setOnClickListener {
            val feed = currentFeed() ?: return@setOnClickListener
            if (feed.isSubscribed) {
                show(fragment.requireContext(), feed, object : OnFeedRemovedListener {
                    override fun onFeedRemoved() {
                        this@FeedItemListHeader.onFeedRemoved()
                    }
                })
            } else {
                DBWriter.subscribeFeed(feed, fragment.requireContext())
            }
        }
        detailInfoView.setOnExpandedChangedListener { updateAboutTile() }
    }

    fun setEpisodesLoaded(loaded: Boolean) {
        detailInfoView.setEpisodesLoaded(loaded)
    }

    /**
     * For a podcast being previewed (not subscribed), offers to play the first highlight of its
     * newest episode that has any, so the show can be sampled before subscribing. Hidden for
     * subscribed and local podcasts and when no episode has highlights.
     */
    fun loadHighlight() {
        highlightDisposable?.dispose()
        val feed = currentFeed()
        if (feed == null || feed.id <= 0 || feed.isSubscribed || feed.isLocalFeed) {
            detailInfoView.setHighlight(null, null)
            return
        }
        highlightDisposable = Maybe.fromCallable<FeedItem> { DBReader.getNewestItemWithSoundbites(feed.id) }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { item: FeedItem ->
                    val soundbite = item.soundbites?.firstOrNull()
                    if (soundbite == null || item.media == null) {
                        detailInfoView.setHighlight(null, null)
                    } else {
                        detailInfoView.setHighlight(soundbite) {
                            PlayAtPosition.play({ fragment.activity }, null, item, soundbite.startMs)
                                ?.let { playDisposables.add(it) }
                        }
                    }
                },
                { error: Throwable -> Log.e(TAG, "could not load a highlight", error) },
                { detailInfoView.setHighlight(null, null) }
            )
    }

    /**
     * The continue button: "Continue" with the episode the listener is at or the one after it,
     * "Play" with the first one for a podcast they have not started, and gone when nothing is
     * left to play. A preview has none.
     */
    private fun loadContinue(feed: Feed) {
        continueDisposable?.dispose()
        if (feed.id <= 0 || !feed.isSubscribed) {
            butContinue.visibility = View.GONE
            return
        }
        continueDisposable = Maybe.fromCallable<FeedItem> { PlaybackOrder.continuePodcast(feed.id) }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { item: FeedItem ->
                    val started = (item.media?.position ?: 0) > 0 || feed.items?.any { it.isPlayed } == true
                    butContinue.text = fragment.getString(
                        if (started) R.string.continue_episode else R.string.play_episode, item.title.orEmpty()
                    )
                    butContinue.visibility = View.VISIBLE
                },
                { error: Throwable -> Log.e(TAG, "could not find the episode to go on with", error) },
                { butContinue.visibility = View.GONE }
            )
    }

    /** Stops pending loads; called when the fragment's view goes away. */
    fun release() {
        continueDisposable?.dispose()
        highlightDisposable?.dispose()
        playDisposables.clear()
    }

    /** The feed is stored, so it can be subscribed to (or removed). */
    fun showSubscribeButton() {
        tileSubscribe.visibility = View.VISIBLE
    }

    fun showFeedUrlFailure() {
        feedUrlFailure = true
        refreshBanner(currentFeed())
    }

    /**
     * Refresh the header: feed title, image, tiles and the banner.
     */
    fun refresh() {
        val feed = currentFeed()
        if (feed == null) {
            Log.e(TAG, "Unable to refresh header view")
            refreshBanner(null)
            return
        }
        loadFeedImage(feed)
        txtvTitle.text = feed.title
        txtvAuthor.text = feed.author
        txtvAuthor.visibility = if (feed.author.isNullOrEmpty()) View.GONE else View.VISIBLE
        setSubscribed(feed.isSubscribed)
        tileSettings.visibility = if (feed.isSubscribed) View.VISIBLE else View.GONE
        val filtered = isFiltered(feed)
        tileFilter.isSelected = filtered
        imgFilter.setImageResource(if (filtered) R.drawable.ic_filter_disable else R.drawable.ic_filter)
        refreshBanner(feed)
        butSort.text = SortOrderNames.of(fragment.requireContext(), feed.sortOrder)
        loadContinue(feed)
    }

    private fun setSubscribed(subscribed: Boolean) {
        tileSubscribe.isSelected = subscribed
        imgSubscribe.setImageResource(if (subscribed) R.drawable.ic_round_check_24 else R.drawable.ic_add)
        txtvSubscribe.setText(if (subscribed) R.string.podcast_tile_subscribed else R.string.subscribe_label)
        tileSubscribe.contentDescription = fragment.getString(
            if (subscribed) R.string.remove_feed_label else R.string.subscribe_label
        )
    }

    private fun isFiltered(feed: Feed): Boolean = !feed.itemFilter?.values.isNullOrEmpty()

    /** One notice at a time, the most pressing first. */
    private fun refreshBanner(feed: Feed?) {
        when {
            feedUrlFailure -> showBanner(R.drawable.ic_round_error_outline_24, R.string.null_value_podcast_error)
            feed == null -> hideBanner()
            feed.hasLastUpdateFailed() -> showBanner(
                R.drawable.ic_round_error_outline_24, R.string.refresh_failed_msg,
                if (feed.id > 0) R.string.retry_label else 0
            ) { DBTasks.forceRefreshFeed(fragment.requireContext(), feed, true) }
            isFiltered(feed) -> showBanner(
                R.drawable.ic_filter, R.string.filtered_label, R.string.clear_filter_label
            ) { FeedMenuProcess.clearFilter(feed) }
            feed.preferences != null && !feed.preferences.keepUpdated -> showBanner(
                R.drawable.ic_refresh, R.string.updates_disabled_label,
                if (feed.isSubscribed) R.string.settings_label else 0
            ) { onSettings() }
            else -> hideBanner()
        }
    }

    private fun showBanner(
        @DrawableRes icon: Int,
        @StringRes text: Int,
        @StringRes action: Int = 0,
        onAction: (() -> Unit)? = null
    ) {
        infoBannerIcon.setImageResource(icon)
        infoBannerText.setText(text)
        if (action != 0 && onAction != null) {
            infoBannerButton.setText(action)
            infoBannerButton.setOnClickListener { onAction() }
            infoBannerButton.visibility = View.VISIBLE
        } else {
            infoBannerButton.setOnClickListener(null)
            infoBannerButton.visibility = View.GONE
        }
        infoBanner.visibility = View.VISIBLE
    }

    private fun hideBanner() {
        infoBanner.visibility = View.GONE
    }

    private fun loadFeedImage(feed: Feed) {
        Glide.with(fragment)
            .load(feed.imageUrl)
            .apply(
                RequestOptions()
                    .placeholder(R.drawable.ic_podcast_background_round)
                    .error(R.drawable.ic_podcast_background_round)
                    .diskCacheStrategy(ApGlideSettings.AP_DISK_CACHE_STRATEGY)
                    .centerCrop()
                    .dontAnimate()
            )
            .into(imgvCover)
    }

    /**
     * Sets up the about panel for the loaded feed. A preview shows the description collapsed, a
     * subscribed podcast hides it until "About"; that default is applied when the feed first loads
     * and when it is subscribed or removed, so reloads keep what the user opened.
     */
    fun initDetailView() {
        runOnUiThread({
            val ctx = fragment.getContext()
            if (ctx == null) {
                //entered from a home screen shortcut: the item gets loaded twice (one recent, one current), which leaves this null and makes neither RxJava branch run afterwards (reason unknown)
                Timber.e(" loadItems break getContext() == null")
                return@runOnUiThread
            }
            val activity = fragment.activity ?: return@runOnUiThread
            val feed = currentFeed() ?: return@runOnUiThread
            setSubscribed(feed.isSubscribed)
            if (feed.isLocalFeed) {
                tileAbout.visibility = View.GONE
                detailInfoView.visibility = View.GONE
                return@runOnUiThread
            }
            tileAbout.visibility = View.VISIBLE
            detailInfoView.setData(feed, activity)
            if (aboutSetUpForSubscribed != feed.isSubscribed) {
                aboutSetUpForSubscribed = feed.isSubscribed
                detailInfoView.visibility = if (feed.isSubscribed) View.GONE else View.VISIBLE
                detailInfoView.setExpanded(false)
            }
            updateAboutTile()
        })
    }

    /**
     * "About": a preview's collapsed description opens in full and closes again; a subscribed
     * podcast's about panel appears in full and goes away again.
     */
    fun openAbout() {
        val feed = currentFeed() ?: return
        if (feed.isLocalFeed || !detailInfoView.isAllDataLoaded) {
            return
        }
        if (feed.isSubscribed) {
            if (detailInfoView.visibility == View.VISIBLE) {
                detailInfoView.visibility = View.GONE
            } else {
                detailInfoView.visibility = View.VISIBLE
                detailInfoView.setExpanded(true)
            }
            updateAboutTile()
        } else {
            detailInfoView.setExpanded(!detailInfoView.isExpanded)
        }
    }

    private fun updateAboutTile() {
        tileAbout.isSelected =
            detailInfoView.visibility == View.VISIBLE && detailInfoView.isExpanded
    }

    private companion object {
        private const val TAG = "ItemlistFragment"
    }
}
