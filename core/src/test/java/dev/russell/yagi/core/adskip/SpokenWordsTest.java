package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The expectations are the output of spoken.py, which prepared the reader's training text. */
public class SpokenWordsTest {

    private static String say(String word) {
        return String.join(" ", SpokenWords.of(word));
    }

    @Test
    public void addressesAreSpelledOut() {
        assertEquals("squarespace dot com slash atp", say("Squarespace.com/ATP"));
        assertEquals("www foo dot co dot uk slash show", say("www.foo.co.uk/show"));
        assertEquals("u s", say("U.S."));
    }

    @Test
    public void numbersAreSpelledOut() {
        assertEquals("twenty percent", say("20%"));
        assertEquals("one thousand two hundred fifty point five zero dollars", say("$1,250.50"));
        assertEquals("twenty twenty four", say("2024"));
        assertEquals("nineteen oh five", say("1905"));
        assertEquals("zero zero seven", say("007"));
        assertEquals("one million", say("1,000,000"));
        assertEquals("ten minute", say("10-minute"));
    }

    @Test
    public void punctuationAndAccentsGo() {
        assertEquals("don't", say("don\u2019t"));
        assertEquals("cafe", say("Caf\u00e9,"));
        assertEquals("at and t", say("AT&T"));
        assertEquals("", say("\u2014"));
    }
}
