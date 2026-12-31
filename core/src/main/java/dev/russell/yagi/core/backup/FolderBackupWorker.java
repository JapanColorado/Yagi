package dev.russell.yagi.core.backup;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.greenrobot.eventbus.EventBus;

import java.io.IOException;

import dev.russell.yagi.core.ClientConfig;
import dev.russell.yagi.core.R;
import dev.russell.yagi.core.util.ui.NotificationUtils;
import dev.russell.yagi.event.FolderBackupEvent;

/**
 * Makes one automatic backup (see {@link FolderBackup}) and records how it went for the settings
 * screen. A daily backup that fails is tried again with WorkManager's backoff; the user is
 * notified when it failed {@link #MAX_ATTEMPTS} times in a row, or at once when the access to the
 * folder is gone, which no retry can fix. "Back up now" is tried once, as its result shows on the
 * screen it was started from.
 */
public class FolderBackupWorker extends Worker {
    private static final String TAG = "FolderBackupWorker";
    static final String KEY_BY_USER = "by_user";
    static final int MAX_ATTEMPTS = 3;

    public FolderBackupWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        ClientConfig.ensureInitialized(context);
        FolderBackupSettings settings = FolderBackupSettings.of(context);
        Uri folder = settings.getFolder();
        if (folder == null) {
            return Result.success();
        }
        EventBus.getDefault().post(new FolderBackupEvent(true));
        try {
            return backUp(context, settings, folder);
        } finally {
            EventBus.getDefault().post(new FolderBackupEvent(false));
        }
    }

    private Result backUp(Context context, FolderBackupSettings settings, Uri folder) {
        boolean byUser = getInputData().getBoolean(KEY_BY_USER, false);
        if (!FolderBackup.hasAccess(context, folder)) {
            String message = context.getString(R.string.folder_backup_no_access);
            settings.recordError(message, System.currentTimeMillis());
            if (!byUser) {
                notifyFailure(context, message);
            }
            return Result.success();
        }
        try {
            FolderBackup.run(context, folder);
            settings.recordSuccess(System.currentTimeMillis());
            cancelNotification(context);
            return Result.success();
        } catch (IOException | RuntimeException e) {
            // RuntimeException: SQLite errors, and whatever the folder's provider throws
            Log.e(TAG, "backup failed", e);
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            settings.recordError(message, System.currentTimeMillis());
            if (byUser) {
                return Result.success();
            }
            if (getRunAttemptCount() < MAX_ATTEMPTS - 1) {
                return Result.retry();
            }
            notifyFailure(context, message);
            return Result.success();
        }
    }

    // Without POST_NOTIFICATIONS (Android 13+, not granted) the system drops the notification
    // silently; the settings screen shows the error in any case.
    @SuppressLint("MissingPermission")
    private static void notifyFailure(Context context, String message) {
        Intent intent = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        PendingIntent pendingIntent = PendingIntent.getActivity(context, R.id.notification_backup_error,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationManagerCompat.from(context).notify(R.id.notification_backup_error,
                new NotificationCompat.Builder(context, NotificationUtils.CHANNEL_ID_BACKUP_ERROR)
                        .setContentTitle(context.getString(R.string.folder_backup_failed))
                        .setContentText(message)
                        .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                        .setContentIntent(pendingIntent)
                        .setSmallIcon(R.drawable.ic_notification_sync_error)
                        .setAutoCancel(true)
                        .build());
    }

    static void cancelNotification(Context context) {
        NotificationManagerCompat.from(context).cancel(R.id.notification_backup_error);
    }
}
