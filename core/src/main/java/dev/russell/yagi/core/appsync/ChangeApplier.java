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
    public static final String ADD_BOOKMARK = "add_bookmark";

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
            case ADD_BOOKMARK:
                return addBookmark(args);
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
        Library.Episode episode = requireEpisode(args);
        if (library.queue().contains(episode.id)) {
            return "already in the queue at position " + library.queue().indexOf(episode.id)
                    + "; left where it was";
        }
        library.enqueue(episode.id, "next".equals(position));
        return null;
    }

    @Nullable
    private String queueRemove(@NonNull JsonObject args) throws ChangeFailure {
        Library.Episode episode = requireEpisode(args);
        if (!library.queue().contains(episode.id)) {
            return "was not in the queue";
        }
        library.dequeue(episode.id);
        return null;
    }

    @Nullable
    private String queueMove(@NonNull JsonObject args) throws ChangeFailure {
        long requested = requireLong(args, "index");
        Library.Episode episode = requireEpisode(args);
        List<Long> queue = library.queue();
        if (!queue.contains(episode.id)) {
            throw new ChangeFailure(describe(episode) + " is not in the queue");
        }
        int index = (int) Math.max(0, Math.min(queue.size() - 1, requested));
        library.moveInQueue(episode.id, index);
        return index == requested ? null
                : "index " + requested + " is outside the queue of " + queue.size()
                        + "; moved to " + index;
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
