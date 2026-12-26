package dev.russell.yagi.core.storage;

import static org.junit.Assert.assertEquals;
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
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.Db;

/**
 * What the app adds to a playlist by itself ({@link DBWriter#addAutomatically}, used for downloads
 * that start and for episodes played from outside the playlists) never lands in a playlist the
 * user made, also while that one is active. Set up the same way as {@link QueuePlacementTest}.
 */
@RunWith(RobolectricTestRunner.class)
public class AutomaticPlaylistTest {

    private Application context;
    private Feed feed;
    private long bestOf;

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

        feed = new Feed("https://a.example/feed.xml", null, "Automatic");
        feed.setSubscribed(true);
        feed.setPreferences(new FeedPreferences(0, true, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF,
                null, null, new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL,
                0, 0, false, new HashSet<>(), false, 0, false, false));
        List<FeedItem> items = new ArrayList<>();
        for (String title : Arrays.asList("A", "B", "C", "D", "E")) {
            FeedItem item = new FeedItem(0, title, "guid-" + title, "https://example.com/" + title,
                    new Date(1_600_000_000_000L), FeedItem.UNPLAYED, feed);
            item.setMedia(new FeedMedia(item, "https://example.com/" + title + ".mp3", 1000L, "audio/mpeg"));
            items.add(item);
        }
        feed.setItems(items);
        await(DBWriter.addNewFeed(context, feed));
        PlaybackPreferences.writeNoMediaPlaying();

        // The default playlist holds A; "Best Of", which the user made, holds C and B and is active.
        await(DBWriter.addQueueItem(context, false, id("A")));
        bestOf = DBWriter.createPlaylist("Best Of").get();
        await(DBWriter.placeInPlaylist(context, bestOf, false, false, id("C"), id("B")));
        await(DBWriter.setActivePlaylist(bestOf));
    }

    @After
    public void tearDown() {
        DBWriter.tearDownTests();
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
        Prefs.resetForTests();
    }

    @Test
    public void aPlayedEpisodeGoesToTheDefaultPlaylistNotTheActiveOne() throws Exception {
        await(DBWriter.addAutomatically(context, true, id("D")));

        assertEquals(Arrays.asList("C", "B"), titles(bestOf));
        assertEquals(Arrays.asList("A", "D"), titles(Db.DEFAULT_PLAYLIST_ID));
    }

    @Test
    public void aStartedDownloadGoesToTheDefaultPlaylistNotTheActiveOne() throws Exception {
        List<FeedItem> added = DBTasks.enqueueFeedItemsToDownload(context, items("D", "E"));

        assertEquals(2, added.size());
        assertEquals(Arrays.asList("C", "B"), titles(bestOf));
        assertEquals(Arrays.asList("A", "D", "E"), titles(Db.DEFAULT_PLAYLIST_ID));
    }

    @Test
    public void downloadingAnEpisodeOfAnyPlaylistCopiesItNowhere() throws Exception {
        List<FeedItem> added = DBTasks.enqueueFeedItemsToDownload(context, items("A", "B"));

        assertTrue(added.isEmpty());
        assertEquals(Arrays.asList("C", "B"), titles(bestOf));
        assertEquals(Collections.singletonList("A"), titles(Db.DEFAULT_PLAYLIST_ID));

        await(DBWriter.setActivePlaylist(Db.DEFAULT_PLAYLIST_ID));
        assertTrue(DBTasks.enqueueFeedItemsToDownload(context, items("A", "B")).isEmpty());
        assertEquals(Collections.singletonList("A"), titles(Db.DEFAULT_PLAYLIST_ID));
    }

    @Test
    public void playingAnEpisodeOfAnotherPlaylistDoesNotCopyIt() throws Exception {
        await(DBWriter.addAutomatically(context, true, id("A")));

        assertEquals(Arrays.asList("C", "B"), titles(bestOf));
        assertEquals(Collections.singletonList("A"), titles(Db.DEFAULT_PLAYLIST_ID));
    }

    @Test
    public void withTheDefaultPlaylistActiveNothingChanges() throws Exception {
        await(DBWriter.setActivePlaylist(Db.DEFAULT_PLAYLIST_ID));

        await(DBWriter.addAutomatically(context, true, id("D")));

        assertEquals(Arrays.asList("A", "D"), titles(Db.DEFAULT_PLAYLIST_ID));
        assertEquals(Arrays.asList("C", "B"), titles(bestOf));
    }

    @Test
    public void withoutTheDefaultPlaylistNothingIsAdded() throws Exception {
        await(DBWriter.deletePlaylist(context, Db.DEFAULT_PLAYLIST_ID));

        await(DBWriter.addAutomatically(context, true, id("D")));

        assertEquals(Arrays.asList("C", "B"), titles(bestOf));
        assertEquals(1, DBReader.getPlaylists().size());
    }

    @Test
    public void theUserStillAddsToTheActivePlaylist() throws Exception {
        await(DBWriter.addQueueItem(context, false, id("D")));
        await(DBWriter.playNext(context, false, id("E")));

        assertEquals(Arrays.asList("E", "C", "B", "D"), titles(bestOf));
        assertEquals(Collections.singletonList("A"), titles(Db.DEFAULT_PLAYLIST_ID));
    }

    @Test
    public void anEpisodeFinishedOutsideTheActivePlaylistLeavesTheDefaultOne() throws Exception {
        await(DBWriter.addAutomatically(context, true, id("D")));

        await(DBWriter.removeFinishedFromPlaylist(context, false, DBReader.getFeedItem(id("D"))));
        assertEquals(Collections.singletonList("A"), titles(Db.DEFAULT_PLAYLIST_ID));

        await(DBWriter.removeFinishedFromPlaylist(context, false, DBReader.getFeedItem(id("C"))));
        assertEquals(Collections.singletonList("B"), titles(bestOf));
        assertEquals(Collections.singletonList("A"), titles(Db.DEFAULT_PLAYLIST_ID));
    }

    @Test
    public void cancellingADownloadTakesItsAddBack() throws Exception {
        DBTasks.enqueueFeedItemsToDownload(context, items("D"));

        await(DBWriter.undoAutomaticAdd(context, id("D")));

        assertEquals(Collections.singletonList("A"), titles(Db.DEFAULT_PLAYLIST_ID));
        assertEquals(Arrays.asList("C", "B"), titles(bestOf));
    }

    // --------------------------------------------------------------- helpers

    private long id(String title) {
        for (FeedItem item : feed.getItems()) {
            if (item.getTitle().equals(title)) {
                return item.getId();
            }
        }
        throw new IllegalArgumentException(title);
    }

    private List<FeedItem> items(String... titles) {
        List<FeedItem> items = new ArrayList<>();
        for (String title : titles) {
            items.add(DBReader.getFeedItem(id(title)));
        }
        return items;
    }

    private static List<String> titles(long playlistId) {
        List<String> titles = new ArrayList<>();
        for (FeedItem item : DBReader.getPlaylistItems(playlistId)) {
            titles.add(item.getTitle());
        }
        return titles;
    }

    private static void await(Future<?> future) throws InterruptedException, ExecutionException {
        future.get();
    }
}
