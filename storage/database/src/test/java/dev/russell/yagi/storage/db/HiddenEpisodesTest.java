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

import dev.russell.yagi.model.feed.EpisodeSearchOptions;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedCounter;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedItemFilter;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.mapper.FeedItemCursorMapper;

/**
 * Hidden episodes: left out of what the user browses (All Episodes and its count, a podcast's
 * episode list and its count, search, the new items and the feed counters) unless the filter asks
 * for them, and still seen by the queries that load a feed's items for other reasons (refresh,
 * sync). Saving an item, as a feed refresh does, never resets the flag.
 */
@RunWith(RobolectricTestRunner.class)
public class HiddenEpisodesTest {

    private static final FeedItemFilter HIDDEN = new FeedItemFilter(new String[]{FeedItemFilter.HIDDEN});

    private Db db;
    private Feed feed;
    private FeedItem hiddenItem;

    @Before
    public void setUp() {
        Context context = ApplicationProvider.getApplicationContext();
        Db.init(context);
        db = Db.getInstance();
        feed = feed("https://example.com/podcast.xml", "Podcast", FeedItem.NEW, FeedItem.NEW, FeedItem.PLAYED);
        db.setCompleteFeed(feed);
        hiddenItem = feed.getItems().get(0);
        db.setFeedItemsHidden(true, hiddenItem.getId());
    }

    @After
    public void tearDown() {
        Db.tearDownTests();
        ApplicationProvider.getApplicationContext().deleteDatabase(Db.DATABASE_NAME);
    }

    @Test
    public void allEpisodesLeavesHiddenOutUnlessAskedFor() {
        Set<Long> shown = idsOf(db.getRecentlyPublishedItemsCursor(0, 100, FeedItemFilter.unfiltered()));
        assertEquals(2, shown.size());
        assertFalse(shown.contains(hiddenItem.getId()));
        assertEquals(2, count(db.getTotalEpisodeCountCursor(FeedItemFilter.unfiltered())));

        Set<Long> hidden = idsOf(db.getRecentlyPublishedItemsCursor(0, 100, HIDDEN));
        assertEquals(Set.of(hiddenItem.getId()), hidden);
        assertEquals(1, count(db.getTotalEpisodeCountCursor(HIDDEN)));
    }

    @Test
    public void feedListLeavesHiddenOutButTheFullListSeesThem() {
        assertEquals(2, idsOf(db.getVisibleItemsOfFeedCursor(feed, FeedItemFilter.unfiltered())).size());
        assertEquals(Set.of(hiddenItem.getId()), idsOf(db.getVisibleItemsOfFeedCursor(feed, HIDDEN)));
        assertEquals(2, db.getFeedItemCount(feed.getId(), FeedItemFilter.unfiltered()));
        assertEquals(1, db.getFeedItemCount(feed.getId(), HIDDEN));

        // refresh, sync and the rest load every item
        assertEquals(3, idsOf(db.getItemsOfFeedCursor(feed, FeedItemFilter.unfiltered())).size());
        assertEquals(3, db.getFeedItemCount(feed.getId()));
    }

    @Test
    public void hiddenEpisodesAreNotNewAndNotCounted() {
        Set<Long> newIds = idsOf(db.getNewItemsCursor(0, 100));
        assertEquals(1, newIds.size());
        assertFalse(newIds.contains(hiddenItem.getId()));
        assertEquals(1, db.getNumberOfNewItems());
        assertEquals(1, db.getFeedCounters(FeedCounter.SHOW_NEW, feed.getId()).get(feed.getId()));
        assertEquals(1, db.getFeedCounters(FeedCounter.SHOW_NEW_UNPLAYED_SUM, feed.getId()).get(feed.getId()));
    }

    @Test
    public void searchLeavesHiddenOutUnlessAskedFor() {
        EpisodeSearchOptions options = EpisodeSearchOptions.defaults();
        Set<Long> found = idsOf(db.searchItems("Podcast", options, System.currentTimeMillis()));
        assertEquals(2, found.size());
        assertFalse(found.contains(hiddenItem.getId()));
        Set<Long> hidden = idsOf(db.searchItems("Podcast", options.withFilter(HIDDEN), System.currentTimeMillis()));
        assertEquals(Set.of(hiddenItem.getId()), hidden);
    }

    @Test
    public void theFlagIsReadAndSurvivesASaveOfTheItem() {
        FeedItem loaded = itemsOf(db.getItemsOfFeedCursor(feed, FeedItemFilter.unfiltered())).stream()
                .filter(i -> i.getId() == hiddenItem.getId()).findFirst().orElseThrow();
        assertTrue(loaded.isHidden());

        // an in-memory copy that never read the flag (as a parsed feed's item merged in a refresh)
        hiddenItem.setHidden(false);
        hiddenItem.setTitle("Renamed");
        db.setSingleFeedItem(hiddenItem);
        assertEquals(Set.of(hiddenItem.getId()), idsOf(db.getVisibleItemsOfFeedCursor(feed, HIDDEN)));

        db.setFeedItemsHidden(false, hiddenItem.getId());
        assertEquals(3, idsOf(db.getVisibleItemsOfFeedCursor(feed, FeedItemFilter.unfiltered())).size());
    }

    @Test
    public void hiddenEpisodesCountAsUserState() {
        Set<Long> ids = new HashSet<>();
        try (Cursor cursor = db.getItemIdsWithUserStateCursor()) {
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0));
            }
        }
        assertTrue(ids.contains(hiddenItem.getId()));
    }

    private static int count(Cursor cursor) {
        try (Cursor c = cursor) {
            assertTrue(c.moveToFirst());
            return c.getInt(0);
        }
    }

    private static List<FeedItem> itemsOf(Cursor cursor) {
        List<FeedItem> items = new ArrayList<>();
        try (Cursor c = cursor) {
            while (c.moveToNext()) {
                items.add(FeedItemCursorMapper.convert(c));
            }
        }
        return items;
    }

    private static Set<Long> idsOf(Cursor cursor) {
        Set<Long> ids = new HashSet<>();
        for (FeedItem item : itemsOf(cursor)) {
            ids.add(item.getId());
        }
        return ids;
    }

    private static Feed feed(String url, String title, int... states) {
        Feed feed = new Feed(url, null, title);
        feed.setSubscribed(true);
        FeedPreferences preferences = new FeedPreferences(0, false, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF, null, null,
                new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL, 0, 0, false, new HashSet<>(),
                false, 0, false, false);
        feed.setPreferences(preferences);
        ArrayList<FeedItem> items = new ArrayList<>();
        for (int i = 0; i < states.length; i++) {
            items.add(new FeedItem(0, title + " episode " + i, "guid-" + title + i, url + "#" + i,
                    new Date(1_600_000_000_000L + i), states[i], feed));
        }
        feed.setItems(items);
        return feed;
    }
}
