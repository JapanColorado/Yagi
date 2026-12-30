package dev.russell.yagi.util

import android.app.Activity
import android.util.Log
import dev.russell.yagi.actionbuttons.PlayActionButton
import dev.russell.yagi.actionbuttons.PlayLocalActionButton
import dev.russell.yagi.actionbuttons.StreamActionButton
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.core.util.FeedItemUtil
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.Playlist
import io.reactivex.Maybe
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers

/**
 * What an episode is started from is what goes on after it, once the queue is empty: the playlist,
 * or the episode's podcast (`core/storage/PlaybackOrder`). So every place that starts an episode
 * says here where it did that.
 */
object PlaylistPlayback {
    private const val TAG = "PlaylistPlayback"

    /**
     * To be called when [item] is started from the queue or playlist with this id, or from
     * anywhere else ([Playlist.NO_PLAYLIST]).
     */
    fun onStart(listId: Long, item: FeedItem) {
        DBWriter.startedFrom(listId, item)
    }

    /** Plays [item] from the list with this id (or from none), from its file or streamed. */
    fun play(activity: Activity, item: FeedItem, listId: Long) {
        val media = item.media ?: return
        when {
            item.feed?.isLocalFeed == true -> PlayLocalActionButton(item, listId)
            media.isDownloaded -> PlayActionButton(item, listId)
            else -> StreamActionButton(item, listId)
        }.onClick(activity)
    }

    /** The play button of the queue or a playlist: goes on where the list was. */
    fun playList(activity: Activity, listId: Long): Disposable =
        playFound(activity, listId) { PlaybackOrder.startOf(listId) }

    /** The play button of a podcast: goes on with the episode the listener is at. */
    fun playPodcast(activity: Activity, feedId: Long): Disposable =
        playFound(activity, Playlist.NO_PLAYLIST) { PlaybackOrder.continuePodcast(feedId) }

    private fun playFound(activity: Activity, listId: Long, find: () -> FeedItem?): Disposable =
        Maybe.fromCallable<FeedItem> { find() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ item ->
                if (activity.isFinishing) {
                    return@subscribe
                }
                if (FeedItemUtil.isCurrentlyPlaying(item.media)) {
                    onStart(listId, item)
                } else {
                    play(activity, item, listId)
                }
            }) { error -> Log.e(TAG, "could not play the list", error) }
}
