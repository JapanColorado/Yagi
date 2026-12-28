package dev.russell.yagi.core.service.playback;

import static org.junit.Assert.assertEquals;

import android.app.Application;
import android.content.Context;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowSystemClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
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
import dev.russell.yagi.model.playback.Playable;
import dev.russell.yagi.storage.db.Db;
import io.reactivex.android.plugins.RxAndroidPlugins;
import io.reactivex.plugins.RxJavaPlugins;
import io.reactivex.schedulers.Schedulers;

/**
 * {@link PlaybackServiceAdSkipper} while an episode is streamed, downloaded and then played from the
 * file, whose stitched-in ads are at other times than the stream's.
 */
@RunWith(RobolectricTestRunner.class)
public class PlaybackServiceAdSkipperSourceTest {

    /** A service that plays what the test says; it is never created, so it has no player. */
    private static class FakeService extends PlaybackService {
        private Playable playable;
        private boolean streaming;
        private int position;
        private final List<Integer> seeks = new ArrayList<>();

        FakeService(Context context) {
            attachBaseContext(context);
        }

        @Override
        public Playable getPlayable() {
            return playable;
        }

        @Override
        public boolean isStreaming() {
            return streaming;
        }

        @Override
        public int getCurrentPosition() {
            return position;
        }

        @Override
        public int getDuration() {
            return 3_600_000;
        }

        @Override
        public float getCurrentPlaybackSpeed() {
            return 1f;
        }

        @Override
        public void seekTo(int target) {
            seeks.add(target);
            position = target;
        }
    }

    private Application context;
    private FakeService service;
    private long itemId;
    private long mediaId;

