package dev.russell.yagi.fragment.player

import android.app.Activity
import android.util.Log
import android.widget.Toast
import dev.russell.yagi.R
import dev.russell.yagi.common.util.TopSnackbarUtil
import dev.russell.yagi.core.feed.FeedEvent
import dev.russell.yagi.core.pref.PlaybackPreferences
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.core.storage.UpNext
import dev.russell.yagi.event.PlaylistsChangedEvent
import dev.russell.yagi.event.QueueEvent
import dev.russell.yagi.event.UnreadItemsUpdateEvent
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * Keeps a player page up to date on what plays next: reads it when started and again whenever
 * something that decides it changes. The page itself calls [load] when another episode starts.
 */
class UpNextLoader(private val onLoaded: (playingItemId: Long, upNext: UpNext) -> Unit) {
    private var disposable: Disposable? = null

    fun start() {
        EventBus.getDefault().register(this)
        load()
    }

    fun stop() {
        EventBus.getDefault().unregister(this)
        disposable?.dispose()
    }

    fun load() {
        disposable?.dispose()
        disposable = Single.fromCallable {
            val playingItemId = DBReader.getFeedMedia(PlaybackPreferences.getCurrentlyPlayingFeedMediaId())
                ?.itemId ?: 0L
            playingItemId to PlaybackOrder.upNext(playingItemId)
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ (playingItemId, upNext) -> onLoaded(playingItemId, upNext) },
                { error -> Log.e(TAG, "could not load what plays next", error) })
    }

    /** "Not this one": passes over what plays next, and says what that did to it. */
    fun passOverNext(activity: Activity, playingItemId: Long, upNext: UpNext) {
        val item = upNext.first() ?: return
        DBWriter.passOverNext(activity.applicationContext, playingItemId)
        val message = if (upNext.queue.isEmpty()) R.string.up_next_passed_over else R.string.up_next_left_queue
        TopSnackbarUtil.showSnack(activity, activity.getString(message, item.title.orEmpty()), Toast.LENGTH_SHORT)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onQueueChanged(@Suppress("UNUSED_PARAMETER") event: QueueEvent) {
        load()
    }

    /** Also posted when what the user listens to changes, and its place. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPlaylistsChanged(@Suppress("UNUSED_PARAMETER") event: PlaylistsChangedEvent) {
        load()
    }

    /** The sort or the filter of a podcast's page, which it goes on in. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onFeedChanged(@Suppress("UNUSED_PARAMETER") event: FeedEvent) {
        load()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onUnreadItemsChanged(@Suppress("UNUSED_PARAMETER") event: UnreadItemsUpdateEvent) {
        load()
    }

    private companion object {
        const val TAG = "UpNextLoader"
    }
}
