package dev.russell.yagi.core.adskip;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import dev.russell.yagi.model.feed.Feed;

/**
 * The speech model for on-device transcription: Vosk's small US English model (Apache 2.0, about
 * 40 MB to download, 68 MB unpacked), fetched once from the Vosk project when the listener turns
 * the feature on, checked against a pinned SHA-256 and unpacked into the app's no-backup storage.
 */
public final class SpeechModel {

    public static final String NAME = "vosk-model-small-en-us-0.15";
    static final String URL = "https://alphacephei.com/vosk/models/" + NAME + ".zip";
    static final String SHA256 = "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498";
    /** Download size, for progress when the server does not say. */
    public static final long SIZE_BYTES = 41_205_931L;

    /** Written last, so a half-unpacked model is never taken for an installed one. */
    private static final String MARKER = ".installed";

    /** Receives download progress, 0 to 1. */
    public interface Progress {
        void onProgress(float fraction);
    }

    private SpeechModel() {
    }

    @NonNull
    private static File root(@NonNull Context context) {
        return new File(context.getNoBackupFilesDir(), "speech");
    }

    /** Where the unpacked model lives; meaningful only when {@link #isInstalled}. */
    @NonNull
    public static File dir(@NonNull Context context) {
        return new File(root(context), NAME);
    }

    public static boolean isInstalled(@NonNull Context context) {
        return new File(dir(context), MARKER).exists();
    }

    /** Removes the model (and anything a failed install left behind). */
    public static void delete(@NonNull Context context) {
        deleteRecursively(root(context));
    }

    /**
     * Downloads, checks and unpacks the model. Blocks; call from a worker.
     *
     * @throws IOException when the download fails, is not the expected file, or cannot be
     *                     unpacked; nothing is left installed then
     */
    @WorkerThread
    public static void install(@NonNull Context context, @NonNull OkHttpClient http,
                               @Nullable Progress progress, @NonNull Cancellation cancelled)
            throws IOException {
        File root = root(context);
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new IOException("cannot create " + root);
        }
        File zip = new File(root, NAME + ".zip.part");
        File unpacking = new File(root, NAME + ".unpacking");
        try {
            download(http, zip, progress, cancelled);
            if (cancelled.isCancelled()) {
                throw new IOException("cancelled");
            }
            String sha = sha256(zip);
            if (!SHA256.equals(sha)) {
                throw new IOException("the downloaded model is not the expected file (" + sha + ")");
            }
            deleteRecursively(unpacking);
            unzip(zip, unpacking, NAME + "/");
            File target = dir(context);
            deleteRecursively(target);
            if (!unpacking.renameTo(target)) {
                throw new IOException("cannot move the model into place");
            }
            if (!new File(target, MARKER).createNewFile() && !new File(target, MARKER).exists()) {
                throw new IOException("cannot mark the model installed");
            }
        } finally {
            deleteRecursively(zip);
            deleteRecursively(unpacking);
        }
    }

    private static void download(@NonNull OkHttpClient http, @NonNull File to,
                                 @Nullable Progress progress, @NonNull Cancellation cancelled)
            throws IOException {
        Request request = new Request.Builder().url(URL).build();
        try (Response response = http.newCall(request).execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("download failed: HTTP " + response.code());
            }
            long total = body.contentLength() > 0 ? body.contentLength() : SIZE_BYTES;
            try (InputStream in = body.byteStream(); OutputStream out = new FileOutputStream(to)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled.isCancelled()) {
                        return;
                    }
                    out.write(buf, 0, n);
                    done += n;
                    if (done > SIZE_BYTES * 2) {
                        throw new IOException("the download is larger than the model");
                    }
                    if (progress != null) {
                        progress.onProgress(Math.min(1f, (float) done / total));
                    }
                }
            }
        }
    }

    /** Unpacks the entries under {@code prefix} into {@code into}, refusing paths that escape it. */
    static void unzip(@NonNull File zip, @NonNull File into, @NonNull String prefix) throws IOException {
        String base = into.getCanonicalPath() + File.separator;
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry entry;
            byte[] buf = new byte[64 * 1024];
            while ((entry = in.getNextEntry()) != null) {
                String name = entry.getName();
                if (!name.startsWith(prefix) || name.length() == prefix.length()) {
                    continue;
                }
                File out = new File(into, name.substring(prefix.length()));
                if (!out.getCanonicalPath().startsWith(base)) {
                    throw new IOException("bad entry in the model archive: " + name);
                }
                if (entry.isDirectory()) {
                    if (!out.isDirectory() && !out.mkdirs()) {
                        throw new IOException("cannot create " + out);
                    }
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                    throw new IOException("cannot create " + parent);
                }
                try (OutputStream o = new FileOutputStream(out)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        o.write(buf, 0, n);
                    }
                }
            }
        }
    }

    @NonNull
    static String sha256(@NonNull File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                digest.update(buf, 0, n);
            }
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    private static void deleteRecursively(@NonNull File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    /**
     * Whether the model can transcribe the podcast: it knows English only. A feed that names no
     * language is tried.
     */
    public static boolean understands(@Nullable Feed feed) {
        String language = feed != null ? feed.getLanguage() : null;
        return language == null || language.trim().isEmpty()
                || language.trim().toLowerCase(Locale.ROOT).startsWith("en");
    }
}
