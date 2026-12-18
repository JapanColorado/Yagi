package dev.russell.yagi.core.service.playback;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import org.greenrobot.eventbus.EventBus;

import java.util.Collections;

import dev.russell.yagi.core.appsync.AppSync;
import dev.russell.yagi.core.feed.util.AudiobookUtils;
import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.DBWriter;
import dev.russell.yagi.core.sync.queue.SynchronizationQueueSink;
import dev.russell.yagi.core.util.IntentUtils;
import dev.russell.yagi.core.util.playback.PlaybackServiceStarter;
import dev.russell.yagi.event.playback.PlaybackServiceEvent;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;

/**
 * The player's "Mark played and play next": the episode ends as if it had played out (marked
 * played, off its playlist, auto-deleted when that is set, a finished listen) and the next one
 * takes its place.
 *
 * <p>While the playback service runs, the service does it ({@link
 * PlaybackService#ACTION_FINISH_CURRENT_EPISODE}) and plays the next episode even if this one was
 * paused, unless the sleep timer ends at this episode or "continue playback" is off. When there is
 * no service, {@link #finishWithoutService} does the same bookkeeping here and starts the next
 * episode.
 */
public final class EpisodeFinisher {

    private EpisodeFinisher() {
    }

    /** True if the service is there to finish the episode: use {@link #finishInService}. */
    public static boolean serviceRunning() {
        return PlaybackService.isRunning;
    }

    public static void finishInService(@NonNull Context context) {
        IntentUtils.sendLocalBroadcast(context, PlaybackService.ACTION_FINISH_CURRENT_EPISODE);
    }

    /**
     * Finishes {@code media} while the service is not running and starts the next episode of its
     * playlist (the next track, for an audiobook). With none, nothing is left to play and the
     * player closes.
     */
    @WorkerThread
    public static void finishWithoutService(@NonNull Context context, @NonNull FeedMedia media) {
        FeedItem item = media.getItem() != null ? media.getItem() : DBReader.getFeedItem(media.getItemId());
        if (item == null || item.getFeed() == null) {
            return;
        }
        // Read before the episode leaves its playlist.
        FeedMedia next = nextMedia(item);

        long now = System.currentTimeMillis();
        long position = Math.max(0, media.getPosition());
        DBWriter.recordListen(item.getId(), now, now, position, position, 0, true);
        SynchronizationQueueSink.enqueueEpisodePlayedIfSynchronizationIsActive(context, media, true);
        media.onPlaybackCompleted(context);
        PlaybackServicePlayerCallback.markDone(context, item, media, true, true);
        DBWriter.addItemToPlaybackHistory(media);
        AppSync.onLocalChange(context);

        if (next != null) {
            new PlaybackServiceStarter(context, next).callEvenIfRunning(true).start();
        } else {
            PlaybackPreferences.writeNoMediaPlaying();
            EventBus.getDefault().post(new PlaybackServiceEvent(PlaybackServiceEvent.Action.SERVICE_SHUT_DOWN));
        }
    }

    @Nullable
    private static FeedMedia nextMedia(@NonNull FeedItem item) {
        Feed feed = item.getFeed();
        FeedItem nextItem;
        if (feed != null && feed.isAudiobook()) {
            nextItem = AudiobookUtils.nextTrack(DBReader.getFeedItemList(feed),
                    AudiobookUtils.playbackOrder(feed), item.getId());
            if (nextItem != null) {
                DBReader.loadAdditionalFeedItemListData(Collections.singletonList(nextItem));
            }
        } else {
            nextItem = DBReader.getNextInQueue(item);
        }
        return nextItem != null ? nextItem.getMedia() : null;
    }
}
