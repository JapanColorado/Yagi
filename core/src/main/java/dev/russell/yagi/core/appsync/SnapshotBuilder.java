package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.jsoup.Jsoup;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;

import dev.russell.yagi.model.feed.Bookmark;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.Listen;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.parser.feed.util.DateUtils;

/**
 * Turns what {@link SnapshotCollector} read from the database into the snapshot JSON of the app
 * sync protocol. Pure: no database, no clock (the export time is added by the caller, after the
 * content has been hashed to see whether it changed).
 *
 * <p>No transcripts are included, only their public URL and type. Descriptions are reduced to
 * plain text of at most {@link #MAX_DESCRIPTION} characters: podcast text is written by strangers
 * and Claude reads it next to tools that change things.</p>
 */
public final class SnapshotBuilder {

    public static final int FORMAT = 1;
    public static final int MAX_DESCRIPTION = 500;

    /** One playlist in the snapshot. */
    public static final class PlaylistEntry {
        final long id;
        @NonNull
        final String name;
        /** True for the queue: it is what a change without a playlist's name is about. */
        final boolean active;
        @NonNull
        final List<Long> episodes;

        public PlaylistEntry(long id, @NonNull String name, boolean active, @NonNull List<Long> episodes) {
            this.id = id;
            this.name = name;
            this.active = active;
            this.episodes = episodes;
        }
    }

    /** What goes into one snapshot. */
    public static final class Data {
        @NonNull
        final List<Feed> feeds;
        @NonNull
        final List<FeedItem> episodes;
        @NonNull
        final List<Long> queue;
        @NonNull
        final Set<Long> favorites;
        @NonNull
        final List<Bookmark> bookmarks;
        /** Episode id to the start of its (HTML) description. */
        @NonNull
        final Map<Long, String> descriptions;
        /** The queue and every playlist; empty leaves {@code playlists} out. */
        @NonNull
        final List<PlaylistEntry> playlists;
        /** The listen log, oldest first. */
        @NonNull
        List<Listen> listens = Collections.emptyList();

        public Data(@NonNull List<Feed> feeds, @NonNull List<FeedItem> episodes,
                    @NonNull List<Long> queue, @NonNull Collection<Long> favorites,
                    @NonNull List<Bookmark> bookmarks, @NonNull Map<Long, String> descriptions) {
            this(feeds, episodes, queue, favorites, bookmarks, descriptions, Collections.emptyList());
        }

        public Data(@NonNull List<Feed> feeds, @NonNull List<FeedItem> episodes,
                    @NonNull List<Long> queue, @NonNull Collection<Long> favorites,
                    @NonNull List<Bookmark> bookmarks, @NonNull Map<Long, String> descriptions,
                    @NonNull List<PlaylistEntry> playlists) {
            this.playlists = playlists;
            this.feeds = feeds;
            this.episodes = episodes;
            this.queue = queue;
            this.favorites = new HashSet<>(favorites);
            this.bookmarks = bookmarks;
            this.descriptions = descriptions;
        }

        /** Adds the listen log. */
        @NonNull
        public Data withListens(@NonNull List<Listen> listens) {
            this.listens = listens;
            return this;
        }
    }

    private SnapshotBuilder() {
    }