    @Before
    public void setUp() throws Exception {
        RxJavaPlugins.setIoSchedulerHandler(scheduler -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(scheduler -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(scheduler -> Schedulers.trampoline());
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
        StreamAds.forget();

        FeedMedia media = storedMedia();
        itemId = media.getItem().getId();
        mediaId = media.getId();
        // No analysis is to be queued by these tests.
        Prefs.markAdAnalyzed(mediaId);
        service = new FakeService(context);
    }

    @After
    public void tearDown() {
        DBWriter.tearDownTests();
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
        Prefs.resetForTests();
        StreamAds.forget();
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test
    public void theStreamsAdsAreStillSkippedAfterTheDownload() throws Exception {
        stream(600_000, 660_000);
        finishDownload(630_000, 690_000);

        playTo(599_000);
        playTo(603_500);

        assertEquals("the end of the stream's own break", Collections.singletonList(659_700), service.seeks);
    }

    @Test
    public void adsFoundInTheStreamAfterTheDownloadAreSkippedToo() throws Exception {
        stream(600_000, 660_000);
        finishDownload(630_000, 690_000);
        StreamAds.set(itemId, Arrays.asList(ad(600_000, 660_000), ad(1_800_000, 1_860_000)));
        service.adSkipper.onSegmentsChanged(itemId);

        playTo(1_803_500);

        assertEquals(Collections.singletonList(1_859_700), service.seeks);
    }

    @Test
    public void theDownloadsAdsAreSkippedAsSoonAsTheDownloadPlays() throws Exception {
        stream(600_000, 660_000);
        finishDownload(630_000, 690_000);
        playTo(300_000);

        // Nothing else changes in the database: the analysis is still transcribing.
        playTheDownload();
        playTo(603_500);
        assertEquals("the stream's break is show here", Collections.emptyList(), service.seeks);
        playTo(633_500);

        assertEquals(Collections.singletonList(689_700), service.seeks);
    }

    @Test
    public void changingToTheDownloadInTheMiddleOfAnAdSkipsIt() throws Exception {
        stream(600_000, 660_000);
        finishDownload(630_000, 690_000);
        playTo(599_000);
        service.position = 650_000;
        playTheDownload();

        playTo(650_000);

        assertEquals(Collections.singletonList(689_700), service.seeks);
    }

    @Test
    public void seekingIntoAnAdDuringALongPauseLetsItPlay() throws Exception {
        stream(600_000, 660_000);
        playTo(100_000);
        service.adSkipper.onPlaybackPaused();
        ShadowSystemClock.advanceBy(Duration.ofMinutes(20));

        playTo(630_000);
        playTo(631_000);

        assertEquals(Collections.emptyList(), service.seeks);
    }

    @Test
    public void aBreakIsSkippedAgainWhenPlayedIntoAgain() throws Exception {
        DBWriter.replaceAdSegments(itemId, AdSegment.Source.DETECTED, Collections.singletonList(
                new AdSegment(itemId, 600_000, 660_000, AdSegment.Source.DETECTED, 0.9f))).get();
        service.streaming = true;
        service.playable = DBReader.getFeedMedia(mediaId);
        service.adSkipper.onMediaChanged(service.playable);
        playTo(599_000);
        playTo(603_500);
        // The last three seconds of the ad play.
        playTo(658_000);
        playTo(659_000);
        playTo(700_000);
        // Rewound to before the ad.
        playTo(590_000);
        playTo(603_500);

        assertEquals(Arrays.asList(657_000, 657_000), service.seeks);
    }

    // --------------------------------------------------------------- helpers

    /** The episode is streamed and this break was found in the stream. */
    private void stream(long adStartMs, long adEndMs) throws Exception {
        service.streaming = true;
        service.playable = DBReader.getFeedMedia(mediaId);
        service.adSkipper.onMediaChanged(service.playable);
        StreamAds.set(itemId, Collections.singletonList(ad(adStartMs, adEndMs)));
        storeSpliced(adStartMs, adEndMs);
        service.adSkipper.onSegmentsChanged(itemId);
        playTo(0);
    }

    /** The stream plays on, the episode is downloaded and this break was found in the file. */
    private void finishDownload(long adStartMs, long adEndMs) throws Exception {
        FeedMedia media = DBReader.getFeedMedia(mediaId);
        media.setFile_url("/episode.mp3");
        media.setDownloaded(true);
        DBWriter.setFeedMedia(media).get();
        storeSpliced(adStartMs, adEndMs);
        service.adSkipper.onSegmentsChanged(itemId);
    }

    private void playTheDownload() {
        service.streaming = false;
        service.playable = DBReader.getFeedMedia(mediaId);
        service.adSkipper.onMediaChanged(service.playable);
    }

    /** The ticker looks a second later, and playback is here. */
    private void playTo(int positionMs) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1));
        service.position = positionMs;
        service.adSkipper.skipIfNecessary();
    }

    private void storeSpliced(long startMs, long endMs) throws Exception {
        DBWriter.replaceAdSegments(itemId, AdSegment.Source.SPLICED,
                Collections.singletonList(ad(startMs, endMs))).get();
    }

    private AdSegment ad(long startMs, long endMs) {
        return new AdSegment(itemId, startMs, endMs, AdSegment.Source.SPLICED, 0.95f);
    }

    private FeedMedia storedMedia() throws Exception {
        Feed feed = new Feed("https://example.com/feed.xml", null, "Stitched");
        feed.setDescription("description");
        feed.setPreferences(new FeedPreferences(0, true, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF,
                null, null, new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL,
                0, 0, false, new HashSet<>(), false, 0, false, false));
        feed.setSubscribed(true);
        FeedItem item = new FeedItem(0, "Episode", "guid", "https://example.com/1",
                new Date(1_600_000_000_000L), FeedItem.NEW, feed);
        FeedMedia media = new FeedMedia(item, "https://example.com/1.mp3", 1, "audio/mpeg");
        item.setMedia(media);
        feed.setItems(new ArrayList<>(Collections.singletonList(item)));
        DBWriter.addNewFeed(context, feed).get();
        return media;
    }
}
