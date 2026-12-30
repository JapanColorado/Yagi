package dev.russell.yagi.fragment.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import android.widget.Toast
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.FitCenter
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bumptech.glide.request.RequestOptions
import dev.russell.yagi.R
import dev.russell.yagi.activity.LockScreenActivity
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.fragment.AudioPlayerFragment
import dev.russell.yagi.fragment.FeedItemlistFragment
import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.common.extensions.textColorPrimary
import dev.russell.yagi.common.util.TopSnackbarUtil
import dev.russell.yagi.core.feed.util.ImageResourceUtils
import dev.russell.yagi.core.glide.ApGlideSettings
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.service.playback.EpisodeFinisher
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.core.storage.UpNext
import dev.russell.yagi.core.util.ChapterUtils
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.PlayerNowPlayingPageBinding
import dev.russell.yagi.dialog.PlaylistDialogs
import dev.russell.yagi.event.FeedItemEvent
import dev.russell.yagi.event.RatingsChangedEvent
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.playback.Playable
import dev.russell.yagi.model.feed.EmbeddedChapterImage
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.util.SortOrderNames
import io.reactivex.Completable
import io.reactivex.Maybe
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * The player's Playing page: the cover (or the picture of the chapter being played), the episode
 * title, the podcast's name and four one-tap actions for the episode: thumbs up, thumbs down,
 * add to a playlist, and "mark played and play next". Under them it says what plays next and why;
 * a tap there opens the Up next page, and its button passes that episode over.
 *
 * A tap on the cover plays or pauses, a tap on the title shows it in full (long titles do not fit
 * here), a tap on the podcast's name opens the podcast; a long press on either text copies it.
 * Tiles that do not apply (a file that is not an episode) are dimmed, never hidden.
 */
class NowPlayingPageFragment : Fragment() {
    private var binding: PlayerNowPlayingPageBinding? = null
    private var controller: PlaybackController? = null
    private var disposable: Disposable? = null
    private var media: Playable? = null
    private var displayedChapterIndex = NO_CHAPTER
    private val upNextLoader = UpNextLoader { playingItemId, upNext -> showUpNext(playingItemId, upNext) }

    /** Whether the page is tall enough to have the up next row next to a cover worth seeing. */
    private var hasRoomForUpNext = false

    /** Not disposed with the page: leaving it must not stop the bookkeeping halfway. */
    private var finishDisposable: Disposable? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val binding = PlayerNowPlayingPageBinding.inflate(inflater, container, false)
        this.binding = binding
        val context = requireContext()
        binding.imgvCover.setOnClickListener { controller?.playPause() }

        binding.txtvPodcastTitle.setTextColor(PlayerColors.accent(context))

