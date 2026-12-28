package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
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
import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.Db;

/** {@link AdAnalysisWorker#refreshSpliced}: a new download gets its own stitched-in ads at once. */
@RunWith(RobolectricTestRunner.class)
public class DownloadedSeamsTest {

    private static final double FRAME_MS = 1152 * 1000.0 / 44100;
    private static final int AD_AT = 12_345;
    private static final int AD_FRAMES = 1_200;

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private Application context;
    private FeedMedia media;
    private long itemId;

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
        Prefs.setAdSkipEnabled(true);
        media = storedDownload();
        itemId = media.getItem().getId();
        // What a stream of the episode had.
        DBWriter.replaceAdSegments(itemId, AdSegment.Source.SPLICED, Collections.singletonList(
                new AdSegment(itemId, 10_000, 40_000, AdSegment.Source.SPLICED, 0.95f))).get();
    }

    @After
    public void tearDown() {
        DBWriter.tearDownTests();
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
        Prefs.resetForTests();
    }

    @Test
    public void theFilesAdsReplaceTheStreams() throws Exception {
        AdAnalysisWorker.refreshSpliced(media, true);

        List<AdSegment> stored = stored();
        assertEquals(1, stored.size());
        assertEquals(AdSegment.Source.SPLICED, stored.get(0).getSource());
        assertEquals(AD_AT * FRAME_MS, stored.get(0).getStartMs(), FRAME_MS + 1);
        assertEquals((AD_AT + AD_FRAMES) * FRAME_MS, stored.get(0).getEndMs(), FRAME_MS + 1);
    }

    @Test
    public void theStreamsAdsAreForgottenEvenWhenTheFileIsNotSearched() throws Exception {
        AdAnalysisWorker.refreshSpliced(media, false);
        assertTrue(stored().isEmpty());
    }

    private List<AdSegment> stored() throws Exception {
        // Writes are queued on one thread: this one runs after those of the call under test.
        DBWriter.replaceAdSegments(itemId, AdSegment.Source.DETECTED, new ArrayList<>()).get();
        return DBReader.loadAdSegmentsOfFeedItem(itemId);
    }

    private FeedMedia storedDownload() throws Exception {
        SyntheticMp3 adEncoder = new SyntheticMp3(5);
        adEncoder.flags = 0;
        List<byte[]> show = new SyntheticMp3(6).encode(24_000);
        File file = folder.newFile("episode.mp3");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(SyntheticMp3.join(show.subList(0, AD_AT), adEncoder.encode(AD_FRAMES),
                    show.subList(AD_AT, show.size())));
        }
        Feed feed = new Feed("https://example.com/feed.xml", null, "Stitched");
        feed.setDescription("description");
        feed.setPreferences(new FeedPreferences(0, true, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF,
                null, null, new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL,
                0, 0, false, new HashSet<>(), false, 0, false, false));
        feed.setSubscribed(true);
        FeedItem item = new FeedItem(0, "Episode", "guid", "https://example.com/1",
                new Date(1_600_000_000_000L), FeedItem.NEW, feed);
        FeedMedia stored = new FeedMedia(item, "https://example.com/1.mp3", 1, "audio/mpeg");
        stored.setFile_url(file.getPath());
        stored.setDownloaded(true);
        item.setMedia(stored);
        feed.setItems(new ArrayList<>(Collections.singletonList(item)));
        DBWriter.addNewFeed(context, feed).get();
        return stored;
    }
}
