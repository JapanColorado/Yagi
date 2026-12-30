package dev.russell.yagi.core.appsync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.google.gson.JsonParser;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;

import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.pref.UsageStatistics;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.DBWriter;
import dev.russell.yagi.core.sync.SynchronizationCredentials;
import dev.russell.yagi.core.sync.SynchronizationSettings;
import dev.russell.yagi.model.feed.Bookmark;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.Playlist;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.Db;

/** Each change type applied through {@link ChangeApplier} to the real database. */
@RunWith(RobolectricTestRunner.class)
public class DbLibraryTest {

    private Application context;
    private ChangeApplier applier;
    private Feed showA;
    private Feed showB;
    private Feed previewed;

    @Before
    public void setUp() throws Exception {
        context = ApplicationProvider.getApplicationContext();
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit();
        Prefs.resetForTests();
        Prefs.init(context);
        PlaybackPreferences.init(context);
        UsageStatistics.init(context);
        SynchronizationCredentials.init(context);
        SynchronizationSettings.init(context);
        Db.init(context);
        applier = new ChangeApplier(new DbLibrary(context));

        showA = feed("A", "https://a.example/feed", true);
        showA.setItems(new ArrayList<>(Arrays.asList(item(showA, "a1", "a1"), item(showA, "a2", "a2"),
                item(showA, "dup", "a3"))));
        showB = feed("B", "https://b.example/feed", true);
        showB.setItems(new ArrayList<>(Arrays.asList(item(showB, "dup", "b1"))));
        previewed = feed("P", "https://p.example/feed", false);
        previewed.setItems(new ArrayList<>(Arrays.asList(item(previewed, "p1", "p1"))));
        DBWriter.addNewFeed(context, showA, showB, previewed).get();
    }

    @After
    public void tearDown() {
        DBWriter.tearDownTests();
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
        Prefs.resetForTests();
    }

    private ChangeResult apply(String type, String args) {
        return applier.apply(new Change(1, type, JsonParser.parseString(args).getAsJsonObject()));
    }

    private static String ref(String guid, String feedUrl) {
        return "{\"guid\": \"" + guid + "\"" + (feedUrl == null ? "" : ", \"feed_url\": \"" + feedUrl + "\"") + "}";
    }

    private long id(Feed feed, int index) {
        return feed.getItems().get(index).getId();
    }

    private List<Long> queue() {
        List<Long> out = new ArrayList<>();
        for (long id : DBReader.getQueueIDList().toArray()) {
            out.add(id);
        }
        return out;
    }

    @Test
    public void queueChanges() {
        assertTrue(apply("queue_add", "{\"episode\": " + ref("a1", null) + ", \"position\": \"last\"}").isApplied());
        assertTrue(apply("queue_add", "{\"episode\": " + ref("a2", null) + ", \"position\": \"last\"}").isApplied());
        assertTrue(apply("queue_add", "{\"episode\": " + ref("dup", "https://b.example/feed")
                + ", \"position\": \"next\"}").isApplied());
        assertEquals(Arrays.asList(id(showB, 0), id(showA, 0), id(showA, 1)), queue());

        assertTrue(apply("queue_move", "{\"episode\": " + ref("a2", null) + ", \"index\": 0}").isApplied());
        assertEquals(Arrays.asList(id(showA, 1), id(showB, 0), id(showA, 0)), queue());

        assertTrue(apply("queue_remove", "{\"episode\": " + ref("dup", "https://b.example/feed") + "}").isApplied());
        assertEquals(Arrays.asList(id(showA, 1), id(showA, 0)), queue());

        ChangeResult bogus = apply("queue_add", "{\"episode\": {\"guid\": \"bogus-guid\", \"title\": \"Ghost\"}}");
        assertFalse(bogus.isApplied());
        assertEquals("no episode matches \"Ghost\" guid bogus-guid", bogus.getMessage());
    }