    /**
     * The snapshot without {@code format}, {@code exported_at} and {@code app_version}: feeds,
     * episodes (sorted by id), the queue, the playlists (the queue again, and marked, among them),
     * bookmarks and listens.
     */
    @NonNull
    public static JsonObject content(@NonNull Data data) {
        JsonObject out = new JsonObject();
        JsonArray feeds = new JsonArray();
        List<Feed> sortedFeeds = new ArrayList<>(data.feeds);
        Collections.sort(sortedFeeds, (a, b) -> Long.compare(a.getId(), b.getId()));
        for (Feed feed : sortedFeeds) {
            feeds.add(feed(feed));
        }
        out.add("feeds", feeds);

        JsonArray episodes = new JsonArray();
        List<FeedItem> sortedItems = new ArrayList<>(data.episodes);
        Collections.sort(sortedItems, (a, b) -> Long.compare(a.getId(), b.getId()));
        for (FeedItem item : sortedItems) {
            episodes.add(episode(item, data.favorites.contains(item.getId()),
                    data.descriptions.get(item.getId())));
        }
        out.add("episodes", episodes);

        JsonArray queue = new JsonArray();
        for (Long id : data.queue) {
            queue.add(id);
        }
        out.add("queue", queue);

        if (!data.playlists.isEmpty()) {
            JsonArray playlists = new JsonArray();
            for (PlaylistEntry entry : data.playlists) {
                JsonObject p = new JsonObject();
                p.addProperty("id", entry.id);
                p.addProperty("name", entry.name);
                p.addProperty("active", entry.active);
                JsonArray ids = new JsonArray();
                for (Long id : entry.episodes) {
                    ids.add(id);
                }
                p.add("episodes", ids);
                playlists.add(p);
            }
            out.add("playlists", playlists);
        }

        JsonArray bookmarks = new JsonArray();
        List<Bookmark> sortedBookmarks = new ArrayList<>(data.bookmarks);
        Collections.sort(sortedBookmarks, (a, b) -> a.getCreatedAt() != b.getCreatedAt()
                ? Long.compare(a.getCreatedAt(), b.getCreatedAt()) : Long.compare(a.getId(), b.getId()));
        for (Bookmark bookmark : sortedBookmarks) {
            JsonObject b = new JsonObject();
            b.addProperty("episode_id", bookmark.getFeedItemId());
            b.addProperty("position_ms", bookmark.getPositionMs());
            b.addProperty("note", bookmark.getNote());
            b.addProperty("created_at", iso(bookmark.getCreatedAt()));
            bookmarks.add(b);
        }
        out.add("bookmarks", bookmarks);

        JsonArray listens = new JsonArray();
        for (Listen listen : data.listens) {
            JsonObject l = new JsonObject();
            l.addProperty("episode_id", listen.getFeedItemId());
            l.addProperty("started_at", iso(listen.getStartedAt()));
            l.addProperty("ended_at", iso(listen.getEndedAt()));
            l.addProperty("from_ms", listen.getFromMs());
            l.addProperty("to_ms", listen.getToMs());
            l.addProperty("played_ms", listen.getPlayedMs());
            l.addProperty("completed", listen.isCompleted());
            listens.add(l);
        }
        out.add("listens", listens);
        return out;
    }

    /** The full snapshot: the header fields followed by {@link #content}. */
    @NonNull
    public static JsonObject withHeader(@NonNull JsonObject content, long exportedAt,
                                        @NonNull String appVersion) {
        JsonObject out = new JsonObject();
        out.addProperty("format", FORMAT);
        out.addProperty("exported_at", iso(exportedAt));
        out.addProperty("app_version", appVersion);
        for (Map.Entry<String, JsonElement> entry : content.entrySet()) {
            out.add(entry.getKey(), entry.getValue());
        }
        return out;
    }

    @NonNull
    private static JsonObject feed(@NonNull Feed feed) {
        JsonObject f = new JsonObject();
        f.addProperty("id", feed.getId());
        f.addProperty("title", feed.getFeedTitle());
        f.addProperty("custom_title", feed.getCustomTitle());
        f.addProperty("url", feed.getDownload_url());
        f.addProperty("link", feed.getLink());
        f.addProperty("author", feed.getAuthor());
        f.addProperty("description", excerpt(feed.getDescription()));
        f.addProperty("image_url", feed.getImageUrl());
        f.addProperty("last_update", lastUpdate(feed.getLastUpdate()));
        f.addProperty("subscribed", feed.isSubscribed());
        JsonArray tags = new JsonArray();
        FeedPreferences preferences = feed.getPreferences();
        if (preferences != null && preferences.getTags() != null) {
            for (String tag : new TreeSet<>(preferences.getTags())) {
                if (tag != null && !FeedPreferences.TAG_ROOT.equals(tag)) {
                    tags.add(tag);
                }
            }
        }
        f.add("tags", tags);
        // Part of the snapshot protocol; Yagi has no audiobooks any more.
        f.addProperty("audiobook", false);
        return f;
    }

