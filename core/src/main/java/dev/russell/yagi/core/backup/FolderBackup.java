package dev.russell.yagi.core.backup;

import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;
import androidx.work.Data;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import java.io.IOException;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import dev.russell.yagi.core.storage.DatabaseExporter;

/**
 * The automatic backup: once a day a full database export ({@link DatabaseExporter}, the same file
 * as "Database export" minus podcast passwords, for "Database import") goes into a folder the user
 * picked. It is off until a folder is picked. {@link FolderBackupWorker} does the work.
 */
public final class FolderBackup {
    private static final String TAG = "FolderBackup";

    private static final String WORK_PERIODIC = "dev.russell.yagi.folderbackup.periodic";
    private static final String WORK_NOW = "dev.russell.yagi.folderbackup.now";
    private static final long PERIOD_DAYS = 1;

    /** How many backups stay in the folder. */
    static final int KEEP = 7;

    private static final int READ_WRITE =
            Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

    private FolderBackup() {
    }

    /** Writes the export into a file that {@link BackupFolder#create} made. */
    interface Export {
        void writeTo(@NonNull Uri file) throws IOException;
    }

    /**
     * Turns the automatic backup on, or moves it to another folder, and backs up at once.
     *
     * @param folder what the system folder picker returned.
     * @throws SecurityException if the folder's provider grants no lasting access.
     */
    public static void setFolder(@NonNull Context context, @NonNull Uri folder) {
        FolderBackupSettings settings = FolderBackupSettings.of(context);
        Uri previous = settings.getFolder();
        context.getContentResolver().takePersistableUriPermission(folder, READ_WRITE);
        DocumentFile document = DocumentFile.fromTreeUri(context, folder);
        String name = document == null ? null : document.getName();
        settings.setFolder(folder, name == null ? folder.getLastPathSegment() : name);
        if (previous != null && !previous.equals(folder)) {
            releaseAccess(context, previous);
        }
        schedule(context);
        backUpNow(context);
    }

    /** Stops the backups. Those already made stay where they are. */
    public static void turnOff(@NonNull Context context) {
        FolderBackupSettings settings = FolderBackupSettings.of(context);
        Uri previous = settings.getFolder();
        settings.setFolder(null, null);
        schedule(context);
        WorkManager.getInstance(context.getApplicationContext()).cancelUniqueWork(WORK_NOW);
        FolderBackupWorker.cancelNotification(context);
        if (previous != null) {
            releaseAccess(context, previous);
        }
    }

    /** Schedules the daily backup when a folder is set, cancels it otherwise. */
    public static void schedule(@NonNull Context context) {
        WorkManager workManager = WorkManager.getInstance(context.getApplicationContext());
        if (FolderBackupSettings.of(context).getFolder() == null) {
            workManager.cancelUniqueWork(WORK_PERIODIC);
            return;
        }
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(FolderBackupWorker.class,
                PERIOD_DAYS, TimeUnit.DAYS)
                // setFolder makes the first backup itself
                .setInitialDelay(PERIOD_DAYS, TimeUnit.DAYS)
                .build();
        workManager.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request);
    }

    public static void backUpNow(@NonNull Context context) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(FolderBackupWorker.class)
                .setInputData(new Data.Builder().putBoolean(FolderBackupWorker.KEY_BY_USER, true).build())
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.REPLACE, request);
    }

    /** Whether Android still lets the app write to the folder. */
    static boolean hasAccess(@NonNull Context context, @NonNull Uri folder) {
        for (UriPermission permission : context.getContentResolver().getPersistedUriPermissions()) {
            if (permission.getUri().equals(folder) && permission.isReadPermission()
                    && permission.isWritePermission()) {
                return true;
            }
        }
        return false;
    }

    /** Read access is kept, as a local podcast may have been added from the same folder. */
    private static void releaseAccess(Context context, Uri folder) {
        try {
            context.getContentResolver().releasePersistableUriPermission(folder,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (SecurityException e) {
            Log.w(TAG, "The access to the previous backup folder was already gone", e);
        }
    }

    static void run(@NonNull Context context, @NonNull Uri folder) throws IOException {
        run(new TreeBackupFolder(context, folder),
                file -> DatabaseExporter.exportToDocument(file, context, false), new Date());
    }

    /**
     * Makes one backup and then deletes the ones beyond {@link #KEEP}. The file has a temporary
     * name until it is complete, and nothing is deleted before the new backup is in the folder
     * under its final name. Synchronized: "Back up now" can meet the daily backup.
     */
    static synchronized void run(@NonNull BackupFolder folder, @NonNull Export export, @NonNull Date now)
            throws IOException {
        String name = BackupNames.finished(now);
        Uri file = folder.create(BackupNames.unfinished(name));
        try {
            export.writeTo(file);
            folder.rename(file, name);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(folder, file);
            throw e;
        }
        Map<String, Uri> files = folder.list();
        if (!files.containsKey(name)) {
            throw new IOException("The finished backup is not in the folder");
        }
        for (String expired : BackupNames.expired(files.keySet(), name, KEEP)) {
            deleteQuietly(folder, files.get(expired));
        }
        for (Map.Entry<String, Uri> entry : files.entrySet()) {
            // Left behind when the app was stopped during a backup
            if (BackupNames.isUnfinished(entry.getKey())) {
                deleteQuietly(folder, entry.getValue());
            }
        }
    }

    /** A file that cannot be deleted is no reason to call the backup failed; the next one retries. */
    private static void deleteQuietly(BackupFolder folder, @Nullable Uri file) {
        if (file == null) {
            return;
        }
        try {
            folder.delete(file);
        } catch (IOException e) {
            Log.w(TAG, "Could not delete an old or unfinished backup", e);
        }
    }
}
