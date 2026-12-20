package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import dev.russell.yagi.model.transcript.Transcript;
import dev.russell.yagi.model.transcript.TranscriptSegment;

/**
 * What the on-device recognizer heard in an episode: utterances of timed words, put together from
 * the pieces the episode was cut into so that several recognizers could work at once.
 *
 * <p>Each piece overlaps the next by a few seconds. A word that starts before the middle of an
 * overlap belongs to the earlier piece, every other one to the later piece, so no word is lost at
 * a cut and none is heard twice. Each recognizer result (Vosk ends one at every pause) becomes one
 * utterance, which becomes one cue of the transcript.
 *
 * <p>Pure Java, so the assembly is tested on the JVM; {@link OnDeviceTranscriber} runs the
 * recognizer.
 */
public final class RecognizedSpeech {

    /** One recognized word, with times in the episode. */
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

    /** One recognizer result: the words between two pauses. */
    static final class Utterance {
        final List<Word> words;

        Utterance(List<Word> words) {
            this.words = words;
        }

        long startMs() {
            return words.get(0).startMs;
        }
    }

    /** The utterances of one piece of the episode, before the cuts are settled. */
    public static final class Piece {
        final long startMs;
        final List<Utterance> utterances = new ArrayList<>();

        /** @param startMs where the piece starts in the episode */
        public Piece(long startMs) {
            this.startMs = startMs;
        }

        /**
         * Adds one Vosk result ({@code {"result": [{"word", "start", "end", "conf"}, ...]}}, times
         * in seconds from the start of the piece). Results without words are ignored.
         */
        public void addResult(@Nullable String json) {
            if (json == null) {
                return;
            }
            JsonArray result;
            try {
                JsonElement root = JsonParser.parseString(json);
                if (!root.isJsonObject() || !root.getAsJsonObject().has("result")) {
                    return;
                }
                result = root.getAsJsonObject().getAsJsonArray("result");
            } catch (JsonParseException | IllegalStateException | ClassCastException e) {
                return;
            }
            List<Word> words = new ArrayList<>(result.size());
            for (JsonElement element : result) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject w = element.getAsJsonObject();
                if (!w.has("word") || !w.has("start") || !w.has("end")) {
                    continue;
                }
                String text = w.get("word").getAsString().trim();
                if (text.isEmpty()) {
                    continue;
                }
                long start = startMs + Math.round(w.get("start").getAsDouble() * 1000);
                long end = startMs + Math.round(w.get("end").getAsDouble() * 1000);
                words.add(new Word(text, start, Math.max(start, end)));
            }
            if (!words.isEmpty()) {
                utterances.add(new Utterance(words));
            }
        }
    }

    @NonNull
    private final List<Utterance> utterances;

    private RecognizedSpeech(@NonNull List<Utterance> utterances) {
        this.utterances = utterances;
    }

    /**
     * Joins the pieces of one episode.
     *
     * @param pieces    in any order
     * @param overlapMs how far each piece reaches into the next one
     */
    @NonNull
    public static RecognizedSpeech join(@NonNull List<Piece> pieces, long overlapMs) {
        List<Piece> sorted = new ArrayList<>(pieces);
        Collections.sort(sorted, (a, b) -> Long.compare(a.startMs, b.startMs));
        List<Utterance> out = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            Piece piece = sorted.get(i);
            // This piece's words from the middle of the overlap with the previous piece ...
            long from = i == 0 ? Long.MIN_VALUE : piece.startMs + overlapMs / 2;
            // ... up to the middle of its overlap with the next one.
            long to = i == sorted.size() - 1 ? Long.MAX_VALUE
                    : sorted.get(i + 1).startMs + overlapMs / 2;
            for (Utterance utterance : piece.utterances) {
                List<Word> kept = new ArrayList<>(utterance.words.size());
                for (Word word : utterance.words) {
                    if (word.startMs >= from && word.startMs < to) {
                        kept.add(word);
                    }
                }
                if (!kept.isEmpty()) {
                    out.add(new Utterance(kept));
                }
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(a.startMs(), b.startMs()));
        return new RecognizedSpeech(out);
    }

    public boolean isEmpty() {
        return utterances.isEmpty();
    }

    /** The speech as a timed transcript, one cue per utterance. */
    @NonNull
    public Transcript toTranscript() {
        List<TranscriptSegment> segments = new ArrayList<>(utterances.size());
        for (Utterance utterance : utterances) {
            List<Word> words = utterance.words;
            segments.add(new TranscriptSegment(words.get(0).startMs,
                    words.get(words.size() - 1).endMs, null, textOf(words)));
        }
        return new Transcript(segments);
    }

    /** The speech as WebVTT, one cue per utterance, for keeping on disk. */
    @NonNull
    public String toVtt() {
        StringBuilder out = new StringBuilder("WEBVTT\n\n");
        for (Utterance utterance : utterances) {
            List<Word> words = utterance.words;
            out.append(time(words.get(0).startMs)).append(" --> ")
                    .append(time(words.get(words.size() - 1).endMs)).append('\n')
                    .append(textOf(words)).append("\n\n");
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
