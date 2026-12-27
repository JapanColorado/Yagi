package dev.russell.yagi.core.adskip;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import dev.russell.yagi.model.feed.Feed;

/**
 * The speech model for on-device transcription: k2-fsa's English zipformer transducer trained on
 * GigaSpeech, with 8-bit weights (Apache 2.0, 74 MB). Its four files are fetched once from Hugging
 * Face, each checked against a pinned SHA-256, into the app's no-backup storage.
 *
 * <p>The addresses name one revision of the repository: its maintainers upload new exports of the
 * model under the same file names, which would not match the pinned hashes.
 */
public final class SpeechModel {

    /** Also the name of the model's directory: another model, or other files, need another name. */
    static final String NAME = "sherpa-onnx-zipformer-gigaspeech-2023-12-12";
    private static final String REVISION = "192481d1e6c471051a0f5a83baaddbf505667dfd";
    static final String URL = "https://huggingface.co/k2-fsa/" + NAME + "/resolve/" + REVISION + "/";

    static final String ENCODER = "encoder-epoch-30-avg-1.int8.onnx";
    static final String DECODER = "decoder-epoch-30-avg-1.int8.onnx";
    static final String JOINER = "joiner-epoch-30-avg-1.int8.onnx";
    static final String TOKENS = "tokens.txt";

    /** One file of the model as it must arrive. */
    static final class ModelFile {
        final String name;
        final long size;
        final String sha256;

        ModelFile(String name, long size, String sha256) {
            this.name = name;
            this.size = size;
            this.sha256 = sha256;
        }
    }

    static final List<ModelFile> FILES = Collections.unmodifiableList(Arrays.asList(
            new ModelFile(TOKENS, 5_020,
                    "0ef7d736bf4de3ef947292e4b119ef13f6808cd5f3aec225a843a7135ac1c2ce"),
            new ModelFile(JOINER, 259_417,
                    "80160e45cca71dd52f6b0a6d3d12be18126f5308b2d4ba03f001300fea377c64"),
            new ModelFile(DECODER, 540_688,
                    "2b0580feb757696fa929922670b7126aaee609630349a1809fd5a2aee926d56e"),
            new ModelFile(ENCODER, 72_850_681,
                    "60d83e92a412b137e89c369d7b99ab00effc3cfedb06bc678041cc4dc7e3d0d6")));

    /** Written last, so a half-finished model is never taken for an installed one. */
    private static final String MARKER = ".installed";
    /** Where the files are collected; kept when a download breaks off, so the next one resumes. */
    private static final String PARTIAL = NAME + ".part";

    /** A cancelled run may still be writing when the one that replaces it starts. */
    private static final Object INSTALL_LOCK = new Object();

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

    /** Where the model lives; meaningful only when {@link #isInstalled}. */
    @NonNull
    public static File dir(@NonNull Context context) {
        return new File(root(context), NAME);
    }

    public static boolean isInstalled(@NonNull Context context) {
        return isInstalled(root(context));
    }

    static boolean isInstalled(@NonNull File root) {
        return new File(new File(root, NAME), MARKER).exists();
    }

    /** Removes the model (and anything a failed install left behind). */
    public static void delete(@NonNull Context context) {
        deleteRecursively(root(context));
    }

    /** Whether there is a model of an earlier version of the app, which this one cannot use. */
    public static boolean hasOldModel(@NonNull Context context) {
        return !oldModels(root(context)).isEmpty();
    }

    /** Removes the models of earlier versions of the app, and only those. */
    @WorkerThread
    public static void deleteOldModels(@NonNull Context context) {
        deleteOldModels(root(context));
    }

    static void deleteOldModels(@NonNull File root) {
        for (File old : oldModels(root)) {
            deleteRecursively(old);
        }
    }

    @NonNull
    static List<File> oldModels(@NonNull File root) {
        File[] old = root.listFiles((dir, name) -> !name.equals(NAME) && !name.equals(PARTIAL));
        return old == null ? Collections.<File>emptyList() : Arrays.asList(old);
    }

