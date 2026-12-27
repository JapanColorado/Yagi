package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;

public class ReaderNotesTest {

    private static WordPieces vocabulary;

    @BeforeClass
    public static void load() throws IOException {
        try (InputStream in = new FileInputStream("src/main/assets/adreader/vocab.txt")) {
            vocabulary = new WordPieces(in);
        }
    }

    private static ReaderNotes notes(String text) {
        return new ReaderNotes(text, "The Garden Shed Hour", vocabulary);
    }

    private static String marks(ReaderNotes notes, String words) {
        StringBuilder out = new StringBuilder();
        for (int mark : notes.marks(words.split(" "))) {
            out.append(mark);
        }
        return out.toString();
    }

    @Test
    public void sponsorsSection() {
        ReaderNotes notes = notes("Tom talks about slugs.\n\nSponsors:\n"
                + "Bright Kettle: boils in a minute\nTumblefolk - https://tumblefolk.com\n"
                + "Links:\nhttps://slugfacts.org");
        assertEquals(2, notes.sponsors.size());
        assertEquals(Collections.singleton("brightkettle"), notes.sponsors.get(0).names);
        assertEquals(Collections.singleton("tumblefolk"), notes.sponsors.get(1).names);
    }

    @Test
    public void sentenceAndCode() {
        ReaderNotes notes = notes("This episode is brought to you by Tumblefolk. Use code SHED");
        assertEquals(Collections.singleton("tumblefolk"), notes.sponsors.get(0).names);
        assertEquals(Collections.singleton("shed"), notes.sponsors.get(0).codes);
    }

    @Test
    public void addressWithTheShowsName() {
        assertEquals(Collections.singleton("tumblefolk"),
                notes("More at https://tumblefolk.com/gardenshed").sponsors.get(0).names);
        assertTrue(notes("More at https://tumblefolk.com/about").sponsors.isEmpty());
    }

    @Test
    public void theShowItselfPlatformsAndChaptersAreNoSponsors() {
        assertTrue(notes("Sponsors:\nhttps://gardenshedhour.com\nhttps://patreon.com/gardenshed\n"
                + "12:30 Sponsor: Tumblefolk").sponsors.isEmpty());
    }

    @Test
    public void marksAMisheardNameAndWhatLiesBetween() {
        ReaderNotes notes = notes("Sponsors:\nTumblefolk: https://tumblefolk.com/shed");
        // "tumble fork" is one letter off the name
        assertEquals("11334444311",
                marks(notes, "thanks to tumble fork go to it at tumblefolk dot com"));
    }

    @Test
    public void aNameAloneIsOnlyAHint() {
        assertEquals("1211", marks(notes("Sponsors:\nTumblefolk"), "the tumblefolk was here"));
    }

    @Test
    public void tracesAreGroupedFromTheFurthestWordReached() {
        // "kettle" is a word of the blurb too, but the name reaches one word further
        StringBuilder words = new StringBuilder("kettle for all");
        for (int i = 0; i < 78; i++) {
            words.append(" w");
        }
        words.append(" kettle for all dot com");
        ReaderNotes notes = notes("Sponsors:\nKettle For All: the kettle for mornings");
        String marks = marks(notes, words.toString());
        assertEquals('4', marks.charAt(40));
        assertEquals("33", marks.substring(81, 83));
    }

    @Test
    public void editDistance() {
        assertEquals(0, ReaderNotes.edits("kettle", "kettle", 2));
        assertEquals(2, ReaderNotes.edits("janestreet", "jainstreet", 2));
        assertEquals(3, ReaderNotes.edits("abcdef", "uvwxyz", 2));
    }

    @Test
    public void htmlBecomesLines() {
        assertEquals("Tom & I\nSponsors\n", ReaderNotes.plain("<p>Tom &amp;amp; I</p><b>Sponsors</b><br/>"));
    }
}
