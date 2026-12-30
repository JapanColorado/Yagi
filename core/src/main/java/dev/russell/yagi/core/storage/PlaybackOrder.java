package dev.russell.yagi.core.storage;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.core.util.ShuffleOrder;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.Playlist;

/**
 * Decides what plays when an episode ends, and says beforehand what that will be. This is the only
 * place that does. First comes the queue, which holds what the user asked to hear next. Then what
 * they were listening to goes on ({@link DBWriter#startedFrom} remembers it):
 * <ul>
 *     <li>the playlist they started, to its end. It is kept as the current playlist, with its place
 *     ({@link PlaybackPreferences#getPlaylistResume}): the episode that plays next from it, or the
 *     one that plays now. Every playlist keeps its place while another is current.
 *     <li>or the podcast they started an episode of, down its page ({@link PodcastOrder}). It is
 *     kept as {@link PlaybackPreferences#getPodcastSource}, with the episode it goes on after.
 *     <li>or, after they started the queue itself, the podcast of the queue's last episode.
 * </ul>
 * Places are episodes and not positions, so changes to a list in the meantime do not move them.
 *
 * <p>A list that is shuffled plays in the order of {@link ShuffleOrder}; the order it is saved in
 * stays as it is. A playlist started in its middle plays to its end; a shuffled one has no end
 * before every episode had its turn, so it goes on from its top.
 */
public final class PlaybackOrder {

    /** No episode. */
    private static final long NONE = 0;

    private PlaybackOrder() {
    }

    /**
     * The episode that plays after {@code item}, or null when playback ends with it. Also moves
     * the place in the playlist or podcast on.
     *
     * @param done whether the listener is done with {@code item}, so that it leaves the queue. If
     *             it stays (a skipped episode that is kept), the episodes before it in the queue
     *             are not started again.
     */
    @Nullable
    @WorkerThread
    public static FeedItem next(@NonNull FeedItem item, boolean done) {
        long playlistId = DBReader.getCurrentPlaylistId();
        LongList playlist = playlistId == Playlist.NO_PLAYLIST ? new LongList() : playOrder(playlistId);
        long resume = playlistId == Playlist.NO_PLAYLIST ? NONE : resumeAfter(item.getId(), playlist,
                PlaybackPreferences.getPlaylistResume(playlistId), isShuffled(playlistId));
        long next = nextInQueue(item.getId(), done);
        if (next == NONE && playlistId != Playlist.NO_PLAYLIST) {
            next = inPlaylist(item.getId(), playlist, resume);
            if (next != NONE) {
                resume = next;
            }
        }
        if (playlistId != Playlist.NO_PLAYLIST) {
            PlaybackPreferences.writePlaylistResume(playlistId, resume);
        }
        if (next != NONE) {
            return DBReader.getFeedItem(next);
        }
        if (playlistId != Playlist.NO_PLAYLIST) {
            return null;
        }
        PodcastOrder podcast = podcastThatGoesOn(item);
        List<FeedItem> following = podcast == null ? new ArrayList<>()
                : podcast.after(podcastPlace(item.getId()), item.getId());
        if (following.isEmpty()) {
            return null;
        }
        PlaybackPreferences.writePodcastSource(podcast.feed.getId(), following.get(0).getId());
        // loaded again for what the list leaves out (its tags)
        return DBReader.getFeedItem(following.get(0).getId());
    }

    /**
     * What plays after the episode {@code playingItemId} (0 when nothing is loaded), in order. It
     * says what {@link #next} will do when that episode has been played.
     */
    @NonNull
    @WorkerThread
    public static UpNext upNext(long playingItemId) {
        List<FeedItem> queue = new ArrayList<>();
        LongList queueIds = new LongList();
        for (FeedItem item : rotatedQueue(playingItemId)) {
            queue.add(item);
            queueIds.add(item.getId());
        }
        long playlistId = DBReader.getCurrentPlaylistId();
        if (playlistId != Playlist.NO_PLAYLIST) {
            Playlist playlist = Playlist.withId(DBReader.getPlaylists(), playlistId);
            return new UpNext(queue, UpNext.Source.PLAYLIST, playlistId,
                    playlist == null ? null : playlist.getName(), null,
                    without(upcomingFromPlaylist(playlistId, playingItemId), queueIds));
        }
        // once the queue has been played, its last episode is the one that a podcast goes on from
        FeedItem last = PlaybackPreferences.getPodcastSource() != PlaybackPreferences.NO_PODCAST
                || queue.isEmpty() ? DBReader.getFeedItem(playingItemId) : queue.get(queue.size() - 1);
        PodcastOrder podcast = last == null ? null : podcastThatGoesOn(last);
        if (podcast == null) {
            return UpNext.queueOnly(queue);
        }
        return new UpNext(queue, UpNext.Source.PODCAST, podcast.feed.getId(), podcast.feed.getTitle(),
                podcast.feed.getSortOrder(),
                without(podcast.after(podcastPlace(last.getId()), playingItemId), queueIds));
    }

