package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** The path search of {@link AdReader}, on made-up scores (the network is not needed for it). */
public class AdReaderDecodeTest {

    private final AdReader reader = new AdReader(null, null, new AdReader.Config());

    /** Words of half a second each. */
    private static List<AdReader.Word> words(int n) {
        List<AdReader.Word> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new AdReader.Word("w", i * 500L, i * 500L + 400));
        }
        return out;
    }

    private static float[][] scores(int n, int from, int to) {
        float[][] out = new float[ReaderNet.OUTPUTS][n];
        for (int i = 0; i < n; i++) {
            out[ReaderNet.OUT_AD][i] = i >= from && i < to ? 8 : -5;
            out[ReaderNet.OUT_START][i] = i == from ? 3 : -8;
            out[ReaderNet.OUT_END][i] = i == to ? 3 : -8;
        }
        return out;
    }

    @Test
    public void oneReadWithItsEdges() {
        List<AdReader.Read> reads = reader.decode(words(400), scores(400, 100, 200));
        assertEquals(1, reads.size());
        assertEquals(50_000, reads.get(0).startMs);
        assertEquals(99_900, reads.get(0).endMs);
        assertTrue(reads.get(0).confidence > 0.95f);
    }

    @Test
    public void readsAtBothEndsOfTheEpisode() {
        float[][] scores = scores(400, 0, 100);
        for (int i = 300; i < 400; i++) {
            scores[ReaderNet.OUT_AD][i] = 8;
        }
        List<AdReader.Read> reads = reader.decode(words(400), scores);
        assertEquals(2, reads.size());
        assertEquals(0, reads.get(0).startMs);
        assertEquals(150_000, reads.get(1).startMs);
        assertEquals(199_900, reads.get(1).endMs);
    }

    @Test
    public void aFewHighWordsAreNotARead() {
        float[][] scores = scores(400, 100, 104);
        scores[ReaderNet.OUT_START][100] = -8;
        scores[ReaderNet.OUT_END][104] = -8;
        assertTrue(reader.decode(words(400), scores).isEmpty());
    }

    @Test
    public void aDipInsideAReadDoesNotSplitIt() {
        float[][] scores = scores(400, 100, 200);
        for (int i = 150; i < 155; i++) {
            scores[ReaderNet.OUT_AD][i] = -2;
        }
        assertEquals(1, reader.decode(words(400), scores).size());
    }

    @Test
    public void wordsOfACueShareItsTime() {
        List<TranscriptLine> lines = new ArrayList<>();
        lines.add(new TranscriptLine(0, 1000, 3000, null, "one three"));
        List<AdReader.Word> words = AdReader.words(lines);
        assertEquals(2, words.size());
        assertEquals(1000, words.get(0).startMs);
        assertEquals(1800, words.get(1).startMs);
        assertEquals(3000, words.get(1).endMs, 250);
    }
}
