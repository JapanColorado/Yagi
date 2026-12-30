package dev.russell.yagi.model.feed;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One of the user's playlists: it holds what the user puts in it and plays when the user starts
 * it. The one being listened to is the current one ({@link #isCurrent()}).
 *
 * <p>The queue is not a playlist: it has its own page, and no list of playlists contains it. It is
 * only stored next to them, as the row with {@link #QUEUE_ID}, so what works on any ordered list of
 * episodes (reading, moving, removing, shuffling) takes a list id, which is that id for the queue.
 */
public class Playlist {

    /** The list id of the queue. Every playlist has a higher one. */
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

    /** True for the playlist the user is listening to: it goes on when the queue is empty. */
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
