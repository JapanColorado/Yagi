package dev.russell.yagi.dialog

import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.R
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.util.playback.PlaybackServiceStarter
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.model.playback.Playable
import dev.russell.yagi.util.PlaylistPlayback
import android.content.Context
import android.content.DialogInterface

/**
 * Asks before streaming on a metered network. [onStream] replaces the default action (start
 * [playable] from its stream), e.g. to switch an episode that is already playing to its video.
 * [listId] is the queue or playlist the episode is started from.
 */
class UseStreamConfirmDialog(
    private val context: Context,
    private val playable: Playable,
    private val listId: Long = Playlist.NO_PLAYLIST,
    private val onStream: (() -> Unit)? = null,
) {
    fun show() {
        AccentMaterialDialog(
            context,
            R.style.MaterialAlertDialogTheme
        )
            .setTitle(R.string.stream_label)
            .setMessage(R.string.confirm_mobile_streaming_notification_message)
            .setPositiveButton(R.string.confirm_mobile_streaming_button_once) { dialog: DialogInterface?, which: Int -> stream() }
            .setNegativeButton(R.string.confirm_mobile_streaming_button_always) { dialog: DialogInterface?, which: Int ->
                Prefs.isAllowMobileStreaming = true
                stream()
            }
            .setNeutralButton(R.string.cancel_label, null)
            .show()
    }

    private fun stream() {
        val action = onStream
        if (action != null) {
            action()
            return
        }
        (playable as? FeedMedia)?.item?.let { PlaylistPlayback.onStart(listId, it) }
        PlaybackServiceStarter(context, playable)
            .callEvenIfRunning(true)
            .shouldStreamThisTime(true)
            .start()
    }
}