package dev.russell.yagi.core.service.playback;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.russell.yagi.model.feed.AdSegment;

/**
 * The ads {@link StreamAdFinder} found in the stream that plays now. They are stored like any
 * others too, but only until the episode is downloaded: from then on the database holds the ads of
 * the download, which are other ones at other times, while the stream may play on for an hour.
 */
final class StreamAds {

    private static long itemId;
    @NonNull
    private static List<AdSegment> found = Collections.emptyList();

    private StreamAds() {
    }

    /** Replaces what is known by what was found in the stream of this episode. */
    static synchronized void set(long feedItemId, @NonNull List<AdSegment> segments) {
        itemId = feedItemId;
        found = Collections.unmodifiableList(new ArrayList<>(segments));
    }

    /** What was found in the stream of this episode; empty when that is not the last one searched. */
    @NonNull
    static synchronized List<AdSegment> of(long feedItemId) {
        return feedItemId == itemId ? found : Collections.<AdSegment>emptyList();
    }

    /** Something else plays now, or a stream that is not searched. */
    static synchronized void forget() {
        itemId = 0;
        found = Collections.emptyList();
    }
}
