package dev.russell.yagi.core.service.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.russell.yagi.model.feed.AdSegment;

/**
 * Plain JUnit tests for the pure decision logic of {@link PlaybackServiceAdSkipper}: which
 * segment (if any) a given playback position should skip, and where a skip lands.
 */
public class PlaybackServiceAdSkipperTest {

    private static final float MEDIUM_CONFIDENCE = 0.60f;
    private static final long ITEM_ID = 42;
    /** The default "Wait before skipping". */
    private static final long DELAY_MS = 3000;
    private static final long MARGIN = PlaybackServiceAdSkipper.END_MARGIN_MS;

    private final SuppressedRanges suppressed = new SuppressedRanges();

    private static AdSegment segment(long id, long startMs, long endMs, AdSegment.Source source,
                                     float confidence) {
        return new AdSegment(id, ITEM_ID, startMs, endMs, source, confidence, true);
    }

    private static AdSegment detected(long id, long startMs, long endMs, float confidence) {
        return segment(id, startMs, endMs, AdSegment.Source.DETECTED, confidence);
    }

    private static List<AdSegment> list(AdSegment... segments) {
        return new ArrayList<>(Arrays.asList(segments));
    }

    /** The decision when playback did not run on from anywhere before {@code positionMs}. */
    private static AdSegment findSegmentToSkip(List<AdSegment> segments, SuppressedRanges suppressed,
                                               long positionMs, float speed, float minConfidence,
                                               long delayMs) {
        return PlaybackServiceAdSkipper.findSegmentToSkip(segments, suppressed, positionMs, positionMs,
                speed, minConfidence, delayMs);
    }

    /** The decision when playback ran on from {@code playedFromMs} to {@code positionMs}. */
    private AdSegment findPlayingFrom(long playedFromMs, long positionMs, AdSegment... segments) {
        return PlaybackServiceAdSkipper.findSegmentToSkip(list(segments), suppressed, positionMs,
                playedFromMs, 1f, MEDIUM_CONFIDENCE, DELAY_MS);
    }

    // ------------------------------------------------------------ entering a segment

