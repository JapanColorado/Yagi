package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dev.russell.yagi.model.feed.Feed;

public class SpeechModelTest {

    private static Feed feedIn(String language) {
        Feed feed = new Feed();
        feed.setLanguage(language);
        return feed;
    }

    @Test
    public void understandsEnglishAndFeedsThatNameNoLanguage() {
        assertTrue(SpeechModel.understands(feedIn("en")));
        assertTrue(SpeechModel.understands(feedIn("en-us")));
        assertTrue(SpeechModel.understands(feedIn(" EN-GB ")));
        assertTrue(SpeechModel.understands(feedIn(null)));
        assertTrue(SpeechModel.understands(feedIn("")));
        assertTrue(SpeechModel.understands(null));
    }

    @Test
    public void doesNotUnderstandOtherLanguages() {
        assertFalse(SpeechModel.understands(feedIn("ja")));
        assertFalse(SpeechModel.understands(feedIn("de-DE")));
    }
}
