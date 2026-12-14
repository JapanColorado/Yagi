package dev.russell.yagi.core.appsync;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.greenrobot.eventbus.EventBus;

import dev.russell.yagi.core.BuildConfig;
import dev.russell.yagi.core.ClientConfig;
import dev.russell.yagi.core.service.download.PodcastHttpClient;
import dev.russell.yagi.event.AppSyncEvent;

/**
 * Runs one Claude sync cycle ({@link AppSyncEngine}). Every trigger enqueues this worker (see
 * {@link AppSync}); it does nothing while sync is not set up. A network failure or a server error
 * is retried with WorkManager's backoff a few times; a refused token is not.
 */
public class AppSyncWorker extends Worker {

    private static final String TAG = "AppSyncWorker";
    private static final int MAX_ATTEMPTS = 3;

    public AppSyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        ClientConfig.ensureInitialized(context);
        AppSyncSettings settings = AppSyncSettings.of(context);
        String token = settings.getToken();
        if (token == null) {
            return Result.success();
        }
        EventBus.getDefault().post(new AppSyncEvent(true));
        AppSync.setSyncing(true);
        try {
            AppSyncClient client = new AppSyncClient(PodcastHttpClient.getHttpClient(),
                    settings.getServerUrl(), token);
            AppSyncEngine engine = new AppSyncEngine(client, settings,
                    new ChangeApplier(new DbLibrary(context)),
                    () -> SnapshotBuilder.content(SnapshotCollector.collect(context)),
                    BuildConfig.VERSION_NAME);
            AppSyncEngine.Outcome outcome = engine.run(System.currentTimeMillis());
            Log.i(TAG, "sync done: " + outcome);
            return Result.success();
        } catch (AppSyncException e) {
            Log.w(TAG, "sync failed: " + e.getMessage());
            if (e.isTransient() && getRunAttemptCount() < MAX_ATTEMPTS - 1) {
                return Result.retry();
            }
            return Result.success();
        } finally {
            AppSync.setSyncing(false);
            EventBus.getDefault().post(new AppSyncEvent(false));
        }
    }
}
