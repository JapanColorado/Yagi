package dev.russell.yagi.core.service.playback;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import dev.russell.yagi.playback.base.PlaybackServiceMediaPlayer;

public class LocalPSMPSeekerTest {

    @Test
    public void seekAtOrBeyondAKnownDurationIsPastTheEnd() {
        assertTrue(LocalPSMPSeeker.isPastEnd(60_000, 60_000));
        assertTrue(LocalPSMPSeeker.isPastEnd(90_000, 60_000));
        assertFalse(LocalPSMPSeeker.isPastEnd(59_999, 60_000));
    }

    @Test
    public void unknownDurationNeverEndsTheEpisode() {
        // a stream prepared again after a pause: ExoPlayer has not read the duration yet
        assertFalse(LocalPSMPSeeker.isPastEnd(1_200_000, PlaybackServiceMediaPlayer.INVALID_TIME));
        assertFalse(LocalPSMPSeeker.isPastEnd(0, PlaybackServiceMediaPlayer.INVALID_TIME));
        assertFalse(LocalPSMPSeeker.isPastEnd(5_000, 0));
    }
}
