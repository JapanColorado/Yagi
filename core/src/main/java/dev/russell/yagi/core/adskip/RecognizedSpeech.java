package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import dev.russell.yagi.model.transcript.Transcript;
import dev.russell.yagi.model.transcript.TranscriptSegment;

/**
 * What the on-device recogniser heard in an episode: timed words, put together from the pieces the
 * episode was cut into ({@link SpeechPieces}) so that several of them could be recognised at once.
 *
 * <p>The recogniser writes word parts ("tokens"), each with the moment it was heard; a part that
 * starts with a space starts a word. It marks no sentences or utterances, so the words are split
 * into cues at pauses, and at the first small pause once a cue is long enough to read.
 *
 * <p>Pure Java, so the assembly is tested on the JVM; {@link OnDeviceTranscriber} runs the
 * recogniser.
 */
public final class RecognizedSpeech {

    /** How long a word lasts after its last token was heard; the recogniser gives no ends. */
    static final long TOKEN_MS = 120;
    /** A pause this long always ends a cue. */
    static final long PAUSE_MS = 1_200;
    /** A cue at least this long ends at the next pause of {@link #SMALL_PAUSE_MS}. */
    static final long LONG_ENOUGH_MS = 6_000;
    static final long SMALL_PAUSE_MS = 300;
    /** No word makes a cue longer than this. */
    static final long MAX_CUE_MS = 12_000;

    /** One recognised word, with times in the episode. */
    static final class Word {
        final String text;
        final long startMs;
        final long endMs;

        Word(String text, long startMs, long endMs) {
            this.text = text;
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    /** The words of one piece of the episode. */
    static final class Piece {
        final long startSample;
        final List<Word> words;

        private Piece(long startSample, List<Word> words) {
            this.startSample = startSample;
            this.words = words;
        }

        /**
         * Builds the words of a piece from the recogniser's tokens.
         *
         * @param startSample where the piece starts in the episode
         * @param tokens      word parts; a leading space (or U+2581, which the model's vocabulary
         *                    has in its place) starts a new word
         * @param timestamps  when each token was heard, in seconds from the start of the piece
         */
        @NonNull
        static Piece of(long startSample, @Nullable String[] tokens, @Nullable float[] timestamps) {
            List<Word> words = new ArrayList<>();
            int count = tokens == null || timestamps == null ? 0
                    : Math.min(tokens.length, timestamps.length);
            double pieceStartMs = startSample * 1000.0 / SpeechPieces.RATE;
            StringBuilder text = new StringBuilder();
            boolean inWord = false;
            long start = 0;
            long last = 0;
            for (int i = 0; i < count; i++) {
                String token = tokens[i];
                if (token == null || token.isEmpty() || token.startsWith("<")) {
                    // "<unk>" and its like are not words.
                    continue;
                }
                long heard = Math.round(pieceStartMs + timestamps[i] * 1000.0);
                char first = token.charAt(0);
                boolean startsWord = first == ' ' || first == '\u2581';
                if (startsWord) {
                    addWord(words, text, start, last);
                }
                if (startsWord || !inWord) {
                    start = heard;
                    inWord = true;
                }
                text.append(token, startsWord ? 1 : 0, token.length());
                last = heard;
            }
            addWord(words, text, start, last);
            return new Piece(startSample, words);
        }

        private static void addWord(List<Word> words, StringBuilder text, long start, long last) {
            String word = text.toString().trim().toLowerCase(Locale.ROOT);
            text.setLength(0);
            if (!word.isEmpty()) {
                words.add(new Word(word, start, Math.max(start, last) + TOKEN_MS));
            }
        }
    }

    /** Every word of the episode, in order. */
    @NonNull
    final List<Word> words;

    private RecognizedSpeech(@NonNull List<Word> words) {
        this.words = words;
    }

    /**
     * Joins the pieces of one episode, given in any order.
     */
    @NonNull
    static RecognizedSpeech join(@NonNull List<Piece> pieces) {
        List<Piece> sorted = new ArrayList<>(pieces);
        Collections.sort(sorted, (a, b) -> Long.compare(a.startSample, b.startSample));
        List<Word> words = new ArrayList<>();
        for (Piece piece : sorted) {
            words.addAll(piece.words);
        }
        return new RecognizedSpeech(words);
    }

    public boolean isEmpty() {
        return words.isEmpty();
    }

    /** The words for {@link AdReader}, with the times of each. */
    @NonNull
    public List<AdReader.Word> toReaderWords() {
        List<AdReader.Word> out = new ArrayList<>(words.size());
        for (Word word : words) {
            out.add(new AdReader.Word(word.text, word.startMs, word.endMs));
        }
        return out;
    }

    /** The speech as a timed transcript. */
    @NonNull
    public Transcript toTranscript() {
        List<TranscriptSegment> cues = new ArrayList<>();
        int first = 0;
        for (int i = 1; i <= words.size(); i++) {
            if (i == words.size() || endsCue(words.get(first), words.get(i - 1), words.get(i))) {
                cues.add(new TranscriptSegment(words.get(first).startMs, words.get(i - 1).endMs,
                        null, textOf(words.subList(first, i))));
                first = i;
            }
        }
        return new Transcript(cues);
    }

    private static boolean endsCue(@NonNull Word first, @NonNull Word last, @NonNull Word next) {
        long pause = next.startMs - last.endMs;
        return pause >= PAUSE_MS
                || (last.endMs - first.startMs >= LONG_ENOUGH_MS && pause >= SMALL_PAUSE_MS)
                || next.endMs - first.startMs > MAX_CUE_MS;
    }

    /** The speech as WebVTT, for keeping on disk. */
    @NonNull
    public String toVtt() {
        StringBuilder out = new StringBuilder("WEBVTT\n\n");
        for (TranscriptSegment cue : toTranscript().getSegments()) {
            out.append(time(cue.getStartMs())).append(" --> ").append(time(cue.getEndMs()))
                    .append('\n').append(cue.getText()).append("\n\n");
        }
        return out.toString();
    }

    @NonNull
    private static String textOf(@NonNull List<Word> words) {
        StringBuilder text = new StringBuilder();
        for (Word word : words) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(word.text);
        }
        return text.toString();
    }

    @NonNull
    private static String time(long ms) {
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", ms / 3_600_000, ms / 60_000 % 60,
                ms / 1000 % 60, ms % 1000);
    }
}
