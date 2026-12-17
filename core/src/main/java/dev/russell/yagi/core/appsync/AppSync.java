package dev.russell.yagi.core.appsync;

import android.content.Context;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import dev.russell.yagi.event.BookmarksChangedEvent;
import dev.russell.yagi.event.FavoritesEvent;
import dev.russell.yagi.event.FeedListUpdateEvent;
import dev.russell.yagi.event.PlaylistsChangedEvent;
import dev.russell.yagi.event.QueueEvent;
import dev.russell.yagi.event.RatingsChangedEvent;
import dev.russell.yagi.event.UnreadItemsUpdateEvent;

/**
 * The triggers of Claude sync. Each enqueues {@link AppSyncWorker}, and all of them do nothing
 * until a server URL and token are set ({@link AppSyncSettings#isConfigured}):
 * <ul>
 *     <li>{@link #onAppForeground}: when the main screen starts, at most once a minute;</li>
 *     <li>{@link #onLocalChange}: {@link #DEBOUNCE_MINUTES} minutes after the last change to the
 *     subscriptions, queue, played state, favourites or bookmarks, or after playback stopped
 *     (the events are observed by {@link #start});</li>
 *     <li>a periodic job every {@link #PERIOD_HOURS} hours while a network is connected
 *     ({@link #schedulePeriodic});</li>
 *     <li>{@link #syncNow}: the "Sync now" button.</li>
 * </ul>
 * Uploads are small, so any network will do, metered or not.
 */
public final class AppSync {

    static final String WORK_NOW = "dev.russell.yagi.appsync.now";
    static final String WORK_DEBOUNCED = "dev.russell.yagi.appsync.debounced";
    static final String WORK_PERIODIC = "dev.russell.yagi.appsync.periodic";

    static final long DEBOUNCE_MINUTES = 3;
    static final long PERIOD_HOURS = 6;
    private static final long FOREGROUND_MIN_GAP_MS = 60_000;
    /** Bursts of events (a whole feed marked played) re-enqueue the debounced sync only once. */
    private static final long DEBOUNCE_REARM_MS = 10_000;

    private static volatile long lastForegroundSync = -FOREGROUND_MIN_GAP_MS;
    private static volatile long lastDebounceArmed = -DEBOUNCE_REARM_MS;

    private static boolean listening;
    /** While a cycle applies Claude's changes, their own events must not re-arm the debounce. */
    private static final AtomicInteger SYNCING = new AtomicInteger();

    private AppSync() {
    }

    /**
     * Starts listening for local changes and (re)schedules the periodic sync. Call once from
     * {@code Application.onCreate}, after the default EventBus is installed.
     */
    public static void start(@NonNull Context context) {
        synchronized (AppSync.class) {
            if (!listening) {
                listening = true;
                EventBus.getDefault().register(new ChangeListener(context.getApplicationContext()));
            }
        }
        schedulePeriodic(context);
    }

    /** Schedules the periodic sync when sync is set up, cancels it otherwise. */
    public static void schedulePeriodic(@NonNull Context context) {
        WorkManager workManager = WorkManager.getInstance(context.getApplicationContext());
        if (!AppSyncSettings.of(context).isConfigured()) {
            workManager.cancelUniqueWork(WORK_PERIODIC);
            workManager.cancelUniqueWork(WORK_DEBOUNCED);
            return;
        }
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(AppSyncWorker.class,
                PERIOD_HOURS, TimeUnit.HOURS)
                .setConstraints(networkConstraint())
                .build();
        workManager.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request);
    }

    /** A full sync when the app comes to the foreground, once there is a network. */
    public static void onAppForeground(@NonNull Context context) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastForegroundSync < FOREGROUND_MIN_GAP_MS
                || !AppSyncSettings.of(context).isConfigured()) {
            return;
        }
        lastForegroundSync = now;
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(AppSyncWorker.class)
                .setConstraints(networkConstraint())
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.KEEP, request);
    }

    /** "Sync now": runs at once, without waiting for a network, so that a failure shows. */
    public static void syncNow(@NonNull Context context) {
        if (!AppSyncSettings.of(context).isConfigured()) {
            return;
        }
        lastForegroundSync = SystemClock.elapsedRealtime();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(AppSyncWorker.class).build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.REPLACE, request);
    }

    /** Set by {@link AppSyncWorker} around a cycle. */
    static void setSyncing(boolean running) {
        if (running) {
            SYNCING.incrementAndGet();
        } else {
            SYNCING.decrementAndGet();
        }
    }

    /**
     * Something Claude can see changed: sync a few minutes after the last such change. Changes
     * made by a running cycle itself are ignored: that cycle uploads them, and re-arming the
     * debounce would cancel the running worker (it is the same unique work).
     */
    public static void onLocalChange(@NonNull Context context) {
        long now = SystemClock.elapsedRealtime();
        if (SYNCING.get() > 0 || now - lastDebounceArmed < DEBOUNCE_REARM_MS
                || !AppSyncSettings.of(context).isConfigured()) {
            return;
        }
        lastDebounceArmed = now;
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(AppSyncWorker.class)
                .setConstraints(networkConstraint())
                .setInitialDelay(DEBOUNCE_MINUTES, TimeUnit.MINUTES)
                .build();
        WorkManager.getInstance(context.getApplicationContext())
                .enqueueUniqueWork(WORK_DEBOUNCED, ExistingWorkPolicy.REPLACE, request);
    }

    @NonNull
    private static Constraints networkConstraint() {
        return new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
    }

    /** Turns the events of local changes into {@link #onLocalChange} calls. */
    public static final class ChangeListener {
        @NonNull
        private final Context context;

        ChangeListener(@NonNull Context context) {
            this.context = context;
        }

        private void changed() {
            onLocalChange(context);
        }

        @Subscribe
        public void onQueueChanged(QueueEvent event) {
            changed();
        }

        @Subscribe
        public void onPlaylistsChanged(PlaylistsChangedEvent event) {
            changed();
        }

        @Subscribe
        public void onFavoritesChanged(FavoritesEvent event) {
            changed();
        }

        @Subscribe
        public void onFeedListChanged(FeedListUpdateEvent event) {
            changed();
        }

        @Subscribe
        public void onPlayedStateChanged(UnreadItemsUpdateEvent event) {
            changed();
        }

        @Subscribe
        public void onBookmarksChanged(BookmarksChangedEvent event) {
            changed();
        }

        @Subscribe
        public void onRatingsChanged(RatingsChangedEvent event) {
            changed();
        }
    }
}
