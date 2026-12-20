package dev.russell.yagi.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;

/**
 * Plain JUnit tests for the pure helpers used by the feed merge and the missing-file sweep.
 */
public class DBTasksPureLogicTest {

    private static FeedItem item(String identifier, String title) {
        FeedItem item = new FeedItem();
        item.setItemIdentifier(identifier);
        item.setTitle(title);
        return item;
    }

    @Test
    public void indexPrefersIdentifierAndKeepsFirstDuplicate() {
        FeedItem a = item("guid-a", "A");
        FeedItem b = item(null, "Only title");
        FeedItem aAgain = item("guid-a", "A again");
        Map<String, FeedItem> index = DBTasks.indexByIdentifyingValue(Arrays.asList(a, b, aAgain));

        assertEquals(2, index.size());
        assertSame(a, index.get("guid-a"));
        assertSame(b, index.get("Only title"));
        assertNull(index.get("missing"));
    }

    @Test
    public void indexOfEmptyListIsEmpty() {
        assertTrue(DBTasks.indexByIdentifyingValue(Collections.emptyList()).isEmpty());
    }

    @Test
    public void fewMissingFilesAreIndividualDeletions() {
        assertFalse(DBTasks.looksLikeStorageOutage(1, 10));
        assertFalse(DBTasks.looksLikeStorageOutage(5, 10));
        assertFalse(DBTasks.looksLikeStorageOutage(3, 3)); // too few files to judge
    }

    @Test
    public void mostFilesMissingLooksLikeAnOutage() {
        assertTrue(DBTasks.looksLikeStorageOutage(6, 10));
        assertTrue(DBTasks.looksLikeStorageOutage(200, 200));
    }

    private static Feed feed(String url, String itunesId, boolean subscribed) {
        Feed feed = new Feed(url, null);
        feed.setItunesId(itunesId);
        feed.setSubscribed(subscribed);
        return feed;
    }

    @Test
    public void knownFeedMatchesByUrlWhenTheStoredOneHasAnItunesId() {
        Feed stored = feed("https://example.com/feed.xml", "12345", true);
        Feed imported = feed("https://example.com/feed.xml", null, true);
        assertSame(stored, DBTasks.findKnownFeed(Collections.singletonList(stored), imported));
    }

    @Test
    public void knownFeedFindsAPreviewAndPrefersTheSubscription() {
        Feed preview = feed("https://example.com/feed.xml", null, false);
        assertSame(preview, DBTasks.findKnownFeed(Collections.singletonList(preview),
                feed("https://example.com/feed.xml", null, true)));

        Feed subscribed = feed("https://example.com/feed.xml", "1", true);
        assertSame(subscribed, DBTasks.findKnownFeed(Arrays.asList(preview, subscribed),
                feed("https://example.com/feed.xml", null, true)));
    }

    @Test
    public void knownFeedPrefersTheIdentifyingValueAndOtherwiseFindsNothing() {
        Feed byItunes = feed("https://old.example.com/feed.xml", "777", true);
        Feed byUrl = feed("https://example.com/feed.xml", null, true);
        assertSame(byItunes, DBTasks.findKnownFeed(Arrays.asList(byUrl, byItunes),
                feed("https://example.com/feed.xml", "777", true)));
        assertNull(DBTasks.findKnownFeed(Arrays.asList(byUrl, byItunes),
                feed("https://other.example.com/feed.xml", null, true)));
    }
}
