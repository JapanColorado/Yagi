package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import dev.russell.yagi.model.transcript.Transcript;

/** {@link GeneratedTranscripts#loadForDisplay}: the phone's transcript as the Transcript page shows it. */
@RunWith(RobolectricTestRunner.class)
public class GeneratedTranscriptsTest {

    private final Context context = ApplicationProvider.getApplicationContext();

    @After
    public void tearDown() {
        GeneratedTranscripts.deleteAll(context);
    }

    @Test
    public void readsTheSavedTranscriptWithCapitalisedLines() {
        GeneratedTranscripts.save(context, 42, "WEBVTT\n\n"
                + "00:00:01.470 --> 00:00:20.062\nthis week on the show\n\n"
                + "00:00:25.320 --> 00:00:27.510\nthis is planet money\n");

        Transcript transcript = GeneratedTranscripts.loadForDisplay(context, 42);

        assertEquals(2, transcript.size());
        assertTrue(transcript.isTimed());
        assertEquals("This week on the show", transcript.getSegments().get(0).getText());
        assertEquals(1470, transcript.getSegments().get(0).getStartMs());
        assertEquals("This is planet money", transcript.getSegments().get(1).getText());
        assertEquals(25320, transcript.getSegments().get(1).getStartMs());
    }

    @Test
    public void noTranscriptIsNull() {
        assertNull(GeneratedTranscripts.loadForDisplay(context, 43));
    }

    @Test
    public void capitalisesOnlyALowerCaseFirstLetter() {
        assertEquals("Hello there", GeneratedTranscripts.capitalized("hello there"));
        assertEquals("Hello", GeneratedTranscripts.capitalized("Hello"));
        assertEquals("", GeneratedTranscripts.capitalized(""));
        assertEquals("42 things", GeneratedTranscripts.capitalized("42 things"));
    }
}