    @Test
    public void playlistChanges() {
        assertTrue(apply("queue_add", "{\"episode\": " + ref("a1", null) + "}").isApplied());
        assertTrue(apply("playlist_create", "{\"name\": \"Later\"}").isApplied());
        assertTrue(apply("queue_add", "{\"episode\": " + ref("a2", null) + ", \"playlist\": \"Later\"}").isApplied());
        assertTrue(apply("queue_add", "{\"episode\": " + ref("a1", null) + ", \"playlist\": \"later\","
                + " \"position\": \"next\"}").isApplied());
        assertEquals(Arrays.asList(id(showA, 0)), queue());

        List<Playlist> playlists = DBReader.getPlaylists();
        assertEquals("the queue is none of them", 1, playlists.size());
        Playlist later = playlists.get(0);
        assertEquals("Later", later.getName());
        assertEquals(2, later.getSize());
        assertEquals(id(showA, 0), DBReader.getPlaylistItemIds(later.getId()).get(0));

        assertTrue(apply("playlist_activate", "{\"playlist\": \"Later\"}").isApplied());
        assertEquals(later.getId(), DBReader.getCurrentPlaylistId());
        assertEquals("the queue stays what it was", Arrays.asList(id(showA, 0)), queue());
        assertTrue(apply("playlist_rename", "{\"playlist\": \"Later\", \"name\": \"Soon\"}").isApplied());
        ChangeResult deleted = apply("playlist_delete", "{\"playlist\": \"Soon\"}");
        assertTrue(String.valueOf(deleted), deleted.isApplied());
        assertEquals(0, DBReader.getPlaylists().size());
        assertEquals(Arrays.asList(id(showA, 0)), queue());
        assertFalse(apply("playlist_delete", "{\"playlist\": \"Queue\"}").isApplied());
    }

    @Test
    public void episodeByEnclosureUrl() {
        assertTrue(apply("favorite", "{\"episode\": {\"url\": \"https://b.example/b1.mp3\"}, \"favorite\": true}")
                .isApplied());
        assertTrue(DBReader.getFavoriteIDList().contains(id(showB, 0)));
    }

    @Test
    public void playedFavoriteAndBookmark() {
        assertTrue(apply("mark_played", "{\"episode\": " + ref("a1", null) + ", \"played\": true}").isApplied());
        FeedItem played = DBReader.getFeedItem(id(showA, 0));
        assertNotNull(played);
        assertTrue(played.isPlayed());
        assertTrue(apply("mark_played", "{\"episode\": " + ref("a1", null) + ", \"played\": false}").isApplied());
        FeedItem unplayed = DBReader.getFeedItem(id(showA, 0));
        assertNotNull(unplayed);
        assertFalse(unplayed.isPlayed());

        assertTrue(apply("favorite", "{\"episode\": " + ref("dup", "https://a.example/feed")
                + ", \"favorite\": true}").isApplied());
        assertTrue(DBReader.getFavoriteIDList().contains(id(showA, 2)));
        assertFalse(DBReader.getFavoriteIDList().contains(id(showB, 0)));
        assertTrue(apply("favorite", "{\"episode\": " + ref("dup", "https://a.example/feed")
                + ", \"favorite\": false}").isApplied());
        assertFalse(DBReader.getFavoriteIDList().contains(id(showA, 2)));

        assertTrue(apply("add_bookmark", "{\"episode\": " + ref("a2", null)
                + ", \"position_ms\": 61000, \"note\": \"here\"}").isApplied());
        List<Bookmark> bookmarks = DBReader.loadBookmarksOfFeedItem(id(showA, 1));
        assertEquals(1, bookmarks.size());
        assertEquals(61_000, bookmarks.get(0).getPositionMs());
        assertEquals("here", bookmarks.get(0).getNote());
    }

    @Test
    public void subscribeKnownFeedsAndUnsubscribe() {
        ChangeResult already = apply("subscribe", "{\"url\": \"https://a.example/feed\"}");
        assertTrue(already.isApplied());
        assertEquals("already subscribed", already.getMessage());

        assertTrue(apply("subscribe", "{\"url\": \"https://p.example/feed\"}").isApplied());
        Feed nowSubscribed = DBReader.getFeed(previewed.getId());
        assertNotNull(nowSubscribed);
        assertTrue(nowSubscribed.isSubscribed());

        assertTrue(apply("unsubscribe", "{\"url\": \"https://b.example/feed\"}").isApplied());
        assertNull(DBReader.getFeed(showB.getId()));
        ChangeResult missing = apply("unsubscribe", "{\"url\": \"https://b.example/feed\"}");
        assertFalse(missing.isApplied());
        assertTrue(missing.getMessage(), missing.getMessage().contains("not subscribed"));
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

    private static FeedItem item(Feed feed, String guid, String name) {
        String base = feed.getDownload_url().replace("/feed", "/");
        FeedItem item = new FeedItem(0, name, guid, base + name, new Date(1_700_000_000_000L),
                FeedItem.UNPLAYED, feed);
        FeedMedia media = new FeedMedia(item, base + name + ".mp3", 1000L, "audio/mpeg");
        media.setDuration(3_600_000);
        item.setMedia(media);
        return item;
    }
}
