package dev.russell.yagi.storage.db;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

/**
 * The hand-written schema upgrade ladder. Each step is guarded by {@code oldVersion < N} so that a
 * database opened from any earlier version walks through every step in order up to
 * {@link DbSchema#VERSION}.
 *
 * <p>Every statement here is written to be safe to run against a database that already has the
 * objects it creates: the fork renumbered the schema, so a database stamped with an old
 * {@code user_version} may still carry a newer physical layout. The CREATE statements therefore use
 * {@code IF NOT EXISTS} and every {@code ALTER TABLE} is guarded by {@link #hasColumn}, which
 * checks {@code PRAGMA table_info}, since SQLite has no {@code IF NOT EXISTS} form for it.</p>
 */
class DBUpgrade {
    /**
     * Upgrades the given database to a new schema version
     */
    static void upgrade(final SQLiteDatabase db, final int oldVersion, final int newVersion) {
        if (oldVersion < 4) {
            // Ad auto-skip: the per-episode advertisement ranges. Version 4 also added the per-feed
            // opt-out column, which version 5 replaced; a database coming from before 4 goes
            // straight to the version-5 column below.
            db.execSQL(DbSchema.CREATE_TABLE_AD_SEGMENTS);
            db.execSQL(DbSchema.CREATE_INDEX_AD_SEGMENTS_FEEDITEM);
        }
        if (oldVersion < 5) {
            upgradeFeedAdSkipToOverride(db);
        }
        if (oldVersion < 6) {
            // Permanently dismissable feed warnings: the table of dismissals and the key that
            // identifies a warning in the download log. Rows logged before this step keep a NULL
            // key; the next refresh that reports the same warning replaces them by title.
            db.execSQL(DbSchema.CREATE_TABLE_DISMISSED_FEED_WARNINGS);
            if (!hasColumn(db, DbSchema.TABLE_NAME_DOWNLOAD_LOG, DbSchema.KEY_WARNING_KEY)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_DOWNLOAD_LOG + " ADD COLUMN "
                        + DbSchema.KEY_WARNING_KEY + " TEXT");
            }
        }
        if (oldVersion < 7) {
            // The per-feed audiobook flag (no longer used), and the disc/track numbers of local files
            // that the track-order sort uses. Existing rows read 0 (numbers unknown).
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_AUDIOBOOK)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEEDS + " ADD COLUMN "
                        + DbSchema.KEY_AUDIOBOOK + " INTEGER DEFAULT 0");
            }
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEED_ITEMS, DbSchema.KEY_DISC_NUMBER)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEED_ITEMS + " ADD COLUMN "
                        + DbSchema.KEY_DISC_NUMBER + " INTEGER DEFAULT 0");
            }
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEED_ITEMS, DbSchema.KEY_TRACK_NUMBER)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEED_ITEMS + " ADD COLUMN "
                        + DbSchema.KEY_TRACK_NUMBER + " INTEGER DEFAULT 0");
            }
        }
        if (oldVersion < 8) {
            upgradeLoudnessToClearVoice(db);
        }
        if (oldVersion < 9) {
            // Transcripts: the URL and type an episode offers, and the cache of downloaded ones.
            // Existing rows read NULL (no transcript) until the next refresh of their feed.
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEED_ITEMS, DbSchema.KEY_TRANSCRIPT_URL)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEED_ITEMS + " ADD COLUMN "
                        + DbSchema.KEY_TRANSCRIPT_URL + " TEXT");
            }
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEED_ITEMS, DbSchema.KEY_TRANSCRIPT_TYPE)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEED_ITEMS + " ADD COLUMN "
                        + DbSchema.KEY_TRANSCRIPT_TYPE + " TEXT");
            }
            db.execSQL(DbSchema.CREATE_TABLE_TRANSCRIPTS);
        }
        if (oldVersion < 10) {
            // Bookmarks: positions the user marked in an episode, each with an optional note.
            db.execSQL(DbSchema.CREATE_TABLE_BOOKMARKS);
            db.execSQL(DbSchema.CREATE_INDEX_BOOKMARKS_FEEDITEM);
        }
        if (oldVersion < 11) {
            // Podcasting 2.0 people (podcast and episode) and soundbites (episode), as JSON.
            // Existing rows read NULL (none) until the next refresh of their feed.
            addTextColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_PERSONS);
            addTextColumn(db, DbSchema.TABLE_NAME_FEED_ITEMS, DbSchema.KEY_PERSONS);
            addTextColumn(db, DbSchema.TABLE_NAME_FEED_ITEMS, DbSchema.KEY_SOUNDBITES);
        }
        if (oldVersion < 12) {
            // How a feed's video episodes play. NULL (every existing feed) follows the default.
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_FEED_VIDEO_OVERRIDE)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEEDS + " ADD COLUMN "
                        + DbSchema.KEY_FEED_VIDEO_OVERRIDE + " INTEGER");
            }
        }
        if (oldVersion < 13) {
            // A feed's own Volume leveling mode, part of its own audio effects. Existing rows read
            // 0 (off), which is also what a feed that follows the defaults stores.
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_VOLUME_LEVELING)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEEDS + " ADD COLUMN "
                        + DbSchema.KEY_VOLUME_LEVELING + " INTEGER DEFAULT 0");
            }
        }
        if (oldVersion < 14) {
            // Indices only, no data changes: episode guid, media download URL, favourite's episode.
            db.execSQL(DbSchema.CREATE_INDEX_FEEDITEMS_IDENTIFIER);
            db.execSQL(DbSchema.CREATE_INDEX_FEEDMEDIA_DOWNLOAD_URL);
            db.execSQL(DbSchema.CREATE_INDEX_FAVORITES_FEEDITEM);
        }
        if (oldVersion < 15) {
            // Several playlists: the existing queue becomes the default playlist (id 1, active),
            // and its rows keep their order because the row id still orders them.
            if (!hasColumn(db, DbSchema.TABLE_NAME_QUEUE, DbSchema.KEY_PLAYLIST_ID)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_QUEUE + " ADD COLUMN "
                        + DbSchema.KEY_PLAYLIST_ID + " INTEGER NOT NULL DEFAULT "
                        + DbSchema.DEFAULT_PLAYLIST_ID);
            }
            db.execSQL(DbSchema.CREATE_TABLE_PLAYLISTS);
            db.execSQL(DbSchema.INSERT_DEFAULT_PLAYLIST);
            db.execSQL(DbSchema.CREATE_INDEX_QUEUE_PLAYLIST);
        }
        if (oldVersion < 16) {
            // Hidden episodes. Existing rows read 0 (shown).
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEED_ITEMS, DbSchema.KEY_HIDDEN)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEED_ITEMS + " ADD COLUMN "
                        + DbSchema.KEY_HIDDEN + " INTEGER DEFAULT 0");
            }
        }
        if (oldVersion < 17) {
            // Episode ratings (existing rows read 0, none) and the listening sessions.
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEED_ITEMS, DbSchema.KEY_RATING)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEED_ITEMS + " ADD COLUMN "
                        + DbSchema.KEY_RATING + " INTEGER DEFAULT 0");
            }
            db.execSQL(DbSchema.CREATE_TABLE_LISTENS);
            db.execSQL(DbSchema.CREATE_INDEX_LISTENS_FEEDITEM);
        }
        if (oldVersion < 18) {
            // Whether a feed's new episodes go to the queue. Every existing feed: no. The playlists
            // need no step: the default one is the queue from here on, with its episodes in their
            // order, and one that was active stays marked, as the playlist that goes on after it.
            if (!hasColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_FEED_QUEUE_NEW)) {
                db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEEDS + " ADD COLUMN "
                        + DbSchema.KEY_FEED_QUEUE_NEW + " INTEGER DEFAULT 0");
            }
        }
    }

    private static void addTextColumn(final SQLiteDatabase db, final String table, final String column) {
        if (!hasColumn(db, table, column)) {
            db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + column + " TEXT");
        }
    }

    /**
     * Version 8: the per-feed "vocal enhancement" switch ({@code loudness}, a fixed-gain Android
     * LoudnessEnhancer) became the Clear voice strength ({@code clear_voice}: 0 off, 1 light,
     * 2 strong). A feed that had vocal enhancement on gets Light, the closest equivalent. As with
     * the version-5 step, the copy only runs when this step created the column, so re-running the
     * ladder never overwrites a choice made after the upgrade. The old column is left unused.
     */
    static void upgradeLoudnessToClearVoice(final SQLiteDatabase db) {
        if (hasColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_CLEAR_VOICE)) {
            return;
        }
        db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEEDS + " ADD COLUMN "
                + DbSchema.KEY_CLEAR_VOICE + " INTEGER DEFAULT 0");
        if (hasColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_LOUDNESS_ENABLED)) {
            db.execSQL("UPDATE " + DbSchema.TABLE_NAME_FEEDS
                    + " SET " + DbSchema.KEY_CLEAR_VOICE + " = 1"
                    + " WHERE " + DbSchema.KEY_LOUDNESS_ENABLED + " = 1");
        }
    }

    /**
     * Version 5: the per-feed ad-skip switch became an override of the global default.
     *
     * <p>Version 4 stored an opt-out, {@code feed_ad_skip INTEGER DEFAULT 1}, under a global
     * master switch. Version 5 stores {@code feed_ad_skip_override}: NULL follows the global
     * default, 1 and 0 are the feed's own choice. The old column cannot be reused because of its
     * {@code DEFAULT 1} (SQLite cannot alter a column's default), which would turn every feed row
     * inserted without its preferences into an explicit "on".
     *
     * <p>The mapping keeps what each feed did before: 1 ("not opted out") under the old master
     * switch meant "whatever the global switch says", so it becomes NULL; 0 stays 0. The copy only
     * runs when this step created the new column, so re-running the ladder never overwrites a
     * choice made after the upgrade.
     */
    static void upgradeFeedAdSkipToOverride(final SQLiteDatabase db) {
        if (hasColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_FEED_AD_SKIP_OVERRIDE)) {
            return;
        }
        db.execSQL("ALTER TABLE " + DbSchema.TABLE_NAME_FEEDS + " ADD COLUMN "
                + DbSchema.KEY_FEED_AD_SKIP_OVERRIDE + " INTEGER");
        if (hasColumn(db, DbSchema.TABLE_NAME_FEEDS, DbSchema.KEY_FEED_AD_SKIP_V4)) {
            db.execSQL("UPDATE " + DbSchema.TABLE_NAME_FEEDS
                    + " SET " + DbSchema.KEY_FEED_AD_SKIP_OVERRIDE + " = 0"
                    + " WHERE " + DbSchema.KEY_FEED_AD_SKIP_V4 + " = 0");
        }
    }

    /**
     * Whether {@code table} has {@code column}. SQLite offers no
     * {@code ALTER TABLE ... ADD COLUMN IF NOT EXISTS}, and repeating the ALTER would abort the
     * whole upgrade with a "duplicate column name" error, so every ALTER checks this first.
     */
    private static boolean hasColumn(final SQLiteDatabase db, final String table, final String column) {
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            int nameIndex = cursor.getColumnIndex("name");
            if (nameIndex < 0) {
                return false;
            }
            while (cursor.moveToNext()) {
                if (column.equals(cursor.getString(nameIndex))) {
                    return true;
                }
            }
        }
        return false;
    }

}
