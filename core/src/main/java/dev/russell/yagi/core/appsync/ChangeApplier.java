package dev.russell.yagi.core.appsync;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.List;
import java.util.Locale;

import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.Playlist;

/**
 * Checks the arguments of one change Claude queued and applies it to the {@link Library}. Every
 * outcome is a {@link ChangeResult}: missing or malformed arguments, an episode that cannot be
 * found and anything the library refuses all fail with a message that says what was wrong.
 */
public final class ChangeApplier {

    private static final String TAG = "ChangeApplier";

    public static final String SUBSCRIBE = "subscribe";
    public static final String UNSUBSCRIBE = "unsubscribe";
    public static final String QUEUE_ADD = "queue_add";
    public static final String QUEUE_REMOVE = "queue_remove";
    public static final String QUEUE_MOVE = "queue_move";
    public static final String MARK_PLAYED = "mark_played";
    public static final String FAVORITE = "favorite";
    public static final String HIDE = "hide";
    public static final String RATE = "rate";
    public static final String ADD_BOOKMARK = "add_bookmark";
    public static final String PLAYLIST_CREATE = "playlist_create";
    public static final String PLAYLIST_RENAME = "playlist_rename";
    public static final String PLAYLIST_DELETE = "playlist_delete";
    public static final String PLAYLIST_ACTIVATE = "playlist_activate";

    /** Longest playlist name accepted. */
    static final int MAX_PLAYLIST_NAME = 100;

    /** Bookmark notes longer than this are cut. */
    static final int MAX_NOTE = 1000;

    @NonNull
    private final Library library;

    public ChangeApplier(@NonNull Library library) {
        this.library = library;
    }

    @WorkerThread
    @NonNull
    public ChangeResult apply(@NonNull Change change) {
        long id = change.getId();
        try {
            return ChangeResult.applied(id, dispatch(change.getType(), change.getArgs()));
        } catch (ChangeFailure e) {
            return ChangeResult.failed(id, String.valueOf(e.getMessage()));
        } catch (RuntimeException e) {
            Log.e(TAG, "change " + id + " (" + change.getType() + ") crashed", e);
            return ChangeResult.failed(id, "Yagi hit an internal error applying this change: " + e);
        }
    }

    @Nullable
    private String dispatch(@NonNull String type, @NonNull JsonObject args) throws ChangeFailure {
        switch (type) {
            case SUBSCRIBE:
                return library.subscribe(requireFeedUrl(args));
            case UNSUBSCRIBE:
                return library.unsubscribe(requireFeedUrl(args));
            case QUEUE_ADD:
                return queueAdd(args);
            case QUEUE_REMOVE:
                return queueRemove(args);
            case QUEUE_MOVE:
                return queueMove(args);
            case MARK_PLAYED: {
                Library.Episode episode = requireEpisode(args);
                library.setPlayed(episode.id, requireBoolean(args, "played"));
                return null;
            }
            case FAVORITE:
                return favorite(args);
            case HIDE:
                return hide(args);
            case RATE:
                return rate(args);
            case ADD_BOOKMARK:
                return addBookmark(args);
            case PLAYLIST_CREATE:
                return playlistCreate(args);
            case PLAYLIST_RENAME:
                return playlistRename(args);
            case PLAYLIST_DELETE:
                return playlistDelete(args);
            case PLAYLIST_ACTIVATE:
                return playlistActivate(args);
            default:
                throw new ChangeFailure("unsupported change type");
        }
    }

    @Nullable
    private String queueAdd(@NonNull JsonObject args) throws ChangeFailure {
        String position = optString(args, "position");
        if (position != null && !"next".equals(position) && !"last".equals(position)) {
            throw new ChangeFailure("position must be \"next\" or \"last\", not \"" + position + "\"");
        }
        Library.PlaylistInfo playlist = targetPlaylist(args);
        Library.Episode episode = requireEpisode(args);
        List<Long> queue = library.queue(playlist.id);
        if (queue.contains(episode.id)) {
            return "already in " + label(playlist) + " at position " + queue.indexOf(episode.id)
                    + "; left where it was";
        }
        library.enqueue(playlist.id, episode.id, "next".equals(position));
        return null;
    }

