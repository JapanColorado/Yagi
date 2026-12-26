package dev.russell.yagi.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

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
import java.util.concurrent.Future;

import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.pref.UsageStatistics;
import dev.russell.yagi.core.sync.SynchronizationCredentials;
import dev.russell.yagi.core.sync.SynchronizationSettings;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.SortOrder;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.Db;

/** What saving a refreshed feed keeps of the stored one. */
@RunWith(RobolectricTestRunner.class)
public class RefreshedFeedStorageTest {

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
    public void aRefreshKeepsSettingsChangedWhileItRan() throws Exception {
        Feed stored = store(feed("Show", "https://example.com/show.xml"));
        // the copy a refresh reads before it parses and merges
        Feed readByRefresh = DBReader.getFeed(stored.getId());
        assertNotNull(readByRefresh);

        // the user changes settings while the refresh is still running
        FeedPreferences prefs = DBReader.getFeed(stored.getId()).getPreferences();
        prefs.setFeedPlaybackSpeed(1.75f);
        prefs.setAdSkipOverride(Boolean.FALSE);
        await(DBWriter.setFeedPreferences(prefs));
        await(DBWriter.setFeedItemSortOrder(stored.getId(), SortOrder.DATE_OLD_NEW));

        readByRefresh.setTitle("Show, renamed");
        readByRefresh.setItems(new ArrayList<>());
        await(DBWriter.setRefreshedFeed(readByRefresh, false));

        Feed reloaded = DBReader.getFeed(stored.getId());
        assertNotNull(reloaded);
        assertEquals("the refresh's own change is saved", "Show, renamed", reloaded.getFeedTitle());
        assertTrue(reloaded.isSubscribed());
        assertEquals(1.75f, reloaded.getPreferences().getFeedPlaybackSpeed(), 0f);
        assertEquals(Boolean.FALSE, reloaded.getPreferences().getAdSkipOverride());
        assertEquals(SortOrder.DATE_OLD_NEW, reloaded.getSortOrder());
    }

    /**
     * A local feed that the removed audiobook features had flagged is refreshed with all the others
     * now. Its place, played state and order must survive that.
     */
    @Test
    public void aFormerAudiobookKeepsItsProgressThroughARefresh() throws Exception {
        Feed book = feed("Book", Feed.PREFIX_LOCAL_FOLDER + "content://book");
        book.setSortOrder(SortOrder.TRACK_ORDER);
        book.setItems(new ArrayList<>(Arrays.asList(
                track(book, "Ch 1.mp3", FeedItem.PLAYED, 0),
                track(book, "Ch 2.mp3", FeedItem.UNPLAYED, 30_000))));
        store(book);
        Db.getInstance().getDb().execSQL("UPDATE " + Db.TABLE_NAME_FEEDS + " SET audiobook = 1");

        // what the scan of an unchanged folder saves
        Feed scanned = DBReader.getFeed(book.getId());
        assertNotNull(scanned);
        scanned.setItems(DBReader.getFeedItemList(scanned));
        DBTasks.updateFeed(context, scanned, true);

        Feed reloaded = DBReader.getFeed(book.getId());
        assertNotNull(reloaded);
        assertTrue(reloaded.isSubscribed());
        assertEquals(SortOrder.TRACK_ORDER, reloaded.getSortOrder());
        List<FeedItem> items = DBReader.getFeedItemList(reloaded);
        assertEquals(2, items.size());
        for (FeedItem item : items) {
            boolean first = "Ch 1.mp3".equals(item.getLink());
            assertEquals(first, item.isPlayed());
            assertFalse(item.isNew());
            assertNotNull(item.getMedia());
            assertEquals(first ? 0 : 30_000, item.getMedia().getPosition());
        }
    }

    private static FeedItem track(Feed feed, String path, int state, int position) {
        FeedItem item = new FeedItem(0, path, "guid-" + path, path, new Date(1_600_000_000_000L), state, feed);
        item.setMedia(new FeedMedia(0, item, 60_000, position, 0, "audio/mpeg",
                "content://" + path, "content://" + path, false, null, 0, position > 0 ? 1000 : 0));
        return item;
    }

    private Feed store(Feed feed) throws Exception {
        await(DBWriter.addNewFeed(context, feed));
        return feed;
    }

    private static void await(Future<?> future) throws Exception {
        future.get();
    }

    private static Feed feed(String title, String url) {
        Feed feed = new Feed(url, null, title);
        feed.setSubscribed(true);
        feed.setItems(new ArrayList<>());
        FeedPreferences preferences = new FeedPreferences(0, false, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF, null, null,
                new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL, 0, 0, false, new HashSet<>(),
                false, 0, false, false);
        feed.setPreferences(preferences);
        return feed;
    }
}
