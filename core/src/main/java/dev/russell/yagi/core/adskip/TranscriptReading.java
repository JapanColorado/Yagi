package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.russell.yagi.model.feed.AdSegment;

/**
 * What reading one episode's transcript produced: the ads and self-promotions found, the
 * stretch of the episode the transcript covers, and how it was read, which decides how much the
 * audio analysis is overruled ({@link TranscriptAdFusion}).
 */
public final class TranscriptReading {

    /** Read by Claude with the user's API key. */
    public static final String METHOD_CLAUDE = "claude";
    /**
     * Read on the phone the way this version of the app does: by {@link AdReader} (then
     * {@link #getWords} is there), or by {@link TranscriptAdHeuristic} where the reader cannot
     * (a language it was not trained on, or a failure that would only repeat itself).
     */
    public static final String METHOD_READER = "reader";
    /** Read on the phone by a version of the app that did not have {@link AdReader} yet. */
    public static final String METHOD_OFFLINE = "offline";
    /** The episode has no transcript that can place an ad (none, untimed, or another cut). */
    public static final String METHOD_NONE = "none";
    /**
     * The episode had no transcript and the phone listened for one but heard no words (music, or
     * a recognizer that failed). Like {@link #METHOD_NONE}, except that it is not tried again.
     */
    public static final String METHOD_NOTHING_HEARD = "unheard";

    /**
     * The download was not transcribed: its chapters or seams already showed the breaks
     * ({@link AdCombination#isEnough}). Says nothing about a stream of the episode.
     */
    public static final String METHOD_NOT_NEEDED = "unneeded";

    @NonNull
    private final String method;
    @NonNull
    private final List<AdSegment> segments;
    @Nullable
    private final long[] span;
    @Nullable
    private final AdTalk adTalk;
    @Nullable
    private final AdReader.Reading words;

    public TranscriptReading(@NonNull String method, @NonNull List<AdSegment> segments,
                             @Nullable long[] span) {
        this(method, segments, span, null);
    }

    public TranscriptReading(@NonNull String method, @NonNull List<AdSegment> segments,
                             @Nullable long[] span, @Nullable AdTalk adTalk) {
        this(method, segments, span, adTalk, null);
    }

    private TranscriptReading(@NonNull String method, @NonNull List<AdSegment> segments,
                              @Nullable long[] span, @Nullable AdTalk adTalk,
                              @Nullable AdReader.Reading words) {
        this.method = method;
        this.segments = Collections.unmodifiableList(segments);
        this.span = span;
        this.adTalk = adTalk;
        this.words = words;
    }

    /**
     * What {@link AdReader} made of the words.
     *
     * @param selfPromo the show's promotions of itself, which the reader does not look for
     */
    @NonNull
    static TranscriptReading byReader(@NonNull AdReader.Reading words,
                                      @NonNull List<AdSegment> selfPromo, @Nullable long[] span,
                                      long feedItemId) {
        List<AdSegment> segments = new ArrayList<>(selfPromo);
        for (AdReader.Read read : words.reads) {
            segments.add(new AdSegment(feedItemId, read.startMs, read.endMs,
                    AdSegment.Source.TRANSCRIPT, read.confidence));
        }
        return new TranscriptReading(METHOD_READER, segments, span, null, words);
    }

    /** No usable transcript: nothing found, and the audio analysis stands alone. */
    @NonNull
    public static TranscriptReading none() {
        return new TranscriptReading(METHOD_NONE, Collections.<AdSegment>emptyList(), null);
    }

    @NonNull
    public String getMethod() {
        return method;
    }

    /** {@link AdSegment.Source#TRANSCRIPT} and {@link AdSegment.Source#SELF_PROMO} segments. */
    @NonNull
    public List<AdSegment> getSegments() {
        return segments;
    }

    /** {start, end} of the transcript in ms, or null when there was none to read. */
    @Nullable
    public long[] getSpan() {
        return span == null ? null : span.clone();
    }

    /** The transcript's ad vocabulary, to vet audio detections with; null when not kept. */
    @Nullable
    public AdTalk getAdTalk() {
        return adTalk;
    }

    /**
     * The view {@link AdReader} has of every word, or null when it did not read the transcript.
     * With it the music-bed detector has nothing to add (docs/AD_SKIP_TUNING.md).
     */
    @Nullable
    AdReader.Reading getWords() {
        return words;
    }

    /** How the audio analysis is combined with this reading. */
    @NonNull
    public TranscriptAdFusion.Config fusionConfig() {
        return METHOD_CLAUDE.equals(method)
                ? TranscriptAdFusion.Config.claude()
                : TranscriptAdFusion.Config.offline();
    }

    /**
     * Whether an episode read with {@code done} needs no new reading when {@code wanted} is the
     * method the settings ask for now: a missing transcript stays missing, and Claude's reading
     * is at least as good as the phone's. The phone's reader takes over from its older method.
     */
    public static boolean satisfies(@Nullable String done, @Nullable String wanted) {
        if (wanted == null) {
            return true;
        }
        if (done == null) {
            return false;
        }
        return done.equals(wanted) || METHOD_NONE.equals(done) || METHOD_NOTHING_HEARD.equals(done)
                || METHOD_NOT_NEEDED.equals(done)
                || (METHOD_READER.equals(wanted) && METHOD_CLAUDE.equals(done));
    }
}
