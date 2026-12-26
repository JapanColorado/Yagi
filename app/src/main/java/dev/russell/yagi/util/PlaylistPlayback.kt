package dev.russell.yagi.util

import android.app.Activity
import dev.russell.yagi.actionbuttons.PlayActionButton
import dev.russell.yagi.actionbuttons.PlayLocalActionButton
import dev.russell.yagi.actionbuttons.StreamActionButton
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.Playlist

/**
 * Playing an episode from a playlist makes that playlist the current one, which goes on whenever
 * the queue is empty (`core/storage/PlaybackOrder`). Every place that starts an episode out of a
 * playlist says so here; starting one from anywhere else leaves the current playlist as it is.
 */
object PlaylistPlayback {

    /** To be called when [item] is started from the playlist with this id (or from none). */
    fun onStart(playlistId: Long, item: FeedItem) {
        if (playlistId != Playlist.NO_PLAYLIST && playlistId != Playlist.QUEUE_ID) {
            DBWriter.setCurrentPlaylist(playlistId, item.id)
        }
    }

    /** Plays [item] from the playlist with this id, from its file or streamed. */
    fun play(activity: Activity, item: FeedItem, playlistId: Long) {
        val media = item.media ?: return
        onStart(playlistId, item)
        when {
            item.feed?.isLocalFeed == true -> PlayLocalActionButton(item)
            media.isDownloaded -> PlayActionButton(item)
            else -> StreamActionButton(item)
        }.onClick(activity)
    }
}
