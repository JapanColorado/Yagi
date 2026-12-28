package dev.russell.yagi.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.pref.UsageStatistics;
import dev.russell.yagi.core.sync.SynchronizationCredentials;
import dev.russell.yagi.core.sync.SynchronizationSettings;
import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.Db;

/**
 * Round trips for the ad auto-skip storage layer: the {@code ad_segments} table through
 * {@link DBWriter} and {@link DBReader}, and the per-feed ad-skip override.
 *
 * <p>The setup mirrors {@link DBReaderWriterTest}: core is initialised piece by piece rather than
 * through {@code ClientConfig.initialize}, and every write is awaited through its {@link Future} so
 * the single-threaded database executor has finished before anything is asserted.</p>
 */
@RunWith(RobolectricTestRunner.class)
public class AdSegmentStorageTest {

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
    public void adSegmentsRoundTripInStartOrder() throws Exception {
        FeedItem item = storedItem("Sponsored episode");

        await(DBWriter.replaceAdSegments(item.getId(), AdSegment.Source.DETECTED, Arrays.asList(
                new AdSegment(item.getId(), 90_000, 120_000, AdSegment.Source.DETECTED, 0.8f),
                new AdSegment(item.getId(), 10_000, 40_000, AdSegment.Source.DETECTED, 0.9f))));

        List<AdSegment> stored = DBReader.loadAdSegmentsOfFeedItem(item.getId());
        assertEquals(2, stored.size());
        assertEquals(10_000, stored.get(0).getStartMs());
        assertEquals(40_000, stored.get(0).getEndMs());
        assertEquals(0.9f, stored.get(0).getConfidence(), 0.0001f);
        assertEquals(AdSegment.Source.DETECTED, stored.get(0).getSource());
        assertTrue(stored.get(0).isEnabled());
        assertEquals(item.getId(), stored.get(0).getFeedItemId());
        assertEquals(90_000, stored.get(1).getStartMs());
        assertTrue("every stored segment must have a row id", stored.get(0).getId() > 0);
    }

    @Test
    public void replacingOneSourceLeavesTheOtherSourcesAlone() throws Exception {
        FeedItem item = storedItem("Mixed sources");
        await(DBWriter.replaceAdSegments(item.getId(), AdSegment.Source.DETECTED,
                Collections.singletonList(
                        new AdSegment(item.getId(), 10_000, 20_000, AdSegment.Source.DETECTED, 0.7f))));
        await(DBWriter.addAdSegment(
                new AdSegment(item.getId(), 50_000, 60_000, AdSegment.Source.MANUAL, 1f)));

        // The detector runs again and finds something different.
        await(DBWriter.replaceAdSegments(item.getId(), AdSegment.Source.DETECTED,
                Collections.singletonList(
                        new AdSegment(item.getId(), 15_000, 25_000, AdSegment.Source.DETECTED, 0.95f))));

        List<AdSegment> stored = DBReader.loadAdSegmentsOfFeedItem(item.getId());
        assertEquals(2, stored.size());
        assertEquals(15_000, stored.get(0).getStartMs());
        assertEquals(AdSegment.Source.DETECTED, stored.get(0).getSource());
        assertEquals("the manual segment must survive a detector re-run",
                AdSegment.Source.MANUAL, stored.get(1).getSource());
        assertEquals(50_000, stored.get(1).getStartMs());
    }

    @Test
    public void manualSegmentCanBeToggledAndDeleted() throws Exception {
        FeedItem item = storedItem("Toggled episode");
        await(DBWriter.addAdSegment(
                new AdSegment(item.getId(), 30_000, 45_000, AdSegment.Source.MANUAL, 1f)));

        AdSegment stored = onlySegment(item.getId());
        assertTrue(stored.isEnabled());

        await(DBWriter.setAdSegmentEnabled(stored.getId(), item.getId(), false));
        assertFalse("the segment must read back disabled", onlySegment(item.getId()).isEnabled());

        await(DBWriter.setAdSegmentEnabled(stored.getId(), item.getId(), true));
        assertTrue(onlySegment(item.getId()).isEnabled());

        await(DBWriter.deleteAdSegment(stored.getId(), item.getId()));
        assertTrue(DBReader.loadAdSegmentsOfFeedItem(item.getId()).isEmpty());
    }

