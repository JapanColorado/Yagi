package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

public class SpeechPiecesTest {

    private static final int RATE = SpeechPieces.RATE;

    private static final class Cut {
        final long start;
        final float[] samples;

        Cut(float[] samples, long start) {
            this.samples = samples;
            this.start = start;
        }
    }

    private static List<Cut> cut(float[] audio, int chunk) {
        List<Cut> cuts = new ArrayList<>();
        SpeechPieces pieces = new SpeechPieces((samples, start) -> cuts.add(new Cut(samples, start)));
        for (int at = 0; at < audio.length; at += chunk) {
            pieces.add(audio, at, Math.min(chunk, audio.length - at));
        }
        pieces.finish();
        return cuts;
    }

    private static float[] noise(int seconds) {
        Random random = new Random(7);
        float[] audio = new float[seconds * RATE];
        for (int i = 0; i < audio.length; i++) {
            audio[i] = 0.2f * (random.nextFloat() - 0.5f);
        }
        return audio;
    }

    private static void silence(float[] audio, double fromSec, double toSec) {
        Arrays.fill(audio, (int) (fromSec * RATE), (int) (toSec * RATE), 0f);
    }

    @Test
    public void piecesFollowEachOtherAndCoverTheEpisode() {
        float[] audio = noise(100);
        List<Cut> cuts = cut(audio, 1234);
        float[] joined = new float[audio.length];
        long next = 0;
        for (Cut piece : cuts) {
            assertEquals(next, piece.start);
            assertTrue(piece.samples.length <= SpeechPieces.PIECE_SAMPLES);
            System.arraycopy(piece.samples, 0, joined, (int) piece.start, piece.samples.length);
            next += piece.samples.length;
        }
        assertEquals(audio.length, next);
        assertArrayEquals(audio, joined, 0f);
    }

    @Test
    public void cutsInTheMiddleOfAPauseInTheLastSeconds() {
        float[] audio = noise(40);
        silence(audio, 10, 11); // too early to count
        silence(audio, 24.5, 24.8);
        List<Cut> cuts = cut(audio, 4000);
        assertEquals(2, cuts.size());
        assertEquals(24.65, cuts.get(1).start / (double) RATE, 0.011);
    }

    @Test
    public void takesTheFirstOfSeveralEquallyQuietPlaces() {
        float[] audio = noise(40);
        silence(audio, 23, 24);
        silence(audio, 26, 27);
        assertEquals((int) (23.15 * RATE), cut(audio, 4000).get(1).start);
    }

    @Test
    public void howTheAudioArrivesDoesNotMatter() {
        float[] audio = noise(90);
        List<Cut> small = cut(audio, 777);
        List<Cut> whole = cut(audio, audio.length);
        assertEquals(whole.size(), small.size());
        for (int i = 0; i < whole.size(); i++) {
            assertEquals(whole.get(i).start, small.get(i).start);
        }
    }

    @Test
    public void anEpisodeOfExactlyOnePieceIsNotCut() {
        List<Cut> cuts = cut(noise(28), 1000);
        assertEquals(1, cuts.size());
        assertEquals(SpeechPieces.PIECE_SAMPLES, cuts.get(0).samples.length);
    }

    @Test
    public void nothingIsMadeOfAFractionOfASecond() {
        assertTrue(cut(new float[SpeechPieces.MIN_SAMPLES], 100).isEmpty());
        assertEquals(1, cut(new float[SpeechPieces.MIN_SAMPLES + 1], 100).size());
        assertTrue(cut(new float[0], 100).isEmpty());
    }
}
