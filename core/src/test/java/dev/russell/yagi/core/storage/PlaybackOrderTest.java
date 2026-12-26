package dev.russell.yagi.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.annotation.Nullable;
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
import dev.russell.yagi.model.feed.Playlist;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.storage.db.Db;

/**
 * One queue, plus playlists that only the user adds to: what plays after an episode
 * ({@link PlaybackOrder}), what a finished episode is taken out of, and what ends up in the queue
 * without being put there. Set up the same way as {@link QueuePlacementTest}.
 */
@RunWith(RobolectricTestRunner.class)
public class PlaybackOrderTest {

    private static final Date PUBLISHED = new Date(1_600_000_000_000L);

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

        feed = newFeed();
        List<FeedItem> items = new ArrayList<>();
        for (String title : Arrays.asList("A", "B", "C", "D", "E", "F")) {
            items.add(newItem(feed, title, PUBLISHED));
        }
        feed.setItems(items);
        await(DBWriter.addNewFeed(context, feed));
        PlaybackPreferences.writeNoMediaPlaying();
        PlaybackPreferences.writePlaylistResume(PlaybackPreferences.PLAYLIST_RESUME_FIRST);

        // "Best Of", which the user made, holds D, E and F; the queue is empty
        bestOf = DBWriter.createPlaylist("Best Of").get();
        await(DBWriter.placeInPlaylist(context, bestOf, false, false, id("D"), id("E"), id("F")));
    }

    @After
    public void tearDown() {
        DBWriter.tearDownTests();
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
        Prefs.resetForTests();
    }

    // ------------------------------------------------------- what plays next

    @Test
    public void theQueuePlaysInOrderAndThenPlaybackStops() throws Exception {
        await(DBWriter.addQueueItem(context, false, id("A"), id("B")));

        assertEquals("B", finish("A"));
        assertNull("no playlist was started, so nothing follows", finish("B"));
        assertEquals(Collections.emptyList(), titles(Playlist.QUEUE_ID));
        assertEquals(Arrays.asList("D", "E", "F"), titles(bestOf));
    }

    @Test
    public void aPlaylistPlaysInOrderToItsEnd() throws Exception {
        start(bestOf, "D");

        assertEquals("E", finish("D"));
        assertEquals("F", finish("E"));
        assertNull(finish("F"));
        assertEquals(Collections.emptyList(), titles(bestOf));
    }

    @Test
    public void theQueuePlaysFirstAndThenThePlaylistPicksUpAgain() throws Exception {
        start(bestOf, "D");
        await(DBWriter.playNext(context, false, id("A")));
        await(DBWriter.playLast(context, false, id("B")));

        assertEquals("A", finish("D"));
        assertEquals("B", finish("A"));
        assertEquals("E", finish("B"));
        assertEquals("F", finish("E"));
    }

    @Test
    public void anEpisodeFromOutsideThePlaylistDoesNotEndIt() throws Exception {
        start(bestOf, "D");
        assertEquals("E", finish("D"));

        // C is tapped somewhere else in the app while E plays
        assertEquals("E, which was not finished", "E", finish("C"));
        assertEquals(Arrays.asList("E", "F"), titles(bestOf));
    }

    @Test
    public void aPlaylistStartedInTheMiddleGoesOnFromThere() throws Exception {
        start(bestOf, "E");
        await(DBWriter.addQueueItem(context, false, id("A")));

        assertEquals("A", finish("E"));
        assertEquals("F", finish("A"));
        assertNull("it was played to its end; D was passed over", finish("F"));
        assertNull(finish("C"));
        assertEquals(Collections.singletonList("D"), titles(bestOf));
        assertEquals("pressing play starts it over", "D", PlaybackOrder.startOf(bestOf).getTitle());
    }

    @Test
    public void aSkippedEpisodeThatIsKeptDoesNotRestartTheQueue() throws Exception {
        await(DBWriter.addQueueItem(context, false, id("A"), id("B")));

        assertEquals("B", skipKeeping("A"));
        assertNull(skipKeeping("B"));
        assertEquals(Arrays.asList("A", "B"), titles(Playlist.QUEUE_ID));

        // finished instead, it makes way for what is still waiting
        assertEquals("A", finish("B"));
    }

    @Test
    public void changesToThePlaylistDoNotLoseItsPlace() throws Exception {
        start(bestOf, "E");
        await(DBWriter.movePlaylistItem(bestOf, 2, 0));
        assertEquals(Arrays.asList("F", "D", "E"), titles(bestOf));
        await(DBWriter.moveToTop(bestOf, id("E")));
        assertEquals("F", finish("E"));

        // the episode it would go on with is taken out: the one after it takes its place
        await(DBWriter.removeFromPlaylist(context, bestOf, false, id("F")));
        assertEquals("D", finish("A"));
    }

    @Test
    public void afterTheUpdateThePlaylistThatWasActiveGoesOn() throws Exception {
        // the database says which one was active, but not where it was
        await(DBWriter.setCurrentPlaylist(bestOf, PlaybackPreferences.PLAYLIST_RESUME_FIRST));

        assertEquals("the episode that was playing is in it", "F", finish("E"));
        PlaybackPreferences.writePlaylistResume(PlaybackPreferences.PLAYLIST_RESUME_FIRST);
        assertEquals("the episode that was playing is not in it", "D", finish("A"));
    }

    @Test
    public void upNextListsWhatWouldPlay() throws Exception {
        start(bestOf, "D");
        assertEquals(Arrays.asList("E", "F"), titlesOf(PlaybackOrder.upcomingFromPlaylist(id("D"))));
        assertEquals("E", finish("D"));
        assertEquals("while another episode plays",
                Arrays.asList("E", "F"), titlesOf(PlaybackOrder.upcomingFromPlaylist(id("A"))));

        await(DBWriter.setCurrentPlaylist(Playlist.QUEUE_ID, 0));
        assertTrue(PlaybackOrder.upcomingFromPlaylist(id("A")).isEmpty());
    }

    @Test
    public void pressingPlayResumesThePlaylistYouWereIn() throws Exception {
        assertEquals("D", PlaybackOrder.startOf(bestOf).getTitle());
        start(bestOf, "E");
        assertEquals("E", PlaybackOrder.startOf(bestOf).getTitle());
        assertNull(PlaybackOrder.startOf(Playlist.QUEUE_ID));
    }

    // ------------------------------------------------- what ends up in a list

    @Test
    public void playNextAndPlayLastGoToTheQueueWhileAPlaylistPlays() throws Exception {
        start(bestOf, "D");
        await(DBWriter.playNext(context, false, id("A")));
        await(DBWriter.playLast(context, false, id("B")));
        await(DBWriter.addQueueItem(context, false, id("C")));

        assertEquals(Arrays.asList("A", "B", "C"), titles(Playlist.QUEUE_ID));
        assertEquals(Arrays.asList("D", "E", "F"), titles(bestOf));
        assertTrue(DBReader.getFeedItem(id("A")).isTagged(FeedItem.TAG_QUEUE));
        assertFalse(DBReader.getFeedItem(id("D")).isTagged(FeedItem.TAG_QUEUE));
    }

    @Test
    public void aFinishedEpisodeLeavesTheQueueAndTheCurrentPlaylistOnly() throws Exception {
        long review = DBWriter.createPlaylist("Review").get();
        await(DBWriter.addToPlaylist(context, review, id("D")));
        await(DBWriter.addQueueItem(context, false, id("D"), id("A")));
        start(bestOf, "D");

        assertEquals("A", finish("D"));
        assertEquals(Collections.singletonList("A"), titles(Playlist.QUEUE_ID));
        assertEquals(Arrays.asList("E", "F"), titles(bestOf));
        assertEquals(Collections.singletonList("D"), titles(review));
    }

    @Test
    public void newEpisodesStayOutOfTheQueueUntilThePodcastIsSetToAddThem() throws Exception {
        assertFalse(feed.getPreferences().isQueueNewEpisodes());
        refresh("G", 1);
        assertEquals(Collections.emptyList(), titles(Playlist.QUEUE_ID));

        Feed saved = DBReader.getFeed(feed.getId());
        FeedPreferences preferences = saved.getPreferences();
        preferences.setQueueNewEpisodes(true);
        await(DBWriter.setFeedPreferences(preferences));
        assertTrue(DBReader.getFeed(feed.getId()).getPreferences().isQueueNewEpisodes());

        refresh("H", 2);
        assertEquals("only what is published from then on",
                Collections.singletonList("H"), titles(Playlist.QUEUE_ID));
        assertTrue("it is still a new episode", DBReader.getQueue().get(0).isNew());
        assertEquals(Arrays.asList("D", "E", "F"), titles(bestOf));
        refresh("H", 2);
        assertEquals(Collections.singletonList("H"), titles(Playlist.QUEUE_ID));
    }

    /**
     * A download puts its episode in no playlist any more, so the cleanup that spares what is in
     * one must not take an episode that has not been played.
     */
    @Test
    public void theCleanupKeepsDownloadsThatHaveNotBeenPlayed() throws Exception {
        for (String title : Arrays.asList("A", "B", "D")) {
            FeedMedia media = DBReader.getFeedItem(id(title)).getMedia();
            media.setFile_url("/nowhere/" + title + ".mp3");
            media.setDownloaded(true);
            await(DBWriter.setFeedMedia(media));
        }
        await(DBWriter.markItemPlayed(FeedItem.PLAYED, id("B"), id("D")));

        assertEquals("B only: A is unplayed and D is in a playlist",
                1, new APQueueCleanupAlgorithm().getReclaimableItems());
    }

    // --------------------------------------------------------------- helpers

    /** The user plays an episode out of a playlist. */
    private void start(long playlistId, String title) throws Exception {
        await(DBWriter.setCurrentPlaylist(playlistId, id(title)));
    }

    /** The episode plays to its end: the same calls, in the same order, as the player's. */
    @Nullable
    private String finish(String title) throws Exception {
        FeedItem item = DBReader.getFeedItem(id(title));
        FeedItem next = PlaybackOrder.next(item, true);
        await(DBWriter.removeFinished(context, false, item));
        return next == null ? null : next.getTitle();
    }

    @Nullable
    private String skipKeeping(String title) {
        FeedItem next = PlaybackOrder.next(DBReader.getFeedItem(id(title)), false);
        return next == null ? null : next.getTitle();
    }

    /** A refresh that finds one more episode, published {@code days} after the others. */
    private void refresh(String title, int days) {
        Feed fetched = newFeed();
        List<FeedItem> items = new ArrayList<>();
        for (FeedItem known : DBReader.getFeedItemList(DBReader.getFeed(feed.getId()))) {
            items.add(newItem(fetched, known.getTitle(), known.getPubDate()));
        }
        boolean known = false;
        for (FeedItem item : items) {
            known |= item.getTitle().equals(title);
        }
        if (!known) {
            items.add(newItem(fetched, title, new Date(PUBLISHED.getTime() + days * 86_400_000L)));
        }
        fetched.setItems(items);
        DBTasks.updateFeed(context, fetched, false);
    }

    private static Feed newFeed() {
        Feed feed = new Feed("https://a.example/feed.xml", null, "Order");
        feed.setSubscribed(true);
        feed.setPreferences(new FeedPreferences(0, true, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF,
                null, null, new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL,
                0, 0, false, new HashSet<>(), false, 0, false, false));
        return feed;
    }

    private static FeedItem newItem(Feed feed, String title, Date published) {
        FeedItem item = new FeedItem(0, title, "guid-" + title, "https://example.com/" + title,
                published, FeedItem.UNPLAYED, feed);
        item.setMedia(new FeedMedia(item, "https://example.com/" + title + ".mp3", 1000L, "audio/mpeg"));
        return item;
    }

    private long id(String title) {
        for (FeedItem item : feed.getItems()) {
            if (item.getTitle().equals(title)) {
                return item.getId();
            }
        }
        throw new IllegalArgumentException(title);
    }

    private static List<String> titles(long playlistId) {
        return titlesOf(DBReader.getPlaylistItems(playlistId));
    }

    private static List<String> titlesOf(List<FeedItem> items) {
        List<String> titles = new ArrayList<>();
        for (FeedItem item : items) {
            titles.add(item.getTitle());
        }
        return titles;
    }

    private static void await(Future<?> future) throws InterruptedException, ExecutionException {
        future.get();
    }
}
