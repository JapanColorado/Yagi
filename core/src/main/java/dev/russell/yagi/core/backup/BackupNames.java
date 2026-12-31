package dev.russell.yagi.core.backup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The names of the files the automatic backup writes, and which of them are due for deletion.
 * Only a name that matches exactly is ever treated as one of its files: the folder is the user's
 * and may hold anything, manual exports ({@code yagiBackup-*.db}) included.
 */
final class BackupNames {
    private static final String PREFIX = "yagi-auto-backup-";
    private static final String SUFFIX = ".db";
    /** Ends the name of a file that is still being written, or whose writing was cut off. */
    private static final String UNFINISHED_SUFFIX = ".part";

    private static final Pattern FINISHED = Pattern.compile("yagi-auto-backup-[0-9]{8}-[0-9]{6}\\.db");
    private static final Pattern UNFINISHED = Pattern.compile("yagi-auto-backup-[0-9]{8}-[0-9]{6}\\.db\\.part");

    private BackupNames() {
    }

    /** The name of a backup made at {@code time}; names sort by time. */
    @NonNull
    static String finished(@NonNull Date time) {
        return PREFIX + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(time) + SUFFIX;
    }

    /** What the backup {@code finishedName} is called until it is complete. */
    @NonNull
    static String unfinished(@NonNull String finishedName) {
        return finishedName + UNFINISHED_SUFFIX;
    }

    static boolean isFinished(@Nullable String name) {
        return name != null && FINISHED.matcher(name).matches();
    }

    static boolean isUnfinished(@Nullable String name) {
        return name != null && UNFINISHED.matcher(name).matches();
    }

    /**
     * The backups to delete so that {@code keep} remain: the oldest by name, never
     * {@code newest}, the one just made (it can sort first after the clock was set back).
     */
    @NonNull
    static List<String> expired(@NonNull Collection<String> names, @NonNull String newest, int keep) {
        List<String> others = new ArrayList<>();
        for (String name : names) {
            if (isFinished(name) && !name.equals(newest)) {
                others.add(name);
            }
        }
        Collections.sort(others);
        return others.subList(0, Math.max(0, others.size() - (keep - 1)));
    }
}
