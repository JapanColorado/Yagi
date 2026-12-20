package dev.russell.yagi.core.adskip;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.IOException;

import dev.russell.yagi.core.ClientConfig;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.service.download.PodcastHttpClient;

/**
 * Downloads and installs the speech model ({@link SpeechModel}) for on-device transcription:
 * right away when the listener switches the setting on, and on Wi-Fi when ad analysis finds the
 * setting on (its default) but no model. Reports its progress as {@link #KEY_PROGRESS} (0 to 1)
 * for the settings screen. Network errors are retried; a model that still cannot be installed
 * after {@link #MAX_ATTEMPTS} tries switches the setting off.
 */
public class SpeechModelWorker extends Worker {

    private static final String TAG = "SpeechModelWorker";
    public static final String WORK_NAME = "speech-model";
    public static final String KEY_PROGRESS = "progress";
    static final int MAX_ATTEMPTS = 4;

    public SpeechModelWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    /** Queues the download on any network, replacing one that waits for Wi-Fi. */
    public static void enqueue(@NonNull Context context) {
        enqueue(context, NetworkType.CONNECTED, ExistingWorkPolicy.REPLACE);
    }

    /** Queues the download for the next unmetered network unless one is already queued. */
    public static void enqueueOnWifi(@NonNull Context context) {
        enqueue(context, NetworkType.UNMETERED, ExistingWorkPolicy.KEEP);
    }

    private static void enqueue(@NonNull Context context, @NonNull NetworkType network,
                                @NonNull ExistingWorkPolicy policy) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(SpeechModelWorker.class)
                .setConstraints(new Constraints.Builder()
                        .setRequiredNetworkType(network)
                        .setRequiresStorageNotLow(true)
                        .build())
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, request);
    }

    /** Stops a download in progress and removes the model. */
    public static void cancelAndDelete(@NonNull Context context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME);
        SpeechModel.delete(context);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        ClientConfig.ensureInitialized(context);
        if (SpeechModel.isInstalled(context)) {
            return Result.success();
        }
        final long[] lastReport = {0};
        try {
            SpeechModel.install(context, PodcastHttpClient.getHttpClient(), fraction -> {
                long now = System.currentTimeMillis();
                if (now - lastReport[0] > 500) {
                    lastReport[0] = now;
                    setProgressAsync(new Data.Builder().putFloat(KEY_PROGRESS, fraction).build());
                }
            }, this::isStopped);
        } catch (IOException e) {
            Log.e(TAG, "Could not install the speech model", e);
            if (isStopped()) {
                return Result.failure();
            }
            if (getRunAttemptCount() + 1 < MAX_ATTEMPTS) {
                return Result.retry();
            }
            Prefs.setAdSkipOnDeviceTranscripts(false);
            return Result.failure();
        }
        Log.i(TAG, "Speech model installed");
        return Result.success();
    }
}
