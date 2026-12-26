package dev.russell.yagi.model.feed;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The queue, or one of the user's playlists. The queue is the playlist with {@link #QUEUE_ID}: it
 * always exists, it plays first, and "add to queue", "play next" and "play last" go there. The
 * others hold what the user puts in them and play when the user starts one; the one started last
 * is the current one ({@link #isCurrent()}), which goes on whenever the queue is empty.
 */
public class Playlist {

    /** The id of the queue. Every other playlist has a higher one. */
    public static final long QUEUE_ID = 1;

    /** Stands for "no playlist" where a playlist id is expected. */
    public static final long NO_PLAYLIST = 0;

    private final long id;
    @Nullable
    private final String name;
    private final boolean active;
    private final int size;

    public Playlist(long id, @Nullable String name, boolean active, int size) {
        this.id = id;
        this.name = name;
        this.active = active;
        this.size = size;
    }

    public long getId() {
        return id;
    }

    /** True for the queue, false for a playlist the user made. */
    public boolean isQueue() {
        return id == QUEUE_ID;
    }

    /** The name the user gave it. The queue's, if it has one, is from before it was the queue. */
    @Nullable
    public String getName() {
        return name;
    }

    /** The name to show: {@code queueName}, the app's word for it, for the queue. */
    @NonNull
    public String getDisplayName(@NonNull String queueName) {
        return isQueue() || name == null || name.trim().isEmpty() ? queueName : name;
    }

    /** True for the playlist the user is listening to: it goes on whenever the queue is empty. */
    public boolean isCurrent() {
        return active && !isQueue();
    }

    /** Number of episodes in it. */
    public int getSize() {
        return size;
    }

    /** How names are compared: case and surrounding blanks do not count. */
    @NonNull
    public static String normalizeName(@NonNull String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * The playlists whose shown name is {@code name} (see {@link #normalizeName}); names are kept
     * unique, so this is at most one unless the database was edited by hand.
     */
    @NonNull
    public static List<Playlist> withName(@NonNull List<Playlist> playlists,
                                          @NonNull String name,
                                          @NonNull String queueName) {
        String wanted = normalizeName(name);
        ArrayList<Playlist> out = new ArrayList<>();
        for (Playlist playlist : playlists) {
            if (normalizeName(playlist.getDisplayName(queueName)).equals(wanted)) {
                out.add(playlist);
            }
        }
        return out;
    }

    /** The playlist with this id, or null when the list does not have it. */
    @Nullable
    public static Playlist withId(@NonNull List<Playlist> playlists, long id) {
        for (Playlist playlist : playlists) {
            if (playlist.getId() == id) {
                return playlist;
            }
        }
        return null;
    }
}