    /**
     * The episode that pressing play on the queue or a playlist starts: where the playlist is at,
     * and the first episode of the queue. Null when the list is empty.
     */
    @Nullable
    @WorkerThread
    public static FeedItem startOf(long listId) {
        List<FeedItem> items = itemsInPlayOrder(listId);
        if (items.isEmpty()) {
            return null;
        }
        if (listId != Playlist.QUEUE_ID) {
            long resume = PlaybackPreferences.getPlaylistResume(listId);
            for (FeedItem item : items) {
                if (item.getId() == resume) {
                    return item;
                }
            }
        }
        return items.get(0);
    }

    /** The episode of the podcast to go on with: see {@link PodcastOrder#whereLeftOff}. */
    @Nullable
    @WorkerThread
    public static FeedItem continuePodcast(long feedId) {
        PodcastOrder podcast = PodcastOrder.of(feedId);
        return podcast == null ? null : podcast.whereLeftOff();
    }

    /** The episodes of the queue or a playlist in the order they play: shuffled if the list is. */
    @NonNull
    @WorkerThread
    public static List<FeedItem> itemsInPlayOrder(long listId) {
        List<FeedItem> items = DBReader.getPlaylistItems(listId);
        if (!isShuffled(listId)) {
            return items;
        }
        LongList ids = new LongList(items.size());
        Map<Long, FeedItem> byId = new HashMap<>();
        for (FeedItem item : items) {
            ids.add(item.getId());
            byId.put(item.getId(), item);
        }
        List<FeedItem> ordered = new ArrayList<>(items.size());
        for (long id : playOrder(listId, ids).toArray()) {
            ordered.add(byId.get(id));
        }
        return ordered;
    }

    /** Whether the queue or the playlist plays in a shuffled order. */
    public static boolean isShuffled(long listId) {
        return PlaybackPreferences.getShuffleSeed(listId) != PlaybackPreferences.NOT_SHUFFLED;
    }

    @NonNull
    private static LongList playOrder(long listId) {
        return playOrder(listId, DBReader.getPlaylistItemIds(listId));
    }

    /** {@code ids}, the list as it is saved, in the order it plays. */
    @NonNull
    static LongList playOrder(long listId, @NonNull LongList ids) {
        if (!isShuffled(listId)) {
            return ids;
        }
        LongList shuffled = ShuffleOrder.order(ids, PlaybackPreferences.getShuffleSeed(listId));
        LongList playNext = listId == Playlist.QUEUE_ID ? PlaybackPreferences.getPlayNext() : new LongList();
        LongList ordered = new LongList(ids.size());
        for (long id : playNext.toArray()) {
            if (ids.contains(id)) {
                ordered.add(id);
            }
        }
        for (long id : shuffled.toArray()) {
            if (!ordered.contains(id)) {
                ordered.add(id);
            }
        }
        return ordered;
    }

    // ----------------------------------------------------------------- the queue

