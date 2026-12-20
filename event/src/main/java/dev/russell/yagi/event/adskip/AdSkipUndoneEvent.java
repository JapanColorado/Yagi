package dev.russell.yagi.event.adskip;

/**
 * Posted by the playback service when the listener undid an automatic skip by rewinding into the
 * stretch it jumped over, so that the app can withdraw its Undo offer.
 */
public class AdSkipUndoneEvent {
    private final long feedItemId;

    public AdSkipUndoneEvent(long feedItemId) {
        this.feedItemId = feedItemId;
    }

    public long getFeedItemId() {
        return feedItemId;
    }
}
