package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.russell.yagi.model.feed.AdSegment;

/** {@link AdAnalysisWorker#keepSwitchedOff}: what the listener switched off survives a re-analysis. */
public class AdAnalysisWorkerTest {

    private static final long ITEM = 9L;

    private static AdSegment segment(long start, long end, AdSegment.Source source, boolean enabled) {
        AdSegment segment = new AdSegment(ITEM, start, end, source, 0.9f);
        segment.setEnabled(enabled);
        return segment;
    }

    @Test
    public void sameRangeOfSameSourceStaysOff() {
        List<AdSegment> stored = Arrays.asList(
                segment(10_000, 70_000, AdSegment.Source.DETECTED, false),
                segment(100_000, 160_000, AdSegment.Source.CHAPTER, true));
        List<AdSegment> fresh = Arrays.asList(
                segment(10_000, 70_000, AdSegment.Source.DETECTED, true),
                segment(100_000, 160_000, AdSegment.Source.CHAPTER, true));

        AdAnalysisWorker.keepSwitchedOff(stored, fresh);

        assertFalse(fresh.get(0).isEnabled());
        assertTrue(fresh.get(1).isEnabled());
    }

    @Test
    public void otherRangeOrOtherSourceIsNotSwitchedOff() {
        List<AdSegment> stored = Collections.singletonList(
                segment(10_000, 70_000, AdSegment.Source.DETECTED, false));
        List<AdSegment> fresh = Arrays.asList(
                segment(10_000, 71_000, AdSegment.Source.DETECTED, true),
                segment(10_000, 70_000, AdSegment.Source.TRANSCRIPT, true));

        AdAnalysisWorker.keepSwitchedOff(stored, fresh);

        assertTrue(fresh.get(0).isEnabled());
        assertTrue(fresh.get(1).isEnabled());
    }

    @Test
    public void aDeletedSegmentDoesNotComeBackEvenSlightlyMoved() {
        List<AdSegment> dismissed = Collections.singletonList(
                segment(10_000, 70_000, AdSegment.Source.DISMISSED, false));
        AdSegment again = segment(11_500, 69_000, AdSegment.Source.DETECTED, true);
        AdSegment fromTranscript = segment(10_000, 70_000, AdSegment.Source.TRANSCRIPT, true);
        AdSegment elsewhere = segment(300_000, 360_000, AdSegment.Source.DETECTED, true);
        AdSegment barelyTouching = segment(65_000, 130_000, AdSegment.Source.DETECTED, true);

        List<AdSegment> kept = AdAnalysisWorker.withoutDismissed(dismissed,
                Arrays.asList(again, fromTranscript, elsewhere, barelyTouching));

        assertEquals(Arrays.asList(elsewhere, barelyTouching), kept);
    }
}
