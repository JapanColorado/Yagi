package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;

import java.util.Arrays;

/**
 * Cuts the audio of an episode into the pieces the on-device recogniser hears one at a time.
 *
 * <p>The recogniser reads a whole piece at once, so a piece may not be long, and a cut inside a
 * word costs that word. Each piece is therefore at most {@link #PIECE_SAMPLES} long and ends in
 * the middle of the quietest 0.3 s of its last 6 s. The pieces neither overlap nor leave gaps.
 * {@code bench/adskip/transcribe.py} cuts the same way.
 *
 * <p>Pure Java, so the cutting is tested on the JVM; {@link OnDeviceTranscriber} runs the
 * recogniser. Not thread safe: feed it from one thread.
 */
final class SpeechPieces {

    /** Receives the pieces in order. It may block, which holds up the decoder. */
    interface Listener {
        /** @param startSample where the piece starts in the episode */
        void onPiece(@NonNull float[] samples, long startSample);
    }

    static final int RATE = AudioFeatureExtractor.SAMPLE_RATE;
    /** The longest piece: 28 s. */
    static final int PIECE_SAMPLES = 28 * RATE;
    /** The end of a full piece that is searched for a quiet place: 6 s. */
    static final int SEARCH_SAMPLES = 6 * RATE;
    /** The resolution of that search: 10 ms. */
    private static final int BLOCK_SAMPLES = RATE / 100;
    /** Blocks that have to be quiet together: 0.3 s. */
    private static final int QUIET_BLOCKS = 30;
    /** What is left at the end of an episode is not worth a piece unless it is longer: 0.1 s. */
    static final int MIN_SAMPLES = RATE / 10;

    @NonNull
    private final Listener listener;
    private final float[] buffer = new float[PIECE_SAMPLES];
    private int buffered;
    private long bufferStartSample;

    SpeechPieces(@NonNull Listener listener) {
        this.listener = listener;
    }

    void add(@NonNull float[] samples, int offset, int length) {
        int at = offset;
        int end = offset + length;
        while (at < end) {
            if (buffered == buffer.length) {
                // Only now is it known that the episode goes on after this piece.
                emit(quietestCut(buffer, buffered));
            }
            int n = Math.min(end - at, buffer.length - buffered);
            System.arraycopy(samples, at, buffer, buffered, n);
            buffered += n;
            at += n;
        }
    }

    /** Hands over what is left as the last piece. */
    void finish() {
        if (buffered > MIN_SAMPLES) {
            emit(buffered);
        }
        buffered = 0;
    }

    private void emit(int count) {
        float[] piece = Arrays.copyOf(buffer, count);
        long start = bufferStartSample;
        System.arraycopy(buffer, count, buffer, 0, buffered - count);
        buffered -= count;
        bufferStartSample += count;
        listener.onPiece(piece, start);
    }

    /**
     * Where to end a piece made of the first {@code count} samples: the middle of the quietest
     * 0.3 s of its last 6 s, the first one when several are equally quiet.
     */
    static int quietestCut(@NonNull float[] samples, int count) {
        int from = count - SEARCH_SAMPLES;
        double[] energy = new double[SEARCH_SAMPLES / BLOCK_SAMPLES];
        for (int b = 0; b < energy.length; b++) {
            for (int i = from + b * BLOCK_SAMPLES; i < from + (b + 1) * BLOCK_SAMPLES; i++) {
                energy[b] += (double) samples[i] * samples[i];
            }
        }
        int best = 0;
        double bestEnergy = Double.MAX_VALUE;
        for (int b = 0; b + QUIET_BLOCKS <= energy.length; b++) {
            double sum = 0;
            for (int k = b; k < b + QUIET_BLOCKS; k++) {
                sum += energy[k];
            }
            if (sum < bestEnergy) {
                bestEnergy = sum;
                best = b;
            }
        }
        return from + (best + QUIET_BLOCKS / 2) * BLOCK_SAMPLES;
    }
}