    @Nullable
    private String queueRemove(@NonNull JsonObject args) throws ChangeFailure {
        Library.PlaylistInfo playlist = targetPlaylist(args);
        Library.Episode episode = requireEpisode(args);
        if (!library.queue(playlist.id).contains(episode.id)) {
            return "was not in " + label(playlist);
        }
        library.dequeue(playlist.id, episode.id);
        return null;
    }

    @Nullable
    private String queueMove(@NonNull JsonObject args) throws ChangeFailure {
        long requested = requireLong(args, "index");
        Library.PlaylistInfo playlist = targetPlaylist(args);
        Library.Episode episode = requireEpisode(args);
        List<Long> queue = library.queue(playlist.id);
        if (!queue.contains(episode.id)) {
            throw new ChangeFailure(describe(episode) + " is not in " + label(playlist));
        }
        int index = (int) Math.max(0, Math.min(queue.size() - 1, requested));
        library.moveInQueue(playlist.id, episode.id, index);
        return index == requested ? null
                : "index " + requested + " is outside " + label(playlist) + " of " + queue.size()
                        + "; moved to " + index;
    }

    // ------------------------------------------------------------------------------- playlists

    @Nullable
    private String playlistCreate(@NonNull JsonObject args) throws ChangeFailure {
        String name = requireNewName(args, -1);
        long id = library.createPlaylist(name);
        Boolean activate = optBoolean(args, "activate");
        if (Boolean.TRUE.equals(activate)) {
            library.activatePlaylist(id);
            return "created; it plays when the queue is empty";
        }
        return null;
    }

    @Nullable
    private String playlistRename(@NonNull JsonObject args) throws ChangeFailure {
        Library.PlaylistInfo playlist = requirePlaylist(args);
        if (playlist.isQueue()) {
            throw new ChangeFailure("the queue cannot be renamed");
        }
        String name = requireNewName(args, playlist.id);
        if (name.equals(playlist.name)) {
            return "already has that name";
        }
        library.renamePlaylist(playlist.id, name);
        return null;
    }

    @Nullable
    private String playlistDelete(@NonNull JsonObject args) throws ChangeFailure {
        Library.PlaylistInfo playlist = requirePlaylist(args);
        if (playlist.isQueue()) {
            throw new ChangeFailure("the queue cannot be deleted");
        }
        library.deletePlaylist(playlist.id);
        return playlist.current ? "it was the current playlist, so it does not go on after the queue any more" : null;
    }

    @Nullable
    private String playlistActivate(@NonNull JsonObject args) throws ChangeFailure {
        Library.PlaylistInfo playlist = requirePlaylist(args);
        if (playlist.current) {
            return "was already the current playlist";
        }
        library.activatePlaylist(playlist.id);
        return null;
    }

    /** The playlist named by the optional {@code playlist} argument, or the queue. */
    @NonNull
    private Library.PlaylistInfo targetPlaylist(@NonNull JsonObject args) throws ChangeFailure {
        return args.has("playlist") && !args.get("playlist").isJsonNull() ? requirePlaylist(args) : queue();
    }

    @NonNull
    private Library.PlaylistInfo queue() throws ChangeFailure {
        for (Library.PlaylistInfo playlist : library.playlists()) {
            if (playlist.isQueue()) {
                return playlist;
            }
        }
        throw new ChangeFailure("Yagi has no queue");
    }

    /**
     * True for a name the queue had while it was a playlist like the others: changes made before
     * the app was updated still use it.
     */
    private static boolean isFormerNameOfQueue(@NonNull Library.PlaylistInfo queue, @NonNull String name) {
        String wanted = Playlist.normalizeName(name);
        return "default".equals(wanted) || "playlist".equals(wanted)
                || (queue.formerName != null && Playlist.normalizeName(queue.formerName).equals(wanted));
    }

