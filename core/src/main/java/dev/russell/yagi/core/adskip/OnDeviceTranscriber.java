package dev.russell.yagi.core.adskip;

import android.app.ActivityManager;
import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

/**
 * Transcribes an episode on the phone with the speech model of {@link SpeechModel}, run by
 * sherpa-onnx, so that episodes without a published transcript can be read for ads too.
 *
 * <p>It is a {@link PcmDecoder.Sink}: the audio analysis decodes the episode once and feeds both
 * the feature extractor and this. {@link SpeechPieces} cuts the audio at quiet places, up to
 * {@link #threads(Context)} pieces are recognised at the same time (recognition is the slow part;
 * decoding is not) and {@link RecognizedSpeech} joins them again. The decoder blocks while every
 * recogniser is busy, so memory stays at one piece per recogniser and the one being filled,
 * however long the episode is.
 *
 * <p>Use one instance per episode: {@link #open}, feed it, then {@link #finish} (or {@link #close}
 * to abandon it).
 */
public final class OnDeviceTranscriber implements PcmDecoder.Sink, AutoCloseable {

    private static final String TAG = "OnDeviceTranscriber";

    private static final int MAX_THREADS = 3;
    /**
     * Phones get one recogniser for this much memory: the model takes about 150 MB, and each
     * recogniser another 200 MB while it works on a full piece.
     */
    private static final long RAM_PER_THREAD = 1_800_000_000L;

    /** Turns one piece of audio into words. Called from several threads at once. */
    interface Recognizer {
        @NonNull
        RecognizedSpeech.Piece recognize(@NonNull float[] samples, long startSample);

        /** Frees the model; no call of {@link #recognize} is running or follows. */
        void release();
    }

    @NonNull
    private final Recognizer recognizer;
    @NonNull
    private final ExecutorService pool;
    @NonNull
    private final Semaphore slots;
    private final SpeechPieces pieces = new SpeechPieces(this::submit);
    private final List<Future<RecognizedSpeech.Piece>> pending = new ArrayList<>();
    private volatile boolean closed;

    OnDeviceTranscriber(@NonNull Recognizer recognizer, int threads) {
        this.recognizer = recognizer;
        this.pool = Executors.newFixedThreadPool(threads);
        this.slots = new Semaphore(threads);
    }

    /**
     * Loads the installed speech model.
     *
     * @throws IOException when the model is not installed or cannot be loaded
     */
    @NonNull
    public static OnDeviceTranscriber open(@NonNull Context context) throws IOException {
        return open(SpeechModel.dir(context), threads(context));
    }

    @NonNull
    static OnDeviceTranscriber open(@NonNull File modelDir, int threads) throws IOException {
        // The native library may end the process over a file it cannot read, so look first.
        SpeechModel.requireComplete(modelDir);
        Recognizer recognizer;
        try {
            recognizer = new SherpaRecognizer(modelDir);
        } catch (LinkageError | RuntimeException e) {
            // A device whose ABI the app does not ship the recogniser for.
            throw new IOException("speech recognition is not available on this device", e);
        }
        return new OnDeviceTranscriber(recognizer, threads);
    }

