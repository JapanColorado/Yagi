package dev.russell.yagi.storage.db;

import static dev.russell.yagi.storage.db.DbSchema.KEY_FEEDITEM;
import static dev.russell.yagi.storage.db.DbSchema.KEY_ID;
import static dev.russell.yagi.storage.db.DbSchema.KEY_LISTEN_COMPLETED;
import static dev.russell.yagi.storage.db.DbSchema.KEY_LISTEN_ENDED_AT;
import static dev.russell.yagi.storage.db.DbSchema.KEY_LISTEN_FROM_MS;
import static dev.russell.yagi.storage.db.DbSchema.KEY_LISTEN_PLAYED_MS;
import static dev.russell.yagi.storage.db.DbSchema.KEY_LISTEN_STARTED_AT;
import static dev.russell.yagi.storage.db.DbSchema.KEY_LISTEN_TO_MS;
import static dev.russell.yagi.storage.db.DbSchema.TABLE_NAME_LISTENS;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

import dev.russell.yagi.model.feed.Listen;

/**
 * Owns the {@code listens} table: one row per listening session. {@link #recordListen} either
 * extends the episode's last session with a fragment that continues it or starts a new one (see
 * {@link Listen}); {@link #getAllListensCursor} leaves out short unfinished sessions.
 */
class ListenDao extends Dao {

    /** The sessions that count as a listen ({@link Listen#isWorthKeeping}). */
    static final String COUNTS_AS_LISTEN = KEY_LISTEN_COMPLETED + "=1 OR " + KEY_LISTEN_PLAYED_MS + ">="
            + Listen.MIN_PLAYED_MS;

    ListenDao(SQLiteDatabase db) {
        super(db);
    }

    /** Every session that counts as a listen ({@link Listen#isWorthKeeping}), oldest first. */
    final Cursor getAllListensCursor() {
        return db.query(TABLE_NAME_LISTENS, null, COUNTS_AS_LISTEN, null, null, null,
                KEY_LISTEN_STARTED_AT + " ASC, " + KEY_ID + " ASC");
    }

    @Nullable
    private Listen lastListenOf(long feedItemId) {
        try (Cursor cursor = db.query(TABLE_NAME_LISTENS, null, KEY_FEEDITEM + "=?",
                new String[]{String.valueOf(feedItemId)}, null, null,
                KEY_LISTEN_ENDED_AT + " DESC, " + KEY_ID + " DESC", "1")) {
            return cursor.moveToFirst() ? fromCursor(cursor) : null;
        }
    }

    /**
     * Records a fragment of playback that just ended: it extends the episode's last session when
     * it continues it, and starts a new session otherwise. Returns the id of the row it went into.
     */
    long recordListen(long feedItemId, long startedAt, long endedAt, long fromMs, long toMs,
                      long playedMs, boolean completed) {
        long[] result = {0};
        inTransaction("recordListen", () -> {
            Listen last = lastListenOf(feedItemId);
            if (last != null && last.continuedBy(feedItemId, startedAt)) {
                last.extend(endedAt, toMs, playedMs, completed);
                ContentValues values = new ContentValues();
                values.put(KEY_LISTEN_ENDED_AT, last.getEndedAt());
                values.put(KEY_LISTEN_TO_MS, last.getToMs());
                values.put(KEY_LISTEN_PLAYED_MS, last.getPlayedMs());
                values.put(KEY_LISTEN_COMPLETED, last.isCompleted() ? 1 : 0);
                db.update(TABLE_NAME_LISTENS, values, KEY_ID + "=?", new String[]{String.valueOf(last.getId())});
                result[0] = last.getId();
            } else {
                ContentValues values = new ContentValues();
                values.put(KEY_FEEDITEM, feedItemId);
                values.put(KEY_LISTEN_STARTED_AT, startedAt);
                values.put(KEY_LISTEN_ENDED_AT, endedAt);
                values.put(KEY_LISTEN_FROM_MS, fromMs);
                values.put(KEY_LISTEN_TO_MS, toMs);
                values.put(KEY_LISTEN_PLAYED_MS, Math.max(0, playedMs));
                values.put(KEY_LISTEN_COMPLETED, completed ? 1 : 0);
                result[0] = db.insert(TABLE_NAME_LISTENS, null, values);
            }
        });
        return result[0];
    }

    /** Removes the sessions of every listed episode (the episode delete cascade). */
    void deleteListensOfItems(final long[] itemIds) {
        if (itemIds == null || itemIds.length == 0) {
            return;
        }
        StringBuilder ids = new StringBuilder();
        for (long itemId : itemIds) {
            if (ids.length() != 0) {
                ids.append(",");
            }
            ids.append(itemId);
        }
        db.execSQL(String.format(Locale.US, "DELETE FROM %s WHERE %s IN (%s)",
                TABLE_NAME_LISTENS, KEY_FEEDITEM, ids));
    }

    @NonNull
    static Listen fromCursor(@NonNull Cursor cursor) {
        return new Listen(
                cursor.getLong(cursor.getColumnIndexOrThrow(KEY_ID)),
                cursor.getLong(cursor.getColumnIndexOrThrow(KEY_FEEDITEM)),
                cursor.getLong(cursor.getColumnIndexOrThrow(KEY_LISTEN_STARTED_AT)),
                cursor.getLong(cursor.getColumnIndexOrThrow(KEY_LISTEN_ENDED_AT)),
                cursor.getLong(cursor.getColumnIndexOrThrow(KEY_LISTEN_FROM_MS)),
                cursor.getLong(cursor.getColumnIndexOrThrow(KEY_LISTEN_TO_MS)),
                cursor.getLong(cursor.getColumnIndexOrThrow(KEY_LISTEN_PLAYED_MS)),
                cursor.getInt(cursor.getColumnIndexOrThrow(KEY_LISTEN_COMPLETED)) == 1);
    }
}
