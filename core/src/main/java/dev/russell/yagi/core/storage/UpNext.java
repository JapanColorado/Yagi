package dev.russell.yagi.core.storage;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.List;

import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.Playlist;
import dev.russell.yagi.model.feed.SortOrder;

/**
 * What plays after an episode, in order, and where each part of it comes from
 * ({@link PlaybackOrder#upNext}): the queue, then the playlist or the podcast that goes on.
 */
public final class UpNext {

    /** What goes on once the queue is empty. */
    public enum Source { NOTHING, PLAYLIST, PODCAST }

    /** What is left of the queue. */
    @NonNull
    public final List<FeedItem> queue;
    @NonNull
    public final Source source;
    /** The playlist's id for {@link Source#PLAYLIST}, the podcast's for {@link Source#PODCAST}. */
    public final long sourceId;
    /** The playlist's or podcast's name. */
    @Nullable
    public final String sourceName;
    /** The sort of the podcast's page, which it goes on in; null for the page's default, newest first. */
    @Nullable
    public final SortOrder sourceSort;
    /** The episodes that follow from the source; none of them is in {@link #queue}. */
    @NonNull
    public final List<FeedItem> fromSource;

    UpNext(@NonNull List<FeedItem> queue, @NonNull Source source, long sourceId,
           @Nullable String sourceName, @Nullable SortOrder sourceSort,
           @NonNull List<FeedItem> fromSource) {
        this.queue = queue;
        this.source = source;
        this.sourceId = sourceId;
        this.sourceName = sourceName;
        this.sourceSort = sourceSort;
        this.fromSource = fromSource;
    }

    static UpNext queueOnly(@NonNull List<FeedItem> queue) {
        return new UpNext(queue, Source.NOTHING, 0, null, null, Collections.emptyList());
    }

    /** The episode that plays next, or null when playback ends. */
    @Nullable
    public FeedItem first() {
        if (!queue.isEmpty()) {
            return queue.get(0);
        }
        return fromSource.isEmpty() ? null : fromSource.get(0);
    }

    /** The list an episode of {@link #fromSource} is started from. */
    public long sourceListId() {
        return source == Source.PLAYLIST ? sourceId : Playlist.NO_PLAYLIST;
    }
}
