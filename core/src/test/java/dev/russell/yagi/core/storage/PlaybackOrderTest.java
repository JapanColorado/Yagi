package dev.russell.yagi.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.database.sqlite.SQLiteDatabase;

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
import dev.russell.yagi.model.feed.FeedItemFilter;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.Playlist;
import dev.russell.yagi.model.feed.SortOrder;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.playback.base.PlayerStatus;
import dev.russell.yagi.storage.db.Db;

/**
 * One queue, playlists that only the user adds to, and podcasts that go on by themselves: what
 * plays after an episode ({@link PlaybackOrder}), shuffling ({@link DBWriter#setShuffled}), what a finished episode is taken out of, and what ends up in the queue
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
        PlaybackPreferences.clearPodcastSource();
        await(DBWriter.setFeedItemSortOrder(feed.getId(), SortOrder.EPISODE_TITLE_A_Z));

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
    public void theQueuePlaysInOrderAndThenThePodcastGoesOn() throws Exception {
        await(DBWriter.addQueueItem(context, false, id("A"), id("B")));
        await(DBWriter.startedFrom(Playlist.QUEUE_ID, item("A")));

        assertEquals("B", finish("A"));
        assertEquals("the podcast of the queue's last episode", "C", finish("B"));
        assertEquals("D", finish("C"));
        assertEquals(Collections.emptyList(), titles(Playlist.QUEUE_ID));
        assertEquals("no playlist was played", Arrays.asList("D", "E", "F"), titles(bestOf));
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
    public void anEpisodeStartedElsewhereGoesOnInItsPodcastAndThePlaylistKeepsItsPlace() throws Exception {
        start(bestOf, "D");
        assertEquals("E", finish("D"));
        await(DBWriter.markItemPlayed(FeedItem.PLAYED, id("D")));

        // A is tapped somewhere else in the app while E plays
        await(DBWriter.startedFrom(Playlist.NO_PLAYLIST, item("A")));
        assertEquals(Playlist.NO_PLAYLIST, DBReader.getCurrentPlaylistId());
        assertEquals("B", finish("A"));
        assertEquals("C", finish("B"));
        assertEquals("E, as D has been played", "E", finish("C"));
        assertEquals(Arrays.asList("E", "F"), titles(bestOf));
        assertEquals("E, which was not finished", "E", PlaybackOrder.startOf(bestOf).getTitle());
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
        assertEquals("not A again", "C", skipKeeping("B"));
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
        PlaybackPreferences.writePlaylistResume(bestOf, PlaybackPreferences.PLAYLIST_RESUME_FIRST);
        assertEquals("the episode that was playing is not in it", "D", finish("A"));
    }

    @Test
    public void upNextListsWhatWouldPlay() throws Exception {
        start(bestOf, "D");
        assertUpNext("D", UpNext.Source.PLAYLIST, Arrays.asList(), Arrays.asList("E", "F"));
        assertEquals("E", finish("D"));
        assertUpNext("A", UpNext.Source.PLAYLIST, Arrays.asList(), Arrays.asList("E", "F"));

        await(DBWriter.addQueueItem(context, false, id("F"), id("B")));
        assertUpNext("E", UpNext.Source.PLAYLIST, Arrays.asList("F", "B"), Arrays.asList());

        await(DBWriter.startedFrom(Playlist.NO_PLAYLIST, item("C")));
        assertUpNext("C", UpNext.Source.PODCAST, Arrays.asList("F", "B"), Arrays.asList("D", "E"));
        assertEquals("F", finish("C"));
        assertEquals("B", finish("F"));
        assertUpNext("B", UpNext.Source.PODCAST, Arrays.asList(), Arrays.asList("D", "E", "F"));
        assertEquals("D", finish("B"));
    }

    // ------------------------------------------------- the podcast that goes on

    @Test
    public void aPodcastGoesOnDownItsPageAndPassesOverWhatIsNotLeftToPlay() throws Exception {
        await(DBWriter.markItemPlayed(FeedItem.PLAYED, id("B")));
        await(DBWriter.setItemsHidden(true, id("C")));
        await(DBWriter.startedFrom(Playlist.NO_PLAYLIST, item("A")));

        assertEquals("B is played and C is hidden", "D", finish("A"));
        assertEquals("E", finish("D"));
        assertEquals("F", finish("E"));
        assertNull("the end of the page is the end", finish("F"));
    }

    @Test
    public void aPodcastFollowsTheSortOfItsPage() throws Exception {
        await(DBWriter.startedFrom(Playlist.NO_PLAYLIST, item("C")));
        assertEquals("D", titlesOf(PlaybackOrder.upNext(id("C")).fromSource).get(0));

        await(DBWriter.setFeedItemSortOrder(feed.getId(), SortOrder.EPISODE_TITLE_Z_A));
        assertEquals(SortOrder.EPISODE_TITLE_Z_A, PlaybackOrder.upNext(id("C")).sourceSort);
        assertEquals("B", finish("C"));
        assertEquals("A", finish("B"));
        assertNull(finish("A"));
    }

    @Test
    public void aPodcastPlaysOnlyWhatThePageFilterShows() throws Exception {
        await(DBWriter.addFavoriteItem(item("E")));
        await(DBWriter.setFeedItemsFilter(feed.getId(), Collections.singleton(FeedItemFilter.IS_FAVORITE)));
        await(DBWriter.startedFrom(Playlist.NO_PLAYLIST, item("B")));

        assertEquals("E", finish("B"));
        assertNull(finish("E"));
    }

    @Test
    public void theQueuePlaysFirstAndThenThePodcastPicksUpAgain() throws Exception {
        await(DBWriter.startedFrom(Playlist.NO_PLAYLIST, item("A")));
        await(DBWriter.playNext(context, false, id("F")));

        assertEquals("F", finish("A"));
        assertEquals("after A, not after F", "B", finish("F"));
    }

    @Test
    public void continuingAPodcastPicksUpWhereItWasLeft() throws Exception {
        assertEquals("nothing was played yet", "A", PlaybackOrder.continuePodcast(feed.getId()).getTitle());
        played("C", 100);
        assertEquals("C", PlaybackOrder.continuePodcast(feed.getId()).getTitle());
        await(DBWriter.markItemPlayed(FeedItem.PLAYED, id("C")));
        assertEquals("D", PlaybackOrder.continuePodcast(feed.getId()).getTitle());
        await(DBWriter.markItemPlayed(FeedItem.PLAYED, id("D"), id("E"), id("F")));
        assertEquals("what was left behind", "A", PlaybackOrder.continuePodcast(feed.getId()).getTitle());
        await(DBWriter.markItemPlayed(FeedItem.PLAYED, id("A"), id("B")));
        assertNull(PlaybackOrder.continuePodcast(feed.getId()));
        assertNull("no such podcast", PlaybackOrder.continuePodcast(feed.getId() + 1));
    }

    // ------------------------------------------------------------ "Not this one"

    @Test
    public void theEpisodeThatIsNextCanBePassedOver() throws Exception {
        await(DBWriter.addQueueItem(context, false, id("F")));
        await(DBWriter.startedFrom(Playlist.NO_PLAYLIST, item("A")));

        await(DBWriter.passOverNext(context, id("A")));
        assertEquals("one from the queue leaves it", Collections.emptyList(), titles(Playlist.QUEUE_ID));
        await(DBWriter.passOverNext(context, id("A")));
        assertUpNext("A", UpNext.Source.PODCAST, Arrays.asList(), Arrays.asList("C", "D", "E", "F"));
        assertEquals("C", finish("A"));

        start(bestOf, "D");
        await(DBWriter.passOverNext(context, id("D")));
        assertUpNext("D", UpNext.Source.PLAYLIST, Arrays.asList(), Arrays.asList("F"));
        assertEquals("F", finish("D"));
        assertEquals("it stays in the playlist", Arrays.asList("E", "F"), titles(bestOf));
        await(DBWriter.passOverNext(context, id("F")));
        assertNull("there is nothing after F to pass over", finish("F"));
    }

    // ----------------------------------------------------------------- shuffling

    @Test
    public void shufflingAPlaylistPlaysAllOfItAndKeepsTheOrderItWasMadeIn() throws Exception {
        long all = DBWriter.createPlaylist("All").get();
        await(DBWriter.addToPlaylist(context, all, id("A"), id("B"), id("C"), id("D"), id("E"), id("F")));
        await(DBWriter.setShuffled(all, true));

        assertTrue(PlaybackOrder.isShuffled(all));
        assertFalse("each list has its own switch", PlaybackOrder.isShuffled(bestOf));
        assertEquals("the saved order", Arrays.asList("A", "B", "C", "D", "E", "F"), titles(all));
        List<String> shuffled = titlesOf(PlaybackOrder.itemsInPlayOrder(all));
        assertEquals(6, shuffled.size());

        // started in the middle, it goes round until every episode has been played
        start(all, shuffled.get(3));
        List<String> heard = new ArrayList<>();
        for (String title = shuffled.get(3); title != null; title = finish(title)) {
            heard.add(title);
        }
        List<String> expected = new ArrayList<>(shuffled.subList(3, 6));
        expected.addAll(shuffled.subList(0, 3));
        assertEquals(expected, heard);
    }

    @Test
    public void switchingTheShuffleOffBringsTheOrderBack() throws Exception {
        play("E");
        start(bestOf, "E");
        await(DBWriter.setShuffled(bestOf, true));
        assertEquals("the episode that plays stays where playback is",
                "E", PlaybackOrder.itemsInPlayOrder(bestOf).get(0).getTitle());
        assertEquals(2, PlaybackOrder.upNext(id("E")).fromSource.size());

        await(DBWriter.setShuffled(bestOf, false));
        assertEquals(Arrays.asList("D", "E", "F"), titlesOf(PlaybackOrder.itemsInPlayOrder(bestOf)));
        assertEquals("F", finish("E"));
    }

    @Test
    public void playNextWorksInAShuffledQueue() throws Exception {
        await(DBWriter.addQueueItem(context, false, id("A"), id("B"), id("C"), id("D")));
        await(DBWriter.setShuffled(Playlist.QUEUE_ID, true));
        List<String> shuffled = titlesOf(PlaybackOrder.itemsInPlayOrder(Playlist.QUEUE_ID));

        await(DBWriter.playNext(context, false, id("F")));
        await(DBWriter.playNext(context, false, id(shuffled.get(3)), id("E")));

        List<String> expected = Arrays.asList(
                shuffled.get(3), "E", "F", shuffled.get(0), shuffled.get(1), shuffled.get(2));
        assertEquals(expected, titlesOf(PlaybackOrder.itemsInPlayOrder(Playlist.QUEUE_ID)));
        assertEquals(expected.get(1), finish(expected.get(0)));
        assertEquals(expected.get(2), finish(expected.get(1)));
        assertEquals(expected.get(3), finish(expected.get(2)));
    }

    @Test
    public void choosingASortEndsTheShuffle() throws Exception {
        await(DBWriter.setShuffled(bestOf, true));
        await(DBWriter.reorderPlaylist(bestOf, SortOrder.EPISODE_TITLE_Z_A));
        assertFalse(PlaybackOrder.isShuffled(bestOf));
        assertEquals(Arrays.asList("F", "E", "D"), titlesOf(PlaybackOrder.itemsInPlayOrder(bestOf)));
    }

    // ---------------------------------------------------------------- each its own

    @Test
    public void everyPlaylistKeepsItsPlace() throws Exception {
        long review = DBWriter.createPlaylist("Review").get();
        await(DBWriter.addToPlaylist(context, review, id("A"), id("B"), id("C")));
        start(bestOf, "E");
        start(review, "B");
        assertEquals("C", finish("B"));

        assertEquals("E", PlaybackOrder.startOf(bestOf).getTitle());
        assertEquals("C", PlaybackOrder.startOf(review).getTitle());

        await(DBWriter.deletePlaylist(review));
        assertEquals("what it leaves behind", PlaybackPreferences.PLAYLIST_RESUME_FIRST,
                PlaybackPreferences.getPlaylistResume(review));
    }

    @Test
    public void theQueueIsNoPlaylistAndHasItsOwnSort() throws Exception {
        assertEquals(1, DBReader.getPlaylists().size());
        assertEquals("Best Of", DBReader.getPlaylists().get(0).getName());

        Prefs.setListKeepSorted(Playlist.QUEUE_ID, true);
        Prefs.setListSortOrder(Playlist.QUEUE_ID, SortOrder.EPISODE_TITLE_A_Z);
        Prefs.setListLocked(Playlist.QUEUE_ID, true);
        assertFalse(Prefs.isListKeepSorted(bestOf));
        assertFalse(Prefs.isListLocked(bestOf));
        await(DBWriter.addToPlaylist(context, bestOf, id("A")));
        assertEquals("the queue's sort is not the playlist's",
                Arrays.asList("D", "E", "F", "A"), titles(bestOf));
        await(DBWriter.addQueueItem(context, false, id("B"), id("A")));
        assertEquals(Arrays.asList("A", "B"), titles(Playlist.QUEUE_ID));
    }

    /**
     * The update itself: a database and settings the way 2.11.0.274 left them. Every playlist and
     * the queue have the same episodes in the same order, and the playlist that was being played
     * goes on where it was.
     */
    @Test
    public void theUpdateKeepsTheQueueAndEveryPlaylistInTheirOrder() throws Exception {
        long review = DBWriter.createPlaylist("Review").get();
        DBWriter.tearDownTests();
        Db.tearDownTests();
        try (SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath(Db.DATABASE_NAME).getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE)) {
            assertEquals("the version that release wrote", 18, raw.getVersion());
            raw.execSQL("DELETE FROM " + Db.TABLE_NAME_QUEUE);
            Object[][] rows = {{"C", 1L}, {"F", bestOf}, {"A", 1L}, {"D", bestOf}, {"B", review}, {"E", bestOf}};
            for (Object[] row : rows) {
                raw.execSQL("INSERT INTO " + Db.TABLE_NAME_QUEUE + " (" + Db.KEY_FEEDITEM + ", " + Db.KEY_FEED + ", "
                                + Db.KEY_PLAYLIST_ID + ") VALUES (?, ?, ?)",
                        new Object[]{id((String) row[0]), feed.getId(), row[1]});
            }
            raw.execSQL("UPDATE " + Db.TABLE_NAME_PLAYLISTS + " SET " + Db.KEY_PLAYLIST_ACTIVE
                    + " = (id = " + bestOf + ")");
        }
        // only the current playlist had a place, under a key without an id
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putLong("dev.russell.yagi.preferences.playlistResume", id("D"))
                .putBoolean("pref_queue_Locked", true)
                .commit();

        assertEquals(Arrays.asList("C", "A"), titles(Playlist.QUEUE_ID));
        assertEquals(Arrays.asList("F", "D", "E"), titles(bestOf));
        assertEquals(Collections.singletonList("B"), titles(review));
        List<String> names = new ArrayList<>();
        for (Playlist playlist : DBReader.getPlaylists()) {
            names.add(playlist.getName());
        }
        assertEquals(Arrays.asList("Best Of", "Review"), names);
        assertEquals("nothing is shuffled", titles(bestOf), titlesOf(PlaybackOrder.itemsInPlayOrder(bestOf)));
        assertEquals("D", PlaybackOrder.startOf(bestOf).getTitle());
        assertEquals("B", PlaybackOrder.startOf(review).getTitle());
        assertTrue("the setting was the queue's too", Prefs.isListLocked(Playlist.QUEUE_ID));

        // the queue first, then the playlist from its place
        assertEquals("C", finish("D"));
        assertEquals("A", finish("C"));
        assertEquals("E", finish("A"));
        assertEquals(Arrays.asList("F", "E"), titles(bestOf));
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

    private void assertUpNext(String playing, UpNext.Source source, List<String> queue, List<String> after) {
        UpNext upNext = PlaybackOrder.upNext(id(playing));
        assertEquals(queue, titlesOf(upNext.queue));
        assertEquals(source, upNext.source);
        assertEquals(after, titlesOf(upNext.fromSource));
    }

    private FeedItem item(String title) {
        return DBReader.getFeedItem(id(title));
    }

    /** The episode is the one in the player. */
    private void play(String title) {
        PlaybackPreferences.writeMediaPlaying(item(title).getMedia(), PlayerStatus.PLAYING);
    }

    /** The episode was listened to for a while at {@code time}. */
    private void played(String title, long time) throws Exception {
        FeedMedia media = item(title).getMedia();
        media.setPosition(500);
        media.setLastPlayedTime(time);
        await(DBWriter.setFeedMedia(media));
    }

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
