package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

public class AdTalkTest {

    @Test
    public void countsAdVocabularyInTheLinesThatOverlap() {
        AdTalk talk = AdTalk.of(Arrays.asList(
                new TranscriptLine(0, 0, 10_000, null, "We were talking about trains."),
                new TranscriptLine(1, 10_000, 20_000, null,
                        "This show is sponsored by Acme. Visit acme.com/pod, code POD."),
                new TranscriptLine(2, 20_000, 30_000, null, "Back to trains.")));

        assertEquals(0, talk.wordsIn(0, 10_000));
        // sponsored, visit, dot com, slash, code
        assertEquals(5, talk.wordsIn(10_000, 20_000));
        assertTrue(talk.isAdTalk(5_000, 25_000));
        assertFalse(talk.isAdTalk(20_000, 30_000));
    }

    @Test
    public void oneStrayWordIsNotAdTalk() {
        AdTalk single = AdTalk.of(Arrays.asList(
                new TranscriptLine(0, 0, 10_000, null, "We should save the world.")));
        assertFalse(single.isAdTalk(0, 10_000));
    }

    @Test
    public void aLongStretchNeedsAdWordsAtAnAdsRate() {
        TranscriptLine[] lines = new TranscriptLine[18];
        for (int i = 0; i < lines.length; i++) {
            lines[i] = new TranscriptLine(i, i * 10_000L, (i + 1) * 10_000L, null,
                    i == 3 ? "You could save a lot there." : i == 8 ? "Did you order it?"
                            : "We kept talking about trains.");
        }
        AdTalk talk = AdTalk.of(Arrays.asList(lines));
        // Two stray words in three minutes of conversation.
        assertEquals(2, talk.wordsIn(0, 180_000));
        assertFalse(talk.isAdTalk(0, 180_000));
        // The same two words within seventy seconds are enough.
        assertTrue(talk.isAdTalk(30_000, 100_000));
    }
}
