package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How much advertising vocabulary each transcript line holds ("sponsored", "dot com", "code",
 * "free trial", ...). {@link TranscriptAdFusion} uses it to vet the audio detector's segments
 * after the phone's reading: music under talk that never sounds like an ad is a show's own bit
 * (games, sketches, theme music), and is discounted far more than a bed under ad talk the
 * heuristic could not place.
 *
 * <p>The word list is deliberately loose: it only has to separate ad talk from conversation
 * across a few lines, not find reads by itself. Pure Java.
 */
public final class AdTalk {

    /** Fewer ad words than this in a detection's lines count as no ad talk. */
    public static final int MIN_WORDS = 2;
    /**
     * And at least this many a minute: a few minutes of conversation always use a word or two of
     * the list ("save", "order"), an ad uses several a minute. Halved the non-ad time the
     * detector skipped after the phone's reading at the same breaks found (docs/AD_SKIP_TUNING.md).
     */
    public static final float MIN_WORDS_PER_MINUTE = 1.5f;

    private static final Pattern AD_WORDS = Pattern.compile("\\b(?:sponsor\\w*|brought to you"
            + "|support for|supported by|dot com|dot co|dot org|slash|promo|code|percent off"
            + "|free trial|offer|visit|learn more|sign up|download|terms|shipping|subscription"
            + "|subscribe|order|discount|get started|for free|save|deal|app store|apply|insurance"
            + "|card|wherever you get (?:your )?podcasts)\\b");

    @NonNull
    private final long[] starts;
    @NonNull
    private final long[] ends;
    @NonNull
    private final int[] words;

    private AdTalk(@NonNull long[] starts, @NonNull long[] ends, @NonNull int[] words) {
        this.starts = starts;
        this.ends = ends;
        this.words = words;
    }

    @NonNull
    public static AdTalk of(@NonNull List<TranscriptLine> lines) {
        int n = lines.size();
        long[] starts = new long[n];
        long[] ends = new long[n];
        int[] words = new int[n];
        for (int i = 0; i < n; i++) {
            TranscriptLine line = lines.get(i);
            starts[i] = line.getStartMs();
            ends[i] = line.getEndMs();
            words[i] = count(TranscriptAdHeuristic.normalize(line.getText()));
        }
        return new AdTalk(starts, ends, words);
    }

    static int count(@NonNull String normalized) {
        Matcher m = AD_WORDS.matcher(normalized);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    /** Ad words in the lines that overlap {@code [startMs, endMs)}. */
    public int wordsIn(long startMs, long endMs) {
        int n = 0;
        for (int i = 0; i < starts.length; i++) {
            if (starts[i] < endMs && ends[i] > startMs) {
                n += words[i];
            }
        }
        return n;
    }

    /**
     * Whether the stretch sounds like an ad by its words: {@link #MIN_WORDS} of them, and
     * {@link #MIN_WORDS_PER_MINUTE} over its length.
     */
    public boolean isAdTalk(long startMs, long endMs) {
        int needed = Math.max(MIN_WORDS,
                (int) Math.ceil((endMs - startMs) / 60_000f * MIN_WORDS_PER_MINUTE));
        return wordsIn(startMs, endMs) >= needed;
    }
}