    private static int threads(@NonNull Context context) {
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        ActivityManager manager =
                (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (manager != null) {
            manager.getMemoryInfo(memory);
        }
        return threads(Runtime.getRuntime().availableProcessors(), memory.totalMem);
    }

    /**
     * Half the cores, at most three, and fewer on phones with little memory: the analysis runs
     * while the phone is in use.
     */
    static int threads(int cores, long totalRam) {
        long threads = Math.min(MAX_THREADS, Math.min(cores / 2, totalRam / RAM_PER_THREAD));
        return (int) Math.max(1, threads);
    }

    @Override
    public void onPcm(@NonNull float[] samples, int offset, int length) {
        if (!closed) {
            pieces.add(samples, offset, length);
        }
    }

    private void submit(@NonNull float[] samples, long startSample) {
        if (closed) {
            return;
        }
        try {
            slots.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closed = true;
            return;
        }
        pending.add(pool.submit(() -> {
            try {
                return closed ? RecognizedSpeech.Piece.of(startSample, null, null)
                        : recognizer.recognize(samples, startSample);
            } finally {
                slots.release();
            }
        }));
    }

    /**
     * Recognises the rest and joins the pieces.
     *
     * @return the speech, or null when the run was closed or a recogniser failed
     */
    @Nullable
    public RecognizedSpeech finish() {
        if (!closed) {
            pieces.finish();
        }
        List<RecognizedSpeech.Piece> recognized = new ArrayList<>(pending.size());
        try {
            for (Future<RecognizedSpeech.Piece> future : pending) {
                recognized.add(future.get());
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
        return wasClosed ? null : RecognizedSpeech.join(recognized);
    }

    /** Stops the recognisers and frees the model. Safe to call more than once. */
    @Override
    public void close() {
        if (pool.isShutdown()) {
            return;
        }
        closed = true;
        pool.shutdown();
        // A running recogniser finishes its piece (a few seconds at most) and uses the model until
        // then. An interrupt must not cut this wait short: the model would be freed under it.
        boolean interrupted = false;
        for (Future<RecognizedSpeech.Piece> future : pending) {
            boolean done = false;
            while (!done) {
                try {
                    future.get();
                    done = true;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    // Already reported by finish(), or irrelevant once closed.
                    Log.d(TAG, "A recogniser ended with " + e.getCause());
                    done = true;
                }
            }
        }
        recognizer.release();
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** The zipformer transducer, one CPU thread per piece; its sessions may run concurrently. */
    private static final class SherpaRecognizer implements Recognizer {
        /**
         * onnxruntime otherwise holds on to the memory of the largest piece, once per recogniser,
         * for the whole episode. Doing without costs a little speed; the words are the same.
         */
        private static final String SESSION_OPTIONS = "EnableCpuMemArena=0\n";

        private final OfflineRecognizer recognizer;

        SherpaRecognizer(@NonNull File modelDir) throws IOException {
            // The library reads session options only from a file, and exits when it is missing.
            File options = new File(modelDir, "session.cfg");
            if (options.length() != SESSION_OPTIONS.length()) {
                try (OutputStream out = new FileOutputStream(options)) {
                    out.write(SESSION_OPTIONS.getBytes(StandardCharsets.US_ASCII));
                }
            }
            OfflineTransducerModelConfig transducer = new OfflineTransducerModelConfig();
            transducer.setEncoder(new File(modelDir, SpeechModel.ENCODER).getPath());
            transducer.setDecoder(new File(modelDir, SpeechModel.DECODER).getPath());
            transducer.setJoiner(new File(modelDir, SpeechModel.JOINER).getPath());
            OfflineModelConfig model = new OfflineModelConfig();
            model.setTransducer(transducer);
            model.setTokens(new File(modelDir, SpeechModel.TOKENS).getPath());
            model.setNumThreads(1);
            model.setProvider("cpu:" + options.getPath());
            OfflineRecognizerConfig config = new OfflineRecognizerConfig();
            config.setModelConfig(model);
            recognizer = new OfflineRecognizer(null, config);
        }

        @NonNull
        @Override
        public RecognizedSpeech.Piece recognize(@NonNull float[] samples, long startSample) {
            OfflineStream stream = recognizer.createStream();
            try {
                stream.acceptWaveform(samples, SpeechPieces.RATE);
                recognizer.decode(stream);
                OfflineRecognizerResult result = recognizer.getResult(stream);
                return RecognizedSpeech.Piece.of(startSample, result.getTokens(),
                        result.getTimestamps());
            } finally {
                stream.release();
            }
        }

        @Override
        public void release() {
            recognizer.release();
        }
    }
}
