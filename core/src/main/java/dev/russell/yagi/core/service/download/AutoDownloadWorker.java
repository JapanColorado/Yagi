package dev.russell.yagi.core.service.download;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.ExecutionException;

import dev.russell.yagi.core.ClientConfig;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.storage.DBTasks;
import dev.russell.yagi.core.util.NetworkUtils;
import dev.russell.yagi.core.util.PowerUtils;

/**
 * Runs the automatic download once the device is on a network it may use and, unless downloads
 * on battery are allowed, on the charger.
 *
 * <p>This replaces two manifest receivers (connectivity change, power connected) that Android has
 * not delivered to since version 8: an auto-download that found the phone on mobile data or
 * unplugged was simply dropped until the next feed refresh happened to find better conditions.
 */
public class AutoDownloadWorker extends Worker {

    private static final String TAG = "AutoDownloadWorker";
    private static final String WORK_NAME = "auto_download_when_ready";

    public AutoDownloadWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @Override
    @NonNull
    public Result doWork() {
        ClientConfig.ensureInitialized(getApplicationContext());
        try {
            // Without rescheduling: should the app's own checks disagree with the constraints
            // that let this run, waiting for the next trigger beats running in a loop.
            DBTasks.autodownloadUndownloadedItemsNow(getApplicationContext()).get();
        } catch (ExecutionException e) {
            Log.e(TAG, "Automatic download failed", e);
            return Result.failure();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failure();
        }
        return Result.success();
    }

    /**
     * Queues one run for when the conditions are met, if automatic downloads are on and the
     * conditions are not met right now. Call it after an automatic download was attempted.
     */
    public static void scheduleIfWaiting(@NonNull Context context) {
        if (!Prefs.isEnableAutodownload()) {
            return;
        }
        boolean networkOk = NetworkUtils.isAutoDownloadAllowed();
        boolean powerOk = PowerUtils.deviceCharging(context) || Prefs.isEnableAutodownloadOnBattery();
        if (networkOk && powerOk) {
            return;
        }
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(AutoDownloadWorker.class)
                .setConstraints(constraintsFor(Prefs.isAllowMobileAutoDownload(),
                        Prefs.isEnableAutodownloadOnBattery()))
                .build();
        try {
            // REPLACE: the settings the constraints come from may have changed since the last one
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME,
                    ExistingWorkPolicy.REPLACE, request);
        } catch (IllegalStateException e) {
            // WorkManager is not initialised (a unit test); the next attempt schedules again.
            Log.e(TAG, "Could not schedule the automatic download", e);
        }
    }

    @VisibleForTesting
    @NonNull
    static Constraints constraintsFor(boolean mobileAllowed, boolean onBatteryAllowed) {
        return new Constraints.Builder()
                .setRequiredNetworkType(mobileAllowed ? NetworkType.CONNECTED : NetworkType.UNMETERED)
                .setRequiresCharging(!onBatteryAllowed)
                .build();
    }
}
