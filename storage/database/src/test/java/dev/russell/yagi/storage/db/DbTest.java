package dev.russell.yagi.storage.db;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;

import dev.russell.yagi.model.download.DownloadError;
import dev.russell.yagi.model.download.DownloadStatus;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedFilter;
import dev.russell.yagi.model.feed.FeedItemFilter;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.VolumeAdaptionSetting;
import dev.russell.yagi.model.feed.Playlist;
import dev.russell.yagi.model.playback.ClearVoiceLevel;
import dev.russell.yagi.model.playback.VolumeLeveling;
import dev.russell.yagi.storage.db.mapper.DownloadStatusCursorMapper;
import dev.russell.yagi.storage.db.mapper.FeedCursorMapper;
import dev.russell.yagi.storage.db.mapper.FeedItemCursorMapper;
import dev.russell.yagi.storage.db.mapper.FeedMediaCursorMapper;

/**
 * Tests for the raw SQLite layer: schema creation, the upgrade ladder, the cursor mappers and the
 * search queries.
 *
 * <p>Note on the upgrade tests: no version-1, -2 or -3 CREATE statements survive anywhere in the
 * tree — the AntennaPod ladder was dropped when the schema was renumbered. The lowest schema the
 * code can construct is therefore the current one, so the upgrade tests build a current schema,
 * stamp an older {@code user_version} onto it and assert that reopening runs {@code onUpgrade}
 * without error, leaves the rows intact and lands on {@link Db#VERSION}. That is what makes every
 * statement in {@link DBUpgrade} re-runnable against objects that already exist; the 3 -&gt; 4,
 * 4 -&gt; 5, 5 -&gt; 6, 6 -&gt; 7 and 7 -&gt; 8 steps are additionally exercised directly against a database rebuilt in the old layout.</p>
 */
@RunWith(RobolectricTestRunner.class)
public class DbTest {

