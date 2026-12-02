package dev.russell.yagi.parser.feed.element.namespace;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;

import dev.russell.yagi.model.feed.Feed;

/** {@code <podcast:chapters>}: set on its item, ignored where there is no item (a liveItem). */
@RunWith(RobolectricTestRunner.class)
public class PodcastIndexChaptersTest {

    @Test
    public void chaptersOutsideAnItemDoNotBreakTheFeed() throws Exception {
        File feedFile = FeedParserTestHelper.getFeedFile("feed-rss-testChapters.xml");
        Feed feed = FeedParserTestHelper.runFeedParser(feedFile);

        assertEquals(2, feed.getItems().size());
        assertEquals("https://example.com/chapters.json", feed.getItems().get(0).getPodcastIndexChapterUrl());
        assertNull(feed.getItems().get(1).getPodcastIndexChapterUrl());
    }
}