    /** The queue from the episode after {@code playingItemId} on; what was before it comes last. */
    @NonNull
    private static List<FeedItem> rotatedQueue(long playingItemId) {
        List<FeedItem> items = itemsInPlayOrder(Playlist.QUEUE_ID);
        long next = nextInQueue(playingItemId, true);
        List<FeedItem> rotated = new ArrayList<>(items.size());
        int start = 0;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).getId() == next) {
                start = i;
            }
        }
        for (int i = 0; i < items.size(); i++) {
            FeedItem item = items.get((start + i) % items.size());
            if (item.getId() != playingItemId) {
                rotated.add(item);
            }
        }
        return rotated;
    }

    private static long nextInQueue(long itemId, boolean done) {
        LongList queue = playOrder(Playlist.QUEUE_ID);
        if (!isShuffled(Playlist.QUEUE_ID)) {
            return nextInQueue(itemId, queue, done);
        }
        for (long id : PlaybackPreferences.getPlayNext().toArray()) {
            if (id != itemId && queue.contains(id)) {
                return id;
            }
        }
        // a shuffled queue has no episodes that were passed over, so it goes round
        int position = queue.indexOf(itemId);
        return position >= 0 && position + 1 < queue.size()
                ? queue.get(position + 1) : firstOtherThan(itemId, queue);
    }

    @VisibleForTesting
    static long nextInQueue(long itemId, @NonNull LongList queue, boolean done) {
        int position = queue.indexOf(itemId);
        if (position >= 0 && position + 1 < queue.size()) {
            return queue.get(position + 1);
        }
        return position < 0 || done ? firstOtherThan(itemId, queue) : NONE;
    }

    // ----------------------------------------------------------- the current playlist

    /** What is left of the playlist while {@code playingItemId} plays: its episodes from its place. */
    @NonNull
    private static List<FeedItem> upcomingFromPlaylist(long playlistId, long playingItemId) {
        List<FeedItem> items = itemsInPlayOrder(playlistId);
        LongList ids = new LongList(items.size());
        for (FeedItem item : items) {
            ids.add(item.getId());
        }
        boolean shuffled = isShuffled(playlistId);
        long first = inPlaylist(playingItemId, ids, resumeAfter(playingItemId, ids,
                PlaybackPreferences.getPlaylistResume(playlistId), shuffled));
        List<FeedItem> upcoming = new ArrayList<>();
        if (first == NONE) {
            return upcoming;
        }
        int start = ids.indexOf(first);
        int count = shuffled ? items.size() : items.size() - start;
        for (int i = 0; i < count; i++) {
            FeedItem item = items.get((start + i) % items.size());
            if (item.getId() != playingItemId) {
                upcoming.add(item);
            }
        }
        return upcoming;
    }

    /** The place in the playlist once {@code itemId} is over; {@code goRound}: past the end is the top. */
    @VisibleForTesting
    static long resumeAfter(long itemId, @NonNull LongList playlist, long resume, boolean goRound) {
        if (resume != itemId && resume != PlaybackPreferences.PLAYLIST_RESUME_FIRST) {
            return resume;
        }
        return playlist.contains(itemId) ? following(itemId, playlist, goRound) : resume;
    }

    /** The episode after {@code itemId}, which the playlist has, or that it ended there. */
    static long following(long itemId, @NonNull LongList playlist, boolean goRound) {
        int position = playlist.indexOf(itemId);
        if (position + 1 < playlist.size()) {
            return playlist.get(position + 1);
        }
        return goRound && playlist.size() > 1 ? playlist.get(0) : PlaybackPreferences.PLAYLIST_RESUME_ENDED;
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

    // ------------------------------------------------------------------- the podcast

    /** The podcast the user is listening to; after the queue on its own, that of {@code item}. */
    @Nullable
    private static PodcastOrder podcastThatGoesOn(@NonNull FeedItem item) {
        long source = PlaybackPreferences.getPodcastSource();
        PodcastOrder podcast = source == PlaybackPreferences.NO_PODCAST ? null : PodcastOrder.of(source);
        if (podcast == null && source != PlaybackPreferences.NO_PODCAST) {
            PlaybackPreferences.clearPodcastSource(); // it was removed
        }
        return podcast != null ? podcast : PodcastOrder.of(item.getFeedId());
    }

    private static long podcastPlace(long itemId) {
        return PlaybackPreferences.getPodcastSource() == PlaybackPreferences.NO_PODCAST
                ? itemId : PlaybackPreferences.getPodcastPlace();
    }

    @NonNull
    private static List<FeedItem> without(@NonNull List<FeedItem> items, @NonNull LongList ids) {
        List<FeedItem> out = new ArrayList<>(items.size());
        for (FeedItem item : items) {
            if (!ids.contains(item.getId())) {
                out.add(item);
            }
        }
        return out;
    }
}
