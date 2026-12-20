package dev.russell.yagi.core.adskip;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

/**
 * Transcribes an episode on the phone with the Vosk speech model ({@link SpeechModel}), so that
 * episodes without a published transcript can be read for ads too.
 *
 * <p>It is a {@link PcmDecoder.Sink}: the audio analysis decodes the episode once and feeds both
 * the feature extractor and this. The audio is cut into pieces of {@link #PIECE_MS} that overlap
 * by {@link #OVERLAP_MS}, and a few recognizers work on pieces at the same time (recognition is
 * the slow part; decoding is not); {@link RecognizedSpeech} joins them again. The decoder blocks
 * while every recognizer is busy, so memory stays at a few pieces however long the episode is.
 *
 * <p>Use one instance per episode: {@link #open}, feed it, then {@link #finish} (or {@link #close}
 * to abandon it).
 */
public final class OnDeviceTranscriber implements PcmDecoder.Sink, AutoCloseable {

    private static final String TAG = "OnDeviceTranscriber";

    static final long PIECE_MS = 120_000;
    static final long OVERLAP_MS = 3_000;
    private static final int RATE = PcmDecoder.TARGET_SAMPLE_RATE;
    private static final int PIECE_SAMPLES = (int) (PIECE_MS * RATE / 1000);
    private static final int OVERLAP_SAMPLES = (int) (OVERLAP_MS * RATE / 1000);
    /** Samples handed to the recognizer per call. */
    private static final int FEED_SAMPLES = 8000;

    @NonNull
    private final Model model;
    @NonNull
    private final ExecutorService pool;
    @NonNull
    private final Semaphore slots;
    private final List<Future<RecognizedSpeech.Piece>> pending = new ArrayList<>();

    /** The piece being filled: samples of the episode from {@link #bufferStartSample}. */
    private short[] buffer = new short[PIECE_SAMPLES + OVERLAP_SAMPLES];
    private int buffered;
    private long bufferStartSample;
    private volatile boolean closed;

    private OnDeviceTranscriber(@NonNull Model model, int threads) {
        this.model = model;
        this.pool = Executors.newFixedThreadPool(threads);
        this.slots = new Semaphore(threads + 1);
    }

    /**
     * Loads the installed speech model.
     *
     * @throws IOException when the model is not installed or cannot be loaded
     */
    @NonNull
    public static OnDeviceTranscriber open(@NonNull String modelPath) throws IOException {
        Model model;
        try {
            model = new Model(modelPath);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            // A device whose ABI the app does not ship the recognizer for.
            throw new IOException("speech recognition is not available on this device", e);
        }
        return new OnDeviceTranscriber(model, threads());
    }

    /** Half the cores, at most three: the analysis runs while the phone is in use. */
    static int threads() {
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(1, Math.min(3, cores / 2));
    }

    @Override
    public void onPcm(@NonNull float[] samples, int offset, int length) {
        int i = 0;
        while (i < length && !closed) {
            int n = Math.min(length - i, buffer.length - buffered);
            for (int k = 0; k < n; k++) {
                float v = samples[offset + i + k] * 32767f;
                buffer[buffered + k] = (short) Math.max(-32768f, Math.min(32767f, v));
            }
            buffered += n;
            i += n;
            if (buffered == buffer.length) {
                submit(buffer, buffered, bufferStartSample);
                short[] next = new short[buffer.length];
                System.arraycopy(buffer, PIECE_SAMPLES, next, 0, OVERLAP_SAMPLES);
                buffer = next;
                buffered = OVERLAP_SAMPLES;
                bufferStartSample += PIECE_SAMPLES;
            }
        }
    }

    private void submit(@NonNull short[] samples, int count, long startSample) {
        try {
            slots.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closed = true;
            return;
        }
        final long startMs = startSample * 1000 / RATE;
        pending.add(pool.submit(() -> {
            try {
                return recognize(samples, count, startMs);
            } finally {
                slots.release();
            }
        }));
    }

    @NonNull
    private RecognizedSpeech.Piece recognize(@NonNull short[] samples, int count, long startMs)
            throws IOException {
        RecognizedSpeech.Piece piece = new RecognizedSpeech.Piece(startMs);
        try (Recognizer recognizer = new Recognizer(model, RATE)) {
            recognizer.setWords(true);
            short[] feed = new short[FEED_SAMPLES];
            for (int at = 0; at < count && !closed; at += FEED_SAMPLES) {
                int n = Math.min(FEED_SAMPLES, count - at);
                System.arraycopy(samples, at, feed, 0, n);
                if (recognizer.acceptWaveForm(feed, n)) {
                    piece.addResult(recognizer.getResult());
                }
            }
            piece.addResult(recognizer.getFinalResult());
        }
        return piece;
    }

    /**
     * Recognizes the rest and joins the pieces.
     *
     * @return the speech, or null when the run was closed or a recognizer failed
     */
    @Nullable
    public RecognizedSpeech finish() {
        if (!closed && buffered > 0) {
            submit(buffer, buffered, bufferStartSample);
            buffered = 0;
        }
        List<RecognizedSpeech.Piece> pieces = new ArrayList<>(pending.size());
        try {
            for (Future<RecognizedSpeech.Piece> future : pending) {
                pieces.add(future.get());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            close();
            return null;
        } catch (ExecutionException e) {
            Log.e(TAG, "Speech recognition failed", e.getCause());
            close();
            return null;
        }
        boolean wasClosed = closed;
        close();
        return wasClosed ? null : RecognizedSpeech.join(pieces.isEmpty()
                ? Collections.<RecognizedSpeech.Piece>emptyList() : pieces, OVERLAP_MS);
    }

    /** Stops the recognizers and frees the model. Safe to call more than once. */
    @Override
    public void close() {
        if (pool.isShutdown()) {
            return;
        }
        closed = true;
        pool.shutdown();
        try {
            // Running recognizers stop at their next feed; wait for them before freeing the model.
            for (Future<RecognizedSpeech.Piece> future : pending) {
                try {
                    future.get();
                } catch (ExecutionException e) {
                    // Already reported by finish(), or irrelevant once closed.
                    Log.d(TAG, "A recognizer ended with " + e.getCause());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        model.close();
    }
}
