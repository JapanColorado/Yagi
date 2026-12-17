package dev.russell.yagi.core.service.playback;

/**
 * Turns the player's start, pause and end callbacks into fragments for the listen log. A fragment
 * runs from a start to the next pause (seeks pause too), the next start of another episode or
 * the end of the service; the database merges the fragments of one sitting into one session
 * (see {@code dev.russell.yagi.model.feed.Listen}). An episode that ends, or is stopped close
 * enough to the end to count as played, adds a finished fragment, which also works when the end
 * is reported after the fragment was already closed. Pure Java, so the bookkeeping is tested on
 * the JVM.
 */
final class ListenTracker {

    /** Where finished fragments go: {@code DBWriter.recordListen} in the app. */
    interface Sink {
        void record(long feedItemId, long startedAt, long endedAt, long fromMs, long toMs,
                    long playedMs, boolean completed);
    }

    /** Wall-clock time in milliseconds. */
    interface Clock {
        long now();
    }

    private final Sink sink;
    private final Clock clock;

    private boolean open;
    private long itemId;
    private long startedAt;
    private long fromMs;

    ListenTracker(Sink sink, Clock clock) {
        this.sink = sink;
        this.clock = clock;
    }

    /**
     * Playback of an episode started (or resumed, or continued after a seek) at
     * {@code positionMs}. A start of the episode already open (the player reports one after a
     * seek without pausing first) changes nothing.
     */
    synchronized void onStart(long feedItemId, long positionMs) {
        if (open && itemId == feedItemId) {
            return;
        }
        if (open) {
            close(-1, false);
        }
        open = true;
        itemId = feedItemId;
        startedAt = clock.now();
        fromMs = Math.max(0, positionMs);
    }

    /** Playback of the episode paused at {@code positionMs} (negative: unknown). */
    synchronized void onPause(long feedItemId, long positionMs) {
        if (open && itemId == feedItemId) {
            close(positionMs, false);
        }
    }

    /**
     * The episode was played to its end or far enough to count as played; {@code toMs} is where
     * it stopped (its duration when it ran out).
     */
    synchronized void onFinished(long feedItemId, long toMs) {
        if (open && itemId == feedItemId) {
            close(toMs, true);
            return;
        }
        long now = clock.now();
        sink.record(feedItemId, now, now, Math.max(0, toMs), Math.max(0, toMs), 0, true);
    }

    /** The service is going away: closes an open fragment at {@code positionMs} (negative: unknown). */
    synchronized void onStop(long positionMs) {
        if (open) {
            close(positionMs, false);
        }
    }

    private void close(long positionMs, boolean completed) {
        long now = clock.now();
        long played = Math.max(0, now - startedAt);
        // Without a position (another episode started first) assume it played straight through.
        long toMs = positionMs >= 0 ? positionMs : fromMs + played;
        open = false;
        sink.record(itemId, startedAt, now, fromMs, toMs, played, completed);
    }
}
