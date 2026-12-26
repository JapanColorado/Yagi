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

import dev.russell.yagi.model.feed.Playlist;

/**
 * Owns the {@code playlists} table: listing the playlists with their sizes, creating, renaming and
 * deleting one (with its entries in the {@code playlist} table), and which one is current. The queue
 * is the playlist with {@link DbSchema#DEFAULT_PLAYLIST_ID}; {@link #getQueueId()} puts it back when
 * the table lost it (emptied by a reset, or a user who deleted that playlist before it was the
 * queue). The {@code active} flag marks the current playlist, the one that goes on whenever the
 * queue is empty; when the flag is on the queue there is none.
 */
class PlaylistDao extends Dao {

    PlaylistDao(SQLiteDatabase db) {
        super(db);
    }

    /**
     * The queue and every playlist in the order they were made: columns id, name, active (0/1)
     * and the number of episodes in it.
     */
    Cursor getPlaylistsCursor() {
        getQueueId(); // makes sure the queue is there
        return db.rawQuery("SELECT p." + KEY_ID + ", p." + KEY_PLAYLIST_NAME + ", p." + KEY_PLAYLIST_ACTIVE
                + ", (SELECT COUNT(*) FROM " + TABLE_NAME_QUEUE + " q WHERE q." + KEY_PLAYLIST_ID
                + " = p." + KEY_ID + ")"
                + " FROM " + TABLE_NAME_PLAYLISTS + " p ORDER BY p." + KEY_ID, null);
    }

    /** The id of the queue, which is made if it is missing. */
    long getQueueId() {
        if (!exists(DEFAULT_PLAYLIST_ID)) {
            db.execSQL(INSERT_DEFAULT_PLAYLIST);
        }
        return DEFAULT_PLAYLIST_ID;
    }

    /** The id of the current playlist, or {@link Playlist#NO_PLAYLIST} when there is none. */
    long getCurrentPlaylistId() {
        try (Cursor c = db.query(TABLE_NAME_PLAYLISTS, new String[]{KEY_ID},
                KEY_PLAYLIST_ACTIVE + "=1 AND " + KEY_ID + "<>" + DEFAULT_PLAYLIST_ID,
                null, null, null, KEY_ID + " ASC", "1")) {
            return c.moveToFirst() ? c.getLong(0) : Playlist.NO_PLAYLIST;
        }
    }

    boolean exists(long playlistId) {
        try (Cursor c = db.query(TABLE_NAME_PLAYLISTS, new String[]{KEY_ID}, KEY_ID + "=?",
                new String[]{String.valueOf(playlistId)}, null, null, null)) {
            return c.moveToFirst();
        }
    }

    /**
     * Makes {@code requestedId} the current playlist, in place of any other. The queue's id or
     * {@link Playlist#NO_PLAYLIST} leaves none.
     */
    void setCurrentPlaylist(long requestedId) {
        final long playlistId = requestedId == Playlist.NO_PLAYLIST ? getQueueId() : requestedId;
        inTransaction("setCurrentPlaylist", () -> {
            ContentValues off = new ContentValues();
            off.put(KEY_PLAYLIST_ACTIVE, 0);
            db.update(TABLE_NAME_PLAYLISTS, off, KEY_ID + "<>?", new String[]{String.valueOf(playlistId)});
            ContentValues on = new ContentValues();
            on.put(KEY_PLAYLIST_ACTIVE, 1);
            db.update(TABLE_NAME_PLAYLISTS, on, KEY_ID + "=?", new String[]{String.valueOf(playlistId)});
        });
    }

    /** Adds an empty playlist and returns its id (-1 if the insert failed). */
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
     * Deletes the playlist and its entries (the episodes themselves stay). The queue stays: there
     * is always one.
     */
    void deletePlaylist(long playlistId) {
        if (playlistId == DEFAULT_PLAYLIST_ID) {
            return;
        }
        inTransaction("deletePlaylist", () -> {
            String[] args = {String.valueOf(playlistId)};
            db.delete(TABLE_NAME_QUEUE, KEY_PLAYLIST_ID + "=?", args);
            db.delete(TABLE_NAME_PLAYLISTS, KEY_ID + "=?", args);
        });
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