    @Test
    public void aDeletedGuessLeavesAMarkerThatIsNeverListed() throws Exception {
        FeedItem item = storedItem("Guessed episode");
        await(DBWriter.replaceAdSegments(item.getId(), AdSegment.Source.DETECTED,
                Collections.singletonList(
                        new AdSegment(item.getId(), 30_000, 90_000, AdSegment.Source.DETECTED, 0.9f))));

        await(DBWriter.deleteAdSegment(onlySegment(item.getId()).getId(), item.getId()));

        assertTrue("gone for players and lists", DBReader.loadAdSegmentsOfFeedItem(item.getId()).isEmpty());
        List<AdSegment> dismissed = DBReader.loadDismissedAdSegmentsOfFeedItem(item.getId());
        assertEquals(1, dismissed.size());
        assertEquals(30_000, dismissed.get(0).getStartMs());
        assertEquals(90_000, dismissed.get(0).getEndMs());
        assertFalse(dismissed.get(0).isEnabled());

        // the detector replacing its own rows leaves the marker alone
        await(DBWriter.replaceAdSegments(item.getId(), AdSegment.Source.DETECTED,
                Collections.<AdSegment>emptyList()));
        assertEquals(1, DBReader.loadDismissedAdSegmentsOfFeedItem(item.getId()).size());
    }

    @Test
    public void episodesWithoutSegmentsReadBackAsAnEmptyList() throws Exception {
        FeedItem item = storedItem("Ad free");
        assertTrue(DBReader.loadAdSegmentsOfFeedItem(item.getId()).isEmpty());
    }

    @Test
    public void deletingAnEpisodeDeletesItsAdSegments() throws Exception {
        Feed feed = subscribedFeed("Cascade", "https://c.example/feed.xml");
        FeedItem kept = item(feed, "Kept");
        FeedItem removed = item(feed, "Removed");
        feed.setItems(new ArrayList<>(Arrays.asList(kept, removed)));
        await(DBWriter.addNewFeed(context, feed));

        await(DBWriter.replaceAdSegments(kept.getId(), AdSegment.Source.DETECTED,
                Collections.singletonList(
                        new AdSegment(kept.getId(), 1_000, 2_000, AdSegment.Source.DETECTED, 0.6f))));
        await(DBWriter.replaceAdSegments(removed.getId(), AdSegment.Source.DETECTED,
                Collections.singletonList(
                        new AdSegment(removed.getId(), 3_000, 4_000, AdSegment.Source.DETECTED, 0.6f))));

        Db adapter = Db.getInstance();
        adapter.open();
        adapter.removeFeedItems(Collections.singletonList(removed));
        adapter.close();

        assertTrue("segments must not outlive their episode",
                DBReader.loadAdSegmentsOfFeedItem(removed.getId()).isEmpty());
        assertEquals("an untouched episode keeps its segments",
                1, DBReader.loadAdSegmentsOfFeedItem(kept.getId()).size());
    }

    @Test
    public void feedPreferencesPersistAdSkipOverride() throws Exception {
        Feed feed = subscribedFeed("Prefs", "https://p.example/feed.xml");
        await(DBWriter.addNewFeed(context, feed));

        Feed reloaded = DBReader.getFeed(feed.getId());
        assertNotNull(reloaded);
        assertNull("a new feed must follow the global default",
                reloaded.getPreferences().getAdSkipOverride());

        FeedPreferences preferences = reloaded.getPreferences();
        preferences.setAdSkipOverride(Boolean.FALSE);
        await(DBWriter.setFeedPreferences(preferences));
        assertEquals(Boolean.FALSE, DBReader.getFeedPreferences(feed.getId()).getAdSkipOverride());

        preferences.setAdSkipOverride(Boolean.TRUE);
        await(DBWriter.setFeedPreferences(preferences));
        assertEquals(Boolean.TRUE, DBReader.getFeed(feed.getId()).getPreferences().getAdSkipOverride());

        preferences.setAdSkipOverride(null);
        await(DBWriter.setFeedPreferences(preferences));
        assertNull(DBReader.getFeedPreferences(feed.getId()).getAdSkipOverride());
    }

    // --------------------------------------------------------------- helpers

