package dev.russell.yagi.parser.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.List;

import dev.russell.yagi.model.feed.Chapter;

@RunWith(RobolectricTestRunner.class)
public class PodcastIndexChapterParserTest {

    @Test
    public void readsWholeAndFractionalStartTimes() {
        List<Chapter> chapters = PodcastIndexChapterParser.parse("{\"version\":\"1.2.0\",\"chapters\":["
                + "{\"startTime\":0,\"title\":\"Intro\"},"
                + "{\"startTime\":94.5,\"title\":\"Sponsor\",\"url\":\"https://example.com\"},"
                + "{\"startTime\":\"120\",\"title\":\"Interview\"}]}");

        assertEquals(3, chapters.size());
        assertEquals(0, chapters.get(0).getStart());
        assertEquals("Intro", chapters.get(0).getTitle());
        assertEquals(94_500, chapters.get(1).getStart());
        assertEquals("https://example.com", chapters.get(1).getLink());
        assertEquals(120_000, chapters.get(2).getStart());
    }

    @Test
    public void malformedJsonGivesNull() {
        assertNull(PodcastIndexChapterParser.parse("<html>not found</html>"));
    }
}