        val tiles = binding.playerTiles
        val container = ColorStateList.valueOf(PlayerColors.container(context))
        for (tile in listOf(tiles.tileRateUp, tiles.tileRateDown, tiles.tilePlaylist, tiles.tileDone)) {
            ViewCompat.setBackgroundTintList(tile, container)
        }
        tiles.tileRateUp.setOnClickListener { rate(FeedItem.RATING_UP) }
        tiles.tileRateDown.setOnClickListener { rate(FeedItem.RATING_DOWN) }
        tiles.tilePlaylist.setOnClickListener {
            shownItem()?.let { PlaylistDialogs.addToPlaylist(requireActivity(), longArrayOf(it.id)) }
        }
        tiles.tileDone.setOnClickListener { markPlayedAndPlayNext() }
        // The lock screen only plays, pauses and seeks.
        tiles.root.visibility = if (activity is LockScreenActivity) View.GONE else View.VISIBLE
        ViewCompat.setBackgroundTintList(binding.upNextRow, container)
        binding.upNextRow.setOnClickListener {
            (parentFragment as? AudioPlayerFragment)?.showPage(PlayerPage.UP_NEXT)
        }
        binding.root.addOnLayoutChangeListener { page, _, _, _, _, _, _, _, _ ->
            val hasRoom = page.height >= MIN_HEIGHT_FOR_UP_NEXT_DP * resources.displayMetrics.density
            if (hasRoom != hasRoomForUpNext) {
                hasRoomForUpNext = hasRoom
                // after this layout pass, which the row would change
                page.post { showUpNextRow() }
            }
        }
        return binding.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding = null
        hasRoomForUpNext = false
    }

    override fun onStart() {
        super.onStart()
        val controller = object : PlaybackController(requireActivity()) {
            override fun loadMediaInfo() {
                // from the database, as in AudioPlayerFragment: the service's copy has stale ratings
                this@NowPlayingPageFragment.loadMediaInfo(false, forceReload = true)
                upNextLoader.load()
            }
        }
        this.controller = controller
        controller.init()
        loadMediaInfo(false)
        upNextLoader.start()
        EventBus.getDefault().register(this)
    }

    override fun onStop() {
        super.onStop()
        upNextLoader.stop()
        disposable?.dispose()
        controller?.release()
        controller = null
        EventBus.getDefault().unregister(this)
    }

    private fun loadMediaInfo(includingChapters: Boolean, forceReload: Boolean = false) {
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
        }.subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ media ->
                this.media = media
                show(media)
                if (media.chapters == null && !includingChapters) {
                    loadMediaInfo(true)
                }
            }, { error -> Log.e(TAG, Log.getStackTraceString(error)) })
    }

    private fun show(media: Playable) {
        val binding = this.binding ?: return
        val feedItem = shownItem()
        binding.txtvPodcastTitle.text = media.feedTitle?.trim().orEmpty()
        binding.txtvPodcastTitle.visibility =
            if (media.feedTitle.isNullOrBlank()) View.INVISIBLE else View.VISIBLE
        // The name leads to the podcast (shown by the chevron), except from the lock screen.
        val opensPodcast = feedItem != null && activity is MainActivity
        if (feedItem != null && opensPodcast) {
            val feedId = feedItem.feedId
            binding.txtvPodcastTitle.setOnClickListener {
                // on top of the page the user was on, so Back returns there
                val main = activity as? MainActivity ?: return@setOnClickListener
                main.bottomSheet.setState(BottomSheetBehavior.STATE_COLLAPSED)
                main.loadChildFragment(FeedItemlistFragment.newInstance(feedId))
            }
        } else {
            binding.txtvPodcastTitle.setOnClickListener(null)
            binding.txtvPodcastTitle.isClickable = false
        }
        binding.txtvPodcastTitle.setCompoundDrawablesRelativeWithIntrinsicBounds(
            null, null, if (opensPodcast) chevron() else null, null
        )
        binding.txtvPodcastTitle.setOnLongClickListener { copyText(media.feedTitle) }
        binding.txtvEpisodeTitle.text = media.episodeTitle
        binding.txtvEpisodeTitle.setOnLongClickListener { copyText(media.episodeTitle) }
        binding.txtvEpisodeTitle.setOnClickListener { showFullTitle(media) }
        displayedChapterIndex = ChapterUtils.getCurrentChapterIndex(media, media.position)
        showCover(media)
        showTiles()
    }

    private fun chevron(): Drawable? {
        val context = context ?: return null
        val icon = AppCompatResources.getDrawable(context, R.drawable.ic_round_keyboard_arrow_right_24)
            ?: return null
        return DrawableCompat.wrap(icon.mutate()).also { DrawableCompat.setTint(it, PlayerColors.accent(context)) }
    }

    /** Shows the episode's state on the tiles: its rating, and whether there is an episode at all. */
    private fun showTiles() {
        val tiles = binding?.playerTiles ?: return
        val context = context ?: return
        val item = shownItem()
        val isEpisode = item != null
        val rating = item?.rating ?: FeedItem.RATING_NONE
        val accent = PlayerColors.accent(context)
        val normal = context.textColorPrimary()

        val up = rating == FeedItem.RATING_UP
        tiles.imgRateUp.setImageResource(if (up) R.drawable.ic_thumb_up else R.drawable.ic_thumb_up_outline)
        ImageViewCompat.setImageTintList(tiles.imgRateUp, ColorStateList.valueOf(if (up) accent else normal))
        tiles.txtvRateUp.setTextColor(if (up) accent else normal)
        ViewCompat.setStateDescription(tiles.tileRateUp, if (up) getString(R.string.rated_up_label) else null)

        val down = rating == FeedItem.RATING_DOWN
        tiles.imgRateDown.setImageResource(if (down) R.drawable.ic_thumb_down else R.drawable.ic_thumb_down_outline)
        ImageViewCompat.setImageTintList(tiles.imgRateDown, ColorStateList.valueOf(if (down) accent else normal))
        tiles.txtvRateDown.setTextColor(if (down) accent else normal)
        ViewCompat.setStateDescription(tiles.tileRateDown, if (down) getString(R.string.rated_down_label) else null)

        for (tile in listOf(tiles.tileRateUp, tiles.tileRateDown, tiles.tilePlaylist, tiles.tileDone)) {
            tile.isEnabled = isEpisode
            tile.alpha = if (isEpisode) 1f else DISABLED_ALPHA
        }
    }

    /** The row is not on the lock screen, which only plays, pauses and seeks. */
    private fun showUpNextRow() {
        binding?.upNextRow?.visibility =
            if (hasRoomForUpNext && activity !is LockScreenActivity) View.VISIBLE else View.GONE
    }

    private fun showUpNext(playingItemId: Long, upNext: UpNext) {
        val binding = this.binding ?: return
        val next = if (Prefs.isFollowQueue) upNext.first() else null
        binding.butNotThisOne.visibility = if (next == null) View.GONE else View.VISIBLE
        if (next == null) {
            binding.txtvUpNextWhy.setText(R.string.player_tab_up_next)
            binding.txtvUpNextTitle.setText(
                if (Prefs.isFollowQueue) R.string.up_next_empty else R.string.up_next_off
            )
        } else {
            binding.txtvUpNextWhy.text =
                getString(R.string.player_dot_separated, getString(R.string.player_tab_up_next), whyNext(upNext))
            binding.txtvUpNextTitle.text = next.title
            binding.butNotThisOne.setOnClickListener {
                DBWriter.passOverNext(requireContext().applicationContext, playingItemId)
            }
        }
        showUpNextRow()
    }

    /** Where the next episode comes from: the queue, the playlist, or the podcast and its sort. */
    private fun whyNext(upNext: UpNext): String {
        val listId = if (upNext.queue.isEmpty()) upNext.sourceListId() else Playlist.QUEUE_ID
        val name = if (upNext.queue.isEmpty()) upNext.sourceName.orEmpty() else getString(R.string.queue_label)
        return when {
            listId == Playlist.NO_PLAYLIST -> getString(
                R.string.player_dot_separated, name, SortOrderNames.of(requireContext(), upNext.sourceSort)
            )
            PlaybackOrder.isShuffled(listId) ->
                getString(R.string.player_dot_separated, name, getString(R.string.shuffled_label))
            else -> name
        }
    }

    private fun shownItem(): FeedItem? = (media as? FeedMedia)?.item

    /** One tap sets the rating; tapping the rating an episode already has clears it. */
    private fun rate(rating: Int) {
        val item = shownItem() ?: return
        val newRating = if (item.rating == rating) FeedItem.RATING_NONE else rating
        item.rating = newRating
        DBWriter.setItemsRating(newRating, item.id)
        showTiles()
    }

    /**
     * Ends the episode as played out and goes on with the next one, through the service when it
     * runs (it does the same as when the episode ends by itself), else here.
     */
    private fun markPlayedAndPlayNext() {
        val media = this.media as? FeedMedia ?: return
        if (media.item == null) {
            return
        }
        val context = requireContext()
        if (EpisodeFinisher.serviceRunning()) {
            EpisodeFinisher.finishInService(context)
        } else {
            val appContext = context.applicationContext
            finishDisposable = Completable
                .fromAction { EpisodeFinisher.finishWithoutService(appContext, media) }
                .subscribeOn(Schedulers.io())
                .subscribe({ }, { error -> Log.e(TAG, "could not finish the episode", error) })
        }
        TopSnackbarUtil.showSnack(activity, getString(R.string.marked_as_played_label), Toast.LENGTH_SHORT)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPositionChanged(event: PlaybackPositionEvent) {
        val media = this.media ?: return
        val index = ChapterUtils.getCurrentChapterIndex(media, event.position)
        if (index != displayedChapterIndex) {
            displayedChapterIndex = index
            showCover(media)
        }
    }

    /** The episode changed in the database (rating, favourite, ...): re-read it. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onFeedItemEvent(event: FeedItemEvent) {
        val shown = shownItem() ?: return
        if (event.items.any { it.id == shown.id }) {
            loadMediaInfo(false, forceReload = true)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onRatingsChanged(@Suppress("UNUSED_PARAMETER") event: RatingsChangedEvent) {
        loadMediaInfo(false, forceReload = true)
    }

    /** The picture of the chapter being played when it has one, else the episode's cover. */
    private fun showCover(media: Playable) {
        val binding = this.binding ?: return
        val options = RequestOptions()
            .diskCacheStrategy(ApGlideSettings.AP_DISK_CACHE_STRATEGY)
            .dontAnimate()
            .transform(FitCenter(), RoundedCorners((COVER_RADIUS_DP * resources.displayMetrics.density).toInt()))
        val cover = Glide.with(this)
            .load(media.imageLocation)
            .error(
                Glide.with(this)
                    .load(ImageResourceUtils.getFallbackImageLocation(media))
                    .apply(options)
            )
            .apply(options)
        val chapters = media.chapters
        val index = displayedChapterIndex
        if (chapters == null || index < 0 || index >= chapters.size
            || TextUtils.isEmpty(chapters[index].imageUrl)
        ) {
            cover.into(binding.imgvCover)
        } else {
            Glide.with(this)
                .load(EmbeddedChapterImage.getModelFor(media, index))
                .apply(options)
                .thumbnail(cover)
                .error(cover)
                .into(binding.imgvCover)
        }
    }

    private fun copyText(text: String?): Boolean {
        if (text.isNullOrEmpty()) {
            return false
        }
        ContextCompat.getSystemService(requireContext(), ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Yagi", text))
        // Android 13 and later show their own confirmation.
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            TopSnackbarUtil.showSnack(activity, getString(R.string.copied_to_clipboard), Toast.LENGTH_SHORT)
        }
        return true
    }

    private fun showFullTitle(media: Playable) {
        val dialog = AccentMaterialDialog(requireContext(), R.style.MaterialAlertDialogTheme)
            .setTitle(media.feedTitle)
            .setMessage(media.episodeTitle)
            .setPositiveButton(R.string.close_label, null)
            .setNeutralButton(android.R.string.copy) { _, _ -> copyText(media.episodeTitle) }
            .show()
        dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }

    private companion object {
        const val TAG = "NowPlayingPageFragment"
        const val NO_CHAPTER = -1
        const val DISABLED_ALPHA = 0.38f
        const val COVER_RADIUS_DP = 24
        const val MIN_HEIGHT_FOR_UP_NEXT_DP = 400
    }
}
