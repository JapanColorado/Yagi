package dev.russell.yagi.core.service.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** The player's callbacks become fragments for the listen log. */
public class ListenTrackerTest {

    private long now = 1_000_000;
    private final List<String> recorded = new ArrayList<>();
    private final ListenTracker tracker = new ListenTracker(
            (item, startedAt, endedAt, fromMs, toMs, playedMs, completed) -> recorded.add(
                    item + " " + startedAt + "-" + endedAt + " " + fromMs + "-" + toMs + " " + playedMs
                            + (completed ? " done" : "")),
            () -> now);

    @Test
    public void startThenPauseIsOneFragment() {
        tracker.onStart(7, 1000);
        now += 60_000;
        tracker.onPause(7, 61_000);
        assertEquals(List.of("7 1000000-1060000 1000-61000 60000"), recorded);
        tracker.onPause(7, 61_000);
        assertEquals(1, recorded.size());
    }

    @Test
    public void aStartOfTheOpenEpisodeChangesNothing() {
        tracker.onStart(7, 0);
        now += 10_000;
        tracker.onStart(7, 50_000);
        now += 10_000;
        tracker.onPause(7, 60_000);
        assertEquals(List.of("7 1000000-1020000 0-60000 20000"), recorded);
    }

    @Test
    public void anotherEpisodeClosesTheOpenOneAndTheEndFinishesIt() {
        tracker.onStart(7, 0);
        now += 30_000;
        tracker.onStart(8, 0);
        now += 1_000;
        tracker.onFinished(7, 3_600_000);
        assertEquals(List.of("7 1000000-1030000 0-30000 30000",
                "7 1031000-1031000 3600000-3600000 0 done"), recorded);
    }

    @Test
    public void finishingTheOpenEpisodeClosesItAsDone() {
        tracker.onStart(7, 0);
        now += 30_000;
        tracker.onFinished(7, 30_000);
        assertEquals(List.of("7 1000000-1030000 0-30000 30000 done"), recorded);
        tracker.onStop(0);
        assertEquals(1, recorded.size());
    }

    @Test
    public void stopClosesWithAnEstimateWithoutAPosition() {
        tracker.onStart(7, 5_000);
        now += 20_000;
        tracker.onStop(-1);
        assertEquals(List.of("7 1000000-1020000 5000-25000 20000"), recorded);
        assertTrue(recorded.stream().noneMatch(r -> r.endsWith("done")));
    }

    @Test
    public void aPauseOfAnotherEpisodeIsIgnored() {
        tracker.onStart(7, 0);
        tracker.onPause(8, 100);
        assertTrue(recorded.isEmpty());
    }
}
