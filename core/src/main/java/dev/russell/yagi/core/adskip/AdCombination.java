package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import dev.russell.yagi.model.feed.AdSegment;

/**
 * Puts together what an episode's chapters, the seams in its file and the reading of its words say
 * about ads.
 *
 * <p>Chapters and seams are exact where they speak, so the reader only adds what they leave: the
 * parts of a read outside them. A part cut off beside one of them is mostly the reader's edge being
 * less exact than the seam, so it has to be long to count.
 *
 * <p>The words overrule a piece between seams in two cases. A piece that holds a long stretch of show
 * is a second recording, a reading, or an ad encoded together with minutes of talk; the reader's own
 * finds stand in for it. And a first piece of the file that nothing marks as an ad may be the show's own
 * opening, uploaded separately; {@link SpliceAdDetector} says so by a low confidence, and it is
 * dropped when nothing in its words reads like advertising. Everywhere else a piece stands whatever
 * its words are: the reader misses some short brand spots and trailers for other podcasts.
 */
public final class AdCombination {

    /** Seams less certain than this are left out, as the app's default sensitivity would. */
    static final float MIN_SPLICE_CONFIDENCE = 0.6f;
    /** {@link SpliceAdDetector}'s highest confidence in a piece that "may open the show". */
    static final float MAY_BE_OPENING = 0.8f;
    /** An opening whose most ad-like ten seconds stay below this is the show. */
    static final float NOT_AN_AD = 0.5f;
    /** Show inside a piece from which it is not taken as a whole; ads that sound like talk are shorter. */
    static final long MAX_SHOW_MS = 70_000;
    /** Shortest part of a read worth keeping beside a chapter or a seam. */
    static final long MIN_REMNANT_MS = 10_000;
    /** Shortest read worth keeping when nothing was cut off it. */
    private static final long MIN_READ_MS = 1_000;

    private AdCombination() {
    }

    /**
     * @param chapters segments of ad chapters ({@link ChapterAdMatcher#match})
     * @param spliced  segments between seams ({@link SpliceAdDetector.Result#toSegments})
     * @param reading  the words' view, or null when there are no words
     * @return all segments by start time. Chapters and seams keep their exact times and may
     *         overlap; {@link AdSegmentMerger} settles that together with the user's marks. Reads
     *         become {@link AdSegment.Source#TRANSCRIPT} segments.
     */
    @NonNull
    public static List<AdSegment> combine(@NonNull List<AdSegment> chapters,
                                          @NonNull List<AdSegment> spliced,
                                          @Nullable AdReader.Reading reading, long feedItemId) {
        List<AdSegment> out = new ArrayList<>(chapters);
        for (AdSegment segment : spliced) {
            if (segment.getConfidence() >= MIN_SPLICE_CONFIDENCE && !isOpening(segment, reading)
                    && !holdsShow(segment, reading)) {
                out.add(segment);
            }
        }
        if (reading != null) {
            List<AdSegment> exact = new ArrayList<>(out);
            for (AdReader.Read read : reading.reads) {
                for (long[] part : without(read, exact)) {
                    out.add(new AdSegment(feedItemId, part[0], part[1],
                            AdSegment.Source.TRANSCRIPT, read.confidence));
                }
            }
        }
        Collections.sort(out, new Comparator<AdSegment>() {
            @Override
            public int compare(AdSegment a, AdSegment b) {
                return Long.compare(a.getStartMs(), b.getStartMs());
            }
        });
        return out;
    }

    /**
     * Whether chapters and seams say enough about a download, so that its words need not be heard:
     * they found a break, and none of the seams is a first piece that may be the show's opening.
     * Where they found something the words add very little (docs/AD_SKIP_TUNING.md), and hearing
     * them takes minutes.
     */
    public static boolean isEnough(@NonNull List<AdSegment> chapters, @NonNull List<AdSegment> spliced) {
        boolean found = !chapters.isEmpty();
        for (AdSegment segment : spliced) {
            if (segment.getStartMs() == 0 && segment.getConfidence() <= MAY_BE_OPENING) {
                return false;
            }
            found |= segment.getConfidence() >= MIN_SPLICE_CONFIDENCE;
        }
        return found;
    }

    /** True when the words say that a doubtful first piece of the file is the show's opening. */
    static boolean isOpening(@NonNull AdSegment spliced, @Nullable AdReader.Reading reading) {
        if (reading == null || spliced.getStartMs() > 0
                || spliced.getConfidence() > MAY_BE_OPENING) {
            return false;
        }
        float peak = reading.peak(spliced.getStartMs(), spliced.getEndMs());
        return peak >= 0 && peak < NOT_AN_AD;
    }

    /** True when the words say that a good part of a piece is not an ad. */
    static boolean holdsShow(@NonNull AdSegment spliced, @Nullable AdReader.Reading reading) {
        return reading != null && reading.longestShowMs(spliced.getStartMs(), spliced.getEndMs())
                >= MAX_SHOW_MS;
    }

    /** The parts of a read outside {@code exact} that are long enough to keep. */
    private static List<long[]> without(AdReader.Read read, List<AdSegment> exact) {
        List<long[]> parts = new ArrayList<>();
        parts.add(new long[]{read.startMs, read.endMs});
        for (AdSegment segment : exact) {
            List<long[]> next = new ArrayList<>();
            for (long[] part : parts) {
                if (segment.getEndMs() <= part[0] || segment.getStartMs() >= part[1]) {
                    next.add(part);
                    continue;
                }
                next.add(new long[]{part[0], Math.min(part[1], segment.getStartMs())});
                next.add(new long[]{Math.max(part[0], segment.getEndMs()), part[1]});
            }
            parts.clear();
            for (long[] part : next) {
                boolean whole = part[0] == read.startMs && part[1] == read.endMs;
                if (part[1] - part[0] > (whole ? MIN_READ_MS : MIN_REMNANT_MS)) {
                    parts.add(part);
                }
            }
        }
        return parts;
    }
}