    @NonNull
    private Library.PlaylistInfo requirePlaylist(@NonNull JsonObject args) throws ChangeFailure {
        String name = blankToNull(optString(args, "playlist"));
        if (name == null) {
            throw new ChangeFailure("missing \"playlist\" (a playlist's name)");
        }
        List<Library.PlaylistInfo> playlists = library.playlists();
        Library.PlaylistInfo found = findByName(playlists, name, -1);
        if (found == null) {
            Library.PlaylistInfo queue = queue();
            if (isFormerNameOfQueue(queue, name)) {
                return queue;
            }
        }
        if (found == null) {
            StringBuilder names = new StringBuilder();
            for (Library.PlaylistInfo playlist : playlists) {
                names.append(names.length() == 0 ? "" : ", ").append('"').append(playlist.name).append('"');
            }
            throw new ChangeFailure("no playlist is named \"" + name + "\"; the playlists are " + names);
        }
        return found;
    }

    /** The {@code name} argument, trimmed, checked, and not the name of another playlist. */
    @NonNull
    private String requireNewName(@NonNull JsonObject args, long ownId) throws ChangeFailure {
        String name = blankToNull(optString(args, "name"));
        if (name == null) {
            throw new ChangeFailure("missing \"name\" (the playlist's name)");
        }
        if (name.length() > MAX_PLAYLIST_NAME) {
            throw new ChangeFailure("the name is longer than " + MAX_PLAYLIST_NAME + " characters");
        }
        if (findByName(library.playlists(), name, ownId) != null) {
            throw new ChangeFailure("there already is a playlist named \"" + name + "\"");
        }
        return name;
    }

    @Nullable
    private static Library.PlaylistInfo findByName(@NonNull List<Library.PlaylistInfo> playlists,
                                                   @NonNull String name, long exceptId) {
        String wanted = name.trim().toLowerCase(Locale.ROOT);
        for (Library.PlaylistInfo playlist : playlists) {
            if (playlist.id != exceptId && playlist.name.trim().toLowerCase(Locale.ROOT).equals(wanted)) {
                return playlist;
            }
        }
        return null;
    }

    @NonNull
    private static String label(@NonNull Library.PlaylistInfo playlist) {
        return playlist.isQueue() ? "the queue" : "the playlist \"" + playlist.name + "\"";
    }

    @Nullable
    private String favorite(@NonNull JsonObject args) throws ChangeFailure {
        boolean favorite = requireBoolean(args, "favorite");
        Library.Episode episode = requireEpisode(args);
        if (library.isFavorite(episode.id) == favorite) {
            return favorite ? "was already a favorite" : "was not a favorite";
        }
        library.setFavorite(episode.id, favorite);
        return null;
    }

    @Nullable
    private String hide(@NonNull JsonObject args) throws ChangeFailure {
        boolean hidden = requireBoolean(args, "hidden");
        Library.Episode episode = requireEpisode(args);
        if (library.isHidden(episode.id) == hidden) {
            return hidden ? "was already hidden" : "was not hidden";
        }
        library.setHidden(episode.id, hidden);
        return null;
    }

    /** {@code rating} is "up", "down" or "none". */
    @Nullable
    private String rate(@NonNull JsonObject args) throws ChangeFailure {
        String value = optString(args, "rating");
        if (value == null) {
            throw new ChangeFailure("missing \"rating\"");
        }
        int rating;
        switch (value) {
            case "up":
                rating = FeedItem.RATING_UP;
                break;
            case "down":
                rating = FeedItem.RATING_DOWN;
                break;
            case "none":
                rating = FeedItem.RATING_NONE;
                break;
            default:
                throw new ChangeFailure("rating must be \"up\", \"down\" or \"none\"");
        }
        Library.Episode episode = requireEpisode(args);
        if (library.getRating(episode.id) == rating) {
            return rating == FeedItem.RATING_NONE ? "was not rated" : "was already rated " + value;
        }
        library.setRating(episode.id, rating);
        return null;
    }

