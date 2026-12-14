package dev.russell.yagi.model.feed;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One of the user's playlists. Exactly one is active: it is the queue that playback follows and
 * that "add to playlist", "play next" and the other queue actions use. The default playlist that
 * every database starts with has no name of its own until the user gives it one, and shows the
 * app's word for playlist instead.
 */
public class Playlist {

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

    /** The name the user gave it, or null for the untitled default playlist. */
    @Nullable
    public String getName() {
        return name;
    }

    /** The name to show: its own, or {@code defaultName} when it has none. */
    @NonNull
    public String getDisplayName(@NonNull String defaultName) {
        return name == null || name.trim().isEmpty() ? defaultName : name;
    }

    public boolean isActive() {
        return active;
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
                                          @NonNull String defaultName) {
        String wanted = normalizeName(name);
        ArrayList<Playlist> out = new ArrayList<>();
        for (Playlist playlist : playlists) {
            if (normalizeName(playlist.getDisplayName(defaultName)).equals(wanted)) {
                out.add(playlist);
            }
        }
        return out;
    }

    /** The active playlist of the list, or null when none is marked active. */
    @Nullable
    public static Playlist active(@NonNull List<Playlist> playlists) {
        for (Playlist playlist : playlists) {
            if (playlist.isActive()) {
                return playlist;
            }
        }
        return null;
    }
}
