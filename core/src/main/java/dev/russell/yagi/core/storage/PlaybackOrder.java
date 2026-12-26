package dev.russell.yagi.core.storage;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;

import java.util.ArrayList;
import java.util.List;

import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.Playlist;

/**
 * Decides what plays when an episode ends: first the queue, then the current playlist (the one the
 * user last played from), which goes on where it was. An episode played from anywhere else changes
 * neither, so it only comes before them.
 *
 * <p>The place in the current playlist is the episode that plays next from it
 * ({@link PlaybackPreferences#getPlaylistResume()}): the one the user started, and once that has
 * ended the one after it. It is an episode and not a position, so changes to the playlist in the
 * meantime do not move it.
 */
public final class PlaybackOrder {

    /** No episode. */
    private static final long NONE = 0;

    private PlaybackOrder() {
    }

    /**
     * The episode that plays after {@code item}, or null when playback ends with it. Also moves
     * the place in the current playlist on when {@code item} was the one it was at.
     *
     * @param done whether the listener is done with {@code item}, so that it leaves the queue. If
     *             it stays (a skipped episode that is kept), the episodes before it in the queue
     *             are not started again.
     */
    @Nullable
    @WorkerThread
    public static FeedItem next(@NonNull FeedItem item, boolean done) {
        LongList queue = DBReader.getQueueIDList();
        long playlistId = DBReader.getCurrentPlaylistId();
        LongList playlist = playlistId == Playlist.NO_PLAYLIST
                ? new LongList() : DBReader.getPlaylistItemIds(playlistId);
        long resume = resumeAfter(item.getId(), playlist, PlaybackPreferences.getPlaylistResume());
        long next = nextInQueue(item.getId(), queue, done);
        if (next == NONE) {
            next = inPlaylist(item.getId(), playlist, resume);
            if (next != NONE) {
                resume = next;
            }
        }
        if (playlistId != Playlist.NO_PLAYLIST) {
            PlaybackPreferences.writePlaylistResume(resume);
        }
        return next == NONE ? null : DBReader.getFeedItem(next);
    }

    /**
     * What is left of the current playlist for after the queue, while the episode
     * {@code playingItemId} plays (0 for none): its episodes from the place it is at.
     */
    @NonNull
    @WorkerThread
    public static List<FeedItem> upcomingFromPlaylist(long playingItemId) {
        long playlistId = DBReader.getCurrentPlaylistId();
        if (playlistId == Playlist.NO_PLAYLIST) {
            return new ArrayList<>();
        }
        List<FeedItem> items = DBReader.getPlaylistItems(playlistId);
        LongList ids = new LongList(items.size());
        for (FeedItem item : items) {
            ids.add(item.getId());
        }
        long first = inPlaylist(playingItemId, ids,
                resumeAfter(playingItemId, ids, PlaybackPreferences.getPlaylistResume()));
        List<FeedItem> upcoming = new ArrayList<>();
        for (int i = first == NONE ? items.size() : ids.indexOf(first); i < items.size(); i++) {
            if (items.get(i).getId() != playingItemId) {
                upcoming.add(items.get(i));
            }
        }
        return upcoming;
    }

    /**
     * The episode that pressing play on a playlist, or on the queue, starts: where the current
     * playlist is at, and the first episode of any other. Null when it is empty.
     */
    @Nullable
    @WorkerThread
    public static FeedItem startOf(long playlistId) {
        List<FeedItem> items = DBReader.getPlaylistItems(playlistId);
        if (items.isEmpty()) {
            return null;
        }
        if (playlistId != Playlist.QUEUE_ID && playlistId == DBReader.getCurrentPlaylistId()) {
            long resume = PlaybackPreferences.getPlaylistResume();
            for (FeedItem item : items) {
                if (item.getId() == resume) {
                    return item;
                }
            }
        }
        return items.get(0);
    }

    @VisibleForTesting
    static long nextInQueue(long itemId, @NonNull LongList queue, boolean done) {
        int position = queue.indexOf(itemId);
        if (position >= 0 && position + 1 < queue.size()) {
            return queue.get(position + 1);
        }
        return position < 0 || done ? firstOtherThan(itemId, queue) : NONE;
    }

    /** The place in the playlist once {@code itemId} is over. */
    @VisibleForTesting
    static long resumeAfter(long itemId, @NonNull LongList playlist, long resume) {
        int position = playlist.indexOf(itemId);
        if (position < 0 || (resume != itemId && resume != PlaybackPreferences.PLAYLIST_RESUME_FIRST)) {
            return resume;
        }
        return position + 1 < playlist.size()
                ? playlist.get(position + 1) : PlaybackPreferences.PLAYLIST_RESUME_ENDED;
    }

    @VisibleForTesting
    static long inPlaylist(long itemId, @NonNull LongList playlist, long resume) {
        if (resume == PlaybackPreferences.PLAYLIST_RESUME_ENDED) {
            return NONE;
        }
        // an episode that has left the playlist since is no place in it any more
        return resume != itemId && playlist.contains(resume) ? resume : firstOtherThan(itemId, playlist);
    }

    private static long firstOtherThan(long itemId, @NonNull LongList ids) {
        for (int i = 0; i < ids.size(); i++) {
            if (ids.get(i) != itemId) {
                return ids.get(i);
            }
        }
        return NONE;
    }
}
