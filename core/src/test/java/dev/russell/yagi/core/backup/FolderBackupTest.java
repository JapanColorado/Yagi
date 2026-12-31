package dev.russell.yagi.core.backup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.apache.commons.io.FileUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.storage.DatabaseExporter;
import dev.russell.yagi.storage.db.Db;

@RunWith(RobolectricTestRunner.class)
public class FolderBackupTest {
    private static final long DAY = 24 * 60 * 60 * 1000L;
    private static final long START = 1_800_000_000_000L;

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();
    private DirectoryFolder folder;

    @Before
    public void setUp() {
        folder = new DirectoryFolder(temporaryFolder.getRoot());
    }

    @After
    public void tearDown() {
        Db.tearDownTests();
        ApplicationProvider.<Application>getApplicationContext().deleteDatabase(Db.DATABASE_NAME);
        Prefs.resetForTests();
    }

    @Test
    public void keepsTheNewestAndTouchesNothingElse() throws IOException {
        Set<String> expected = new HashSet<>(Arrays.asList("yagiBackup-2020-01-01.db", "notes.txt"));
        for (String other : expected) {
            write(other);
        }
        for (int day = 0; day < 10; day++) {
            FolderBackup.run(folder, FolderBackupTest::writeContent, new Date(START + day * DAY));
            if (day >= 10 - FolderBackup.KEEP) {
                expected.add(BackupNames.finished(new Date(START + day * DAY)));
            }
        }
        assertEquals(expected, names());
    }

    @Test
    public void theFileHasATemporaryNameAndNothingIsDeletedWhileItIsWritten() throws IOException {
        Set<String> before = fill();
        Date now = new Date(START + 100 * DAY);
        FolderBackup.run(folder, file -> {
            Set<String> during = new HashSet<>(before);
            during.add(BackupNames.unfinished(BackupNames.finished(now)));
            assertEquals(during, names());
            writeContent(file);
        }, now);
        assertEquals(FolderBackup.KEEP, names().size());
        assertTrue(names().contains(BackupNames.finished(now)));
    }

    @Test
    public void aFailedExportLeavesTheOldBackupsAndNoFile() throws IOException {
        Set<String> before = fill();
        assertThrows(IOException.class, () -> FolderBackup.run(folder, file -> {
            throw new IOException("disk full");
        }, new Date(START + 100 * DAY)));
        assertEquals(before, names());
    }

    @Test
    public void aFailedRenameLeavesTheOldBackupsAndNoFile() throws IOException {
        Set<String> before = fill();
        folder.renames = false;
        assertThrows(IOException.class, () ->
                FolderBackup.run(folder, FolderBackupTest::writeContent, new Date(START + 100 * DAY)));
        assertEquals(before, names());
    }

    @Test
    public void whatAnInterruptedBackupLeftGoesWithTheNextOne() throws IOException {
        write(BackupNames.unfinished(BackupNames.finished(new Date(START))));
        write("download.part");
        Date now = new Date(START + DAY);
        FolderBackup.run(folder, FolderBackupTest::writeContent, now);
        assertEquals(new HashSet<>(Arrays.asList("download.part", BackupNames.finished(now))), names());
    }

    @Test
    public void theBackupImportsAndHoldsNoPasswords() throws Exception {
        Application context = ApplicationProvider.getApplicationContext();
        Prefs.resetForTests();
        Prefs.init(context);
        Db.init(context);
        Db.getInstance().open();
        Db.getInstance().getDb().execSQL("INSERT INTO " + Db.TABLE_NAME_FEEDS
                + " (title, username, password) VALUES ('Private show', 'listener', 'hunter2-synthetic')");
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString("pref_test", "kept").commit();
        FolderBackupSettings.of(context).setFolder(Uri.parse("content://test/tree/backup-folder"), "Backups");

        Date now = new Date(START);
        FolderBackup.run(folder, file -> DatabaseExporter.exportToDocument(file, context, false), now);

        File backup = new File(temporaryFolder.getRoot(), BackupNames.finished(now));
        String bytes = FileUtils.readFileToString(backup, StandardCharsets.ISO_8859_1);
        assertTrue(bytes.contains("pref_test"));
        assertFalse(bytes.contains("hunter2-synthetic"));
        assertFalse(bytes.contains("backup-folder"));
        assertEquals("the live database keeps it", "hunter2-synthetic", password());

        Db.getInstance().getDb().execSQL("DELETE FROM " + Db.TABLE_NAME_FEEDS);
        DatabaseExporter.importBackup(Uri.fromFile(backup), context);
        Db.tearDownTests();
        DatabaseExporter.applyPendingImport(context);
        Db.init(context);
        Db.getInstance().open();
        assertEquals("", password());
    }

    /** The only feed's password, "" when it has none. */
    private static String password() {
        SQLiteDatabase db = Db.getInstance().getDb();
        try (Cursor cursor = db.rawQuery("SELECT IFNULL(password, '') FROM " + Db.TABLE_NAME_FEEDS
                + " WHERE title = 'Private show' AND username = 'listener'", null)) {
            assertTrue(cursor.moveToFirst());
            return cursor.getString(0);
        }
    }

    /** One backup more than is kept, as after a failed deletion. */
    private Set<String> fill() throws IOException {
        for (int day = 0; day <= FolderBackup.KEEP; day++) {
            write(BackupNames.finished(new Date(START + day * DAY)));
        }
        return names();
    }

    private void write(String name) throws IOException {
        FileUtils.writeStringToFile(new File(temporaryFolder.getRoot(), name), "x", StandardCharsets.UTF_8);
    }

    private Set<String> names() {
        return folder.list().keySet();
    }

    private static void writeContent(Uri file) throws IOException {
        FileUtils.writeStringToFile(new File(file.getPath()), "x", StandardCharsets.UTF_8);
    }

    /** A plain directory in place of a picked folder. */
    private static class DirectoryFolder implements BackupFolder {
        private final File directory;
        private boolean renames = true;

        DirectoryFolder(File directory) {
            this.directory = directory;
        }

        @Override
        public Map<String, Uri> list() {
            Map<String, Uri> files = new HashMap<>();
            for (File file : directory.listFiles()) {
                files.put(file.getName(), Uri.fromFile(file));
            }
            return files;
        }

        @Override
        public Uri create(String name) throws IOException {
            File file = new File(directory, name);
            assertTrue(file.createNewFile());
            return Uri.fromFile(file);
        }

        @Override
        public void rename(Uri file, String newName) throws IOException {
            if (!renames || !new File(file.getPath()).renameTo(new File(directory, newName))) {
                throw new IOException("rename failed");
            }
        }

        @Override
        public void delete(Uri file) {
            assertTrue(new File(file.getPath()).delete());
        }
    }
}
