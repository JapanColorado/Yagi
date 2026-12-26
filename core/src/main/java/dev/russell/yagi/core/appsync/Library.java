package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.util.List;

import dev.russell.yagi.model.feed.Playlist;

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

    /** The queue or a playlist, as {@link #playlists} lists it. */
    final class PlaylistInfo {
        public final long id;
        /** The name shown in the app (the queue's is the app's word for it). */
        @NonNull
        public final String name;
        /** For the queue: the name the user gave it before it was the queue. */
        @Nullable
        public final String formerName;
        /** Whether it is the playlist that goes on when the queue is empty. */
        public final boolean current;

        public PlaylistInfo(long id, @NonNull String name, @Nullable String formerName, boolean current) {
            this.id = id;
            this.name = name;
            this.formerName = formerName;
            this.current = current;
        }

        public boolean isQueue() {
            return id == Playlist.QUEUE_ID;
        }
    }

    /** The queue and every playlist, oldest first. */
    @NonNull
    List<PlaylistInfo> playlists();

    /** Episode ids of the queue or a playlist, in order. */
    @NonNull
    List<Long> queue(long playlistId);

    void enqueue(long playlistId, long episodeId, boolean next) throws ChangeFailure;

    void dequeue(long playlistId, long episodeId) throws ChangeFailure;

    /** Moves an episode of the playlist to {@code index}, which is within the playlist. */
    void moveInQueue(long playlistId, long episodeId, int index) throws ChangeFailure;

    /** Makes an empty playlist and returns its id. */
    long createPlaylist(@NonNull String name) throws ChangeFailure;

    void renamePlaylist(long playlistId, @NonNull String name) throws ChangeFailure;

    /** Deletes the playlist (not its episodes); never called for the queue. */
    void deletePlaylist(long playlistId) throws ChangeFailure;

    /** Makes it the playlist that goes on when the queue is empty; the queue's id leaves none. */
    void activatePlaylist(long playlistId) throws ChangeFailure;

    /** Played (position reset) or unplayed. */
    void setPlayed(long episodeId, boolean played) throws ChangeFailure;

    boolean isFavorite(long episodeId);

    void setFavorite(long episodeId, boolean favorite) throws ChangeFailure;

    boolean isHidden(long episodeId);

    /** Hides the episode from the app's episode lists, or shows it again. */
    void setHidden(long episodeId, boolean hidden) throws ChangeFailure;

    /** 1 thumbs up, -1 thumbs down, 0 not rated. */
    int getRating(long episodeId);

    void setRating(long episodeId, int rating) throws ChangeFailure;

    void addBookmark(long episodeId, long positionMs, @Nullable String note) throws ChangeFailure;
}
