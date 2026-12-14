package dev.russell.yagi.storage.db;

import static dev.russell.yagi.storage.db.DbSchema.DEFAULT_PLAYLIST_ID;
import static dev.russell.yagi.storage.db.DbSchema.INSERT_DEFAULT_PLAYLIST;
import static dev.russell.yagi.storage.db.DbSchema.KEY_FEEDITEM;
import static dev.russell.yagi.storage.db.DbSchema.KEY_ID;
import static dev.russell.yagi.storage.db.DbSchema.KEY_PLAYLIST_ACTIVE;
import static dev.russell.yagi.storage.db.DbSchema.KEY_PLAYLIST_ID;
import static dev.russell.yagi.storage.db.DbSchema.KEY_PLAYLIST_NAME;
import static dev.russell.yagi.storage.db.DbSchema.TABLE_NAME_PLAYLISTS;
import static dev.russell.yagi.storage.db.DbSchema.TABLE_NAME_QUEUE;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.annotation.Nullable;

/**
 * Owns the {@code playlists} table: listing the playlists with their sizes, creating, renaming and
 * deleting one (with its entries in the {@code playlist} table), and which one is active. There is
 * always exactly one active playlist; {@link #getActivePlaylistId()} repairs a table that lost it
 * (emptied by a reset, or a hand-edited database) rather than leaving playback without a queue.
 */
class PlaylistDao extends Dao {

    PlaylistDao(SQLiteDatabase db) {
        super(db);
    }

    /**
     * Every playlist in the order they were made: columns id, name, active (0/1) and the number
     * of episodes in it.
     */
    Cursor getPlaylistsCursor() {
        getActivePlaylistId(); // makes sure one exists and is active
        return db.rawQuery("SELECT p." + KEY_ID + ", p." + KEY_PLAYLIST_NAME + ", p." + KEY_PLAYLIST_ACTIVE
                + ", (SELECT COUNT(*) FROM " + TABLE_NAME_QUEUE + " q WHERE q." + KEY_PLAYLIST_ID
                + " = p." + KEY_ID + ")"
                + " FROM " + TABLE_NAME_PLAYLISTS + " p ORDER BY p." + KEY_ID, null);
    }

    long getActivePlaylistId() {
        try (Cursor c = db.query(TABLE_NAME_PLAYLISTS, new String[]{KEY_ID}, KEY_PLAYLIST_ACTIVE + "=1",
                null, null, null, KEY_ID + " ASC", "1")) {
            if (c.moveToFirst()) {
                return c.getLong(0);
            }
        }
        long first = -1;
        try (Cursor c = db.query(TABLE_NAME_PLAYLISTS, new String[]{KEY_ID}, null,
                null, null, null, KEY_ID + " ASC", "1")) {
            if (c.moveToFirst()) {
                first = c.getLong(0);
            }
        }
        if (first < 0) {
            db.execSQL(INSERT_DEFAULT_PLAYLIST);
            return DEFAULT_PLAYLIST_ID;
        }
        setActivePlaylist(first);
        return first;
    }

    boolean exists(long playlistId) {
        try (Cursor c = db.query(TABLE_NAME_PLAYLISTS, new String[]{KEY_ID}, KEY_ID + "=?",
                new String[]{String.valueOf(playlistId)}, null, null, null)) {
            return c.moveToFirst();
        }
    }

    /** Makes {@code playlistId} the only active playlist. */
    void setActivePlaylist(long playlistId) {
        inTransaction("setActivePlaylist", () -> {
            ContentValues off = new ContentValues();
            off.put(KEY_PLAYLIST_ACTIVE, 0);
            db.update(TABLE_NAME_PLAYLISTS, off, KEY_ID + "<>?", new String[]{String.valueOf(playlistId)});
            ContentValues on = new ContentValues();
            on.put(KEY_PLAYLIST_ACTIVE, 1);
            db.update(TABLE_NAME_PLAYLISTS, on, KEY_ID + "=?", new String[]{String.valueOf(playlistId)});
        });
    }

    /** Adds an empty, inactive playlist and returns its id (-1 if the insert failed). */
    long createPlaylist(@Nullable String name) {
        ContentValues values = new ContentValues();
        values.put(KEY_PLAYLIST_NAME, name);
        values.put(KEY_PLAYLIST_ACTIVE, 0);
        return db.insert(TABLE_NAME_PLAYLISTS, null, values);
    }

    void renamePlaylist(long playlistId, @Nullable String name) {
        ContentValues values = new ContentValues();
        values.put(KEY_PLAYLIST_NAME, name);
        db.update(TABLE_NAME_PLAYLISTS, values, KEY_ID + "=?", new String[]{String.valueOf(playlistId)});
    }

    /**
     * Deletes the playlist and its entries (the episodes themselves stay). If it was the active
     * one, the oldest remaining playlist becomes active.
     */
    void deletePlaylist(long playlistId) {
        inTransaction("deletePlaylist", () -> {
            String[] args = {String.valueOf(playlistId)};
            db.delete(TABLE_NAME_QUEUE, KEY_PLAYLIST_ID + "=?", args);
            db.delete(TABLE_NAME_PLAYLISTS, KEY_ID + "=?", args);
        });
        getActivePlaylistId();
    }

    /** The ids of the episodes that are in at least one playlist. */
    Cursor getItemIdsInAnyPlaylistCursor() {
        return db.rawQuery("SELECT DISTINCT " + KEY_FEEDITEM + " FROM " + TABLE_NAME_QUEUE, null);
    }

    /** Ids of the playlists that hold the episode, oldest playlist first. */
    Cursor getPlaylistIdsOfItemCursor(long feedItemId) {
        return db.rawQuery("SELECT DISTINCT " + KEY_PLAYLIST_ID + " FROM " + TABLE_NAME_QUEUE
                + " WHERE " + KEY_FEEDITEM + "=? ORDER BY " + KEY_PLAYLIST_ID,
                new String[]{String.valueOf(feedItemId)});
    }
}
