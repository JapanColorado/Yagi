package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Finds the ads in a transcript on the phone by reading it: a small neural network
 * ({@link ReaderNet}) scores every word for being inside an ad, starting one, or being the first
 * word after one, and a two-state path search turns the scores into whole reads.
 *
 * <p>The network sees about two minutes of speech at a time, the pauses between words and
 * where the talk is about a sponsor the show notes name. It was trained on publishers' own marks
 * (chapters and time lists that say "Sponsor") and on spots whose edges the encoder left in the
 * file. Plain Java; several seconds of work per hour of audio on a desktop
 * core, so call it off the main thread. An instance is not safe for use by several threads.
 */
public final class AdReader {

    /** One word of the transcript with its times in the episode. */
    public static final class Word {
        final String text;
        final long startMs;
        final long endMs;

        public Word(@NonNull String text, long startMs, long endMs) {
            this.text = text;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    /** What the reader made of one episode. */
    public static final class Reading {
        /** Words a stretch needs before {@link #peak} says anything about it. */
        static final int MIN_WORDS = 40;
        /** Words that {@link #peak} averages over, about ten seconds of talk. */
        private static final int PEAK_WORDS = 25;
        /** Words that a stretch of show has at least for {@link #longestShowMs}. */
        private static final int MIN_SHOW_WORDS = 60;
        /** How far a word's time may be off the edges of the stretch asked about. */
        private static final long TOLERANCE_MS = 250;

        /** The ads, in order. */
        @NonNull
        public final List<Read> reads;
        private final List<Word> words;
        private final float[] scores;

        Reading(@NonNull List<Read> reads, @NonNull List<Word> words, @NonNull float[] scores) {
            this.reads = Collections.unmodifiableList(reads);
            this.words = words;
            this.scores = scores;
        }

        /**
         * How much the most ad-like ten seconds between two times read like advertising, 0 to 1,
         * or -1 when too few words were heard there to tell.
         */
        public float peak(long fromMs, long toMs) {
            int from = 0;
            while (from < words.size() && words.get(from).startMs < fromMs) {
                from++;
            }
            int to = from;
            while (to < words.size() && words.get(to).endMs <= toMs) {
                to++;
            }
            if (to - from < MIN_WORDS) {
                return -1;
            }
            double sum = 0;
            double best = 0;
            for (int i = from; i < to; i++) {
                sum += probability(scores[i]);
                if (i - from >= PEAK_WORDS) {
                    sum -= probability(scores[i - PEAK_WORDS]);
                }
                if (i - from >= PEAK_WORDS - 1) {
                    best = Math.max(best, sum);
                }
            }
            return (float) (best / PEAK_WORDS);
        }

        /**
         * The longest stretch between two times that reads like the show from end to end: at every
         * word of it, the ten seconds of talk around it do not sound like advertising. 0 when
         * there are too few words to tell.
         */
        public long longestShowMs(long fromMs, long toMs) {
            int from = 0;
            while (from < words.size() && words.get(from).startMs < fromMs - TOLERANCE_MS) {
                from++;
            }
            int to = from;
            while (to < words.size() && words.get(to).startMs < toMs - TOLERANCE_MS) {
                to++;
            }
            int n = to - from;
            if (n < MIN_SHOW_WORDS) {
                return 0;
            }
            double[] sums = new double[n + 1];
            for (int i = 0; i < n; i++) {
                sums[i + 1] = sums[i] + probability(scores[from + i]);
            }
            long longest = 0;
            int first = 0;
            for (int i = 0; i <= n; i++) {
                int around = Math.max(0, Math.min(i - PEAK_WORDS / 2, n - PEAK_WORDS));
                if (i < n && (sums[around + PEAK_WORDS] - sums[around]) / PEAK_WORDS < 0.5) {
                    continue;
                }
                if (i - first >= MIN_SHOW_WORDS) {
                    long start = first == 0 ? fromMs : words.get(from + first).startMs;
                    long end = i == n ? toMs : words.get(from + i).startMs;
                    longest = Math.max(longest, end - start);
                }
                first = i + 1;
            }
            return longest;
        }
    }

    /** A stretch that reads like advertising. */
    public static final class Read {
        public final long startMs;
        public final long endMs;
        /** From 0.6, just enough for the app's default sensitivity, to 1. */
        public final float confidence;

        Read(long startMs, long endMs, float confidence) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.confidence = confidence;
        }
    }

