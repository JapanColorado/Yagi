package dev.russell.yagi.storage.db;

import static dev.russell.yagi.storage.db.DbSchema.KEY_FEED;
import static dev.russell.yagi.storage.db.DbSchema.KEY_FEEDITEM;
import static dev.russell.yagi.storage.db.DbSchema.KEY_ID;
import static dev.russell.yagi.storage.db.DbSchema.KEY_PLAYLIST_ID;
import static dev.russell.yagi.storage.db.DbSchema.SELECT_FEED_ITEMS_AND_MEDIA;
import static dev.russell.yagi.storage.db.DbSchema.SELECT_KEY_ITEM_ID;
import static dev.russell.yagi.storage.db.DbSchema.TABLE_NAME_QUEUE;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.List;

import dev.russell.yagi.model.feed.FeedItem;

/**
 * Owns every statement against the {@code playlist} table, always for one playlist: replacing a
 * playlist's entries in one transaction (the row id orders them, so a playlist is rewritten rather
 * than patched), clearing it, and the cursors that read it back — the entries joined with episodes
 * and media, the bare item ids in order, the item that follows a given one, and the size.
 */
class QueueDao extends Dao {

    QueueDao(SQLiteDatabase db) {
        super(db);
    }

    private static String inPlaylist(long playlistId) {
        return TABLE_NAME_QUEUE + "." + KEY_PLAYLIST_ID + " = " + playlistId;
    }

    void setQueue(long playlistId, List<FeedItem> queue) {
        ContentValues values = new ContentValues();
        inTransaction("setQueue", () -> {
            db.delete(TABLE_NAME_QUEUE, KEY_PLAYLIST_ID + "=?", new String[]{String.valueOf(playlistId)});
            for (int i = 0; i < queue.size(); i++) {
                FeedItem item = queue.get(i);
                // no explicit id: each new row is numbered after every row in the table, so the
                // order of the inserts is the order of the playlist
                values.put(KEY_FEEDITEM, item.getId());
                values.put(KEY_FEED, item.getFeed().getId());
                values.put(KEY_PLAYLIST_ID, playlistId);
                db.insert(TABLE_NAME_QUEUE, null, values);
            }
        });
    }

    void clearQueue(long playlistId) {
        db.delete(TABLE_NAME_QUEUE, KEY_PLAYLIST_ID + "=?", new String[]{String.valueOf(playlistId)});
    }

    /**
     * Returns a cursor which contains all feed items in the playlist. The returned
     * cursor uses the FEEDITEM_SEL_FI_SMALL selection.
     */
    final Cursor getQueueCursor(long playlistId) {
        final String query = SELECT_FEED_ITEMS_AND_MEDIA
                + " INNER JOIN " + TABLE_NAME_QUEUE
                + " ON " + SELECT_KEY_ITEM_ID + " = " + TABLE_NAME_QUEUE + "." + KEY_FEEDITEM
                + " WHERE " + inPlaylist(playlistId)
                + " ORDER BY " + TABLE_NAME_QUEUE + "." + KEY_ID;
        return db.rawQuery(query, null);
    }

    Cursor getQueueIDCursor(long playlistId) {
        return db.query(TABLE_NAME_QUEUE, new String[]{KEY_FEEDITEM}, KEY_PLAYLIST_ID + "=?",
                new String[]{String.valueOf(playlistId)}, null, null, KEY_ID + " ASC", null);
    }

    Cursor getNextInQueue(long playlistId, final FeedItem item) {
        final String query = SELECT_FEED_ITEMS_AND_MEDIA
                + "INNER JOIN " + TABLE_NAME_QUEUE
                + " ON " + SELECT_KEY_ITEM_ID + " = " + TABLE_NAME_QUEUE + "." + KEY_FEEDITEM
                + " WHERE " + inPlaylist(playlistId)
                + " AND " + TABLE_NAME_QUEUE + "." + KEY_ID + " > (SELECT " + TABLE_NAME_QUEUE + "." + KEY_ID
                + " FROM " + TABLE_NAME_QUEUE + " WHERE " + TABLE_NAME_QUEUE + "." + KEY_FEEDITEM + " = "
                + item.getId() + " AND " + inPlaylist(playlistId)
                + " LIMIT 1)"
                + " ORDER BY " + TABLE_NAME_QUEUE + "." + KEY_ID
                + " LIMIT 1";
        return db.rawQuery(query, null);
    }

    int getQueueSize(long playlistId) {
        final String query = String.format("SELECT COUNT(%s) FROM %s WHERE %s", KEY_ID, TABLE_NAME_QUEUE,
                inPlaylist(playlistId));
        Cursor c = db.rawQuery(query, null);
        int result = 0;
        if (c.moveToFirst()) {
            result = c.getInt(0);
        }
        c.close();
        return result;
    }
}
