package dev.russell.yagi.fragment

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bumptech.glide.request.RequestOptions
import com.google.android.material.bottomsheet.BottomSheetBehavior
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.common.util.RetroUtil
import dev.russell.yagi.core.feed.util.ImageResourceUtils
import dev.russell.yagi.core.glide.ApGlideSettings
import dev.russell.yagi.core.pref.PlaybackPreferences
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.service.playback.PlaybackService
import dev.russell.yagi.core.util.TimeSpeedConverter
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.ExternalPlayerFragmentBinding
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.event.playback.PlaybackServiceEvent
import dev.russell.yagi.event.playback.SpeedChangedEvent
import dev.russell.yagi.fragment.player.PlayerColors
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.playback.Playable
import dev.russell.yagi.playback.base.PlayerStatus
import io.reactivex.Maybe
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import java.text.NumberFormat

/**
 * The mini player: the bar at the top edge of the collapsed player sheet, so at the bottom of
 * every screen while something is loaded. A thin line along its top edge shows the progress; the
 * bar itself holds the cover, the episode title over "podcast · time left", rewind and play (and
 * fast forward on tablets or with the "Extra controls" setting). A tap anywhere else opens the
 * player, or the video player for an episode that is being watched.
 */
class MiniPlayerFragment : Fragment() {
    private var binding: ExternalPlayerFragmentBinding? = null
    private var controller: PlaybackController? = null
    private var disposable: Disposable? = null
    private var feedTitle: String? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val binding = ExternalPlayerFragmentBinding.inflate(inflater, container, false)
        this.binding = binding
        val context = requireContext()
        binding.root.setBackgroundColor(PlayerColors.panel(context))
        binding.episodeProgress.setIndicatorColor(PlayerColors.accent(context))
        binding.episodeProgress.trackColor = PlayerColors.container(context)
        binding.episodeProgress.max = PROGRESS_MAX