    @Nullable
    private String addBookmark(@NonNull JsonObject args) throws ChangeFailure {
        long position = requireLong(args, "position_ms");
        if (position < 0) {
            throw new ChangeFailure("position_ms must not be negative");
        }
        Library.Episode episode = requireEpisode(args);
        if (episode.durationMs > 0 && position > episode.durationMs) {
            throw new ChangeFailure(String.format(Locale.US,
                    "position_ms %d is past the end of %s (%d ms long)",
                    position, describe(episode), episode.durationMs));
        }
        String note = optString(args, "note");
        if (note != null) {
            note = note.trim();
            if (note.isEmpty()) {
                note = null;
            } else if (note.length() > MAX_NOTE) {
                note = note.substring(0, MAX_NOTE);
            }
        }
        library.addBookmark(episode.id, position, note);
        return null;
    }

    // ------------------------------------------------------------------------------- arguments

    @NonNull
    private static String requireFeedUrl(@NonNull JsonObject args) throws ChangeFailure {
        String url = optString(args, "url");
        if (url == null || url.trim().isEmpty()) {
            throw new ChangeFailure("missing \"url\" (the feed's RSS URL)");
        }
        url = url.trim();
        String lower = url.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            throw new ChangeFailure("\"url\" must be an http(s) feed URL: " + url);
        }
        return url;
    }

    @NonNull
    private Library.Episode requireEpisode(@NonNull JsonObject args) throws ChangeFailure {
        JsonElement ref = args.get("episode");
        if (ref == null || !ref.isJsonObject()) {
            throw new ChangeFailure("missing \"episode\" (an object with guid, url and/or feed_url)");
        }
        JsonObject episode = ref.getAsJsonObject();
        String guid = blankToNull(optString(episode, "guid"));
        String url = blankToNull(optString(episode, "url"));
        String feedUrl = blankToNull(optString(episode, "feed_url"));
        if (guid == null && url == null) {
            throw new ChangeFailure("the episode reference needs a guid or a url");
        }
        Library.Episode found = library.findEpisode(guid, url, feedUrl);
        if (found == null) {
            StringBuilder message = new StringBuilder("no episode matches");
            String title = optString(episode, "title");
            if (title != null) {
                message.append(" \"").append(title).append('"');
            }
            if (guid != null) {
                message.append(" guid ").append(guid);
            }
            if (url != null) {
                message.append(guid != null ? " or" : "").append(" url ").append(url);
            }
            if (feedUrl != null) {
                message.append(" (feed ").append(feedUrl).append(')');
            }
            throw new ChangeFailure(message.toString());
        }
        return found;
    }

    private static boolean requireBoolean(@NonNull JsonObject args, @NonNull String key)
            throws ChangeFailure {
        JsonElement value = args.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new ChangeFailure("missing \"" + key + "\" (true or false)");
        }
        return value.getAsBoolean();
    }

    @Nullable
    private static Boolean optBoolean(@NonNull JsonObject args, @NonNull String key) throws ChangeFailure {
        JsonElement value = args.get(key);
        if (value == null || value.isJsonNull()) {
            return null;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw new ChangeFailure("\"" + key + "\" must be true or false");
        }
        return value.getAsBoolean();
    }

    private static long requireLong(@NonNull JsonObject args, @NonNull String key) throws ChangeFailure {
        JsonElement value = args.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new ChangeFailure("missing \"" + key + "\" (a number)");
        }
        JsonPrimitive number = value.getAsJsonPrimitive();
        double asDouble = number.getAsDouble();
        if (Double.isNaN(asDouble) || Double.isInfinite(asDouble)) {
            throw new ChangeFailure("\"" + key + "\" is not a finite number");
        }
        return Math.round(asDouble);
    }

    @Nullable
    private static String optString(@NonNull JsonObject object, @NonNull String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        return value.getAsString();
    }

    @Nullable
    private static String blankToNull(@Nullable String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    @NonNull
    private static String describe(@NonNull Library.Episode episode) {
        return episode.title == null ? "episode " + episode.id : "\"" + episode.title + "\"";
    }
}
