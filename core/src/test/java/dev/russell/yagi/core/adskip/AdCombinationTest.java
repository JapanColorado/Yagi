package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.russell.yagi.model.feed.AdSegment;

public class AdCombinationTest {

    private static final List<AdSegment> NONE = Collections.emptyList();

    private static List<AdSegment> spliced(long start, long end, float confidence) {
        return Collections.singletonList(
                new AdSegment(7, start, end, AdSegment.Source.SPLICED, confidence));
    }

    /** Two words a second for ten minutes, all with the same score, and the given reads. */
    private static AdReader.Reading reading(float score, long... reads) {
        List<AdReader.Word> words = new ArrayList<>();
        float[] scores = new float[1200];
        for (int i = 0; i < scores.length; i++) {
            words.add(new AdReader.Word("w", i * 500L, i * 500L + 400));
            scores[i] = score;
        }
        List<AdReader.Read> list = new ArrayList<>();
        for (int i = 0; i < reads.length; i += 2) {
            list.add(new AdReader.Read(reads[i], reads[i + 1], 0.8f));
        }
        return new AdReader.Reading(list, words, scores);
    }

    private static String times(List<AdSegment> segments) {
        StringBuilder out = new StringBuilder();
        for (AdSegment segment : segments) {
            out.append(segment.getSource().name().charAt(0)).append(segment.getStartMs() / 1000)
                    .append('-').append(segment.getEndMs() / 1000).append(' ');
        }
        return out.toString().trim();
    }

    @Test
    public void aReadElsewhereIsAdded() {
        assertEquals("S100-160 T300-360", times(AdCombination.combine(NONE,
                spliced(100_000, 160_000, 0.97f), reading(5, 300_000, 360_000), 7)));
    }

    @Test
    public void whatSticksOutBesideASeamMustBeLong() {
        assertEquals("S100-160", times(AdCombination.combine(NONE,
                spliced(100_000, 160_000, 0.97f), reading(5, 95_000, 168_000), 7)));
        assertEquals("S100-160 T160-190", times(AdCombination.combine(NONE,
                spliced(100_000, 160_000, 0.97f), reading(5, 95_000, 190_000), 7)));
    }

    @Test
    public void chaptersCountLikeSeams() {
        List<AdSegment> chapters = Collections.singletonList(
                new AdSegment(7, 300_000, 360_000, AdSegment.Source.CHAPTER, 1));
        assertEquals("C300-360", times(AdCombination.combine(chapters, NONE,
                reading(-5, 302_000, 366_000), 7)));
    }

    @Test
    public void uncertainSeamsAreLeftOut() {
        assertTrue(AdCombination.combine(NONE, spliced(100_000, 104_000, 0.5f), null, 7).isEmpty());
    }

    @Test
    public void theWordsOverruleADoubtfulOpeningOnly() {
        assertTrue(AdCombination.combine(NONE, spliced(0, 60_000, 0.8f), reading(-5), 7).isEmpty());
        assertEquals("reads like an ad", 1, AdCombination.combine(NONE,
                spliced(0, 60_000, 0.8f), reading(5), 7).size());
        assertEquals("the file is sure", 1, AdCombination.combine(NONE,
                spliced(0, 50_000, 0.95f), reading(-5), 7).size());
        assertEquals("not at the start", 1, AdCombination.combine(NONE,
                spliced(100_000, 150_000, 0.8f), reading(-5), 7).size());
        assertEquals("too few words", 1, AdCombination.combine(NONE,
                spliced(0, 15_000, 0.8f), reading(-5), 7).size());
        assertEquals("no words", 1, AdCombination.combine(NONE,
                spliced(0, 60_000, 0.8f), null, 7).size());
    }

    @Test
    public void aPieceWithMinutesOfShowGivesWayToTheReads() {
        assertTrue(AdCombination.combine(NONE, spliced(100_000, 400_000, 0.97f), reading(-5), 7)
                .isEmpty());
        assertEquals("T100-130", times(AdCombination.combine(NONE,
                spliced(100_000, 400_000, 0.97f), reading(-5, 100_000, 130_000), 7)));
        assertEquals("S100-400", times(AdCombination.combine(NONE,
                spliced(100_000, 400_000, 0.97f), reading(5), 7)));
    }

    @Test
    public void showIsMeasuredBetweenTheAds() {
        List<AdReader.Word> words = new ArrayList<>();
        float[] scores = new float[1200];
        for (int i = 0; i < scores.length; i++) {
            words.add(new AdReader.Word("w", i * 500L, i * 500L + 400));
            scores[i] = i >= 400 && i < 600 ? -8 : 8;
        }
        AdReader.Reading reading =
                new AdReader.Reading(Collections.<AdReader.Read>emptyList(), words, scores);
        assertEquals(100_000, reading.longestShowMs(100_000, 500_000), 2_000);
        assertEquals(40_000, reading.longestShowMs(260_000, 500_000), 2_000);
        assertEquals("too few words", 0, reading.longestShowMs(280_000, 500_000));
        assertEquals(0, reading.longestShowMs(320_000, 500_000));
    }

    // ------------------------------------------------------- whether to listen to a download

    private static AdSegment of(AdSegment.Source source, long start, long end, float confidence) {
        return new AdSegment(7, start, end, source, confidence);
    }

    @Test
    public void aBreakBetweenSeamsOrAnAdChapterIsEnough() {
        List<AdSegment> none = Collections.emptyList();
        assertTrue(AdCombination.isEnough(none, Collections.singletonList(
                of(AdSegment.Source.SPLICED, 600_000, 660_000, 0.9f))));
        assertTrue(AdCombination.isEnough(Collections.singletonList(
                of(AdSegment.Source.CHAPTER, 600_000, 660_000, 1f)), none));
        assertFalse(AdCombination.isEnough(none, none));
        assertFalse("too weak to be skipped", AdCombination.isEnough(none, Collections.singletonList(
                of(AdSegment.Source.SPLICED, 600_000, 660_000, 0.5f))));
    }

    @Test
    public void aFirstPieceThatMayBeTheOpeningIsNotEnough() {
        AdSegment certain = of(AdSegment.Source.SPLICED, 600_000, 660_000, 0.95f);
        assertFalse(AdCombination.isEnough(Collections.<AdSegment>emptyList(), Arrays.asList(
                of(AdSegment.Source.SPLICED, 0, 60_000, AdCombination.MAY_BE_OPENING), certain)));
        assertTrue(AdCombination.isEnough(Collections.<AdSegment>emptyList(), Arrays.asList(
                of(AdSegment.Source.SPLICED, 0, 60_000, 0.95f), certain)));
    }
}