    @Test
    public void playingIntoASegmentSkipsItOnceTheLeadInIsOver() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        AdSegment found = findSegmentToSkip(
                list(ad), suppressed, 63_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS);
        assertSame(ad, found);
    }

    @Test
    public void theLeadInPlaysWithoutSuppressingTheSegment() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        assertNull(findSegmentToSkip(
                list(ad), suppressed, 60_000, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
        assertNull(findSegmentToSkip(
                list(ad), suppressed, 62_900, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
        assertTrue(suppressed.isEmpty());
        // Exactly the delay in, the skip is due.
        assertSame(ad, findSegmentToSkip(list(ad), suppressed,
                60_000 + DELAY_MS, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    @Test
    public void theEntryWindowGrowsWithThePlaybackSpeed() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        // 4.5 s after the skip was due: outside the window at 1x, inside it at 2x.
        assertNull(findSegmentToSkip(
                list(ad), new SuppressedRanges(), 67_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
        assertSame(ad, findSegmentToSkip(
                list(ad), new SuppressedRanges(), 67_500, 2f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    @Test
    public void anUnknownSpeedIsTreatedAsNormalSpeed() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        assertSame(ad, findSegmentToSkip(
                list(ad), suppressed, 65_000, 0f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    // ------------------------------------------------------------- the chosen delay

    private AdSegment find(AdSegment ad, long positionMs, long delayMs) {
        return findSegmentToSkip(
                list(ad), suppressed, positionMs, 1f, MEDIUM_CONFIDENCE, delayMs);
    }

    @Test
    public void withoutADelayTheSkipIsDueAsSoonAsTheSegmentStarts() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        assertNull(find(ad, 59_999, 0));
        assertSame(ad, find(ad, 60_000, 0));
        // The ticker may come up to a second (of wall-clock time) later.
        assertSame(ad, find(ad, 60_990, 0));
    }

    @Test
    public void aLongerDelayPlaysMoreOfTheAdFirst() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        assertNull(find(ad, 64_900, 5000));
        assertTrue(suppressed.isEmpty());
        assertSame(ad, find(ad, 65_000, 5000));
    }

    @Test
    public void theEntryWindowStartsWhenTheDelayIsOver() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        assertSame(ad, find(ad, 63_000, 0));
        assertSame(ad, find(ad, 68_000, 5000));
        assertTrue(suppressed.isEmpty());
        assertNull(find(ad, 63_100, 0));
        assertTrue(suppressed.covers(ad));
    }

    @Test
    public void theDelayDecidesHowShortASkippedSegmentMayBe() {
        // At least 3 s must be left between the delay and the 3 s at the end.
        assertTrue(PlaybackServiceAdSkipper.isLongEnoughToSkip(detected(1, 0, 6_000, 0.9f), 0));
        assertFalse(PlaybackServiceAdSkipper.isLongEnoughToSkip(detected(1, 0, 5_999, 0.9f), 0));
        assertTrue(PlaybackServiceAdSkipper.isLongEnoughToSkip(detected(1, 0, 11_000, 0.9f), 5000));
        assertFalse(PlaybackServiceAdSkipper.isLongEnoughToSkip(detected(1, 0, 10_999, 0.9f), 5000));
    }

    // ---------------------------------------------------------- seeking into a segment

    @Test
    public void seekingIntoTheMiddleOfASegmentSuppressesItInsteadOfSkipping() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        assertNull(findSegmentToSkip(
                list(ad), suppressed, 90_000, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
        assertTrue(suppressed.covers(ad));

        // ... and it stays suppressed even once playback reaches its start window again.
        assertNull(findSegmentToSkip(
                list(ad), suppressed, 63_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    @Test
    public void anAlreadySuppressedSegmentIsNeverSkipped() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        suppressed.add(ad);
        assertNull(findSegmentToSkip(
                list(ad), suppressed, 63_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    // ------------------------------------------------------------- filters

    @Test
    public void aDisabledSegmentIsIgnoredAndNotEvenSuppressed() {
        AdSegment ad = new AdSegment(1, ITEM_ID, 60_000, 120_000,
                AdSegment.Source.DETECTED, 0.9f, false);
        assertNull(findSegmentToSkip(
                list(ad), suppressed, 63_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
        assertNull(findSegmentToSkip(
                list(ad), suppressed, 90_000, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
        assertFalse(suppressed.covers(ad));
    }

    @Test
    public void aDetectedSegmentBelowTheThresholdIsIgnored() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.5f);
        assertNull(findSegmentToSkip(
                list(ad), suppressed, 63_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
        assertFalse(suppressed.covers(ad));

        // The same segment skips once the user raises the sensitivity.
        assertSame(ad, findSegmentToSkip(
                list(ad), suppressed, 63_500, 1f, 0.45f, DELAY_MS));
    }

    @Test
    public void chapterAndManualSegmentsSkipRegardlessOfTheThreshold() {
        AdSegment chapter = segment(1, 60_000, 120_000, AdSegment.Source.CHAPTER, 0f);
        assertSame(chapter, findSegmentToSkip(
                list(chapter), new SuppressedRanges(), 63_500, 1f, 0.99f, DELAY_MS));

        AdSegment manual = segment(2, 60_000, 120_000, AdSegment.Source.MANUAL, 0f);
        assertSame(manual, findSegmentToSkip(
                list(manual), new SuppressedRanges(), 63_500, 1f, 0.99f, DELAY_MS));
    }

    @Test
    public void aSegmentTooShortForBothMarginsPlays() {
        // 8 s: the two 3 s margins would leave a 2 s jump.
        AdSegment shortAd = detected(1, 60_000, 68_000, 0.9f);
        assertFalse(PlaybackServiceAdSkipper.isLongEnoughToSkip(shortAd, DELAY_MS));
        assertNull(findSegmentToSkip(
                list(shortAd), suppressed, 63_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
        assertTrue(suppressed.isEmpty());

        assertTrue(PlaybackServiceAdSkipper.isLongEnoughToSkip(detected(2, 60_000, 69_000, 0.9f), DELAY_MS));
    }

    @Test
    public void aPositionOutsideEverySegmentSkipsNothing() {
        assertNull(findSegmentToSkip(
                list(detected(1, 60_000, 120_000, 0.9f)), suppressed, 10_000, 1f,
                MEDIUM_CONFIDENCE, DELAY_MS));
        assertNull(findSegmentToSkip(
                Collections.emptyList(), suppressed, 10_000, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    @Test
    public void theSegmentContainingThePositionIsPickedOutOfSeveral() {
        AdSegment first = detected(1, 10_000, 20_000, 0.9f);
        AdSegment second = detected(2, 60_000, 120_000, 0.9f);
        assertSame(second, findSegmentToSkip(
                list(first, second), suppressed, 63_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    // ------------------------------------------------------------- the skip target

    @Test
    public void theTargetLandsTheMarginBeforeTheEndOfTheSegment() {
        assertEquals(117_000,
                PlaybackServiceAdSkipper.skipTarget(120_000, MARGIN, 3_600_000));
    }

    @Test
    public void theTargetNeverGetsWithinASecondOfTheEndOfTheEpisode() {
        assertEquals(119_000,
                PlaybackServiceAdSkipper.skipTarget(125_000, MARGIN, 120_000));
    }

    @Test
    public void anUnknownDurationDoesNotClampTheTarget() {
        assertEquals(117_000,
                PlaybackServiceAdSkipper.skipTarget(120_000, MARGIN, 0));
    }

    @Test
    public void theSkipButtonLandsTheMarginBeforeTheEnd() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        assertEquals(117_000, PlaybackServiceAdSkipper.manualSkipTarget(ad.getEndMs(), MARGIN,
                60_500, 3_600_000));
    }

    @Test
    public void theSkipButtonInsideTheClosingMarginGoesToTheEnd() {
        AdSegment ad = detected(1, 60_000, 120_000, 0.9f);
        assertEquals(120_000, PlaybackServiceAdSkipper.manualSkipTarget(ad.getEndMs(), MARGIN,
                118_000, 3_600_000));
        assertEquals(119_000, PlaybackServiceAdSkipper.manualSkipTarget(ad.getEndMs(), MARGIN,
                118_000, 120_000));
    }

    @Test
    public void aSegmentReachingTheEndOfTheEpisodeIsRecognised() {
        assertTrue(PlaybackServiceAdSkipper.runsToEndOfEpisode(
                120_000, 120_000));
        assertTrue(PlaybackServiceAdSkipper.runsToEndOfEpisode(
                119_500, 120_000));
        assertFalse(PlaybackServiceAdSkipper.runsToEndOfEpisode(
                110_000, 120_000));
        // An unknown duration can never be "the end".
        assertFalse(PlaybackServiceAdSkipper.runsToEndOfEpisode(
                120_000, 0));
    }

    // ------------------------------------------------------------ implausible segments

    @Test
    public void aGuessedSegmentOverMostOfTheEpisodeIsNotSkipped() {
        long hour = 3_600_000;
        assertTrue(PlaybackServiceAdSkipper.isImplausiblyLong(detected(1, 0, hour, 1f), hour));
        assertTrue(PlaybackServiceAdSkipper.isImplausiblyLong(
                segment(2, 60_000, hour - 60_000, AdSegment.Source.TRANSCRIPT, 1f), hour));
        assertTrue(PlaybackServiceAdSkipper.isImplausiblyLong(
                segment(3, 0, hour / 2 + 1, AdSegment.Source.SELF_PROMO, 1f), hour));
    }

    @Test
    public void ordinaryAdBreaksAndTheUsersOwnSegmentsStaySkippable() {
        long hour = 3_600_000;
        assertFalse(PlaybackServiceAdSkipper.isImplausiblyLong(detected(1, 0, 120_000, 1f), hour));
        assertFalse(PlaybackServiceAdSkipper.isImplausiblyLong(detected(2, 0, hour / 2, 1f), hour));
        assertFalse(PlaybackServiceAdSkipper.isImplausiblyLong(
                segment(3, 0, hour, AdSegment.Source.MANUAL, 1f), hour));
        assertFalse(PlaybackServiceAdSkipper.isImplausiblyLong(
                segment(4, 0, hour, AdSegment.Source.CHAPTER, 1f), hour));
        // an unknown duration proves nothing
        assertFalse(PlaybackServiceAdSkipper.isImplausiblyLong(detected(5, 0, hour, 1f), 0));
    }

    @Test
    public void aSkipLandsRightAtASeam() {
        AdSegment guess = detected(1, 60_000, 118_000, 0.9f);
        AdSegment seam = segment(2, 60_000, 120_000, AdSegment.Source.SPLICED, 0.95f);
        long margin = PlaybackServiceAdSkipper.endMargin(list(guess, seam), 120_000);
        assertEquals(PlaybackServiceAdSkipper.SPLICED_END_MARGIN_MS, margin);
        assertEquals(119_700, PlaybackServiceAdSkipper.skipTarget(120_000, margin, 3_600_000));
        assertEquals("a break that a guess ends keeps the wide margin",
                MARGIN, PlaybackServiceAdSkipper.endMargin(list(guess, seam), 118_000));
        assertTrue(PlaybackServiceAdSkipper.isLongEnoughToSkip(
                segment(3, 0, 6_300, AdSegment.Source.SPLICED, 0.95f), DELAY_MS));
    }

    // ------------------------------------------------------------- breaks of several segments

    @Test
    public void overlappingAndBackToBackSegmentsAreSkippedAsOneBreak() {
        AdSegment first = detected(1, 60_000, 120_000, 0.9f);
        AdSegment overlapping = segment(2, 100_000, 150_000, AdSegment.Source.TRANSCRIPT, 0.9f);
        AdSegment next = segment(3, 154_000, 190_000, AdSegment.Source.CHAPTER, 1f);
        AdSegment later = detected(4, 300_000, 360_000, 0.9f);
        assertEquals(190_000, PlaybackServiceAdSkipper.chainEnd(
                list(first, overlapping, next, later), first, MEDIUM_CONFIDENCE));
    }

    @Test
    public void aBreakIsNotExtendedBySegmentsThatWouldNotBeSkipped() {
        AdSegment first = detected(1, 60_000, 120_000, 0.9f);
        AdSegment unsure = detected(2, 110_000, 200_000, 0.3f);
        AdSegment off = new AdSegment(3, ITEM_ID, 115_000, 220_000, AdSegment.Source.DETECTED,
                0.9f, false);
        assertEquals(120_000, PlaybackServiceAdSkipper.chainEnd(
                list(first, unsure, off), first, MEDIUM_CONFIDENCE));
    }

    @Test
    public void undoingOneSegmentOfABreakKeepsTheOthersFromSkippingAgain() {
        AdSegment detectedAd = detected(1, 60_000, 120_000, 0.9f);
        AdSegment transcriptAd = segment(2, 62_000, 118_000, AdSegment.Source.TRANSCRIPT, 0.9f);
        // The break was skipped from 63.5 s and then undone: its whole stretch is suppressed.
        suppressed.add(60_000, 120_000);
        assertNull(findSegmentToSkip(
                list(detectedAd, transcriptAd), suppressed, 65_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    @Test
    public void suppressionSurvivesSegmentsBeingReplacedWithNewIds() {
        suppressed.add(detected(1, 60_000, 120_000, 0.9f));
        AdSegment reanalysed = detected(77, 61_000, 121_000, 0.9f);
        assertNull(findSegmentToSkip(
                list(reanalysed), suppressed, 64_500, 1f, MEDIUM_CONFIDENCE, DELAY_MS));
    }

    // ----------------------------------------------------------------- rewind as undo

    private static PlaybackServiceAdSkipper.Skip skip() {
        // Skipped at 63.5 s to 117 s, ten seconds of uptime in.
        return new PlaybackServiceAdSkipper.Skip(ITEM_ID, 63_500, 117_000, 60_000, 120_000, 10_000);
    }

    @Test
    public void rewindingIntoTheSkippedStretchGoesBackToWhereTheSkipHappened() {
        assertEquals(63_500, PlaybackServiceAdSkipper.undoTarget(
                skip(), ITEM_ID, 125_000, 110_000, 20_000));
    }

    @Test
    public void rewindingLongAfterTheSkipIsAnOrdinaryRewind() {
        assertEquals(110_000, PlaybackServiceAdSkipper.undoTarget(
                skip(), ITEM_ID, 125_000, 110_000,
                10_000 + PlaybackServiceAdSkipper.UNDO_WINDOW_MS + 1));
    }

    @Test
    public void seekingBehindTheAdOrForwardIsLeftAlone() {
        // to before the ad: the listener wants that, not the ad
        assertEquals(30_000, PlaybackServiceAdSkipper.undoTarget(
                skip(), ITEM_ID, 125_000, 30_000, 20_000));
        // forward
        assertEquals(140_000, PlaybackServiceAdSkipper.undoTarget(
                skip(), ITEM_ID, 125_000, 140_000, 20_000));
        // another episode
        assertEquals(110_000, PlaybackServiceAdSkipper.undoTarget(
                skip(), ITEM_ID + 1, 125_000, 110_000, 20_000));
        // nothing to undo
        assertEquals(110_000, PlaybackServiceAdSkipper.undoTarget(
                null, ITEM_ID, 125_000, 110_000, 20_000));
    }

    // ------------------------------------------- ads found while they are already playing

    @Test
    public void aBreakFoundWhilePlaybackIsInItIsSkipped() {
        AdSegment opening = segment(1, 0, 60_000, AdSegment.Source.SPLICED, 0.95f);
        assertNull("the lead-in still plays", findPlayingFrom(1_000, 2_000, opening));
        assertSame(opening, findPlayingFrom(1_000, 12_000, opening));
        assertNull("over", findPlayingFrom(1_000, 61_000, opening));
        assertTrue(suppressed.isEmpty());
    }

    @Test
    public void aLateTickStillSkipsWhatPlaybackRanInto() {
        // The phone was busy (transcribing, say) and the ticker came 20 s late.
        AdSegment ad = segment(1, 600_000, 660_000, AdSegment.Source.SPLICED, 0.95f);
        assertSame(ad, findPlayingFrom(1_000, 623_000, ad));
    }

    @Test
    public void aListenerWhoSeekedIntoABreakBeforeItWasFoundHearsIt() {
        AdSegment ad = segment(1, 600_000, 660_000, AdSegment.Source.SPLICED, 0.95f);
        assertNull(findPlayingFrom(620_000, 625_000, ad));
        assertTrue(suppressed.covers(ad));
        assertFalse("not looked yet", PlaybackServiceAdSkipper.playedInto(ad, -1));
    }

    @Test
    public void aGuessTooWeakToSkipDoesNotHideASureBreakFoundLater() {
        AdSegment guess = detected(1, 599_000, 655_000, 0.3f);
        AdSegment ad = segment(2, 600_000, 660_000, AdSegment.Source.SPLICED, 0.95f);
        assertNull(findPlayingFrom(1_000, 620_000, guess));
        assertSame(ad, findPlayingFrom(1_000, 625_000, guess, ad));
    }

    @Test
    public void anUndoneBreakIsNotSkippedLate() {
        AdSegment ad = segment(1, 0, 60_000, AdSegment.Source.SPLICED, 0.95f);
        suppressed.add(ad);
        assertNull(findPlayingFrom(1_000, 12_000, ad));
    }

    @Test
    public void theEndOfASkippedBreakIsNotTakenForASeekIntoIt() {
        // Skipped to 117 s of a break that ends at 120 s.
        assertTrue(PlaybackServiceAdSkipper.isTailOfSkip(skip(), 117_000));
        assertTrue(PlaybackServiceAdSkipper.isTailOfSkip(skip(), 119_900));
        assertFalse(PlaybackServiceAdSkipper.isTailOfSkip(skip(), 120_000));
        assertFalse("rewound to its start", PlaybackServiceAdSkipper.isTailOfSkip(skip(), 63_500));
        assertFalse(PlaybackServiceAdSkipper.isTailOfSkip(null, 117_000));
    }

    // ------------------------------------------- a stream whose episode was downloaded meanwhile

    @Test
    public void aStreamKeepsItsOwnAdsOnceTheEpisodeIsDownloaded() {
        AdSegment inStream = segment(1, 600_000, 660_000, AdSegment.Source.SPLICED, 0.95f);
        AdSegment foundLater = segment(0, 1_800_000, 1_860_000, AdSegment.Source.SPLICED, 0.95f);
        AdSegment read = segment(2, 900_000, 930_000, AdSegment.Source.TRANSCRIPT, 0.9f);
        AdSegment inFile = segment(3, 630_000, 720_000, AdSegment.Source.SPLICED, 0.95f);
        AdSegment heardInFile = segment(4, 960_000, 990_000, AdSegment.Source.TRANSCRIPT, 0.9f);
        AdSegment marked = segment(5, 100_000, 120_000, AdSegment.Source.MANUAL, 1f);
        AdSegment chapter = segment(6, 200_000, 230_000, AdSegment.Source.CHAPTER, 1f);

        List<AdSegment> fitting = PlaybackServiceAdSkipper.fitToStream(
                list(marked, chapter, inFile, heardInFile), list(), list(inStream, read),
                list(inStream, foundLater));

        assertEquals(Arrays.asList(100_000L, 200_000L, 600_000L, 900_000L, 1_800_000L),
                starts(fitting));
    }

    @Test
    public void whatTheListenerSwitchedOffOrDeletedInAStreamStaysSo() {
        AdSegment off = new AdSegment(1, ITEM_ID, 600_000, 660_000, AdSegment.Source.SPLICED,
                0.95f, false);
        AdSegment again = segment(0, 600_000, 660_000, AdSegment.Source.SPLICED, 0.95f);
        AdSegment deleted = segment(0, 1_800_000, 1_860_000, AdSegment.Source.SPLICED, 0.95f);
        AdSegment marker = new AdSegment(2, ITEM_ID, 1_800_000, 1_860_000,
                AdSegment.Source.DISMISSED, 0.95f, false);

        List<AdSegment> fitting = PlaybackServiceAdSkipper.fitToStream(
                list(), list(marker), list(off), list(again, deleted));

        assertEquals(Collections.singletonList(600_000L), starts(fitting));
        assertFalse(fitting.get(0).isEnabled());
        assertTrue("the finder's own list is left alone", again.isEnabled());
    }

    private static List<Long> starts(List<AdSegment> segments) {
        List<Long> starts = new ArrayList<>();
        for (AdSegment segment : segments) {
            starts.add(segment.getStartMs());
        }
        return starts;
    }

    @Test
    public void tellsAJumpFromPlayingOn() {
        assertFalse(PlaybackServiceAdSkipper.isJump(10_000, 11_000, 1_000, 1f));
        assertFalse("double speed", PlaybackServiceAdSkipper.isJump(10_000, 12_100, 1_000, 2f));
        assertFalse("a late look", PlaybackServiceAdSkipper.isJump(10_000, 70_000, 60_000, 1f));
        assertFalse("buffering", PlaybackServiceAdSkipper.isJump(10_000, 10_000, 9_000, 1f));
        assertTrue("fast forward", PlaybackServiceAdSkipper.isJump(10_000, 40_000, 1_000, 1f));
        assertTrue("rewind", PlaybackServiceAdSkipper.isJump(40_000, 30_000, 1_000, 1f));
    }
}
