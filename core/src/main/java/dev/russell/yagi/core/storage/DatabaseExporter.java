package dev.russell.yagi.core.storage;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.text.format.Formatter;
import android.util.Log;
import androidx.preference.PreferenceManager;

import dev.russell.yagi.core.R;
import dev.russell.yagi.core.adskip.GeneratedTranscripts;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.storage.db.Db;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.util.List;

public class DatabaseExporter {
    private static final String TAG = "DatabaseExporter";
    private static final String TEMP_DB_NAME = Db.DATABASE_NAME + "_tmp";
    /** An imported database waiting for the next start, see {@link #applyPendingImport}. */
    private static final String PENDING_IMPORT_DB_NAME = Db.DATABASE_NAME + "_import";
    private static final String EXPORT_DB_NAME = Db.DATABASE_NAME + "_export";

    public static void exportToDocument(Uri uri, Context context) throws IOException {
        exportToDocument(uri, context, true);
    }

    /**
     * As above; without {@code withPasswords} the passwords of password-protected podcasts are
     * left out of the copy, for exports that are written unattended (see {@code FolderBackup}).
     */
    public static void exportToDocument(Uri uri, Context context, boolean withPasswords) throws IOException {
        ParcelFileDescriptor pfd = null;
        FileOutputStream fileOutputStream = null;
        try {
            pfd = context.getContentResolver().openFileDescriptor(uri, "wt");
            fileOutputStream = new FileOutputStream(pfd.getFileDescriptor());
            exportToStream(fileOutputStream, context, withPasswords);
        } catch (IOException e) {
            Log.e(TAG, Log.getStackTraceString(e));
            throw e;
        } finally {
            IOUtils.closeQuietly(fileOutputStream);

            if (pfd != null) {
                try {
                    pfd.close();
                } catch (IOException e) {
                    Log.d(TAG, "Unable to close ParcelFileDescriptor");
                }
            }
        }
    }

    /**
     * Writes a copy of the database with the user's settings added to it (see
     * {@link PreferencesBackup}). The settings go into a temporary copy, never the live database.
     */
    public static void exportToStream(FileOutputStream outFileStream, Context context) throws IOException {
        exportToStream(outFileStream, context, true);
    }

    /** Synchronized because every export goes through the same temporary copy. */
    private static synchronized void exportToStream(FileOutputStream outFileStream, Context context,
                                                    boolean withPasswords) throws IOException {
        File exportDB = new File(context.getCacheDir(), EXPORT_DB_NAME);
        FileChannel src = null;
        FileChannel dst = null;
        try {
            File currentDB = context.getDatabasePath(Db.DATABASE_NAME);
            if (!currentDB.exists()) {
                throw new IOException("Can not access current database");
            }
            SQLiteDatabase.deleteDatabase(exportDB);
            copyWhileNothingIsWritten(currentDB, exportDB);
            SQLiteDatabase db = SQLiteDatabase.openDatabase(exportDB.getAbsolutePath(),
                    null, SQLiteDatabase.OPEN_READWRITE);
            try {
                // Keep the copy in rollback-journal mode like the live database, so that
                // everything is in the one file that gets exported.
                db.disableWriteAheadLogging();
                PreferencesBackup.writeTo(db, context);
                if (!withPasswords) {
                    removePasswords(db);
                }
            } finally {
                db.close();
            }

            src = new FileInputStream(exportDB).getChannel();
            dst = outFileStream.getChannel();
            long srcSize = src.size();
            dst.transferFrom(src, 0, srcSize);

            long newDstSize = dst.size();
            if (newDstSize != srcSize) {
                throw new IOException(String.format(
                        "Unable to write entire database. Expected to write %s, but wrote %s.",
                        Formatter.formatShortFileSize(context, srcSize),
                        Formatter.formatShortFileSize(context, newDstSize)));
            }
        } catch (IOException | SQLiteException e) {
            Log.e(TAG, Log.getStackTraceString(e));
            throw e;
        } finally {
            IOUtils.closeQuietly(src);
            IOUtils.closeQuietly(dst);
            SQLiteDatabase.deleteDatabase(exportDB);
        }
    }

    private static void removePasswords(SQLiteDatabase exportCopy) {
        ContentValues noPassword = new ContentValues();
        noPassword.putNull(Db.KEY_PASSWORD);
        int removed = exportCopy.update(Db.TABLE_NAME_FEEDS, noPassword, Db.KEY_PASSWORD + " <> ''", null);
        if (removed > 0) {
            // An update leaves the old text in the file's unused space
            exportCopy.execSQL("VACUUM");
        }
    }