        binding.root.setOnClickListener { openPlayer() }
        binding.butPlay.setOnClickListener { playPause() }
        binding.butRev.setOnClickListener {
            controller?.let { it.seekTo(it.position - Prefs.rewindSecs * 1000) }
        }
        binding.butFF.setOnClickListener {
            controller?.let { it.seekTo(it.position + Prefs.fastForwardSecs * 1000) }
        }
        binding.butFFFrame.visibility =
            if (RetroUtil.isTablet(context) || Prefs.showExtraMiniButtons()) View.VISIBLE else View.GONE
        return binding.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding = null
    }

    private fun openPlayer() {
        val controller = this.controller ?: return
        val media = controller.media ?: return
        if (controller.isShowingVideo) {
            startActivity(PlaybackService.getPlayerActivityIntent(activity, media))
        } else {
            // Audio, and video episodes listened to as audio only, use the player sheet.
            (activity as? MainActivity)?.bottomSheet?.setState(BottomSheetBehavior.STATE_EXPANDED)
        }
    }

    private fun playPause() {
        val controller = this.controller ?: return
        val media = controller.media
        if (media != null && controller.isShowingVideo && controller.status != PlayerStatus.PLAYING) {
            controller.playPause()
            startActivity(PlaybackService.getPlayerActivityIntent(context, media))
        } else {
            controller.playPause()
        }
    }

    private fun setupPlaybackController(): PlaybackController {
        return object : PlaybackController(requireActivity()) {
            override fun updatePlayButtonShowsPlay(showPlay: Boolean) {
                binding?.butPlay?.setIsShowPlay(showPlay)
            }

            override fun loadMediaInfo() {
                this@MiniPlayerFragment.loadMediaInfo()
            }

            override fun onPlaybackEnd() {
                (activity as? MainActivity)?.setPlayerVisible(false)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val controller = setupPlaybackController()
        this.controller = controller
        controller.init()
        loadMediaInfo()
        EventBus.getDefault().register(this)
        binding?.let {
            val numbers = NumberFormat.getInstance()
            it.txtvRev.text = numbers.format(Prefs.rewindSecs.toLong())
            it.txtvFF.text = numbers.format(Prefs.fastForwardSecs.toLong())
        }
    }

    override fun onStop() {
        super.onStop()
        controller?.release()
        controller = null
        EventBus.getDefault().unregister(this)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPositionObserverUpdate(event: PlaybackPositionEvent) {
        showProgress(event.position, event.duration)
    }

    /** The time left is shown in listening time, so it changes with the speed. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onSpeedChanged(@Suppress("UNUSED_PARAMETER") event: SpeedChangedEvent) {
        val controller = this.controller ?: return
        showProgress(controller.position, controller.duration)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPlaybackServiceChanged(event: PlaybackServiceEvent) {
        if (event.action == PlaybackServiceEvent.Action.SERVICE_SHUT_DOWN) {
            (activity as? MainActivity)?.setPlayerVisible(false)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        disposable?.dispose()
    }

    override fun onPause() {
        super.onPause()
        controller?.pause()
    }

    private fun loadMediaInfo() {
        val controller = this.controller
        if (controller == null) {
            Log.w(TAG, "loadMediaInfo was called while PlaybackController was null!")
            return
        }
        disposable?.dispose()
        disposable = Maybe.fromCallable { controller.media }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { media: Playable? -> updateUi(media) },
                { error: Throwable? -> Log.e(TAG, Log.getStackTraceString(error)) }
            ) { (activity as? MainActivity)?.setPlayerVisible(false) }
    }

    private fun updateUi(media: Playable?) {
        val binding = this.binding
        if (media == null || binding == null) {
            return
        }
        (activity as? MainActivity)?.setPlayerVisible(true)
        binding.txtvTitle.text = media.episodeTitle
        feedTitle = media.feedTitle
        showProgress(media.position, media.duration)
        val options = RequestOptions()
            .placeholder(R.drawable.ic_podcast_background_round)
            .error(R.drawable.ic_podcast_background_round)
            .diskCacheStrategy(ApGlideSettings.AP_DISK_CACHE_STRATEGY)
            .transform(CenterCrop(), RoundedCorners((COVER_RADIUS_DP * resources.displayMetrics.density).toInt()))
            .dontAnimate()
        Glide.with(this)
            .load(ImageResourceUtils.getEpisodeListImageLocation(media))
            .error(
                Glide.with(this)
                    .load(ImageResourceUtils.getFallbackImageLocation(media))
                    .apply(options)
            )
            .apply(options)
            .into(binding.imgvCover)
        if (controller?.isShowingVideo == true && isEpisodePlaying(media)) {
            (activity as? MainActivity)?.bottomSheet?.setState(BottomSheetBehavior.STATE_COLLAPSED)
        }
    }

    /**
     * While another episode starts, the controller can still hold the one played before, until it
     * is bound to the service again. If that one was a video switched to audio only, the service
     * has already forgotten the switch, so it would look like a video being watched and close the
     * sheet. Only the episode recorded as playing can do that.
     */
    private fun isEpisodePlaying(media: Playable): Boolean {
        return media !is FeedMedia || media.id == PlaybackPreferences.getCurrentlyPlayingFeedMediaId()
    }

    /** Moves the progress line and rewrites "podcast · time left" when its minute changed. */
    private fun showProgress(position: Int, duration: Int) {
        val binding = this.binding ?: return
        if (position == PlaybackService.INVALID_TIME || duration == PlaybackService.INVALID_TIME || duration <= 0) {
            binding.txtvAuthor.text = feedTitle
            return
        }
        binding.episodeProgress.progress =
            (position.toLong() * PROGRESS_MAX / duration).toInt().coerceIn(0, PROGRESS_MAX)
        val speed = controller?.currentPlaybackSpeedMultiplier ?: 1f
        val leftMs = TimeSpeedConverter(speed).convert((duration - position).coerceAtLeast(0))
        val timeLeft = timeLeftText(leftMs)
        val title = feedTitle
        val subtitle = when {
            timeLeft == null -> title.orEmpty()
            title.isNullOrBlank() -> timeLeft
            else -> getString(R.string.player_dot_separated, title, timeLeft)
        }
        if (binding.txtvAuthor.text?.toString() != subtitle) {
            binding.txtvAuthor.text = subtitle
        }
    }

    /** "12 min left" / "1 h 5 min left", rounded up to the minute; null at the very end. */
    private fun timeLeftText(leftMs: Int): String? {
        if (leftMs <= 0) {
            return null
        }
        val minutes = (leftMs + MINUTE_MS - 1) / MINUTE_MS
        return if (minutes >= 60) {
            getString(R.string.time_left_hours_minutes, minutes / 60, minutes % 60)
        } else {
            getString(R.string.time_left_minutes, minutes)
        }
    }

    companion object {
        const val TAG = "MiniPlayerFragment"
        private const val PROGRESS_MAX = 1000
        private const val MINUTE_MS = 60_000
        private const val COVER_RADIUS_DP = 10
    }
}