    /** Tunables of the path search; chosen on held-out training shows (docs/AD_SKIP_TUNING.md). */
    static final class Config {
        /** Added to every word's ad score: lower finds less and loses less of the show. */
        float bias = -4f;
        /** Weight of one word's score, and its limit before weighting. */
        float scale = 0.05f;
        float clip = 4f;
        /** Added to the score of words between traces of a sponsor the show notes name. */
        float sponsor = 4f;
        /** Price of entering or leaving a read where the network sees no edge. */
        float turn = 5f;
        long minMs = 15_000;
        long maxMs = 420_000;
    }

    private static final int WINDOW = 512;
    private static final int STEP = 384;
    /** Upper ends of the pause classes 1 to 4, in seconds; longer pauses are class 5. */
    private static final float[] PAUSES = {0.2f, 0.5f, 1f, 2f};

    private final ReaderNet net;
    private final WordPieces vocabulary;
    private final Config config;

    /** @param weights the network, @param vocab its vocabulary; neither stream is closed */
    public AdReader(@NonNull InputStream weights, @NonNull InputStream vocab) throws IOException {
        this(new ReaderNet(weights), new WordPieces(vocab), new Config());
    }

    AdReader(@NonNull ReaderNet net, @NonNull WordPieces vocabulary, @NonNull Config config) {
        this.net = net;
        this.vocabulary = vocabulary;
        this.config = config;
    }

    /** The words of cues without word times: each cue's time is shared out by letters. */
    @NonNull
    public static List<Word> words(@NonNull List<TranscriptLine> lines) {
        List<Word> out = new ArrayList<>();
        for (TranscriptLine line : lines) {
            String[] parts = line.getText().trim().split("\\s+");
            int letters = 0;
            for (String part : parts) {
                letters += part.length() + 1;
            }
            double span = line.getDurationMs();
            int at = 0;
            for (String part : parts) {
                if (!part.isEmpty()) {
                    out.add(new Word(part, line.getStartMs() + Math.round(span * at / letters),
                            line.getStartMs() + Math.round(span * (at + part.length()) / letters)));
                }
                at += part.length() + 1;
            }
        }
        return out;
    }

    /**
     * Reads one episode.
     *
     * @param transcript the words with their times: best as the recogniser gave them, since the
     *                   pauses between them count; {@link #words} makes them out of cues
     * @param show       the podcast's name, or null; keeps the show itself from being taken for a
     *                   sponsor
     * @param notes      the show notes as they are in the feed (HTML or plain text), or null
     * @return null when {@code cancellation} says stop
     */
    @Nullable
    public Reading read(@NonNull List<Word> transcript, @Nullable String show,
                        @Nullable String notes, @Nullable Cancellation cancellation) {
        List<Word> words = spoken(transcript);
        if (words.isEmpty()) {
            return new Reading(Collections.<Read>emptyList(), words, new float[0]);
        }
        float[][] scores = score(words, show, notes == null ? null : ReaderNotes.plain(notes),
                cancellation);
        return scores == null ? null
                : new Reading(decode(words, scores), words, scores[ReaderNet.OUT_AD]);
    }

    /** The transcript as spoken words; one that becomes several shares its time evenly. */
    @NonNull
    static List<Word> spoken(@NonNull List<Word> transcript) {
        List<Word> out = new ArrayList<>(transcript.size());
        for (Word word : transcript) {
            List<String> parts = SpokenWords.of(word.text);
            int n = parts.size();
            double span = word.endMs - word.startMs;
            for (int k = 0; k < n; k++) {
                out.add(new Word(parts.get(k), word.startMs + Math.round(span * k / n),
                        word.startMs + Math.round(span * (k + 1) / n)));
            }
        }
        return out;
    }

