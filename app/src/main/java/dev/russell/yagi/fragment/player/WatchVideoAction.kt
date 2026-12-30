package dev.russell.yagi.fragment.player

import android.util.Log
import androidx.fragment.app.Fragment
import com.google.android.material.bottomsheet.BottomSheetBehavior
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.core.feed.util.VideoModeUtils
import dev.russell.yagi.core.service.playback.PlaybackService
import dev.russell.yagi.core.util.NetworkUtils
import dev.russell.yagi.core.util.VideoStreamCheck
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.dialog.UseStreamConfirmDialog
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.playback.Playable
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import java.text.DecimalFormat

/**
 * "Watch video" in the player sheet: moves a video episode that is being listened to as audio
 * only into the video player.
 *
 * An audio-only download holds no picture, so watching it streams the video. That is asked first
 * when streaming is not allowed on this connection, and because the stream of a 4K episode can
 * need far more than the connection delivers, Android's speed estimate is compared with the
 * stream's bitrate and the user is warned when it will not keep up. (If it is watched anyway and
 * never starts, the service goes back to the audio.)
 */
internal class WatchVideoAction(
    private val fragment: Fragment,
    private val controller: () -> PlaybackController?,
) {
    private var streamCheck: Disposable? = null

    fun start(media: Playable) {
        when {
            !VideoModeUtils.isAudioOnlyDownload(media) -> watch(media)
            media !is FeedMedia -> watch(media)
            !NetworkUtils.isStreamingAllowed() ->
                UseStreamConfirmDialog(fragment.requireContext(), media, onStream = { checkStreamThenWatch(media) }).show()
            else -> checkStreamThenWatch(media)
        }
    }

    fun dispose() {
        streamCheck?.dispose()
        streamCheck = null
    }

    private fun checkStreamThenWatch(media: FeedMedia) {
        streamCheck?.dispose()
        val appContext = fragment.requireContext().applicationContext
        streamCheck = Single.fromCallable { VideoStreamCheck.fetchStreamSize(media) }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ size ->
                val speed = VideoStreamCheck.watchingSpeed(media)
                val required = VideoStreamCheck.requiredKbps(size, media.duration.toLong(), speed)
                val available = VideoStreamCheck.estimatedDownstreamKbps(appContext)
                if (fragment.isAdded) {
                    if (VideoStreamCheck.isLikelyTooSlow(required, available)) {
                        showTooHeavyDialog(media, required, available, speed)
                    } else {
                        watch(media)
                    }
                }
            }, { error ->
                Log.e(TAG, "Checking the video stream failed", error)
                watch(media)
            })
    }

    private fun showTooHeavyDialog(media: FeedMedia, requiredKbps: Long, availableKbps: Long, speed: Float) {
        val number = DecimalFormat("0.#")
        AccentMaterialDialog(fragment.requireContext(), R.style.MaterialAlertDialogTheme)
            .setTitle(R.string.video_stream_too_heavy_title)
            .setMessage(
                fragment.getString(
                    R.string.video_stream_too_heavy_message,
                    number.format(speed.toDouble()), number.format(requiredKbps / KBPS_PER_MBPS),
                    number.format(availableKbps / KBPS_PER_MBPS)
                )
            )
            .setPositiveButton(R.string.video_stream_watch_anyway) { _, _ -> watch(media) }
            .setNegativeButton(R.string.video_stream_keep_listening, null)
            .show()
    }

    private fun watch(media: Playable) {
        val controller = controller() ?: return
        if (!fragment.isAdded) {
            return
        }
        controller.setShowVideo(true)
        (fragment.activity as? MainActivity)?.bottomSheet?.setState(BottomSheetBehavior.STATE_COLLAPSED)
        fragment.startActivity(PlaybackService.getPlayerActivityIntent(fragment.requireContext(), media))
    }

    private companion object {
        const val TAG = "WatchVideoAction"
        const val KBPS_PER_MBPS = 1000.0
    }
}