    /**
     * Checks that the model's files are there in full, by their sizes (their contents were checked
     * when they were downloaded).
     */
    static void requireComplete(@NonNull File modelDir) throws IOException {
        for (ModelFile file : FILES) {
            long size = new File(modelDir, file.name).length();
            if (size != file.size) {
                throw new IOException("the speech model is incomplete: " + file.name + " has "
                        + size + " bytes instead of " + file.size);
            }
        }
    }

    /**
     * Downloads and checks the model. Blocks; call from a worker.
     *
     * @throws IOException when a download fails or is not the expected file. Nothing is installed
     *                     then; what arrived is kept for the next attempt
     */
    @WorkerThread
    public static void install(@NonNull Context context, @NonNull OkHttpClient http,
                               @Nullable Progress progress, @NonNull Cancellation cancelled)
            throws IOException {
        install(root(context), URL, FILES, http, progress, cancelled);
    }

    static void install(@NonNull File root, @NonNull String url, @NonNull List<ModelFile> files,
                        @NonNull OkHttpClient http, @Nullable Progress progress,
                        @NonNull Cancellation cancelled) throws IOException {
        synchronized (INSTALL_LOCK) {
            File partial = new File(root, PARTIAL);
            // Checked here too: this may have waited for a cancelled run, or be one.
            throwIfCancelled(cancelled);
            if (!partial.isDirectory() && !partial.mkdirs()) {
                throw new IOException("cannot create " + partial);
            }
            long total = 0;
            for (ModelFile file : files) {
                total += file.size;
            }
            long done = 0;
            for (ModelFile file : files) {
                File to = new File(partial, file.name);
                if (to.length() != file.size) {
                    download(http, url + file.name, file, to, done, total, progress, cancelled);
                }
                String sha = sha256(to);
                if (!file.sha256.equals(sha)) {
                    deleteRecursively(to);
                    throw new IOException(file.name + " is not the expected file (" + sha + ")");
                }
                done += file.size;
            }
            throwIfCancelled(cancelled);
            File target = new File(root, NAME);
            deleteRecursively(target);
            if (!partial.renameTo(target)) {
                throw new IOException("cannot move the model into place");
            }
            File marker = new File(target, MARKER);
            if (!marker.createNewFile() && !marker.exists()) {
                throw new IOException("cannot mark the model installed");
            }
        }
    }

    /** Fetches one file, going on where an earlier attempt broke off if the server allows it. */
    private static void download(@NonNull OkHttpClient http, @NonNull String url,
                                 @NonNull ModelFile file, @NonNull File to, long before, long total,
                                 @Nullable Progress progress, @NonNull Cancellation cancelled)
            throws IOException {
        long have = to.length();
        if (have > file.size) {
            deleteRecursively(to);
            have = 0;
        }
        // As served: with OkHttp's transparent gzip a range would count compressed bytes.
        Request.Builder request = new Request.Builder().url(url).header("Accept-Encoding", "identity");
        if (have > 0) {
            request.header("Range", "bytes=" + have + "-");
        }
        try (Response response = http.newCall(request.build()).execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("download failed: HTTP " + response.code());
            }
            boolean resumed = have > 0 && response.code() == HttpURLConnection.HTTP_PARTIAL;
            long done = resumed ? have : 0;
            long length = body.contentLength();
            if (length >= 0 && length != file.size - done) {
                // Another file: nothing to go on from, now or on the next attempt.
                deleteRecursively(to);
                throw new IOException(file.name + " is not the expected file (" + length
                        + " bytes to come after " + done + ")");
            }
            try (InputStream in = body.byteStream();
                    OutputStream out = new FileOutputStream(to, resumed)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    throwIfCancelled(cancelled);
                    done += n;
                    if (done > file.size) {
                        throw new IOException(file.name + " is larger than expected");
                    }
                    out.write(buf, 0, n);
                    if (progress != null) {
                        progress.onProgress(Math.min(1f, (float) (before + done) / total));
                    }
                }
            }
            if (done != file.size) {
                throw new IOException(file.name + " broke off after " + done + " bytes");
            }
        }
    }

    private static void throwIfCancelled(@NonNull Cancellation cancelled) throws IOException {
        if (cancelled.isCancelled()) {
            throw new IOException("cancelled");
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
