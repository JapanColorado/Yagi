package dev.russell.yagi.storage.db;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.Listen;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.mapper.FeedItemCursorMapper;

/**
 * Episode ratings (their own setter, kept by a refresh, read by the item mapper) and the listen
 * log (fragments merged into sessions, short sessions left out, finished sessions never
 * continued, rows removed with their episode), plus the full-catalogue id query of the sync.
 */
@RunWith(RobolectricTestRunner.class)
public class RatingsAndListensTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final long MIN = 60_000;

    private Db db;
    private Feed feed;
    private long itemId;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        Db.init(context);
        db = Db.getInstance();
        feed = feed("https://example.com/podcast.xml", true, 3);
        db.setCompleteFeed(feed);
        itemId = feed.getItems().get(0).getId();
    }

    @After
    public void tearDown() {
        Db.tearDownTests();
        ApplicationProvider.getApplicationContext().deleteDatabase(Db.DATABASE_NAME);
    }

    @Test
    public void ratingIsStoredAndSurvivesARefresh() {
        db.setFeedItemsRating(-5, itemId);
        assertEquals(FeedItem.RATING_DOWN, item(itemId).getRating());
        // an in-memory copy that never read the rating (as a parsed feed's item merged in a refresh)
        FeedItem refreshed = feed.getItems().get(0);
        refreshed.setRating(FeedItem.RATING_NONE);
        refreshed.setTitle("Renamed");
        db.setSingleFeedItem(refreshed);
        assertEquals(FeedItem.RATING_DOWN, item(itemId).getRating());
        db.setFeedItemsRating(FeedItem.RATING_UP, itemId);
        assertEquals(FeedItem.RATING_UP, item(itemId).getRating());
        assertTrue(userStateIds().contains(itemId));
        db.setFeedItemsRating(FeedItem.RATING_NONE, itemId);
        assertEquals(FeedItem.RATING_NONE, item(itemId).getRating());
        assertFalse(userStateIds().contains(itemId));
    }

    @Test
    public void fragmentsOfOneSittingMergeIntoOneSession() {
        db.recordListen(itemId, T0, T0 + 5_000, 0, 5_000, 5_000, false);
        // a seek: the next fragment starts right away somewhere else
        db.recordListen(itemId, T0 + 5_000, T0 + 20_000, 90_000, 105_000, 15_000, false);
        // a pause of five minutes, then more
        db.recordListen(itemId, T0 + 5 * MIN, T0 + 15 * MIN, 105_000, 705_000, 10 * MIN, false);
        List<Listen> listens = listens();
        assertEquals(1, listens.size());
        Listen listen = listens.get(0);
        assertEquals(T0, listen.getStartedAt());
        assertEquals(T0 + 15 * MIN, listen.getEndedAt());
        assertEquals(0, listen.getFromMs());
        assertEquals(705_000, listen.getToMs());
        assertEquals(20_000 + 10 * MIN, listen.getPlayedMs());
        assertFalse(listen.isCompleted());
        assertTrue(userStateIds().contains(itemId));
    }

    @Test
    public void shortSessionsAreLeftOutAndLongGapsStartANewSession() {
        db.recordListen(itemId, T0, T0 + 10_000, 0, 10_000, 10_000, false);
        assertTrue(listens().isEmpty());
        // an hour later: a new session
        db.recordListen(itemId, T0 + 60 * MIN, T0 + 70 * MIN, 10_000, 610_000, 10 * MIN, false);
        List<Listen> listens = listens();
        assertEquals(1, listens.size());
        assertEquals(T0 + 60 * MIN, listens.get(0).getStartedAt());
    }

    @Test
    public void aFinishedSessionIsNeverContinued() {
        db.recordListen(itemId, T0, T0 + 30 * MIN, 0, 30 * MIN, 30 * MIN, false);
        // the end is reported after the fragment closed: it finishes the same session
        db.recordListen(itemId, T0 + 30 * MIN + 500, T0 + 30 * MIN + 500, 30 * MIN, 30 * MIN, 0, true);
        // played again right away: a relisten
        db.recordListen(itemId, T0 + 31 * MIN, T0 + 40 * MIN, 0, 9 * MIN, 9 * MIN, false);
        List<Listen> listens = listens();
        assertEquals(2, listens.size());
        assertTrue(listens.get(0).isCompleted());
        assertEquals(30 * MIN, listens.get(0).getPlayedMs());
        assertFalse(listens.get(1).isCompleted());
        assertEquals(T0 + 31 * MIN, listens.get(1).getStartedAt());
    }

    @Test
    public void otherEpisodesDoNotMerge() {
        long other = feed.getItems().get(1).getId();
        db.recordListen(itemId, T0, T0 + MIN, 0, MIN, MIN, false);
        db.recordListen(other, T0 + MIN, T0 + 2 * MIN, 0, MIN, MIN, false);
        assertEquals(2, listens().size());
    }

    @Test
    public void listensGoWithTheirEpisode() {
        db.recordListen(itemId, T0, T0 + MIN, 0, MIN, MIN, false);
        db.removeFeed(feed);
        assertTrue(listens().isEmpty());
        try (Cursor cursor = db.getDb().rawQuery("SELECT COUNT(*) FROM " + Db.TABLE_NAME_LISTENS, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(0, cursor.getInt(0));
        }
    }

    @Test
    public void fullCatalogueIsEveryEpisodeOfTheSubscribedFeeds() {
        Feed previewed = feed("https://example.com/other.xml", false, 2);
        db.setCompleteFeed(previewed);
        Set<Long> ids = new HashSet<>();
        try (Cursor cursor = db.getItemIdsOfSubscribedFeedsCursor()) {
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0));
            }
        }
        Set<Long> expected = new HashSet<>();
        for (FeedItem item : feed.getItems()) {
            expected.add(item.getId());
        }
        assertEquals(expected, ids);
    }

    private FeedItem item(long id) {
        try (Cursor cursor = db.getFeedItemCursor(new String[]{String.valueOf(id)})) {
            assertTrue(cursor.moveToFirst());
            return FeedItemCursorMapper.convert(cursor);
        }
    }

    private List<Listen> listens() {
        List<Listen> out = new ArrayList<>();
        try (Cursor cursor = db.getAllListensCursor()) {
            while (cursor.moveToNext()) {
                out.add(Db.listenFromCursor(cursor));
            }
        }
        return out;
    }

    private Set<Long> userStateIds() {
        Set<Long> ids = new HashSet<>();
        try (Cursor cursor = db.getItemIdsWithUserStateCursor()) {
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0));
            }
        }
        return ids;
    }

    private static Feed feed(String url, boolean subscribed, int count) {
        Feed feed = new Feed(url, null, url);
        feed.setSubscribed(subscribed);
        FeedPreferences preferences = new FeedPreferences(0, false, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF, null, null,
                new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL, 0, 0, false, new HashSet<>(),
                false, 0, false, false);
        feed.setPreferences(preferences);
        ArrayList<FeedItem> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            items.add(new FeedItem(0, "episode " + i, url + "-guid-" + i, url + "#" + i,
                    new Date(1_600_000_000_000L + i), FeedItem.UNPLAYED, feed));
        }
        feed.setItems(items);
        return feed;
    }
}
