package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The shipped model on an invented episode, against the scores the Python model it was trained as
 * gives for the same words.
 */
public class AdReaderModelTest {

    private static final String SHOW = "The Garden Shed Hour";
    private static AdReader reader;
    private static List<AdReader.Word> words;
    private static String notes;

    @BeforeClass
    public static void load() throws IOException {
        try (InputStream weights = new FileInputStream(asset("model.bin"));
                InputStream vocabulary = new FileInputStream(asset("vocab.txt"))) {
            reader = new AdReader(weights, vocabulary);
        }
        words = new ArrayList<>();
        for (String line : lines("words.tsv")) {
            String[] parts = line.split("\t");
            words.add(new AdReader.Word(parts[0], Long.parseLong(parts[1]),
                    Long.parseLong(parts[2])));
        }
        notes = lines("notes.html").get(0);
    }

    private static File asset(String name) {
        return new File("src/main/assets/adreader", name);
    }

    private static List<String> lines(String name) throws IOException {
        List<String> out = new ArrayList<>();
        InputStream in = AdReaderModelTest.class.getResourceAsStream("/adreader/" + name);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
            String line = reader.readLine();
            while (line != null) {
                out.add(line);
                line = reader.readLine();
            }
        }
        return out;
    }

    @Test
    public void scoresAreThoseOfThePythonModel() throws IOException {
        List<AdReader.Word> spoken = AdReader.spoken(words);
        float[][] scores = reader.score(spoken, SHOW, ReaderNotes.plain(notes), null);
        List<String> expected = lines("scores.tsv");
        assertEquals(expected.size(), spoken.size());
        for (int i = 0; i < spoken.size(); i++) {
            String[] row = expected.get(i).split("\t");
            for (int k = 0; k < ReaderNet.OUTPUTS; k++) {
                assertEquals("word " + i + " output " + k, Float.parseFloat(row[k]), scores[k][i],
                        0.1f);
            }
        }
    }

    @Test
    public void findsTheReadFromItsFirstWordToItsLast() {
        List<AdReader.Read> reads = reader.read(words, SHOW, notes, null).reads;
        assertEquals(1, reads.size());
        assertEquals(61_035, reads.get(0).startMs, 1);
        assertEquals(96_680, reads.get(0).endMs, 1);
        assertTrue(reads.get(0).confidence > 0.9f);
    }

    @Test
    public void peakTellsTheReadFromTheTalk() {
        AdReader.Reading reading = reader.read(words, SHOW, notes, null);
        assertTrue(reading.peak(61_000, 97_000) > 0.9f);
        assertTrue(reading.peak(0, 45_000) < 0.5f);
        assertEquals(-1, reading.peak(0, 3_000), 0);
    }

    @Test
    public void stopsWhenAsked() {
        assertNull(reader.read(words, SHOW, notes, new Cancellation() {
            @Override
            public boolean isCancelled() {
                return true;
            }
        }));
    }

    @Test
    public void noWordsNoReads() {
        assertTrue(reader.read(Collections.<AdReader.Word>emptyList(), null, null, null)
                .reads.isEmpty());
    }
}
