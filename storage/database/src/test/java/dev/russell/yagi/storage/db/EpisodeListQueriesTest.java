package dev.russell.yagi.storage.db;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.Cursor;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;

import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedItemFilter;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.mapper.FeedItemCursorMapper;

/**
 * The podcast-wide episode lists (All Episodes and its count, the new items and their count) hold
 * every subscribed feed, including local folders that the removed audiobook features had flagged,
 * and leave unsubscribed feeds out.
 */
@RunWith(RobolectricTestRunner.class)
public class EpisodeListQueriesTest {

    private Db db;
    private Feed podcast;
    private Feed formerAudiobook;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        Db.init(context);
        db = Db.getInstance();
        podcast = feed("https://example.com/podcast.xml", "Podcast", true, FeedItem.NEW, FeedItem.PLAYED);
        formerAudiobook = feed("FocusPodcastLocal:content://book", "Book", true,
                FeedItem.UNPLAYED, FeedItem.UNPLAYED, FeedItem.PLAYED);
        Feed unsubscribed = feed("https://example.com/preview.xml", "Preview", false, FeedItem.UNPLAYED);
        db.setCompleteFeed(podcast, formerAudiobook, unsubscribed);
        db.getDb().execSQL("UPDATE " + DbSchema.TABLE_NAME_FEEDS + " SET " + DbSchema.KEY_AUDIOBOOK + " = 1"
                + " WHERE " + DbSchema.KEY_ID + " = " + formerAudiobook.getId());
    }

    @After
    public void tearDown() {
        Db.tearDownTests();
        ApplicationProvider.getApplicationContext().deleteDatabase(Db.DATABASE_NAME);
    }

    @Test
    public void allEpisodesListsEverySubscribedFeed() {
        List<Long> feedIds = feedIdsOf(db.getRecentlyPublishedItemsCursor(0, 100, FeedItemFilter.unfiltered()));
        assertEquals(5, feedIds.size());
        assertEquals(2, Collections.frequency(feedIds, podcast.getId()));
        assertEquals(3, Collections.frequency(feedIds, formerAudiobook.getId()));
    }

    @Test
    public void totalCountWithoutFilterMatchesTheList() {
        try (Cursor cursor = db.getTotalEpisodeCountCursor(FeedItemFilter.unfiltered())) {
            assertTrue(cursor.moveToFirst());
            assertEquals(5, cursor.getInt(0));
        }
    }

    @Test
    public void totalCountWithFilterLeavesOutUnsubscribedFeeds() {
        try (Cursor cursor = db.getTotalEpisodeCountCursor(new FeedItemFilter(FeedItemFilter.UNPLAYED))) {
            assertTrue(cursor.moveToFirst());
            assertEquals(3, cursor.getInt(0));
        }
    }

    @Test
    public void unplayedTracksOfAFormerAudiobookAreNotNew() {
        List<Long> feedIds = feedIdsOf(db.getNewItemsCursor(0, 100));
        assertEquals(Collections.singletonList(podcast.getId()), feedIds);
        assertEquals(1, db.getNumberOfNewItems());
    }

    private static List<Long> feedIdsOf(Cursor cursor) {
        List<Long> ids = new ArrayList<>();
        try (Cursor c = cursor) {
            while (c.moveToNext()) {
                ids.add(FeedItemCursorMapper.convert(c).getFeedId());
            }
        }
        return ids;
    }

    private static Feed feed(String url, String title, boolean subscribed, int... states) {
        Feed feed = new Feed(url, null, title);
        feed.setSubscribed(subscribed);
        FeedPreferences preferences = new FeedPreferences(0, false, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF, null, null,
                new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL, 0, 0, false, new HashSet<>(),
                false, 0, false, false);
        feed.setPreferences(preferences);
        ArrayList<FeedItem> items = new ArrayList<>();
        for (int i = 0; i < states.length; i++) {
            items.add(new FeedItem(0, title + i, "guid-" + title + i, url + "#" + i,
                    new Date(1_600_000_000_000L + i), states[i], feed));
        }
        feed.setItems(items);
        return feed;
    }
}
