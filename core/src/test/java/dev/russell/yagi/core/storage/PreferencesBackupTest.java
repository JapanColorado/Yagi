package dev.russell.yagi.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.HashSet;

import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.pref.UsageStatistics;
import dev.russell.yagi.core.sync.SynchronizationCredentials;
import dev.russell.yagi.core.sync.SynchronizationSettings;
import dev.russell.yagi.storage.db.Db;

/**
 * Settings travelling inside a database export: written into the exported copy only, pulled out
 * and dropped on import, and applied by {@link PreferencesBackup#applyPendingRestore} on the next
 * start, with sync logins and the proxy password kept from the device.
 */
@RunWith(RobolectricTestRunner.class)
public class PreferencesBackupTest {

    private static final String UI_FILE = "SwipeActionsPrefs";
    private static final String SYNC_FILE = "gpodder.net";
    private static final String CLAUDE_KEY_FILE = "anthropic";
    private static final String APP_SYNC_FILE = "appsync";

    private Application context;
    private File backup;

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        defaults().edit().clear().commit();
        prefs(CLAUDE_KEY_FILE).edit().clear().commit();
        prefs(APP_SYNC_FILE).edit().clear().commit();
        Prefs.resetForTests();
        Prefs.init(context);
        PlaybackPreferences.init(context);
        UsageStatistics.init(context);
        SynchronizationCredentials.init(context);
        SynchronizationSettings.init(context);
        Db.init(context);
        Db.getInstance().open();
        backup = new File(context.getCacheDir(), "backup.db");
    }

    @After
    public void tearDown() {
        DBWriter.tearDownTests();
        Db.tearDownTests();
        context.deleteDatabase(Db.DATABASE_NAME);
        backup.delete();
        Prefs.resetForTests();
    }

    @Test
    public void exportImportRestoresSettingsOnNextStart() throws Exception {
        defaults().edit()
                .putString("pref_string", "exported")
                .putInt("pref_int", 7)
                .putLong("pref_long", 1L << 40)
                .putFloat("pref_float", 1.25f)
                .putBoolean("pref_boolean", true)
                .putStringSet("pref_set", new HashSet<>(Arrays.asList("a", "b")))
                .putString(Prefs.PREF_PROXY_PASSWORD, "exported secret")
                .commit();
        prefs(UI_FILE).edit().putString("swipe", "exported").commit();
        prefs(SYNC_FILE).edit().putString("username", "exported user").commit();
        Prefs.setClaudeApiKey("exported key");
        prefs(APP_SYNC_FILE).edit().putString("token", "exported sync token").commit();

        try (FileOutputStream out = new FileOutputStream(backup)) {
            DatabaseExporter.exportToStream(out, context);
        }
        assertFalse("the live database never gets the table", hasTable(Db.getInstance().getDb()));
        assertExportedRowsExcludeSecrets();

        defaults().edit()
                .putString("pref_string", "changed")
                .putInt("pref_int", 8)
                .putString("pref_added_later", "gone after restore")
                .putString(Prefs.PREF_PROXY_PASSWORD, "device secret")
                .commit();
        prefs(UI_FILE).edit().putString("swipe", "changed").commit();
        prefs(SYNC_FILE).edit().putString("username", "device user").commit();
        Prefs.setClaudeApiKey("device key");

        DatabaseExporter.importBackup(Uri.fromFile(backup), context);
        assertEquals("nothing changes before the restart", "changed",
                defaults().getString("pref_string", null));

        PreferencesBackup.applyPendingRestore(context);

        assertEquals("exported", defaults().getString("pref_string", null));
        assertEquals(7, defaults().getInt("pref_int", 0));
        assertEquals(1L << 40, defaults().getLong("pref_long", 0));
        assertEquals(1.25f, defaults().getFloat("pref_float", 0), 0f);
        assertTrue(defaults().getBoolean("pref_boolean", false));
        assertEquals(new HashSet<>(Arrays.asList("a", "b")), defaults().getStringSet("pref_set", null));
        assertFalse(defaults().contains("pref_added_later"));
        assertEquals("device secret", defaults().getString(Prefs.PREF_PROXY_PASSWORD, null));
        assertEquals("exported", prefs(UI_FILE).getString("swipe", null));
        assertEquals("device user", prefs(SYNC_FILE).getString("username", null));
        assertEquals("device key", Prefs.getClaudeApiKey());

        SQLiteDatabase imported = SQLiteDatabase.openDatabase(
                context.getDatabasePath(Db.DATABASE_NAME).getPath(), null, SQLiteDatabase.OPEN_READONLY);
        try {
            assertFalse("the import drops the table", hasTable(imported));
        } finally {
            imported.close();
        }

        defaults().edit().putString("pref_string", "after restart").commit();
        PreferencesBackup.applyPendingRestore(context);
        assertEquals("a restore is applied only once", "after restart",
                defaults().getString("pref_string", null));
    }

    @Test
    public void importedDatabaseReplacesTheCurrentOneOnlyAtTheNextStart() throws Exception {
        Db.getInstance().getDb().execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (title) VALUES ('exported')");
        try (FileOutputStream out = new FileOutputStream(backup)) {
            DatabaseExporter.exportToStream(out, context);
        }
        Db.getInstance().getDb().execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (title) VALUES ('later')");

        DatabaseExporter.importBackup(Uri.fromFile(backup), context);
        assertEquals("the open database is left alone", 2, feedCount());
        // the app keeps writing until the restart; that must not reach the imported file
        Db.getInstance().getDb().execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS + " (title) VALUES ('last')");

        Db.tearDownTests();
        DatabaseExporter.applyPendingImport(context);
        Db.init(context);
        Db.getInstance().open();
        assertEquals(1, feedCount());

        Db.tearDownTests();
        DatabaseExporter.applyPendingImport(context);
        Db.init(context);
        Db.getInstance().open();
        assertEquals("applied once", 1, feedCount());
    }

    @Test
    public void importForgetsTranscriptsAndAnalysisOfTheReplacedDatabase() throws Exception {
        defaults().edit()
                .putStringSet(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA, new HashSet<>(Arrays.asList("1")))
                .putStringSet(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED, new HashSet<>(Arrays.asList("1:offline")))
                .commit();
        try (FileOutputStream out = new FileOutputStream(backup)) {
            DatabaseExporter.exportToStream(out, context);
        }
        defaults().edit()
                .putStringSet(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA, new HashSet<>(Arrays.asList("1", "2")))
                .commit();
        File transcripts = new File(context.getNoBackupFilesDir(), "transcripts");
        assertTrue(transcripts.mkdirs() || transcripts.isDirectory());
        File transcript = new File(transcripts, "2.vtt");
        assertTrue(transcript.createNewFile());

        DatabaseExporter.importBackup(Uri.fromFile(backup), context);
        Db.tearDownTests();
        DatabaseExporter.applyPendingImport(context);
        assertFalse("transcripts are named by the replaced database's ids", transcript.exists());
        assertFalse(defaults().contains(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA));
        assertFalse(defaults().contains(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED));

        // the export carried its own bookkeeping, which matches the imported database
        PreferencesBackup.applyPendingRestore(context);
        assertEquals(new HashSet<>(Arrays.asList("1")),
                defaults().getStringSet(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA, null));
        assertEquals(new HashSet<>(Arrays.asList("1:offline")),
                defaults().getStringSet(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED, null));
        Db.init(context);
        Db.getInstance().open();
    }

    private static int feedCount() {
        try (Cursor cursor = Db.getInstance().getDb().rawQuery(
                "SELECT COUNT(*) FROM " + Db.TABLE_NAME_FEEDS, null)) {
            cursor.moveToFirst();
            return cursor.getInt(0);
        }
    }

    @Test
    public void backupWithoutSettingsLeavesSettingsAlone() throws Exception {
        try (FileOutputStream out = new FileOutputStream(backup)) {
            DatabaseExporter.exportToStream(out, context);
        }
        SQLiteDatabase db = SQLiteDatabase.openDatabase(backup.getPath(), null, SQLiteDatabase.OPEN_READWRITE);
        try {
            db.execSQL("DROP TABLE " + PreferencesBackup.TABLE);
            assertNull(PreferencesBackup.takeFrom(db));
        } finally {
            db.close();
        }
        defaults().edit().putString("pref_string", "kept").commit();

        DatabaseExporter.importBackup(Uri.fromFile(backup), context);
        PreferencesBackup.applyPendingRestore(context);

        assertEquals("kept", defaults().getString("pref_string", null));
    }

    private void assertExportedRowsExcludeSecrets() {
        SQLiteDatabase db = SQLiteDatabase.openDatabase(backup.getPath(), null, SQLiteDatabase.OPEN_READONLY);
        try {
            assertEquals(1, countRows(db, "file = ? AND key = ?", PreferencesBackup.DEFAULT_FILE, "pref_string"));
            assertEquals(1, countRows(db, "file = ?", UI_FILE));
            assertEquals(0, countRows(db, "file = ?", SYNC_FILE));
            assertEquals(0, countRows(db, "file = ?", CLAUDE_KEY_FILE));
            assertEquals(0, countRows(db, "file = ?", APP_SYNC_FILE));
            assertEquals(0, countRows(db, "key = ?", Prefs.PREF_PROXY_PASSWORD));
        } finally {
            db.close();
        }
    }

    private static int countRows(SQLiteDatabase db, String where, String... args) {
        try (Cursor cursor = db.rawQuery("SELECT COUNT(*) FROM " + PreferencesBackup.TABLE
                + " WHERE " + where, args)) {
            cursor.moveToFirst();
            return cursor.getInt(0);
        }
    }

    private static boolean hasTable(SQLiteDatabase db) {
        try (Cursor cursor = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                new String[]{PreferencesBackup.TABLE})) {
            return cursor.moveToFirst();
        }
    }

    private SharedPreferences defaults() {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    private SharedPreferences prefs(String name) {
        return context.getSharedPreferences(name, Context.MODE_PRIVATE);
    }
}
