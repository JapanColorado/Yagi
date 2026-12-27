package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import dev.russell.yagi.model.feed.AdSegment;

public class SpliceAdDetectorTest {

    private static final double FRAME_MS = 1152 * 1000.0 / 44100;

    private static SpliceAdDetector.Result detect(byte[] file) throws IOException {
        return SpliceAdDetector.detect(new ByteArrayInputStream(file), Cancellation.NEVER);
    }

    private static List<byte[]> show(long seed, int frames) {
        return new SyntheticMp3(seed).encode(frames);
    }

    private static List<byte[]> ad(long seed, double seconds) {
        return new SyntheticMp3(seed).encode(SyntheticMp3.framesIn(seconds, 44100));
    }

    private static void assertSpan(SpliceAdDetector.Stretch stretch, int firstFrame, int endFrame, double frameMs) {
        assertEquals("start", firstFrame * frameMs, stretch.startMs, frameMs + 1);
        assertEquals("end", endFrame * frameMs, stretch.endMs, frameMs + 1);
    }

    @Test
    public void oneRecordingHasNoSeams() throws IOException {
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(show(1, 30_000)));
        assertTrue(result.mp3);
        assertTrue(result.seamless);
        assertTrue(result.stretches.isEmpty());
        assertEquals(30_000 * FRAME_MS, result.durationMs, 1);
    }

    /**
     * One seam in 49 falls where the padding goes on by chance. That may cost a spot at the edge of
     * a break, but must never reach into the show.
     */
    @Test
    public void findsAdsOfTheSameEncoderInsideTheShow() throws IOException {
        Random random = new Random(7);
        int exact = 0;
        for (int round = 0; round < 50; round++) {
            List<byte[]> show = show(100 + round, 18_000);
            int cut = 8_500 + random.nextInt(1_000);
            List<byte[]> first = ad(1000 + round, 20 + random.nextInt(40));
            List<byte[]> second = ad(2000 + round, 20 + random.nextInt(40));
            SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                    show.subList(0, cut), first, second, show.subList(cut, show.size())));
            assertFalse(result.seamless);
            assertEquals("round " + round, 1, result.stretches.size());
            SpliceAdDetector.Stretch stretch = result.stretches.get(0);
            double start = cut * FRAME_MS;
            double end = (cut + first.size() + second.size()) * FRAME_MS;
            assertTrue("round " + round, stretch.startMs > start - 14 * FRAME_MS);
            assertTrue("round " + round, stretch.endMs < end + 14 * FRAME_MS);
            exact += Math.abs(stretch.startMs - start) < 14 * FRAME_MS
                    && Math.abs(stretch.endMs - end) < 14 * FRAME_MS && stretch.confidence > 0.9 ? 1 : 0;
        }
        assertTrue("exact in " + exact + " of 50", exact >= 46);
    }

    @Test
    public void otherHeaderFlagsPlaceTheEdgeOnTheFrame() throws IOException {
        SyntheticMp3 encoder = new SyntheticMp3(5);
        encoder.flags = 0;
        List<byte[]> ad = encoder.encode(1_200);
        List<byte[]> show = show(6, 24_000);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                show.subList(0, 12_345), ad, show.subList(12_345, 24_000)));
        assertEquals(1, result.stretches.size());
        assertSpan(result.stretches.get(0), 12_345, 13_545, FRAME_MS);
        assertEquals(1, result.stretches.get(0).spots.size());
    }

    @Test
    public void makesOneSegmentOfEachBreak() throws IOException {
        List<byte[]> show = show(15, 16_000);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                show.subList(0, 9_000), ad(16, 30), ad(17, 30), show.subList(9_000, 16_000)));
        List<AdSegment> segments = result.toSegments(42);
        assertEquals(1, segments.size());
        AdSegment segment = segments.get(0);
        assertEquals(42, segment.getFeedItemId());
        assertEquals(AdSegment.Source.SPLICED, segment.getSource());
        assertEquals(result.stretches.get(0).startMs, segment.getStartMs());
        assertEquals(result.stretches.get(0).endMs, segment.getEndMs());
        assertEquals(result.stretches.get(0).confidence, segment.getConfidence(), 0);
        assertTrue(segment.isEnabled());
    }

    @Test
    public void findsAdsBeforeAndAfterTheShow() throws IOException {
        List<byte[]> before = ad(11, 30);
        List<byte[]> show = show(12, 20_000);
        List<byte[]> after = ad(13, 45);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(before, show, after));
        assertEquals(2, result.stretches.size());
        assertSpan(result.stretches.get(0), 0, before.size(), FRAME_MS);
        int end = before.size() + show.size();
        assertSpan(result.stretches.get(1), end, end + after.size(), FRAME_MS);
        assertEquals(0.8f, result.stretches.get(0).confidence, 0.001f);   // it could be a teaser
        assertTrue(result.stretches.get(1).confidence >= 0.9f);
    }

    @Test
    public void namesTheSpotsAndSeesOneThatIsRepeated() throws IOException {
        List<byte[]> show = show(21, 20_000);
        List<byte[]> one = ad(22, 30);
        List<byte[]> two = ad(23, 15);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                one, show.subList(0, 9_000), two, one, show.subList(9_000, 20_000)));
        assertEquals(2, result.stretches.size());
        assertTrue(result.stretches.get(0).spots.get(0).repeated);
        List<SpliceAdDetector.Spot> spots = result.stretches.get(1).spots;
        assertEquals(2, spots.size());
        assertFalse(spots.get(0).repeated);
        assertTrue(spots.get(1).repeated);
        assertEquals((one.size() + 9_000 + two.size()) * FRAME_MS, spots.get(1).startMs, FRAME_MS + 1);
    }

    @Test
    public void aShortOpeningBeforeTheFirstBreakIsTheShow() throws IOException {
        // 40 s of show, then a minute of ads, then the rest: only the accumulator tells them apart.
        SyntheticMp3 encoder = new SyntheticMp3(31);
        encoder.encoder = "LAME4.0";
        List<byte[]> show = encoder.encode(20_000);
        List<byte[]> ad = ad(32, 60);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                show.subList(0, 1_530), ad, show.subList(1_530, 20_000)));
        assertEquals(1, result.stretches.size());
        assertEquals(1_530 * FRAME_MS, result.stretches.get(0).startMs, FRAME_MS + 1);
    }

    @Test
    public void aTeaserUploadedSeparatelyIsTheShow() throws IOException {
        SyntheticMp3 encoder = new SyntheticMp3(35);
        encoder.encoder = "LAME4.0";
        List<byte[]> teaser = encoder.encode(2_290);
        List<byte[]> show = encoder.encode(20_000);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                teaser, ad(36, 30), show.subList(0, 9_000), ad(37, 60), ad(38, 30), show.subList(9_000, 20_000)));
        assertEquals(2, result.stretches.size());
        assertEquals(2_290 * FRAME_MS, result.stretches.get(0).startMs, FRAME_MS + 1);
    }

    @Test
    public void aServerThatDropsAFrameAtTheCutChangesNothing() throws IOException {
        List<byte[]> show = show(41, 20_000);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                show.subList(0, 2_000), ad(42, 30), show.subList(2_001, 20_000)));
        assertEquals(1, result.stretches.size());
        assertEquals(2_000 * FRAME_MS, result.stretches.get(0).startMs, FRAME_MS + 1);
    }

    @Test
    public void aShowEncodedInEqualChunksHasNoAds() throws IOException {
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                show(51, 5_000), show(52, 5_100), show(53, 4_950), show(54, 5_050)));
        assertFalse(result.seamless);
        assertTrue(result.stretches.isEmpty());
    }

    @Test
    public void anEncoderThatRoundsIsNotAFileOfManyPieces() throws IOException {
        SyntheticMp3 encoder = new SyntheticMp3(55);
        encoder.slipEvery = 730;
        List<byte[]> show = encoder.encode(30_000);
        assertTrue(detect(SyntheticMp3.join(show)).stretches.isEmpty());
        List<byte[]> ad = ad(56, 60);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                show.subList(0, 12_000), ad, show.subList(12_000, 30_000)));
        assertEquals(1, result.stretches.size());
        assertEquals(12_000 * FRAME_MS, result.stretches.get(0).startMs, FRAME_MS + 1);
        assertEquals((12_000 + ad.size()) * FRAME_MS, result.stretches.get(0).endMs, 14 * FRAME_MS);
    }

    @Test
    public void saysNothingWhenMostOfTheFileLooksInserted() throws IOException {
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                ad(57, 60), ad(58, 70), ad(59, 90), ad(60, 61), ad(61, 75)));
        assertEquals(5, result.pieces.size());
        assertTrue(result.stretches.isEmpty());
    }

    @Test
    public void findsAdsAtARateThatNeedsNoPadding() throws IOException {
        SyntheticMp3 encoder = new SyntheticMp3(61);
        encoder.sampleRate = 48000;
        List<byte[]> show = encoder.encode(30_000);
        List<byte[]> ad = encoder.encode(1_250);
        List<byte[]> last = encoder.encode(625);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(ad, show, last));
        assertEquals(2, result.stretches.size());
        assertSpan(result.stretches.get(0), 0, 1_250, 24);
        assertSpan(result.stretches.get(1), 31_250, 31_875, 24);
        assertFalse(detect(SyntheticMp3.join(show)).seamless);   // nothing proves it here
    }

    @Test
    public void findsAdsWhoseFramesAllStandAlone() throws IOException {
        SyntheticMp3 encoder = new SyntheticMp3(71);
        encoder.alwaysEmpty = true;
        List<byte[]> one = encoder.encode(1_148);
        List<byte[]> two = encoder.encode(2_297);
        List<byte[]> show = show(72, 20_000);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                show.subList(0, 9_000), one, two, show.subList(9_000, 20_000)));
        assertEquals(1, result.stretches.size());
        assertSpan(result.stretches.get(0), 9_000, 9_000 + 1_148 + 2_297, FRAME_MS);
        assertEquals(2, result.stretches.get(0).spots.size());
        assertEquals((9_000 + 1_148) * FRAME_MS, result.stretches.get(0).spots.get(1).startMs, FRAME_MS + 1);
    }

    @Test
    public void findsTheSeamInsideSilence() throws IOException {
        SyntheticMp3 encoder = new SyntheticMp3(81);
        encoder.kbps = 192;
        List<byte[]> show = encoder.encode(20_000);
        encoder.silentHead = 40;
        encoder.silentTail = 15;
        List<byte[]> one = encoder.encode(1_200);
        List<byte[]> two = encoder.encode(1_301);
        SpliceAdDetector.Result result = detect(SyntheticMp3.join(
                show.subList(0, 8_000), one, two, show.subList(8_000, 20_000)));
        assertEquals(1, result.stretches.size());
        SpliceAdDetector.Stretch stretch = result.stretches.get(0);
        assertSpan(stretch, 8_000, 10_501, FRAME_MS);
        assertEquals(2, stretch.spots.size());
        assertEquals(9_200 * FRAME_MS, stretch.spots.get(1).startMs, FRAME_MS + 1);
    }

    @Test
    public void pausesOfAHighBitrateShowAreNotSeams() throws IOException {
        SyntheticMp3 encoder = new SyntheticMp3(91);
        encoder.kbps = 192;
        encoder.sampleRate = 48000;
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        // One run would do, but this checks the harder case where nothing can be proved: a rate
        // without padding and a reservoir that empties at each of many pauses.
        encoder.silentTail = 4;
        for (int i = 0; i < 40; i++) {
            file.write(SyntheticMp3.join(encoder.encode(700)));
        }
        assertTrue(detect(file.toByteArray()).stretches.isEmpty());
    }

    @Test
    public void readsPastTagsAndJunk() throws IOException {
        SyntheticMp3 encoder = new SyntheticMp3(101);
        encoder.lavcFrame = true;
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        file.write(new byte[]{'I', 'D', '3', 4, 0, 0, 0, 0, 2, 0});
        file.write(new byte[256]);
        List<byte[]> ad = encoder.encode(1_148);
        file.write(SyntheticMp3.join(ad));
        file.write(new byte[333]);
        file.write(SyntheticMp3.join(show(102, 15_000)));
        file.write(new byte[]{(byte) 0xff, (byte) 0xfb, (byte) 0x90});
        SpliceAdDetector.Result result = detect(file.toByteArray());
        assertEquals(1, result.stretches.size());
        assertSpan(result.stretches.get(0), 0, 1_149, FRAME_MS);
    }

    @Test
    public void readsStreamsThatDeliverLittleAtATime() throws IOException {
        byte[] file = SyntheticMp3.join(ad(111, 30), show(112, 12_000));
        InputStream slow = new ByteArrayInputStream(file) {
            private final Random random = new Random(1);

            @Override
            public synchronized int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(len, 1 + random.nextInt(900)));
            }
        };
        SpliceAdDetector.Result result = SpliceAdDetector.detect(slow, Cancellation.NEVER);
        assertEquals(1, result.stretches.size());
        assertEquals(Math.round(detect(file).durationMs), result.durationMs);
    }

    @Test
    public void otherFilesHaveNothingToSay() throws IOException {
        assertFalse(detect(new byte[0]).mp3);
        assertFalse(detect("RIFF, but not audio at all".getBytes("UTF-8")).mp3);
        byte[] noise = new byte[200_000];
        new Random(3).nextBytes(noise);
        assertTrue(detect(noise).stretches.isEmpty());
    }

    @Test(expected = IOException.class)
    public void stopsWhenCancelled() throws IOException {
        SpliceAdDetector.detect(new ByteArrayInputStream(SyntheticMp3.join(show(1, 10_000))), () -> true);
    }

    /**
     * While a file arrives, a break is reported once ten minutes after its start are there, and
     * the last report is what the whole file says.
     */
    @Test
    public void reportsBreaksOfAFileThatIsStillArriving() throws IOException {
        List<byte[]> show = show(31, SyntheticMp3.framesIn(1500, 44100));
        int cut = SyntheticMp3.framesIn(900, 44100);
        byte[] file = SyntheticMp3.join(ad(32, 30), show.subList(0, cut), ad(33, 45),
                show.subList(cut, show.size()));
        List<Integer> found = new ArrayList<>();
        List<Long> loaded = new ArrayList<>();
        List<SpliceAdDetector.Stretch> last = new ArrayList<>();
        SpliceAdDetector.detectWhileLoading(new ByteArrayInputStream(file), Cancellation.NEVER,
                (stretches, loadedMs, mp3, complete) -> {
                    assertTrue(mp3);
                    assertEquals(complete, loadedMs > 1_570_000);
                    found.add(stretches.size());
                    loaded.add(loadedMs);
                    last.clear();
                    last.addAll(stretches);
                });
        for (int i = 0; i < found.size() - 1; i++) {
            int expected = loaded.get(i) < 600_000 ? 0 : loaded.get(i) < 1_530_000 ? 1 : 2;
            assertEquals("at " + loaded.get(i), expected, (int) found.get(i));
        }
        assertTrue(found.size() > 40);
        assertEquals(detect(file).stretches.toString(), last.toString());
        assertEquals(2, last.size());
    }

    @Test
    public void saysThatAStreamIsNoMp3() throws IOException {
        List<Boolean> reports = new ArrayList<>();
        SpliceAdDetector.detectWhileLoading(new ByteArrayInputStream(new byte[2_000_000]),
                Cancellation.NEVER, (stretches, loadedMs, mp3, complete) -> reports.add(mp3));
        assertEquals(java.util.Collections.singletonList(false), reports);
    }
}