    /**
     * Scores per word: {@code [output][word]}, the in-ad score raised where the notes' sponsors
     * are the topic. Windows overlap, and each word leans on the windows that have it near their
     * middle.
     */
    @Nullable
    float[][] score(@NonNull List<Word> words, @Nullable String show, @Nullable String notes,
                    @Nullable Cancellation cancellation) {
        int n = words.size();
        String[] texts = new String[n];
        int[][] pieces = new int[n][];
        int total = 0;
        for (int i = 0; i < n; i++) {
            texts[i] = words.get(i).text;
            pieces[i] = vocabulary.encode(texts[i]);
            total += pieces[i].length;
        }
        int[] marks = new ReaderNotes(notes, show, vocabulary).marks(texts);
        int[] ids = new int[total];
        int[] owner = new int[total];
        int[] gaps = new int[total];
        int at = 0;
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < pieces[i].length; k++) {
                ids[at] = pieces[i][k];
                owner[at] = i;
                gaps[at] = k > 0 ? 0 : i == 0 ? 1 : pauseClass(
                        (words.get(i).startMs - words.get(i - 1).endMs) / 1000f);
                at++;
            }
        }
        float[][] sums = new float[ReaderNet.OUTPUTS][n];
        float[] weights = new float[n];
        for (int step = 0; ; step += STEP) {
            if (cancellation != null && cancellation.isCancelled()) {
                return null;
            }
            int from = Math.max(0, Math.min(step, total - WINDOW));
            window(ids, owner, gaps, marks, from, Math.min(total, from + WINDOW), sums, weights);
            if (step + WINDOW >= total) {
                break;
            }
        }
        for (float[] sum : sums) {
            for (int i = 0; i < n; i++) {
                sum[i] /= Math.max(weights[i], 1e-6f);
            }
        }
        for (int i = 0; i < n; i++) {
            if (marks[i] >= ReaderNotes.SPONSOR) {
                sums[ReaderNet.OUT_AD][i] += config.sponsor;
            }
        }
        return sums;
    }

    private void window(int[] ids, int[] owner, int[] gaps, int[] marks, int from, int to,
                        float[][] sums, float[] weights) {
        int length = to - from;
        int[] windowIds = Arrays.copyOfRange(ids, from, to);
        int[] windowGaps = Arrays.copyOfRange(gaps, from, to);
        int[] windowMarks = new int[length];
        for (int t = 0; t < length; t++) {
            windowMarks[t] = marks[owner[from + t]];
        }
        float[][] out = net.run(windowIds, windowGaps, windowMarks);
        int t = 0;
        while (t < length) {
            int word = owner[from + t];
            int end = t + 1;
            float ad = out[t][ReaderNet.OUT_AD];
            while (end < length && owner[from + end] == word) {
                ad += out[end][ReaderNet.OUT_AD];
                end++;
            }
            float place = (t + 0.5f) / length;
            float weight = Math.min(Math.min(place, 1 - place) * 4, 1) + 0.02f;
            sums[ReaderNet.OUT_AD][word] += weight * ad / (end - t);
            sums[ReaderNet.OUT_START][word] +=
                    weight * out[t][ReaderNet.OUT_START];
            sums[ReaderNet.OUT_END][word] +=
                    weight * out[t][ReaderNet.OUT_END];
            weights[word] += weight;
            t = end;
        }
    }

    private static int pauseClass(float seconds) {
        int k = 0;
        while (k < PAUSES.length && seconds >= PAUSES[k]) {
            k++;
        }
        return k + 1;
    }

    /**
     * The best path through "show" and "ad". Each word inside a read adds its score; entering and
     * leaving cost {@link Config#turn} less what the network says about an edge there.
     */
    @NonNull
    List<Read> decode(@NonNull List<Word> words, @NonNull float[][] scores) {
        int n = words.size();
        boolean[] left = new boolean[n];
        boolean[] entered = new boolean[n];
        double show = 0;
        double ad = -config.turn / 2 + evidence(scores, 0);
        for (int i = 1; i < n; i++) {
            double leave = ad - config.turn + edge(scores[ReaderNet.OUT_END][i]);
            double enter = show - config.turn + edge(scores[ReaderNet.OUT_START][i]);
            left[i] = leave > show;
            entered[i] = enter > ad;
            show = Math.max(show, leave);
            ad = Math.max(ad, enter) + evidence(scores, i);
        }
        List<Read> reads = new ArrayList<>();
        boolean inside = ad - config.turn / 2 > show;
        int end = n;
        for (int i = n - 1; i > 0; i--) {
            if (inside && entered[i]) {
                add(reads, words, scores, i, end);
                inside = false;
            } else if (!inside && left[i]) {
                inside = true;
                end = i;
            }
        }
        if (inside) {
            add(reads, words, scores, 0, end);
        }
        Collections.reverse(reads);
        return reads;
    }

    private static double probability(float score) {
        return 1 / (1 + Math.exp(-score));
    }

    private double evidence(float[][] scores, int word) {
        float score = scores[ReaderNet.OUT_AD][word] + config.bias;
        return Math.max(-config.clip, Math.min(config.clip, score)) * config.scale;
    }

    private static double edge(float score) {
        return Math.max(0, Math.min(8, score + 4));
    }

    private void add(List<Read> reads, List<Word> words, float[][] scores, int from, int to) {
        long start = words.get(from).startMs;
        long end = words.get(to - 1).endMs;
        if (end - start < config.minMs || end - start > config.maxMs) {
            return;
        }
        double sum = 0;
        for (int i = from; i < to; i++) {
            sum += probability(scores[ReaderNet.OUT_AD][i]);
        }
        double sure = Math.max(0, 2 * sum / (to - from) - 1);
        reads.add(new Read(start, end, (float) (0.6 + 0.4 * sure)));
    }
}