    @NonNull
    private static JsonObject episode(@NonNull FeedItem item, boolean favorite,
                                      @Nullable String description) {
        FeedMedia media = item.getMedia();
        JsonObject e = new JsonObject();
        e.addProperty("id", item.getId());
        e.addProperty("feed_id", item.getFeedId());
        e.addProperty("guid", item.getItemIdentifier());
        e.addProperty("title", item.getTitle());
        Date pubDate = item.getPubDate();
        e.addProperty("pub_date", pubDate == null || pubDate.getTime() <= 0 ? null : iso(pubDate.getTime()));
        e.addProperty("link", item.getLink());
        e.addProperty("url", media == null ? null : media.getDownload_url());
        e.addProperty("duration_ms", media == null ? 0 : Math.max(0, media.getDuration()));
        e.addProperty("state", state(item));
        e.addProperty("position_ms", media == null ? 0 : Math.max(0, media.getPosition()));
        e.addProperty("last_played_at", media == null || media.getLastPlayedTime() <= 0
                ? null : iso(media.getLastPlayedTime()));
        Date completed = media == null ? null : media.getPlaybackCompletionDate();
        e.addProperty("completed_at", completed == null || completed.getTime() <= 0
                ? null : iso(completed.getTime()));
        e.addProperty("played_duration_ms", media == null ? 0 : Math.max(0, media.getPlayedDuration()));
        e.addProperty("downloaded", media != null && media.isDownloaded());
        e.addProperty("favorite", favorite);
        e.addProperty("hidden", item.isHidden());
        e.addProperty("rating", rating(item));
        e.addProperty("description", excerpt(description));
        e.addProperty("transcript_url", item.getTranscriptUrl());
        e.addProperty("transcript_type", item.getTranscriptType());
        return e;
    }

    /** "up", "down" or null. */
    @Nullable
    static String rating(@NonNull FeedItem item) {
        switch (item.getRating()) {
            case FeedItem.RATING_UP:
                return "up";
            case FeedItem.RATING_DOWN:
                return "down";
            default:
                return null;
        }
    }

    @NonNull
    static String state(@NonNull FeedItem item) {
        switch (item.getPlayState()) {
            case FeedItem.PLAYED:
                return "played";
            case FeedItem.NEW:
                return "new";
            default:
                return "unplayed";
        }
    }

    /**
     * Plain text of an HTML (or plain) description, whitespace collapsed, cut at a word boundary
     * to at most {@link #MAX_DESCRIPTION} characters with an ellipsis when cut; null when empty.
     */
    @Nullable
    public static String excerpt(@Nullable String html) {
        if (html == null || html.trim().isEmpty()) {
            return null;
        }
        String text = Jsoup.parse(html).text().replaceAll("\\s+", " ").trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() <= MAX_DESCRIPTION) {
            return text;
        }
        int end = MAX_DESCRIPTION - 1;
        if (Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        int space = text.lastIndexOf(' ', end);
        if (space > MAX_DESCRIPTION / 2) {
            end = space;
        }
        return text.substring(0, end).trim() + "…";
    }

    /** A feed's stored last-update value (an HTTP date) as ISO 8601, or null. */
    @Nullable
    static String lastUpdate(@Nullable String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        try {
            Date date = DateUtils.parse(value);
            return date == null ? null : iso(date.getTime());
        } catch (RuntimeException e) {
            return null;
        }
    }

    @NonNull
    static String iso(long millis) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(millis));
    }
}
