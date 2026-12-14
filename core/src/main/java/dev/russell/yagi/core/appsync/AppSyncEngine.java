package dev.russell.yagi.core.appsync;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;

import com.google.gson.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/**
 * One sync cycle of the app sync protocol:
 * <ol>
 *     <li>fetch the changes Claude queued and apply each in id order; a change this phone already
 *     applied (its result is remembered in {@link AppSyncSettings}) is not applied again, its
 *     remembered result is reported instead;</li>
 *     <li>report the results;</li>
 *     <li>upload the snapshot if it differs from the last upload or that is more than
 *     {@link #MAX_UPLOAD_AGE_MS} old.</li>
 * </ol>
 * Cycles never overlap: the worker's triggers can fire together.
 */
public final class AppSyncEngine {

    private static final String TAG = "AppSyncEngine";

    /** A snapshot is uploaded at least this often even when nothing changed. */
    static final long MAX_UPLOAD_AGE_MS = 24L * 60 * 60 * 1000;

    private static final Object LOCK = new Object();

    /** Builds the snapshot content (see {@link SnapshotBuilder#content}). */
    public interface SnapshotSource {
        @NonNull
        JsonObject content();
    }

    /** What one cycle did, for the log. */
    public static final class Outcome {
        public final int applied;
        public final int failed;
        public final boolean uploaded;

        Outcome(int applied, int failed, boolean uploaded) {
            this.applied = applied;
            this.failed = failed;
            this.uploaded = uploaded;
        }

        @NonNull
        @Override
        public String toString() {
            return applied + " applied, " + failed + " failed, snapshot " + (uploaded ? "uploaded" : "unchanged");
        }
    }

    @NonNull
    private final AppSyncClient client;
    @NonNull
    private final AppSyncSettings settings;
    @NonNull
    private final ChangeApplier applier;
    @NonNull
    private final SnapshotSource snapshot;
    @NonNull
    private final String appVersion;

    public AppSyncEngine(@NonNull AppSyncClient client, @NonNull AppSyncSettings settings,
                         @NonNull ChangeApplier applier, @NonNull SnapshotSource snapshot,
                         @NonNull String appVersion) {
        this.client = client;
        this.settings = settings;
        this.applier = applier;
        this.snapshot = snapshot;
        this.appVersion = appVersion;
    }

    /**
     * Runs one cycle and records its success or error in the settings.
     *
     * @throws AppSyncException when the server could not be reached or refused a request
     */
    @WorkerThread
    @NonNull
    public Outcome run(long now) throws AppSyncException {
        synchronized (LOCK) {
            try {
                Outcome outcome = cycle(now);
                settings.recordSuccess(now);
                return outcome;
            } catch (AppSyncException e) {
                settings.recordError(String.valueOf(e.getMessage()), now);
                throw e;
            } catch (RuntimeException e) {
                Log.e(TAG, "sync cycle crashed", e);
                settings.recordError("Internal error: " + e, now);
                throw new AppSyncException("Internal error: " + e, AppSyncException.NO_STATUS, null);
            }
        }
    }

    @NonNull
    private Outcome cycle(long now) throws AppSyncException {
        List<Change> changes = client.fetchChanges();
        List<ChangeResult> results = new ArrayList<>(changes.size());
        int applied = 0;
        int failed = 0;
        for (Change change : changes) {
            ChangeResult result = settings.rememberedResult(change.getId());
            if (result == null) {
                result = applier.apply(change);
                settings.remember(result);
                Log.i(TAG, "change " + change.getType() + " " + result);
            } else {
                Log.i(TAG, "change " + change.getId() + " was applied before, reporting it again");
            }
            results.add(result);
            if (result.isApplied()) {
                applied++;
            } else {
                failed++;
            }
        }
        if (!results.isEmpty()) {
            client.postResults(results);
        }

        JsonObject content = snapshot.content();
        String hash = sha256(content.toString());
        boolean upload = !hash.equals(settings.getLastUploadHash())
                || now - settings.getLastUploadAt() > MAX_UPLOAD_AGE_MS
                || now < settings.getLastUploadAt();
        if (upload) {
            // applying changes (a subscription downloads a feed) can take a while after `now`
            long exportedAt = Math.max(now, System.currentTimeMillis());
            JsonObject full = SnapshotBuilder.withHeader(content, exportedAt, appVersion);
            client.putSnapshot(gzip(full.toString()), appVersion);
            settings.recordUpload(hash, now);
        }
        return new Outcome(applied, failed, upload);
    }

    @NonNull
    static byte[] gzip(@NonNull String text) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("gzip into memory failed", e);
        }
        return bytes.toByteArray();
    }

    @NonNull
    static String sha256(@NonNull String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format(java.util.Locale.ROOT, "%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing", e);
        }
    }
}