    /**
     * Copies the live database file while holding a write transaction on the app's own
     * connection, so that no other thread commits half-way through the copy (a playback position
     * being saved, a download finishing) and leaves the export torn.
     */
    private static void copyWhileNothingIsWritten(File currentDB, File exportDB) throws IOException {
        SQLiteDatabase live = Db.getInstance().getDb();
        boolean locked = false;
        if (live != null && live.isOpen() && !live.isReadOnly()) {
            live.beginTransactionNonExclusive();
            locked = true;
        }
        try {
            FileUtils.copyFile(currentDB, exportDB);
        } finally {
            if (locked) {
                live.endTransaction();
            }
        }
    }

    public static void importBackup(Uri inputUri, Context context) throws IOException {
        InputStream inputStream = null;
        try {
            File tempDB = context.getDatabasePath(TEMP_DB_NAME);
            inputStream = context.getContentResolver().openInputStream(inputUri);
            FileUtils.copyInputStreamToFile(inputStream, tempDB);

            List<PreferencesBackup.Row> settings;
            SQLiteDatabase db = SQLiteDatabase.openDatabase(tempDB.getAbsolutePath(),
                    null, SQLiteDatabase.OPEN_READWRITE);
            try {
                if (db.getVersion() > Db.VERSION) {
                    throw new IOException(context.getString(R.string.import_no_downgrade));
                }
                db.disableWriteAheadLogging();
                settings = PreferencesBackup.takeFrom(db);
            } finally {
                db.close();
            }
            deleteJournalFiles(tempDB);

            // Not swapped in here: the app still has the current database open, and replacing
            // the file under that connection lets its next write (or its journal) damage the
            // imported one. applyPendingImport() swaps it in when the app starts again, before
            // anything opens the database.
            File pendingDB = context.getDatabasePath(PENDING_IMPORT_DB_NAME);
            FileUtils.deleteQuietly(pendingDB);
            FileUtils.moveFile(tempDB, pendingDB);
            // Applied on the next start, which the import's success dialog forces
            if (settings != null) {
                PreferencesBackup.savePendingRestore(context, settings);
            }
        } catch (IOException | SQLiteException e) {
            Log.e(TAG, Log.getStackTraceString(e));
            throw e;
        } finally {
            IOUtils.closeQuietly(inputStream);
        }
    }

    /**
     * Puts a database imported by {@link #importBackup} in place of the current one. Must run at
     * process start, before the database is opened for the first time.
     */
    public static void applyPendingImport(Context context) {
        File pendingDB = context.getDatabasePath(PENDING_IMPORT_DB_NAME);
        if (!pendingDB.exists()) {
            return;
        }
        File currentDB = context.getDatabasePath(Db.DATABASE_NAME);
        try {
            deleteJournalFiles(currentDB);
            FileUtils.deleteQuietly(currentDB);
            FileUtils.moveFile(pendingDB, currentDB);
        } catch (IOException e) {
            // Keep the pending file: the next start tries again.
            Log.e(TAG, "Could not put the imported database in place", e);
            return;
        }
        forgetWhatBelongsToTheOldDatabase(context);
    }

    /**
     * Drops what is kept outside the database under its episode and media ids, which in the
     * imported database name other episodes: the transcripts made on the phone, and which
     * episodes were analysed for ads and how. The analysis bookkeeping is cleared here and comes
     * back with the imported settings when the export carried them ({@link PreferencesBackup}
     * restores them right after this, from the device that wrote the imported database).
     */
    private static void forgetWhatBelongsToTheOldDatabase(Context context) {
        GeneratedTranscripts.deleteAll(context);
        boolean cleared = PreferenceManager.getDefaultSharedPreferences(context).edit()
                .remove(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA)
                .remove(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED)
                .commit();
        if (!cleared) {
            Log.e(TAG, "Could not forget the ad analysis of the replaced database");
        }
    }

    /** Removes what SQLite may leave next to a database file that is about to be moved. */
    private static void deleteJournalFiles(File db) {
        for (String suffix : new String[]{"-journal", "-wal", "-shm"}) {
            FileUtils.deleteQuietly(new File(db.getPath() + suffix));
        }
    }
}
