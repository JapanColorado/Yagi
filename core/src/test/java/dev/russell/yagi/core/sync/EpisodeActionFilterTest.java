package dev.russell.yagi.core.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.core.util.Pair;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Map;

import dev.russell.yagi.sync.model.EpisodeAction;

@RunWith(RobolectricTestRunner.class)
public class EpisodeActionFilterTest {

    private static final String PODCAST = "https://example.com/feed";
    private static final String EPISODE = "https://example.com/1.mp3";

    private static EpisodeAction play(Date timestamp, int position) {
        return new EpisodeAction.Builder(PODCAST, EPISODE, EpisodeAction.PLAY)
                .timestamp(timestamp).started(0).position(position).total(600).build();
    }

    @Test
    public void newerRemotePlayOverridesOlderLocalPlay() {
        EpisodeAction remote = play(new Date(2_000), 120);
        EpisodeAction local = play(new Date(1_000), 60);

        Map<Pair<String, String>, EpisodeAction> result = EpisodeActionFilter
                .getRemoteActionsOverridingLocalActions(Collections.singletonList(remote),
                        Collections.singletonList(local));

        assertEquals(1, result.size());
        assertSame(remote, result.values().iterator().next());
    }

    @Test
    public void remotePlayWithoutTimestampLosesToDatedActions() {
        EpisodeAction undated = play(null, 120);
        EpisodeAction local = play(new Date(1_000), 60);

        // used to throw a NullPointerException, which failed every sync from then on
        assertTrue(EpisodeActionFilter.getRemoteActionsOverridingLocalActions(
                Collections.singletonList(undated), Collections.singletonList(local)).isEmpty());

        EpisodeAction dated = play(new Date(2_000), 90);
        Map<Pair<String, String>, EpisodeAction> result = EpisodeActionFilter
                .getRemoteActionsOverridingLocalActions(Arrays.asList(dated, undated),
                        Collections.<EpisodeAction>emptyList());
        assertSame(dated, result.values().iterator().next());
    }
}
