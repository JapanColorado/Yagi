package dev.russell.yagi.parser.media.vorbis;

import static org.junit.Assert.assertEquals;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.ByteArrayInputStream;
import java.util.List;

import dev.russell.yagi.model.feed.Chapter;

@RunWith(RobolectricTestRunner.class)
public class VorbisCommentChapterReaderTest {

    @Test
    public void startTimeKeepsFractionsOfASecond() throws Exception {
        assertEquals(83_456, VorbisCommentChapterReader.getStartTimeFromValue("00:01:23.456"));
        assertEquals(3_600_000 + 2 * 60_000 + 3_000,
                VorbisCommentChapterReader.getStartTimeFromValue("01:02:03"));
    }

    @Test
    public void chapterIdsUseAllThreeDigits() throws Exception {
        VorbisCommentChapterReader reader =
                new VorbisCommentChapterReader(new ByteArrayInputStream(new byte[0]));
        reader.onContentVectorValue("chapter001", "00:00:00.000");
        reader.onContentVectorValue("chapter001name", "One");
        // used to be read as chapter 1 again: "duplicate ID", and no chapters at all
        reader.onContentVectorValue("chapter101", "05:00:00.000");
        reader.onContentVectorValue("chapter101name", "Hundred and one");

        List<Chapter> chapters = reader.getChapters();
        assertEquals(2, chapters.size());
        assertEquals("One", chapters.get(0).getTitle());
        assertEquals("Hundred and one", chapters.get(1).getTitle());
        assertEquals(5 * 3_600_000L, chapters.get(1).getStart());
    }
}
