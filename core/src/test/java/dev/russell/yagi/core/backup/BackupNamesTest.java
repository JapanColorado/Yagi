package dev.russell.yagi.core.backup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.List;

public class BackupNamesTest {
    private static final String NEWEST = "yagi-auto-backup-20270104-040000.db";

    @Test
    public void namesCarryTheTime() {
        String name = BackupNames.finished(new GregorianCalendar(2027, 0, 4, 4, 5, 6).getTime());
        assertEquals("yagi-auto-backup-20270104-040506.db", name);
        assertTrue(BackupNames.isFinished(name));
        assertFalse(BackupNames.isUnfinished(name));
    }

    @Test
    public void anUnfinishedFileDoesNotLookLikeABackup() {
        String name = BackupNames.unfinished(NEWEST);
        assertFalse(BackupNames.isFinished(name));
        assertFalse(name.endsWith(".db"));
        assertTrue(BackupNames.isUnfinished(name));
    }

    @Test
    public void onlyExactNamesAreRecognised() {
        for (String other : Arrays.asList("yagiBackup-2027-01-04.db", "yagi.db", "",
                "yagi-auto-backup-20270104-040000 (1).db", "my yagi-auto-backup-20270104-040000.db",
                "yagi-auto-backup-20270104.db", "yagi-auto-backup-20270104-040000.db.bak",
                "yagi-auto-backup-20270104-040000.sync-conflict-20270105-010101-ABCDEFG.db",
                "yagi-auto-backup-20270104-040000.db\n")) {
            assertFalse(other, BackupNames.isFinished(other));
            assertFalse(other, BackupNames.isUnfinished(other));
        }
        assertFalse(BackupNames.isFinished(null));
        assertFalse(BackupNames.isUnfinished(null));
    }

    @Test
    public void theOldestExpire() {
        List<String> names = Arrays.asList(NEWEST, "yagi-auto-backup-20270102-040000.db", "holiday.jpg",
                "yagi-auto-backup-20270101-040000.db", "yagiBackup-2020-01-01.db",
                "yagi-auto-backup-20270103-040000.db", BackupNames.unfinished(NEWEST));
        assertEquals(Arrays.asList("yagi-auto-backup-20270101-040000.db", "yagi-auto-backup-20270102-040000.db"),
                BackupNames.expired(names, NEWEST, 2));
        assertEquals(Collections.emptyList(), BackupNames.expired(names, NEWEST, 4));
        assertEquals(Collections.emptyList(), BackupNames.expired(names, NEWEST, 7));
    }

    @Test
    public void theOneJustMadeStaysEvenIfTheClockWasSetBack() {
        List<String> names = Arrays.asList("yagi-auto-backup-20300101-040000.db", NEWEST,
                "yagi-auto-backup-20300102-040000.db");
        assertEquals(Collections.singletonList("yagi-auto-backup-20300101-040000.db"),
                BackupNames.expired(names, NEWEST, 2));
    }
}
