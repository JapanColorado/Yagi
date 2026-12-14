package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.util.List;

/**
 * What {@link ChangeApplier} needs from the podcast library. {@link DbLibrary} is the real one;
 * tests use a fake. Every method runs on the sync worker's thread and returns once the change is
 * in the database. Methods that may leave nothing to do return a note for Claude (or null).
 */
@WorkerThread
public interface Library {

    /** An episode found by {@link #findEpisode}. */
    final class Episode {
        public final long id;
        @Nullable
        public final String title;
        /** 0 when unknown. */
        public final long durationMs;

        public Episode(long id, @Nullable String title, long durationMs) {
            this.id = id;
            this.title = title;
            this.durationMs = durationMs;
        }
    }

    /**
     * The episode with this guid or enclosure URL, preferring one in the feed at {@code feedUrl}
     * when that is given; null when none matches.
     */
    @Nullable
    Episode findEpisode(@Nullable String guid, @Nullable String url, @Nullable String feedUrl);

    /** Subscribes to the feed at {@code url}, downloading it if the app does not know it yet. */
    @Nullable
    String subscribe(@NonNull String url) throws ChangeFailure;

    /** Removes the subscription with this feed URL. */
    @Nullable
    String unsubscribe(@NonNull String url) throws ChangeFailure;

    /** Episode ids in queue order. */
    @NonNull
    List<Long> queue();

    void enqueue(long episodeId, boolean next) throws ChangeFailure;

    void dequeue(long episodeId) throws ChangeFailure;

    /** Moves a queued episode to {@code index}, which is within the queue. */
    void moveInQueue(long episodeId, int index) throws ChangeFailure;

    /** Played (position reset) or unplayed. */
    void setPlayed(long episodeId, boolean played) throws ChangeFailure;

    boolean isFavorite(long episodeId);

    void setFavorite(long episodeId, boolean favorite) throws ChangeFailure;

    void addBookmark(long episodeId, long positionMs, @Nullable String note) throws ChangeFailure;
}
