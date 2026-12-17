package dev.russell.yagi.core.appsync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;

import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.pref.UsageStatistics;
import dev.russell.yagi.core.storage.DBWriter;
import dev.russell.yagi.core.sync.SynchronizationCredentials;
import dev.russell.yagi.core.sync.SynchronizationSettings;
import dev.russell.yagi.model.feed.Bookmark;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.Db;

/**
 * The snapshot read from a real (Robolectric) database: which episodes it includes, and the shape
 * of the feeds, episodes, queue and bookmarks.
 */
@RunWith(RobolectricTestRunner.class)
public class SnapshotTest {

    private static final long DAY = 24L * 60 * 60 * 1000;
    private static final long T0 = 1_700_000_000_000L;

    private Application context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit();
        Prefs.resetForTests();
        Prefs.init(context);
        PlaybackPreferences.init(context);
        UsageStatistics.init(context);
        SynchronizationCredentials.init(context);
        SynchronizationSettings.init(context);
        Db.init(context);
    }

    @After
    public void tearDown() {
        DBWriter.tearDownTests();
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
        Prefs.resetForTests();
    }

    @Test
    public void includesEveryEpisodeOfSubscribedFeedsAndDescribesTheStatefulAndNewest() throws Exception {
        Feed feed = feed("Show", "https://show.example/feed", true);
        feed.getPreferences().getTags().add("Science");
        feed.setDescription("<p>A <b>show</b> about things.</p>");
        List<FeedItem> items = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            items.add(item(feed, i));
        }
        FeedItem oldest = items.get(0);
        FeedItem oldFavorite = items.get(1);
        FeedItem oldBookmarked = items.get(2);
        FeedItem oldUntouched = items.get(3);
        FeedItem oldHidden = items.get(4);
        FeedItem newest = items.get(59);
        newest.setTranscript("https://show.example/59.vtt", "text/vtt");
        StringBuilder notes = new StringBuilder("<p>Show notes with <a href=\"https://x\">a link</a>.</p>");
        for (int i = 0; i < 200; i++) {
            notes.append("<p>More words here</p>");
        }
        newest.setDescriptionIfLonger(notes.toString());
        oldUntouched.setDescriptionIfLonger("<p>Old notes</p>");
        feed.setItems(items);

        Feed previewed = feed("Preview", "https://preview.example/feed", false);
        previewed.setItems(new ArrayList<>(Arrays.asList(item(previewed, 0))));

        await(DBWriter.addNewFeed(context, feed, previewed));
        await(DBWriter.markItemPlayed(oldest, FeedItem.PLAYED, true));
        await(DBWriter.addFavoriteItem(oldFavorite));
        await(DBWriter.addBookmark(new Bookmark(oldBookmarked.getId(), 61_000, "good bit", T0)));
        await(DBWriter.addQueueItem(context, false, false, newest.getId(), oldFavorite.getId()));
        await(DBWriter.setItemsHidden(true, oldHidden.getId()));
        await(DBWriter.setItemsRating(FeedItem.RATING_DOWN, oldFavorite.getId()));
        await(DBWriter.recordListen(oldest.getId(), T0, T0 + 600_000, 0, 1_800_000, 600_000, true));
        await(DBWriter.recordListen(oldUntouched.getId(), T0, T0 + 5_000, 0, 5_000, 5_000, false));

        JsonObject content = SnapshotBuilder.content(SnapshotCollector.collect(context));

        JsonArray feeds = content.getAsJsonArray("feeds");
        assertEquals(2, feeds.size());
        JsonObject show = byId(feeds, feed.getId());
        assertEquals("Show", show.get("title").getAsString());
        assertTrue(show.get("custom_title").isJsonNull());
        assertEquals("https://show.example/feed", show.get("url").getAsString());
        assertEquals("A show about things.", show.get("description").getAsString());
        assertTrue(show.get("subscribed").getAsBoolean());
        assertEquals("[\"Science\"]", show.get("tags").toString());
        assertFalse(show.get("audiobook").getAsBoolean());
        assertFalse(byId(feeds, previewed.getId()).get("subscribed").getAsBoolean());

        Map<Long, JsonObject> episodes = new HashMap<>();
        for (JsonElement e : content.getAsJsonArray("episodes")) {
            episodes.put(e.getAsJsonObject().get("id").getAsLong(), e.getAsJsonObject());
        }
        assertEquals("every episode of the subscribed feed", 60, episodes.size());
        assertTrue(episodes.get(oldHidden.getId()).get("hidden").getAsBoolean());
        assertFalse(episodes.get(oldFavorite.getId()).get("hidden").getAsBoolean());
        assertTrue(episodes.containsKey(oldest.getId()));
        assertTrue(episodes.containsKey(oldFavorite.getId()));
        assertTrue(episodes.containsKey(oldBookmarked.getId()));
        assertTrue(episodes.containsKey(oldUntouched.getId()));
        assertTrue("only the stateful and the newest 50 are described",
                episodes.get(oldUntouched.getId()).get("description").isJsonNull());
        assertEquals("down", episodes.get(oldFavorite.getId()).get("rating").getAsString());
        assertTrue(episodes.get(oldBookmarked.getId()).get("rating").isJsonNull());
        assertFalse("previewed feeds contribute only episodes with state",
                episodes.containsKey(previewed.getItems().get(0).getId()));

        assertEquals("played", episodes.get(oldest.getId()).get("state").getAsString());
        assertTrue(episodes.get(oldFavorite.getId()).get("favorite").getAsBoolean());
        JsonObject latest = episodes.get(newest.getId());
        assertEquals("guid-59", latest.get("guid").getAsString());
        assertEquals(feed.getId(), latest.get("feed_id").getAsLong());
        assertEquals("https://show.example/59.mp3", latest.get("url").getAsString());
        assertEquals(1_800_000, latest.get("duration_ms").getAsLong());
        assertEquals("https://show.example/59.vtt", latest.get("transcript_url").getAsString());
        assertEquals("text/vtt", latest.get("transcript_type").getAsString());
        String description = latest.get("description").getAsString();
        assertTrue(description, description.startsWith("Show notes with a link. More words here"));
        assertTrue(description.length() <= SnapshotBuilder.MAX_DESCRIPTION);
        assertFalse(description.contains("<"));
        assertTrue(latest.get("pub_date").getAsString().endsWith("Z"));
        assertTrue(latest.get("last_played_at").isJsonNull());
        assertTrue(episodes.get(items.get(13).getId()).get("transcript_url").isJsonNull());

        assertEquals("[" + newest.getId() + "," + oldFavorite.getId() + "]",
                content.getAsJsonArray("queue").toString());

        JsonArray bookmarks = content.getAsJsonArray("bookmarks");
        assertEquals(1, bookmarks.size());
        JsonObject bookmark = bookmarks.get(0).getAsJsonObject();
        assertEquals(oldBookmarked.getId(), bookmark.get("episode_id").getAsLong());
        assertEquals(61_000, bookmark.get("position_ms").getAsLong());
        assertEquals("good bit", bookmark.get("note").getAsString());
        assertEquals("2023-11-14T22:13:20Z", bookmark.get("created_at").getAsString());

        JsonArray listens = content.getAsJsonArray("listens");
        assertEquals("the 5 s session is left out", 1, listens.size());
        JsonObject listen = listens.get(0).getAsJsonObject();
        assertEquals(oldest.getId(), listen.get("episode_id").getAsLong());
        assertEquals("2023-11-14T22:13:20Z", listen.get("started_at").getAsString());
        assertEquals("2023-11-14T22:23:20Z", listen.get("ended_at").getAsString());
        assertEquals(0, listen.get("from_ms").getAsLong());
        assertEquals(1_800_000, listen.get("to_ms").getAsLong());
        assertEquals(600_000, listen.get("played_ms").getAsLong());
        assertTrue(listen.get("completed").getAsBoolean());

        JsonObject full = SnapshotBuilder.withHeader(content, T0, "9.9");
        assertEquals(1, full.get("format").getAsInt());
        assertEquals("9.9", full.get("app_version").getAsString());
        assertNotNull(full.getAsJsonArray("feeds"));
    }

    @Test
    public void excerptStripsHtmlAndCutsAtAWord() {
        assertNull(SnapshotBuilder.excerpt(null));
        assertNull(SnapshotBuilder.excerpt("  <p> </p> "));
        assertEquals("Hello world", SnapshotBuilder.excerpt("<div>Hello\n\n  <i>world</i></div>"));
        StringBuilder words = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            words.append("word").append(i).append(' ');
        }
        String cut = SnapshotBuilder.excerpt(words.toString());
        assertNotNull(cut);
        assertTrue(cut.length() <= SnapshotBuilder.MAX_DESCRIPTION);
        assertTrue(cut, cut.endsWith("…"));
        assertFalse(cut, cut.endsWith(" …"));
    }

    @Test
    public void lastUpdateIsIsoOrNull() {
        assertEquals("2026-12-14T10:00:00Z", SnapshotBuilder.lastUpdate("Mon, 14 Dec 2026 10:00:00 GMT"));
        assertNull(SnapshotBuilder.lastUpdate(null));
        assertNull(SnapshotBuilder.lastUpdate("\"etag-value\""));
    }

    private static JsonObject byId(JsonArray array, long id) {
        for (JsonElement e : array) {
            if (e.getAsJsonObject().get("id").getAsLong() == id) {
                return e.getAsJsonObject();
            }
        }
        throw new AssertionError("no element with id " + id);
    }

    private static Feed feed(String title, String url, boolean subscribed) {
        Feed feed = new Feed(url, null, title);
        feed.setPreferences(new FeedPreferences(0, true, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF,
                null, null, new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL,
                0, 0, false, new HashSet<>(), false, 0, false, false));
        feed.setSubscribed(subscribed);
        return feed;
    }

    private static FeedItem item(Feed feed, int n) {
        String base = feed.getDownload_url().replace("/feed", "/");
        FeedItem item = new FeedItem(0, "Episode " + n, "guid-" + n, base + n,
                new Date(T0 + n * DAY), FeedItem.UNPLAYED, feed);
        FeedMedia media = new FeedMedia(item, base + n + ".mp3", 1000L, "audio/mpeg");
        media.setDuration(1_800_000);
        item.setMedia(media);
        return item;
    }

    private static void await(Future<?> future) throws Exception {
        future.get();
    }
}