    private Context context;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        Db.init(context);
    }

    @After
    public void tearDown() {
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
    }

    // ---------------------------------------------------------------- schema

    @Test
    public void freshDatabaseIsAtSchemaVersion18() {
        assertEquals(18, Db.VERSION);
        assertEquals(Db.VERSION, Db.getInstance().getDb().getVersion());
    }

    @Test
    public void freshDatabaseHasEveryExpectedTable() {
        List<String> tables = tableNames(Db.getInstance().getDb());
        assertTrue(tables.toString(), tables.containsAll(Arrays.asList(
                Db.TABLE_NAME_FEEDS,
                Db.TABLE_NAME_FEED_ITEMS,
                Db.TABLE_NAME_FEED_MEDIA,
                Db.TABLE_NAME_DOWNLOAD_LOG,
                Db.TABLE_NAME_QUEUE,
                Db.TABLE_NAME_PLAYLISTS,
                Db.TABLE_NAME_SIMPLECHAPTERS,
                Db.TABLE_NAME_FAVORITES,
                Db.TABLE_NAME_AD_SEGMENTS,
                Db.TABLE_NAME_DISMISSED_FEED_WARNINGS,
                Db.TABLE_NAME_TRANSCRIPTS,
                Db.TABLE_NAME_BOOKMARKS,
                Db.TABLE_NAME_LISTENS)));
        assertTrue(columnNames(Db.getInstance().getDb(), Db.TABLE_NAME_DOWNLOAD_LOG)
                .contains(Db.KEY_WARNING_KEY));
    }

    @Test
    public void freshDatabaseHasEveryExpectedIndex() {
        List<String> indexes = new ArrayList<>();
        try (Cursor cursor = Db.getInstance().getDb().rawQuery(
                "SELECT name FROM sqlite_master WHERE type='index' AND name NOT LIKE 'sqlite_%'", null)) {
            while (cursor.moveToNext()) {
                indexes.add(cursor.getString(0));
            }
        }
        assertTrue(indexes.toString(), indexes.containsAll(Arrays.asList(
                Db.TABLE_NAME_FEED_ITEMS + "_" + Db.KEY_FEED,
                Db.TABLE_NAME_FEED_ITEMS + "_" + Db.KEY_PUBDATE,
                Db.TABLE_NAME_FEED_ITEMS + "_" + Db.KEY_READ,
                Db.TABLE_NAME_QUEUE + "_" + Db.KEY_FEEDITEM,
                Db.TABLE_NAME_FEED_MEDIA + "_" + Db.KEY_FEEDITEM,
                Db.TABLE_NAME_SIMPLECHAPTERS + "_" + Db.KEY_FEEDITEM,
                Db.TABLE_NAME_AD_SEGMENTS + "_" + Db.KEY_FEEDITEM,
                Db.TABLE_NAME_BOOKMARKS + "_" + Db.KEY_FEEDITEM)));
    }

    // --------------------------------------------------------------- upgrade

    private static final String[] VERSION_14_INDICES = {
        Db.TABLE_NAME_FEED_ITEMS + "_" + Db.KEY_ITEM_IDENTIFIER,
        Db.TABLE_NAME_FEED_MEDIA + "_" + Db.KEY_DOWNLOAD_URL,
        Db.TABLE_NAME_FAVORITES + "_" + Db.KEY_FEEDITEM,
    };

    private static List<String> indexNames(SQLiteDatabase db) {
        List<String> names = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null)) {
            while (cursor.moveToNext()) {
                names.add(cursor.getString(0));
            }
        }
        return names;
    }

    @Test
    public void freshDatabaseHasTheVersion14Indices() {
        List<String> names = indexNames(Db.getInstance().getDb());
        for (String index : VERSION_14_INDICES) {
            assertTrue(index, names.contains(index));
        }
    }

    /** The real 13 -&gt; 14 step, as a version-13 database (installed or imported) goes through it. */
    @Test
    public void upgradeFromVersion13AddsTheIndicesAndKeepsRows() {
        Db.getInstance().getDb().execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (title) VALUES ('kept')");
        for (String index : VERSION_14_INDICES) {
            Db.getInstance().getDb().execSQL("DROP INDEX " + index);
        }
        Db.tearDownTests();
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath(Db.DATABASE_NAME).getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
        raw.setVersion(13);
        raw.close();

        SQLiteDatabase db = Db.getInstance().getDb();
        assertEquals(Db.VERSION, db.getVersion());
        List<String> names = indexNames(db);
        for (String index : VERSION_14_INDICES) {
            assertTrue(index, names.contains(index));
        }
        try (Cursor cursor = db.rawQuery("SELECT title FROM " + Db.TABLE_NAME_FEEDS, null)) {
            assertEquals(1, cursor.getCount());
            assertTrue(cursor.moveToFirst());
            assertEquals("kept", cursor.getString(0));
        }
        // running the step again on what it just created must not fail
        DBUpgrade.upgrade(db, 13, Db.VERSION);
    }

    /** The real 15 -&gt; 16 step: episodes get the hidden column, and every existing one is shown. */
    @Test
    public void upgradeFromVersion15AddsTheHiddenColumnAndKeepsRows() {
        SQLiteDatabase old = Db.getInstance().getDb();
        old.execSQL("DROP TABLE " + Db.TABLE_NAME_FEED_ITEMS);
        old.execSQL("CREATE TABLE " + Db.TABLE_NAME_FEED_ITEMS + "(" + Db.KEY_ID + " INTEGER PRIMARY KEY,"
                + Db.KEY_TITLE + " TEXT," + Db.KEY_READ + " INTEGER)");
        old.execSQL("INSERT INTO " + Db.TABLE_NAME_FEED_ITEMS + " VALUES (5, 'kept', 0)");
        Db.tearDownTests();
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath(Db.DATABASE_NAME).getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
        raw.setVersion(15);
        raw.close();

        SQLiteDatabase db = Db.getInstance().getDb();
        assertEquals(Db.VERSION, db.getVersion());
        assertTrue(columnNames(db, Db.TABLE_NAME_FEED_ITEMS).contains(Db.KEY_HIDDEN));
        try (Cursor cursor = db.rawQuery("SELECT " + Db.KEY_TITLE + ", " + Db.KEY_HIDDEN
                + " FROM " + Db.TABLE_NAME_FEED_ITEMS, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("kept", cursor.getString(0));
            assertEquals(0, cursor.getInt(1));
        }
        DBUpgrade.upgrade(db, 15, Db.VERSION);
    }

    @Test
    public void upgradeFromVersion16AddsRatingsAndTheListenLog() {
        SQLiteDatabase old = Db.getInstance().getDb();
        old.execSQL("DROP TABLE " + Db.TABLE_NAME_FEED_ITEMS);
        old.execSQL("DROP TABLE " + Db.TABLE_NAME_LISTENS);
        old.execSQL("CREATE TABLE " + Db.TABLE_NAME_FEED_ITEMS + "(" + Db.KEY_ID + " INTEGER PRIMARY KEY,"
                + Db.KEY_TITLE + " TEXT," + Db.KEY_HIDDEN + " INTEGER DEFAULT 0)");
        old.execSQL("INSERT INTO " + Db.TABLE_NAME_FEED_ITEMS + " VALUES (5, 'kept', 1)");
        Db.tearDownTests();
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath(Db.DATABASE_NAME).getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
        raw.setVersion(16);
        raw.close();

        SQLiteDatabase db = Db.getInstance().getDb();
        assertEquals(Db.VERSION, db.getVersion());
        assertTrue(tableNames(db).contains(Db.TABLE_NAME_LISTENS));
        try (Cursor cursor = db.rawQuery("SELECT " + Db.KEY_TITLE + ", " + Db.KEY_HIDDEN + ", " + Db.KEY_RATING
                + " FROM " + Db.TABLE_NAME_FEED_ITEMS, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("kept", cursor.getString(0));
            assertEquals(1, cursor.getInt(1));
            assertEquals(0, cursor.getInt(2));
        }
        DBUpgrade.upgrade(db, 16, Db.VERSION);
    }

    /**
     * The real 14 -&gt; 15 step: the queue of a version-14 database (no playlist column, no
     * playlists table) is still the queue, in the same order.
     */
    @Test
    public void upgradeFromVersion14KeepsTheQueue() {
        SQLiteDatabase old = Db.getInstance().getDb();
        old.execSQL("DROP TABLE " + Db.TABLE_NAME_QUEUE);
        old.execSQL("DROP TABLE " + Db.TABLE_NAME_PLAYLISTS);
        old.execSQL("CREATE TABLE " + Db.TABLE_NAME_QUEUE + "(" + Db.KEY_ID + " INTEGER PRIMARY KEY,"
                + Db.KEY_FEEDITEM + " INTEGER," + Db.KEY_FEED + " INTEGER)");
        old.execSQL("INSERT INTO " + Db.TABLE_NAME_QUEUE + " VALUES (0, 30, 1), (1, 10, 1), (2, 20, 1)");
        Db.tearDownTests();
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath(Db.DATABASE_NAME).getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
        raw.setVersion(14);
        raw.close();

        Db adapter = Db.getInstance();
        assertEquals(Db.VERSION, adapter.getDb().getVersion());
        long queue = adapter.getQueueId();
        assertEquals(1, queue);
        assertEquals(Playlist.NO_PLAYLIST, adapter.getCurrentPlaylistId());
        List<Long> ids = new ArrayList<>();
        try (Cursor cursor = adapter.getQueueIDCursor(queue)) {
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0));
            }
        }
        assertEquals(Arrays.asList(30L, 10L, 20L), ids);
        try (Cursor cursor = adapter.getPlaylistsCursor()) {
            assertEquals(1, cursor.getCount());
            assertTrue(cursor.moveToFirst());
            assertTrue(cursor.isNull(1));
            assertEquals(3, cursor.getInt(3));
        }
        DBUpgrade.upgrade(adapter.getDb(), 14, Db.VERSION);
    }

    @Test
    public void playlistsHoldTheirOwnEntries() {
        Db adapter = Db.getInstance();
        long first = adapter.getQueueId();
        long second = adapter.createPlaylist("Second");
        adapter.getDb().execSQL("INSERT INTO " + Db.TABLE_NAME_QUEUE + " (" + Db.KEY_FEEDITEM + ", "
                + Db.KEY_FEED + ", " + Db.KEY_PLAYLIST_ID + ") VALUES (5, 1, " + second + "), (6, 1, " + first + ")");
        assertEquals(1, adapter.getQueueSize());
        adapter.setCurrentPlaylist(second);
        assertEquals(second, adapter.getCurrentPlaylistId());
        assertEquals("the queue stays the queue", first, adapter.getQueueId());
        adapter.clearQueue();
        try (Cursor cursor = adapter.getItemIdsInAnyPlaylistCursor()) {
            assertEquals(1, cursor.getCount());
        }
        adapter.deletePlaylist(second);
        assertEquals(Playlist.NO_PLAYLIST, adapter.getCurrentPlaylistId());
        adapter.deletePlaylist(first);
        assertTrue("the queue cannot be deleted", adapter.playlistExists(first));
        // an emptied table gets its queue back
        adapter.getDb().execSQL("DELETE FROM " + Db.TABLE_NAME_PLAYLISTS);
        assertEquals(1, adapter.getQueueId());
        assertTrue(adapter.playlistExists(1));
    }

    /**
     * The real 17 -&gt; 18 step, on a database like the user's: a default playlist they had named,
     * and two of their own, one of them active. Every playlist keeps its episodes in their order;
     * the default one is the queue, and the active one is the playlist that goes on after it.
     */
    @Test
    public void upgradeFromVersion17KeepsEveryPlaylistAndItsOrder() {
        SQLiteDatabase old = Db.getInstance().getDb();
        old.execSQL("ALTER TABLE " + Db.TABLE_NAME_FEEDS + " RENAME TO feeds_new");
        String columns = columnsWithout(old, "feeds_new", Db.KEY_FEED_QUEUE_NEW);
        old.execSQL("CREATE TABLE " + Db.TABLE_NAME_FEEDS + " AS SELECT " + columns + " FROM feeds_new");
        old.execSQL("DROP TABLE feeds_new");
        old.execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (" + Db.KEY_ID + ") VALUES (1)");
        old.execSQL("DELETE FROM " + Db.TABLE_NAME_PLAYLISTS);
        old.execSQL("INSERT INTO " + Db.TABLE_NAME_PLAYLISTS
                + " VALUES (1, 'Default', 0), (2, 'Best Of', 1), (3, 'Review', 0)");
        old.execSQL("INSERT INTO " + Db.TABLE_NAME_QUEUE + " (" + Db.KEY_FEEDITEM + ", " + Db.KEY_FEED + ", "
                + Db.KEY_PLAYLIST_ID + ") VALUES (30, 1, 2), (10, 1, 1), (20, 1, 2), (11, 1, 3), (9, 1, 1), (12, 1, 2)");
        Db.tearDownTests();
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                context.getDatabasePath(Db.DATABASE_NAME).getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
        raw.setVersion(17);
        raw.close();

        Db adapter = Db.getInstance();
        assertEquals(Db.VERSION, adapter.getDb().getVersion());
        assertEquals(Arrays.asList(10L, 9L), episodesOf(adapter, adapter.getQueueId()));
        assertEquals(Arrays.asList(30L, 20L, 12L), episodesOf(adapter, 2));
        assertEquals(Arrays.asList(11L), episodesOf(adapter, 3));
        assertEquals(2, adapter.getCurrentPlaylistId());
        // no podcast that was there starts filling the queue
        try (Cursor cursor = adapter.getDb().rawQuery(
                "SELECT " + Db.KEY_FEED_QUEUE_NEW + " FROM " + Db.TABLE_NAME_FEEDS, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(0, cursor.getInt(0));
        }
        DBUpgrade.upgrade(adapter.getDb(), 17, Db.VERSION);
    }

    private static List<Long> episodesOf(Db adapter, long playlistId) {
        List<Long> ids = new ArrayList<>();
        try (Cursor cursor = adapter.getQueueIDCursor(playlistId)) {
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0));
            }
        }
        return ids;
    }

    private static String columnsWithout(SQLiteDatabase db, String table, String column) {
        List<String> names = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            while (cursor.moveToNext()) {
                String name = cursor.getString(1);
                if (!column.equals(name)) {
                    names.add(name);
                }
            }
        }
        return android.text.TextUtils.join(", ", names);
    }

    @Test
    public void upgradeFromVersion1ReachesTheCurrentVersionAndKeepsRows() {
        assertUpgradePreservesRows(1);
    }

    @Test
    public void upgradeFromVersion2ReachesTheCurrentVersionAndKeepsRows() {
        assertUpgradePreservesRows(2);
    }

    @Test
    public void upgradeFromVersion3ReachesTheCurrentVersionAndKeepsRows() {
        assertUpgradePreservesRows(3);
    }

    @Test
    public void upgradeFromVersion4ReachesTheCurrentVersionAndKeepsRows() {
        assertUpgradePreservesRows(4);
    }

    @Test
    public void upgradeFromVersion5ReachesTheCurrentVersionAndKeepsRows() {
        assertUpgradePreservesRows(5);
    }

    /**
     * The real 5 -&gt; 6 step: rebuild the download log without the warning key, drop the
     * dismissals table, run the ladder and check both come back with the old log rows intact.
     */
    @Test
    public void upgradeFromVersion5AddsTheDismissedWarningsTableAndKeyColumn() {
        SQLiteDatabase db = Db.getInstance().getDb();
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_DISMISSED_FEED_WARNINGS);
        String current = "," + Db.KEY_WARNING_KEY + " TEXT)";
        assertTrue(DbSchema.CREATE_TABLE_DOWNLOAD_LOG.endsWith(current));
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_DOWNLOAD_LOG);
        db.execSQL(DbSchema.CREATE_TABLE_DOWNLOAD_LOG.replace(current, ")"));
        db.execSQL("INSERT INTO " + Db.TABLE_NAME_DOWNLOAD_LOG + " (" + Db.KEY_FEEDFILE + ", "
                + Db.KEY_DOWNLOADSTATUS_TITLE + ") VALUES (1, 'Old row')");
        assertFalse(columnNames(db, Db.TABLE_NAME_DOWNLOAD_LOG).contains(Db.KEY_WARNING_KEY));

        DBUpgrade.upgrade(db, 5, Db.VERSION);

        assertTrue(tableNames(db).contains(Db.TABLE_NAME_DISMISSED_FEED_WARNINGS));
        assertTrue(columnNames(db, Db.TABLE_NAME_DOWNLOAD_LOG).contains(Db.KEY_WARNING_KEY));
        assertEquals(1, rowCount(db, Db.TABLE_NAME_DOWNLOAD_LOG));

        // Running it again must not fail on the objects it just created.
        DBUpgrade.upgrade(db, 5, Db.VERSION);
        assertEquals(1, rowCount(db, Db.TABLE_NAME_DOWNLOAD_LOG));
    }

    @Test
    public void upgradeFromVersion6ReachesTheCurrentVersionAndKeepsRows() {
        assertUpgradePreservesRows(6);
    }

    /**
     * The real 6 -&gt; 7 step: rebuild the feeds and items tables without the (now unused) audiobook flag and
     * the disc/track numbers, run the ladder and check the columns come back with their defaults
     * on the old rows.
     */
    @Test
    public void upgradeFromVersion6AddsTheAudiobookAndTrackColumns() {
        SQLiteDatabase db = Db.getInstance().getDb();
        String audiobookColumn = DbSchema.KEY_AUDIOBOOK + " INTEGER DEFAULT 0,";
        assertTrue(DbSchema.CREATE_TABLE_FEEDS.contains(audiobookColumn));
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_FEEDS);
        db.execSQL(DbSchema.CREATE_TABLE_FEEDS.replace(audiobookColumn, ""));
        String trackColumns = DbSchema.KEY_DISC_NUMBER + " INTEGER DEFAULT 0,"
                + DbSchema.KEY_TRACK_NUMBER + " INTEGER DEFAULT 0,";
        assertTrue(DbSchema.CREATE_TABLE_FEED_ITEMS.contains(trackColumns));
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_FEED_ITEMS);
        db.execSQL(DbSchema.CREATE_TABLE_FEED_ITEMS.replace(trackColumns, ""));
        db.execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (" + Db.KEY_TITLE + ") VALUES ('Old feed')");
        long feedId = lastInsertId(db);
        db.execSQL("INSERT INTO " + Db.TABLE_NAME_FEED_ITEMS + " (" + Db.KEY_TITLE + ", " + Db.KEY_FEED
                + ") VALUES ('Old item', " + feedId + ")");
        assertFalse(columnNames(db, Db.TABLE_NAME_FEEDS).contains(DbSchema.KEY_AUDIOBOOK));
        assertFalse(columnNames(db, Db.TABLE_NAME_FEED_ITEMS).contains(Db.KEY_TRACK_NUMBER));

        DBUpgrade.upgrade(db, 6, Db.VERSION);

        assertTrue(columnNames(db, Db.TABLE_NAME_FEEDS).contains(DbSchema.KEY_AUDIOBOOK));
        assertTrue(columnNames(db, Db.TABLE_NAME_FEED_ITEMS).contains(Db.KEY_DISC_NUMBER));
        assertTrue(columnNames(db, Db.TABLE_NAME_FEED_ITEMS).contains(Db.KEY_TRACK_NUMBER));
        try (Cursor cursor = Db.getInstance().getFeedCursor(feedId)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("Old feed", FeedCursorMapper.convert(cursor).getTitle());
        }
        try (Cursor cursor = db.rawQuery("SELECT " + Db.KEY_DISC_NUMBER + ", " + Db.KEY_TRACK_NUMBER
                + " FROM " + Db.TABLE_NAME_FEED_ITEMS, null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(0, cursor.getInt(0));
            assertEquals(0, cursor.getInt(1));
        }

        // Running it again must not fail on the columns it just added.
        DBUpgrade.upgrade(db, 6, Db.VERSION);
        assertEquals(1, rowCount(db, Db.TABLE_NAME_FEED_ITEMS));
    }

    @Test
    public void upgradeFromVersion7ReachesTheCurrentVersionAndKeepsRows() {
        assertUpgradePreservesRows(7);
    }

    /**
     * The real 7 -&gt; 8 step: rebuild the feeds table without the Clear voice column, with one
     * feed that had the old vocal enhancement switch on and one that had it off. The first must
     * come out Light, the second Off.
     */
    @Test
    public void upgradeFromVersion7MapsVocalEnhancementOntoClearVoiceLight() {
        SQLiteDatabase db = Db.getInstance().getDb();
        String clearVoiceColumn = DbSchema.KEY_CLEAR_VOICE + " INTEGER DEFAULT 0,";
        assertTrue(DbSchema.CREATE_TABLE_FEEDS.contains(clearVoiceColumn));
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_FEEDS);
        db.execSQL(DbSchema.CREATE_TABLE_FEEDS.replace(clearVoiceColumn, ""));
        assertFalse(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_CLEAR_VOICE));
        long enhanced = insertV7Feed(db, "Enhanced", 1);
        long plain = insertV7Feed(db, "Plain", 0);

        DBUpgrade.upgrade(db, 7, Db.VERSION);

        assertTrue(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_CLEAR_VOICE));
        assertEquals(ClearVoiceLevel.LIGHT, mappedClearVoiceOf(enhanced));
        assertEquals(ClearVoiceLevel.OFF, mappedClearVoiceOf(plain));

        // A choice made after the upgrade survives the ladder being run again.
        db.execSQL("UPDATE " + Db.TABLE_NAME_FEEDS + " SET " + Db.KEY_CLEAR_VOICE
                + " = 2 WHERE " + Db.KEY_ID + " = " + enhanced);
        db.execSQL("UPDATE " + Db.TABLE_NAME_FEEDS + " SET " + Db.KEY_CLEAR_VOICE
                + " = 0 WHERE " + Db.KEY_ID + " = " + plain);
        DBUpgrade.upgrade(db, 7, Db.VERSION);
        assertEquals(ClearVoiceLevel.STRONG, mappedClearVoiceOf(enhanced));
        assertEquals(ClearVoiceLevel.OFF, mappedClearVoiceOf(plain));
    }

    @Test
    public void clearVoiceLevelRoundTripsThroughTheFeedPreferences() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Noisy");
        db.setCompleteFeed(feed);
        assertEquals(ClearVoiceLevel.OFF, mappedClearVoiceOf(feed.getId()));

        for (int level : new int[]{ClearVoiceLevel.STRONG, ClearVoiceLevel.LIGHT, ClearVoiceLevel.OFF}) {
            feed.getPreferences().setClearVoiceLevel(level);
            db.setFeedPreferences(feed.getPreferences());
            assertEquals(level, mappedClearVoiceOf(feed.getId()));
        }
    }

    @Test
    public void discAndTrackNumbersRoundTripThroughTheItemMapper() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Book");
        FeedItem item = newItem(feed, "Chapter", "body");
        item.setDiscNumber(2);
        item.setTrackNumber(14);
        feed.setItems(new ArrayList<>(Arrays.asList(item)));
        db.setCompleteFeed(feed);

        try (Cursor cursor = db.getItemsOfFeedCursor(feed, FeedItemFilter.unfiltered())) {
            assertTrue(cursor.moveToFirst());
            FeedItem reloaded = FeedItemCursorMapper.convert(cursor);
            assertEquals(2, reloaded.getDiscNumber());
            assertEquals(14, reloaded.getTrackNumber());
        }
    }

    /**
     * The real 3 -&gt; 5 path: strip the objects versions 4 and 5 added, then run the ladder and
     * check it puts them back.
     */
    @Test
    public void upgradeFromVersion3AddsTheAdSkipTableAndColumn() {
        SQLiteDatabase db = Db.getInstance().getDb();
        db.execSQL("DROP INDEX " + Db.TABLE_NAME_AD_SEGMENTS + "_" + Db.KEY_FEEDITEM);
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_AD_SEGMENTS);
        // SQLite cannot drop a column on this API level, so the feeds table is rebuilt without it.
        rebuildFeedsTable(db, ")");
        assertFalse(tableNames(db).contains(Db.TABLE_NAME_AD_SEGMENTS));
        assertFalse(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_FEED_AD_SKIP_OVERRIDE));

        DBUpgrade.upgrade(db, 3, Db.VERSION);

        assertTrue(tableNames(db).contains(Db.TABLE_NAME_AD_SEGMENTS));
        assertTrue(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_FEED_AD_SKIP_OVERRIDE));
        assertFalse("a pre-4 database never needs the version-4 column",
                columnNames(db, Db.TABLE_NAME_FEEDS).contains(DbSchema.KEY_FEED_AD_SKIP_V4));

        // Running it again must not fail on the objects it just created.
        DBUpgrade.upgrade(db, 3, Db.VERSION);
        assertTrue(tableNames(db).contains(Db.TABLE_NAME_AD_SEGMENTS));
        assertEquals(0, rowCount(db, Db.TABLE_NAME_AD_SEGMENTS));
    }

    /**
     * The real 4 -&gt; 5 step: the version-4 opt-out column ({@code DEFAULT 1}, 0 = opted out) is
     * mapped onto the override column. 1 meant "follow the global master switch" and becomes
     * NULL; 0 stays an explicit "off".
     */
    @Test
    public void upgradeFromVersion4MapsTheAdSkipOptOutOntoTheOverride() {
        SQLiteDatabase db = Db.getInstance().getDb();
        rebuildFeedsTable(db, "," + DbSchema.KEY_FEED_AD_SKIP_V4 + " INTEGER DEFAULT 1)");
        long optedIn = insertV4Feed(db, "Default", 1);
        long optedOut = insertV4Feed(db, "Opted out", 0);
        db.execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (" + Db.KEY_TITLE + ") VALUES ('Unset')");
        long unset = lastInsertId(db);

        DBUpgrade.upgrade(db, 4, Db.VERSION);

        assertTrue(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_FEED_AD_SKIP_OVERRIDE));
        assertEquals(null, adSkipOverrideOf(optedIn));
        assertEquals(Boolean.FALSE, adSkipOverrideOf(optedOut));
        assertEquals(null, adSkipOverrideOf(unset));

        // A choice made after the upgrade survives the ladder being run again.
        db.execSQL("UPDATE " + Db.TABLE_NAME_FEEDS + " SET " + Db.KEY_FEED_AD_SKIP_OVERRIDE
                + " = 1 WHERE " + Db.KEY_ID + " = " + optedIn);
        DBUpgrade.upgrade(db, 4, Db.VERSION);
        assertEquals(Boolean.TRUE, adSkipOverrideOf(optedIn));
        assertEquals(Boolean.FALSE, adSkipOverrideOf(optedOut));
    }

    @Test
    public void feedAdSkipOverrideRoundTripsAllThreeStates() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Override feed");
        db.setCompleteFeed(feed);
        assertEquals("a new feed follows the global default", null, mappedAdSkipOverrideOf(feed.getId()));

        feed.getPreferences().setAdSkipOverride(Boolean.TRUE);
        db.setFeedPreferences(feed.getPreferences());
        assertEquals(Boolean.TRUE, mappedAdSkipOverrideOf(feed.getId()));

        feed.getPreferences().setAdSkipOverride(Boolean.FALSE);
        db.setFeedPreferences(feed.getPreferences());
        assertEquals(Boolean.FALSE, mappedAdSkipOverrideOf(feed.getId()));

        feed.getPreferences().setAdSkipOverride(null);
        db.setFeedPreferences(feed.getPreferences());
        assertEquals(null, mappedAdSkipOverrideOf(feed.getId()));
    }

    /**
     * The real 11 -&gt; 12 step: rebuild the feeds table without the video column, run the ladder
     * and check the column comes back with every existing feed following the default.
     */
    @Test
    public void upgradeFromVersion11AddsTheVideoOverrideColumn() {
        SQLiteDatabase db = Db.getInstance().getDb();
        String videoColumn = DbSchema.KEY_FEED_VIDEO_OVERRIDE + " INTEGER,";
        assertTrue(DbSchema.CREATE_TABLE_FEEDS.contains(videoColumn));
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_FEEDS);
        db.execSQL(DbSchema.CREATE_TABLE_FEEDS.replace(videoColumn, ""));
        assertFalse(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_FEED_VIDEO_OVERRIDE));
        db.execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (" + Db.KEY_TITLE + ") VALUES ('Old')");
        long old = lastInsertId(db);

        DBUpgrade.upgrade(db, 11, Db.VERSION);

        assertTrue(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_FEED_VIDEO_OVERRIDE));
        assertEquals(null, mappedVideoOverrideOf(old));
        // Running it again must not fail on the column it just added.
        DBUpgrade.upgrade(db, 11, Db.VERSION);
    }

    @Test
    public void feedVideoOverrideRoundTripsAllThreeStates() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Video feed");
        db.setCompleteFeed(feed);
        assertEquals("a new feed follows the global default", null, mappedVideoOverrideOf(feed.getId()));

        feed.getPreferences().setVideoOverride(Boolean.TRUE);
        db.setFeedPreferences(feed.getPreferences());
        assertEquals(Boolean.TRUE, mappedVideoOverrideOf(feed.getId()));

        feed.getPreferences().setVideoOverride(Boolean.FALSE);
        db.setFeedPreferences(feed.getPreferences());
        assertEquals(Boolean.FALSE, mappedVideoOverrideOf(feed.getId()));

        feed.getPreferences().setVideoOverride(null);
        db.setFeedPreferences(feed.getPreferences());
        assertEquals(null, mappedVideoOverrideOf(feed.getId()));
    }

    /**
     * The real 12 -&gt; 13 step: rebuild the feeds table without the volume leveling column, run
     * the ladder and check the column comes back with every existing feed reading "off".
     */
    @Test
    public void upgradeFromVersion12AddsTheVolumeLevelingColumn() {
        SQLiteDatabase db = Db.getInstance().getDb();
        String levelingColumn = DbSchema.KEY_VOLUME_LEVELING + " INTEGER DEFAULT 0,";
        assertTrue(DbSchema.CREATE_TABLE_FEEDS.contains(levelingColumn));
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_FEEDS);
        db.execSQL(DbSchema.CREATE_TABLE_FEEDS.replace(levelingColumn, ""));
        assertFalse(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_VOLUME_LEVELING));
        db.execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (" + Db.KEY_TITLE + ") VALUES ('Old')");
        long old = lastInsertId(db);

        DBUpgrade.upgrade(db, 12, Db.VERSION);

        assertTrue(columnNames(db, Db.TABLE_NAME_FEEDS).contains(Db.KEY_VOLUME_LEVELING));
        assertEquals(VolumeLeveling.OFF, mappedVolumeLevelingOf(old));
        // Running it again must not fail on the column it just added.
        DBUpgrade.upgrade(db, 12, Db.VERSION);
    }

    @Test
    public void feedVolumeLevelingRoundTripsEveryMode() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Leveled feed");
        db.setCompleteFeed(feed);
        assertEquals(VolumeLeveling.OFF, mappedVolumeLevelingOf(feed.getId()));
        for (int mode : new int[]{VolumeLeveling.GENTLE, VolumeLeveling.STRONG, VolumeLeveling.OFF}) {
            feed.getPreferences().setVolumeLeveling(mode);
            db.setFeedPreferences(feed.getPreferences());
            assertEquals(mode, mappedVolumeLevelingOf(feed.getId()));
        }
    }

    // ------------------------------------------------------ feed warnings

    @Test
    public void dismissedWarningIsDroppedWhenWrittenAgain() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Warned");
        db.setCompleteFeed(feed);

        db.setDownloadStatus(duplicateWarning(feed, "Episode", "dup2:a|b"));
        assertEquals(1, rowCount(db.getDb(), Db.TABLE_NAME_DOWNLOAD_LOG));

        db.dismissFeedWarning(feed.getId(), DownloadError.ERROR_PARSER_EXCEPTION_DUPLICATE.getCode(),
                "dup2:a|b", "Episode");
        assertEquals("dismissing removes the logged row", 0, rowCount(db.getDb(), Db.TABLE_NAME_DOWNLOAD_LOG));
        assertEquals(1, db.getDismissedFeedWarningCount(feed.getId()));

        assertEquals(0, db.setDownloadStatus(duplicateWarning(feed, "Episode", "dup2:a|b")));
        assertEquals(0, rowCount(db.getDb(), Db.TABLE_NAME_DOWNLOAD_LOG));

        // dismissing twice keeps one row
        db.dismissFeedWarning(feed.getId(), DownloadError.ERROR_PARSER_EXCEPTION_DUPLICATE.getCode(),
                "dup2:a|b", "Episode");
        assertEquals(1, db.getDismissedFeedWarningCount(feed.getId()));
    }

    @Test
    public void successClearsEarlierFailuresButKeepsWarnings() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Flaky");
        db.setCompleteFeed(feed);
        Feed other = newFeed("Other");
        db.setCompleteFeed(other);

        db.setDownloadStatus(new DownloadStatus(feed, "Flaky", DownloadError.ERROR_CONNECTION_ERROR,
                false, "offline", false));
        db.setDownloadStatus(new DownloadStatus(feed, "Flaky", DownloadError.ERROR_HTTP_DATA_ERROR,
                false, "500", false));
        db.setDownloadStatus(duplicateWarning(feed, "Episode", "dup2:a|b"));
        db.setDownloadStatus(new DownloadStatus(other, "Other", DownloadError.ERROR_CONNECTION_ERROR,
                false, "offline", false));
        assertEquals(4, rowCount(db.getDb(), Db.TABLE_NAME_DOWNLOAD_LOG));

        DownloadStatus success = new DownloadStatus(feed, "Flaky", DownloadError.SUCCESS, true, null, false);
        assertEquals("a new status has no id", 0, success.getId());
        db.setDownloadStatus(success);

        assertEquals("the warning and the other feed's failure stay",
                2, rowCount(db.getDb(), Db.TABLE_NAME_DOWNLOAD_LOG));
        try (Cursor cursor = db.getDownloadLog(Feed.FEEDFILETYPE_FEED, feed.getId())) {
            assertTrue(cursor.moveToFirst());
            assertEquals(DownloadError.ERROR_PARSER_EXCEPTION_DUPLICATE,
                    DownloadStatusCursorMapper.convert(cursor).getReason());
        }
    }

    @Test
    public void anotherWarningOfTheSameFeedStillShows() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Warned");
        db.setCompleteFeed(feed);
        db.dismissFeedWarning(feed.getId(), DownloadError.ERROR_PARSER_EXCEPTION_DUPLICATE.getCode(),
                "dup2:a|b", "Episode");

        db.setDownloadStatus(duplicateWarning(feed, "Episode", "dup2:a|c"));

        assertEquals(1, rowCount(db.getDb(), Db.TABLE_NAME_DOWNLOAD_LOG));
    }

    @Test
    public void repeatedWarningReplacesItsRow() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Warned");
        db.setCompleteFeed(feed);

        db.setDownloadStatus(duplicateWarning(feed, "Old title", "idchg:5"));
        db.setDownloadStatus(duplicateWarning(feed, "Retitled by the host", "idchg:5"));

        assertEquals(1, rowCount(db.getDb(), Db.TABLE_NAME_DOWNLOAD_LOG));
        try (Cursor cursor = db.getDownloadLogCursor(10)) {
            assertTrue(cursor.moveToFirst());
            DownloadStatus status = DownloadStatusCursorMapper.convert(cursor);
            assertEquals("Retitled by the host", status.getTitle());
            assertEquals("idchg:5", status.getWarningKey());
        }
    }

    @Test
    public void legacyRowWithoutAKeyIsReplacedByTitle() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Warned");
        db.setCompleteFeed(feed);
        // a row logged before version 6
        db.setDownloadStatus(duplicateWarning(feed, "Episode", null));

        db.setDownloadStatus(duplicateWarning(feed, "Episode", "dup2:a|b"));

        assertEquals(1, rowCount(db.getDb(), Db.TABLE_NAME_DOWNLOAD_LOG));
        try (Cursor cursor = db.getDownloadLogCursor(10)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("dup2:a|b", DownloadStatusCursorMapper.convert(cursor).getWarningKey());
        }
    }

    @Test
    public void removingAFeedForgetsItsDismissals() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Warned");
        db.setCompleteFeed(feed);
        db.dismissFeedWarning(feed.getId(), DownloadError.ERROR_PARSER_EXCEPTION_DUPLICATE.getCode(),
                "dup2:a|b", "Episode");

        db.removeFeed(feed);

        assertEquals(0, rowCount(db.getDb(), Db.TABLE_NAME_DISMISSED_FEED_WARNINGS));
    }

    @Test
    public void cleaningUpUnsubscribedFeedsForgetsTheirDismissals() {
        Db db = Db.getInstance();
        Feed kept = newFeed("Kept");
        kept.setSubscribed(true);
        Feed dropped = newFeed("Dropped");
        dropped.setDownload_url("https://example.com/dropped.xml");
        db.setCompleteFeed(kept, dropped);
        int reason = DownloadError.ERROR_PARSER_EXCEPTION_DUPLICATE.getCode();
        db.dismissFeedWarning(kept.getId(), reason, "dup2:a|b", "Episode");
        db.dismissFeedWarning(dropped.getId(), reason, "dup2:a|b", "Episode");

        db.removeFeedsNotSubAndNotInPlaylistAndFav();

        assertEquals(1, db.getDismissedFeedWarningCount(kept.getId()));
        assertEquals(0, db.getDismissedFeedWarningCount(dropped.getId()));
    }

    private static DownloadStatus duplicateWarning(Feed feed, String title, String key) {
        DownloadStatus status = new DownloadStatus(feed, title,
                DownloadError.ERROR_PARSER_EXCEPTION_DUPLICATE, false, "details", false);
        status.setWarningKey(key);
        return status;
    }

    /**
     * Replaces the feeds table with the current layout minus the ad-skip override column (and the
     * later video override, queue and persons columns, which the upgrade ladder adds back).
     */
    private static void rebuildFeedsTable(SQLiteDatabase db, String tail) {
        String current = "," + Db.KEY_FEED_AD_SKIP_OVERRIDE + " INTEGER,"
                + Db.KEY_FEED_VIDEO_OVERRIDE + " INTEGER," + Db.KEY_FEED_QUEUE_NEW + " INTEGER DEFAULT 0,"
                + Db.KEY_PERSONS + " TEXT)";
        assertTrue(DbSchema.CREATE_TABLE_FEEDS.endsWith(current));
        db.execSQL("DROP TABLE " + Db.TABLE_NAME_FEEDS);
        db.execSQL(DbSchema.CREATE_TABLE_FEEDS.replace(current, tail));
    }

    private static long insertV7Feed(SQLiteDatabase db, String title, int loudness) {
        db.execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (" + Db.KEY_TITLE + ", "
                + DbSchema.KEY_LOUDNESS_ENABLED + ") VALUES ('" + title + "', " + loudness + ")");
        return lastInsertId(db);
    }

    /** Reads a feed's Clear voice level back through the real cursor mapper. */
    private static int mappedClearVoiceOf(long feedId) {
        try (Cursor cursor = Db.getInstance().getFeedCursor(feedId)) {
            assertTrue(cursor.moveToFirst());
            return FeedCursorMapper.convert(cursor).getPreferences().getClearVoiceLevel();
        }
    }

    private static long insertV4Feed(SQLiteDatabase db, String title, int adSkip) {
        db.execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (" + Db.KEY_TITLE + ", "
                + DbSchema.KEY_FEED_AD_SKIP_V4 + ") VALUES ('" + title + "', " + adSkip + ")");
        return lastInsertId(db);
    }

    private static long lastInsertId(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT last_insert_rowid()", null)) {
            assertTrue(cursor.moveToFirst());
            return cursor.getLong(0);
        }
    }

    /** The raw stored override: null for SQL NULL, else whether the INTEGER is non-zero. */
    private static Boolean adSkipOverrideOf(long feedId) {
        try (Cursor cursor = Db.getInstance().getDb().rawQuery("SELECT "
                + Db.KEY_FEED_AD_SKIP_OVERRIDE + " FROM " + Db.TABLE_NAME_FEEDS
                + " WHERE " + Db.KEY_ID + " = " + feedId, null)) {
            assertTrue(cursor.moveToFirst());
            return cursor.isNull(0) ? null : cursor.getInt(0) != 0;
        }
    }

    /** Reads a feed's override back through the real cursor mapper. */
    private static Boolean mappedAdSkipOverrideOf(long feedId) {
        try (Cursor cursor = Db.getInstance().getFeedCursor(feedId)) {
            assertTrue(cursor.moveToFirst());
            return FeedCursorMapper.convert(cursor).getPreferences().getAdSkipOverride();
        }
    }

    /** Reads a feed's video override back through the real cursor mapper. */
    private static Boolean mappedVideoOverrideOf(long feedId) {
        try (Cursor cursor = Db.getInstance().getFeedCursor(feedId)) {
            assertTrue(cursor.moveToFirst());
            return FeedCursorMapper.convert(cursor).getPreferences().getVideoOverride();
        }
    }

    /** Reads a feed's volume leveling mode back through the real cursor mapper. */
    private static int mappedVolumeLevelingOf(long feedId) {
        try (Cursor cursor = Db.getInstance().getFeedCursor(feedId)) {
            assertTrue(cursor.moveToFirst());
            return FeedCursorMapper.convert(cursor).getPreferences().getVolumeLeveling();
        }
    }

    private void assertUpgradePreservesRows(int oldVersion) {
        Feed feed = newFeed("Kept across the upgrade");
        feed.setItems(new ArrayList<>(Arrays.asList(newItem(feed, "Episode kept", "body"))));
        Db.getInstance().setCompleteFeed(feed);
        long feedId = feed.getId();
        assertTrue(feedId > 0);

        stampSchemaVersion(oldVersion);

        // Reopening runs DbHelper.onUpgrade(oldVersion, 3).
        Db reopened = Db.getInstance();
        assertEquals(Db.VERSION, reopened.getDb().getVersion());

        try (Cursor cursor = reopened.getFeedCursor(feedId)) {
            assertTrue("feed row was lost by the upgrade", cursor.moveToFirst());
            assertEquals("Kept across the upgrade", FeedCursorMapper.convert(cursor).getFeedTitle());
        }
        Feed reloaded = new Feed(null, null);
        reloaded.setId(feedId);
        try (Cursor cursor = reopened.getItemsOfFeedCursor(reloaded, FeedItemFilter.unfiltered())) {
            assertEquals("item rows were lost by the upgrade", 1, cursor.getCount());
        }
    }

    /** Closes the database, rewrites its {@code user_version} and drops the cached instance. */
    private void stampSchemaVersion(int version) {
        Db.tearDownTests();
        File path = context.getDatabasePath(Db.DATABASE_NAME);
        SQLiteDatabase raw = SQLiteDatabase.openDatabase(
                path.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
        raw.setVersion(version);
        assertEquals(version, raw.getVersion());
        raw.close();
    }

    // ----------------------------------------------------------- round trips

    @Test
    public void feedItemAndMediaRoundTripThroughTheCursorMappers() {
        Feed feed = newFeed("Round trip feed");
        FeedItem item = newItem(feed, "Round trip episode", "Episode description");
        FeedMedia media = new FeedMedia(item, "https://example.com/ep1.mp3", 12345L, "audio/mpeg");
        media.setDuration(60000);
        media.setPosition(1234);
        item.setMedia(media);
        feed.setItems(new ArrayList<>(Arrays.asList(item)));

        Db db = Db.getInstance();
        db.setCompleteFeed(feed);
        assertTrue(item.getId() > 0);
        assertTrue(media.getId() > 0);

        try (Cursor cursor = db.getFeedCursor(feed.getId())) {
            assertTrue(cursor.moveToFirst());
            Feed read = FeedCursorMapper.convert(cursor);
            assertEquals(feed.getId(), read.getId());
            assertEquals("Round trip feed", read.getFeedTitle());
            assertEquals("https://example.com/feed.xml", read.getDownload_url());
            assertEquals("Feed description", read.getDescription());
            assertNotNull(read.getPreferences());
            assertEquals("user", read.getPreferences().getUsername());
        }

        try (Cursor cursor = db.getItemsOfFeedCursor(feed, FeedItemFilter.unfiltered())) {
            assertTrue(cursor.moveToFirst());
            FeedItem readItem = FeedItemCursorMapper.convert(cursor);
            assertEquals(item.getId(), readItem.getId());
            assertEquals("Round trip episode", readItem.getTitle());
            assertEquals(feed.getId(), readItem.getFeedId());

            FeedMedia readMedia = FeedMediaCursorMapper.convert(cursor);
            assertEquals(media.getId(), readMedia.getId());
            assertEquals("https://example.com/ep1.mp3", readMedia.getDownload_url());
            assertEquals(12345L, readMedia.getSize());
            assertEquals("audio/mpeg", readMedia.getMime_type());
            assertEquals(60000, readMedia.getDuration());
            assertEquals(1234, readMedia.getPosition());
            assertFalse(readMedia.isDownloaded());
        }
    }

    @Test
    public void descriptionIsStoredWithTheItem() {
        Feed feed = newFeed("Description feed");
        FeedItem item = newItem(feed, "Episode", "The long form show notes");
        feed.setItems(new ArrayList<>(Arrays.asList(item)));
        Db db = Db.getInstance();
        db.setCompleteFeed(feed);

        try (Cursor cursor = db.getDescriptionOfItem(item)) {
            assertTrue(cursor.moveToFirst());
            assertEquals("The long form show notes", cursor.getString(0));
        }
    }

    // ------------------------------------------------------------ search

    @Test
    public void searchItemsFindsByTitle() {
        Db db = Db.getInstance();
        Feed feed = seedSearchableFeed(db);

        try (Cursor cursor = db.searchItems(0, "Rocket")) {
            assertEquals(1, cursor.getCount());
            assertTrue(cursor.moveToFirst());
            assertEquals("Rocket science", FeedItemCursorMapper.convert(cursor).getTitle());
        }
        try (Cursor cursor = db.searchItems(feed.getId(), "Rocket")) {
            assertEquals(1, cursor.getCount());
        }
    }

    @Test
    public void searchItemsFindsByDescription() {
        Db db = Db.getInstance();
        seedSearchableFeed(db);

        try (Cursor cursor = db.searchItems(0, "turbopump")) {
            assertEquals(1, cursor.getCount());
            assertTrue(cursor.moveToFirst());
            assertEquals("Rocket science", FeedItemCursorMapper.convert(cursor).getTitle());
        }
    }

    @Test
    public void searchItemsIgnoresOtherFeedsWhenGivenAFeedId() {
        Db db = Db.getInstance();
        seedSearchableFeed(db);

        Feed other = newFeed("Other feed");
        other.setDownload_url("https://example.com/other.xml");
        other.setItems(new ArrayList<>(Arrays.asList(newItem(other, "Rocket science", "copy"))));
        db.setCompleteFeed(other);

        try (Cursor cursor = db.searchItems(0, "Rocket")) {
            assertEquals(2, cursor.getCount());
        }
        try (Cursor cursor = db.searchItems(other.getId(), "Rocket")) {
            assertEquals(1, cursor.getCount());
        }
    }

    @Test
    public void searchItemsFindsNothingForAnUnknownWord() {
        Db db = Db.getInstance();
        seedSearchableFeed(db);
        try (Cursor cursor = db.searchItems(0, "definitelyabsent")) {
            assertEquals(0, cursor.getCount());
        }
    }

    @Test
    public void searchItemsEscapesQuotes() {
        Db db = Db.getInstance();
        seedSearchableFeed(db);
        // Must not blow up with a syntax error; the escaped quote simply matches nothing.
        try (Cursor cursor = db.searchItems(0, "O'Brien")) {
            assertEquals(0, cursor.getCount());
        }
    }

    @Test
    public void searchFeedsOnlyReturnsSubscribedFeeds() {
        Db db = Db.getInstance();
        Feed feed = seedSearchableFeed(db);

        try (Cursor cursor = db.searchFeeds("Searchable")) {
            assertEquals("unsubscribed feeds must not be found", 0, cursor.getCount());
        }
        db.subscribeFeed(feed.getId());
        try (Cursor cursor = db.searchFeeds("Searchable")) {
            assertEquals(1, cursor.getCount());
        }
    }

    private Feed seedSearchableFeed(Db db) {
        Feed feed = newFeed("Searchable feed");
        List<FeedItem> items = new ArrayList<>(Arrays.asList(
                newItem(feed, "Rocket science", "All about the turbopump"),
                newItem(feed, "Gardening hour", "Tomatoes and compost")));
        feed.setItems(items);
        db.setCompleteFeed(feed);
        return feed;
    }

    // ------------------------------------------------- subscribe / unsubscribe

    @Test
    public void feedsStartUnsubscribed() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Not yet subscribed");
        db.setCompleteFeed(feed);

        try (Cursor cursor = db.getSubscribedFeedsCursor()) {
            assertEquals(0, cursor.getCount());
        }
        try (Cursor cursor = db.getAllFeedsCursor()) {
            assertEquals(1, cursor.getCount());
            assertTrue(cursor.moveToFirst());
            assertFalse(FeedCursorMapper.convert(cursor).isSubscribed());
        }
    }

    @Test
    public void subscribeFlagRoundTrips() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Subscribable");
        db.setCompleteFeed(feed);

        db.subscribeFeed(feed.getId());
        try (Cursor cursor = db.getSubscribedFeedsCursor()) {
            assertEquals(1, cursor.getCount());
            assertTrue(cursor.moveToFirst());
            assertTrue(FeedCursorMapper.convert(cursor).isSubscribed());
        }
        try (Cursor cursor = db.getSubFeedCursorDownloadUrls()) {
            assertTrue(cursor.moveToFirst());
            assertEquals("https://example.com/feed.xml", cursor.getString(1));
        }

        // Writing the feed back with the flag cleared unsubscribes it again.
        feed.setSubscribed(false);
        db.setCompleteFeed(feed);
        try (Cursor cursor = db.getSubscribedFeedsCursor()) {
            assertEquals(0, cursor.getCount());
        }
        try (Cursor cursor = db.getFeedsNotSubAndNotInPlaylistAndFavCursor()) {
            assertEquals(1, cursor.getCount());
        }
    }

    @Test
    public void unsubscribedFeedsWithoutQueueOrFavouriteEntriesAreRemovable() {
        Db db = Db.getInstance();
        Feed kept = newFeed("Kept");
        kept.setSubscribed(true);
        Feed dropped = newFeed("Dropped");
        dropped.setDownload_url("https://example.com/dropped.xml");
        db.setCompleteFeed(kept, dropped);

        db.removeFeedsNotSubAndNotInPlaylistAndFav();

        try (Cursor cursor = db.getAllFeedsCursor()) {
            assertEquals(1, cursor.getCount());
            assertTrue(cursor.moveToFirst());
            assertEquals("Kept", FeedCursorMapper.convert(cursor).getFeedTitle());
        }
    }

    @Test
    public void itunesIdAndCustomTitleRoundTrip() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Original title");
        db.setCompleteFeed(feed);

        db.setFeedItunesId(feed.getId(), "id1234");
        db.setFeedCustomTitle(feed.getId(), "My own name");

        try (Cursor cursor = db.getFeedCursor(feed.getId())) {
            assertTrue(cursor.moveToFirst());
            Feed read = FeedCursorMapper.convert(cursor);
            assertEquals("id1234", read.getItunesId());
            assertEquals("My own name", read.getCustomTitle());
            assertEquals("My own name", read.getTitle());
        }
        try (Cursor cursor = db.getFeedCursorByItunesFeedId("id1234")) {
            assertEquals(1, cursor.getCount());
        }
    }

    @Test
    public void removingAFeedRemovesItsItemsAndMedia() {
        Feed feed = newFeed("Doomed");
        FeedItem item = newItem(feed, "Doomed episode", "notes");
        item.setMedia(new FeedMedia(item, "https://example.com/doomed.mp3", 1L, "audio/mpeg"));
        feed.setItems(new ArrayList<>(Arrays.asList(item)));

        Db db = Db.getInstance();
        db.setCompleteFeed(feed);
        db.removeFeed(feed);

        try (Cursor cursor = db.getAllFeedsCursor()) {
            assertEquals(0, cursor.getCount());
        }
        assertEquals(0, rowCount(db.getDb(), Db.TABLE_NAME_FEED_ITEMS));
        assertEquals(0, rowCount(db.getDb(), Db.TABLE_NAME_FEED_MEDIA));
    }

    @Test
    public void queueRoundTripsInOrderAndClears() {
        Feed feed = newFeed("Queue feed");
        FeedItem first = newItem(feed, "First", "a");
        FeedItem second = newItem(feed, "Second", "b");
        feed.setItems(new ArrayList<>(Arrays.asList(first, second)));

        Db db = Db.getInstance();
        db.setCompleteFeed(feed);
        db.setQueue(Arrays.asList(second, first));

        assertEquals(2, db.getQueueSize());
        List<Long> ids = new ArrayList<>();
        try (Cursor cursor = db.getQueueIDCursor()) {
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0));
            }
        }
        assertEquals(Arrays.asList(second.getId(), first.getId()), ids);

        db.clearQueue();
        assertEquals(0, db.getQueueSize());
    }

    @Test
    public void feedPreferencesRoundTrip() {
        Db db = Db.getInstance();
        Feed feed = newFeed("Prefs feed");
        db.setCompleteFeed(feed);

        FeedPreferences prefs = feed.getPreferences();
        prefs.setKeepUpdated(false);
        prefs.setFeedPlaybackSpeed(1.5f);
        prefs.setFeedSkipIntro(7);
        prefs.setFeedSkipEnding(11);
        db.setFeedPreferences(prefs);

        try (Cursor cursor = db.getFeedCursor(feed.getId())) {
            assertTrue(cursor.moveToFirst());
            FeedPreferences read = FeedCursorMapper.convert(cursor).getPreferences();
            assertFalse(read.getKeepUpdated());
            assertEquals(1.5f, read.getFeedPlaybackSpeed(), 0.001f);
            assertEquals(7, read.getFeedSkipIntro());
            assertEquals(11, read.getFeedSkipEnding());
            assertEquals("user", read.getUsername());
            assertEquals("pass", read.getPassword());
        }
    }

    @Test
    public void readStateRoundTrips() {
        Feed feed = newFeed("Read state feed");
        FeedItem item = newItem(feed, "Episode", "notes");
        feed.setItems(new ArrayList<>(Arrays.asList(item)));

        Db db = Db.getInstance();
        db.setCompleteFeed(feed);
        assertEquals(1, db.getNumberOfNewItems());

        db.setFeedItemRead(FeedItem.PLAYED, item.getId());
        assertEquals(0, db.getNumberOfNewItems());

        try (Cursor cursor = db.getItemsOfFeedCursor(feed, FeedItemFilter.unfiltered())) {
            assertTrue(cursor.moveToFirst());
            assertTrue(FeedItemCursorMapper.convert(cursor).isPlayed());
        }
    }

    @Test
    public void deleteDatabaseEmptiesEveryTableButKeepsTheSchema() {
        Feed feed = newFeed("Wiped");
        feed.setItems(new ArrayList<>(Arrays.asList(newItem(feed, "Episode", "notes"))));
        Db db = Db.getInstance();
        db.setCompleteFeed(feed);

        assertTrue(Db.deleteDatabase());

        assertEquals(0, rowCount(db.getDb(), Db.TABLE_NAME_FEEDS));
        assertEquals(0, rowCount(db.getDb(), Db.TABLE_NAME_FEED_ITEMS));
        assertTrue(tableNames(db.getDb()).contains(Db.TABLE_NAME_FEEDS));
    }

    @Test
    public void getInstanceWithoutInitThrows() {
        Db.tearDownTests();
        resetStaticContext();
        try {
            Db.getInstance();
            throw new AssertionError("expected an IllegalStateException");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("Db.init"));
        } finally {
            Db.init(context);
        }
    }

    @Test
    public void initRejectsANullContext() {
        try {
            Db.init(null);
            throw new AssertionError("expected an IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    // --------------------------------------------------------------- helpers

    /** Clears the package-private static context so {@link Db#getInstance()} fails again. */
    private static void resetStaticContext() {
        try {
            java.lang.reflect.Field field = Db.class.getDeclaredField("context");
            field.setAccessible(true);
            field.set(null, null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static List<String> columnNames(SQLiteDatabase db, String table) {
        List<String> columns = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            int nameIndex = cursor.getColumnIndex("name");
            while (cursor.moveToNext()) {
                columns.add(cursor.getString(nameIndex));
            }
        }
        return columns;
    }

    private static List<String> tableNames(SQLiteDatabase db) {
        List<String> tables = new ArrayList<>();
        try (Cursor cursor = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", null)) {
            while (cursor.moveToNext()) {
                tables.add(cursor.getString(0));
            }
        }
        return tables;
    }

    private static int rowCount(SQLiteDatabase db, String table) {
        try (Cursor cursor = db.rawQuery("SELECT count(*) FROM " + table, null)) {
            assertTrue(cursor.moveToFirst());
            return cursor.getInt(0);
        }
    }

    private static Feed newFeed(String title) {
        Feed feed = new Feed("https://example.com/feed.xml", null, title);
        feed.setDescription("Feed description");
        feed.setAuthor("An author");
        feed.setImageUrl("https://example.com/cover.png");
        feed.setPreferences(new FeedPreferences(0, true, true,
                FeedPreferences.AutoDeleteAction.GLOBAL, VolumeAdaptionSetting.OFF,
                "user", "pass", new FeedFilter(), FeedPreferences.SPEED_USE_GLOBAL,
                0, 0, false, new HashSet<>(), false, 0, false, false));
        return feed;
    }

    private static FeedItem newItem(Feed feed, String title, String description) {
        FeedItem item = new FeedItem(0, title, "guid-" + title, "https://example.com/" + title,
                new Date(1_600_000_000_000L), FeedItem.NEW, feed);
        item.setDescriptionIfLonger(description);
        return item;
    }

    /** Guards against the query silently matching something for an absent row. */
    @Test
    public void unknownFeedIdYieldsAnEmptyCursor() {
        try (Cursor cursor = Db.getInstance().getFeedCursor(4242L)) {
            assertFalse(cursor.moveToFirst());
        }
    }
}
