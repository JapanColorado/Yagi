package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.Chapter;

/**
 * Reads the episode's chapter list and turns ad-labelled chapters into {@link AdSegment}s.
 *
 * <p>This is the cheap, exact half of ad detection: when a publisher bothers to title a chapter
 * "Sponsor" or "Mid-roll", there is nothing to infer. Such segments carry a confidence of 1 and, in
 * {@link AdSegmentMerger}, override anything the audio analysis guessed in the same range.
 *
 * <p>The difficulty is telling a label from a topic. "Durex Ad", "Ad: Durex" and "Ad break" are
 * labels; "Dr Amir Breaks Down Attachment Styles", "Create the Ads" and "A commercial roastery" are
 * what the show is about, and skipping those loses minutes of it. So "sponsor" counts anywhere, but
 * the other words count only where a label puts them: the whole title, in front of a colon or dash,
 * or at the end of a title that does not read like a phrase. The rules were made against the 447
 * titles containing any of these words in the chapters of 392 episodes (150 podcasts).
 */
public final class ChapterAdMatcher {

    /**
     * A chapter that runs longer than this does not say how long its ads are. Some files mark where
     * the ad slots of the original recording were, and then the "ad break" chapter runs on over the
     * show until the next slot. Of 573 labelled chapters 98 % were shorter than 5.5 minutes.
     */
    static final long MAX_AD_CHAPTER_MS = 7 * 60_000L;

    /** Words that make a label wherever they stand. */
    private static final Pattern SURE = Pattern.compile(
            "\\b(?:sponsors?|sponsored(?! content)|sponsorship by|brought to you by"
                    + "|(?:mid|pre|post)-?rolls?"
                    + "|(?:ads?|adverts?|advertising|advertisement|promo|promotional|commercial"
                    + "|sponsorship) (?:breaks?|reads?|spots?|messages?|segments?))\\b"
                    + "|[(\\[]ad[)\\]]",
            Pattern.CASE_INSENSITIVE);

    private static final String AD_WORD =
            "(?:ads?|adverts?|advertising|advertisements?|sponsorships?|promos?|promotions?"
                    + "|commercials?)";

    /** "Ad", "Ads 2", "Promo: ...", "Ad - ...", but not "Ads for selling" or "ADS-B". */
    private static final Pattern LEADING = Pattern.compile(
            "^\\W*" + AD_WORD + "(?:\\W*$|\\W*\\d+\\b|\\s*[:|(\\[/]|\\s+[-\u2013\u2014]\\s)",
            Pattern.CASE_INSENSITIVE);

    /** "Durex Ad", when {@link #PHRASE} finds nothing. */
    private static final Pattern TRAILING = Pattern.compile(
            "\\b" + AD_WORD + "\\W*(?:\\d+\\W*)?$", Pattern.CASE_INSENSITIVE);

    /** Words and signs of a title that talks about something: "Create the Ads". */
    private static final Pattern PHRASE = Pattern.compile(
            "\\b(?:the|an?|for|in|of|to|on|with|or|is|are|vs|from|about|how|why|what|when|who"
                    + "|his|her|their|our|your|my|its|using|social|paid|online|digital|facebook"
                    + "|google|tv)\\b|[?(\"\u201c]",
            Pattern.CASE_INSENSITIVE);

    /** "Break", "Short break", "Break 2", but not "Back from break". */
    private static final Pattern BREAK = Pattern.compile(
            "^\\W*(?:(?:a|short|quick|music|station) )*breaks?\\W*(?:\\d+\\W*)?$",
            Pattern.CASE_INSENSITIVE);

    private ChapterAdMatcher() {
    }

    /** True when a chapter title names an ad break. Null and blank titles are never ads. */
    public static boolean isAdTitle(@Nullable String title) {
        if (title == null || title.trim().isEmpty()) {
            return false;
        }
        return SURE.matcher(title).find()
                || LEADING.matcher(title).find()
                || BREAK.matcher(title).find()
                || TRAILING.matcher(title).find() && !PHRASE.matcher(title).find();
    }

    /**
     * Converts ad-labelled chapters into segments.
     *
     * <p>Each segment runs from its chapter's start to the start of the next chapter, or to the end
     * of the episode for the last one. Chapters have no declared length in any feed format, so the
     * next start is the only end available. Chapters longer than {@link #MAX_AD_CHAPTER_MS} give no
     * segment.
     *
     * @param chapters   the episode's chapters; need not be sorted, a sorted copy is taken.
     * @param durationMs episode duration, used as the end of the final chapter. Values that are not
     *                   positive mean "unknown", and a trailing ad chapter is then skipped because
     *                   its end cannot be established.
     * @param feedItemId stamped onto every returned segment.
     * @return segments with Source.CHAPTER and confidence 1, sorted by start.
     */
    @NonNull
    public static List<AdSegment> match(@Nullable List<Chapter> chapters, long durationMs,
                                        long feedItemId) {
        if (chapters == null || chapters.isEmpty()) {
            return Collections.emptyList();
        }
        List<Chapter> sorted = new ArrayList<>(chapters.size());
        for (Chapter chapter : chapters) {
            if (chapter != null && chapter.getStart() >= 0) {
                sorted.add(chapter);
            }
        }
        Collections.sort(sorted, new Comparator<Chapter>() {
            @Override
            public int compare(Chapter a, Chapter b) {
                return Long.compare(a.getStart(), b.getStart());
            }
        });

        List<AdSegment> out = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            Chapter chapter = sorted.get(i);
            if (!isAdTitle(chapter.getTitle())) {
                continue;
            }
            long start = chapter.getStart();
            long end;
            if (i + 1 < sorted.size()) {
                end = sorted.get(i + 1).getStart();
            } else if (durationMs > 0) {
                end = durationMs;
            } else {
                continue;
            }
            if (durationMs > 0) {
                end = Math.min(end, durationMs);
            }
            if (end > start && end - start <= MAX_AD_CHAPTER_MS) {
                out.add(new AdSegment(feedItemId, start, end, AdSegment.Source.CHAPTER, 1f));
            }
        }
        return out;
    }
}