    private AdSegment onlySegment(long feedItemId) {
        List<AdSegment> segments = DBReader.loadAdSegmentsOfFeedItem(feedItemId);
        assertEquals(1, segments.size());
        return segments.get(0);
    }

    @Test
    public void seamsOfAFileGoWithTheFile() throws Exception {
        File file = File.createTempFile("episode", ".mp3");
        Feed feed = subscribedFeed("Stitched feed", "https://example.com/stitched.xml");
        FeedItem item = item(feed, "Stitched episode");
        FeedMedia media = new FeedMedia(item, "https://example.com/stitched.mp3", 1, "audio/mpeg");
        media.setFile_url(file.getPath());
        media.setDownloaded(true);
        item.setMedia(media);
        feed.setItems(new ArrayList<>(Collections.singletonList(item)));
        await(DBWriter.addNewFeed(context, feed));
        await(DBWriter.replaceAdSegments(item.getId(), AdSegment.Source.SPLICED,
                Collections.singletonList(
                        new AdSegment(item.getId(), 10_000, 40_000, AdSegment.Source.SPLICED, 0.95f))));
        await(DBWriter.replaceAdSegments(item.getId(), AdSegment.Source.TRANSCRIPT,
                Collections.singletonList(
                        new AdSegment(item.getId(), 80_000, 99_000, AdSegment.Source.TRANSCRIPT, 0.9f))));
        Prefs.markAdAnalyzed(media.getId());
        await(DBWriter.addAdSegment(
                new AdSegment(item.getId(), 50_000, 60_000, AdSegment.Source.MANUAL, 1f)));
        assertEquals(AdSegment.Source.SPLICED,
                DBReader.loadAdSegmentsOfFeedItem(item.getId()).get(0).getSource());

        await(DBWriter.deleteFeedMediaOfItem(context, media.getId()));

        assertFalse(file.exists());
        assertEquals("the stream may carry other ads at other times",
                AdSegment.Source.MANUAL, onlySegment(item.getId()).getSource());
        assertFalse("the next file has to be analysed itself", Prefs.isAdAnalyzed(media.getId()));
    }

    @Test
    public void whatWasHeardInAFileWithoutSeamsStaysWhenItIsDeleted() throws Exception {
        File file = File.createTempFile("episode", ".mp3");
        Feed feed = subscribedFeed("Plain feed", "https://example.com/plain.xml");
        FeedItem item = item(feed, "Plain episode");
        FeedMedia media = new FeedMedia(item, "https://example.com/plain.mp3", 1, "audio/mpeg");
        media.setFile_url(file.getPath());
        media.setDownloaded(true);
        item.setMedia(media);
        feed.setItems(new ArrayList<>(Collections.singletonList(item)));
        await(DBWriter.addNewFeed(context, feed));
        await(DBWriter.replaceAdSegments(item.getId(), AdSegment.Source.TRANSCRIPT,
                Collections.singletonList(
                        new AdSegment(item.getId(), 80_000, 99_000, AdSegment.Source.TRANSCRIPT, 0.9f))));

        await(DBWriter.deleteFeedMediaOfItem(context, media.getId()));

        assertEquals(AdSegment.Source.TRANSCRIPT, onlySegment(item.getId()).getSource());
    }

    private FeedItem storedItem(String title) throws Exception {
        Feed feed = subscribedFeed(title + " feed", "https://example.com/" + title + ".xml");
        FeedItem item = item(feed, title);
        feed.setItems(new ArrayList<>(Collections.singletonList(item)));
        await(DBWriter.addNewFeed(context, feed));
        assertTrue(item.getId() > 0);
        return item;
    }

    private static void await(Future<?> future) throws InterruptedException, ExecutionException {
        future.get();
    }

    private static Feed subscribedFeed(String title, String url) {
        Feed feed = new Feed(url, null, title);
        feed.setDescription(title + " description");
        feed.setPreferences(new FeedPreferences(0, true, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF,
                null, null, new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL,
                0, 0, false, new HashSet<>(), false, 0, false, false));
        feed.setSubscribed(true);
        return feed;
    }

    private static FeedItem item(Feed feed, String title) {
        return new FeedItem(0, title, "guid-" + title, "https://example.com/" + title,
                new Date(1_600_000_000_000L), FeedItem.NEW, feed);
    }
}
