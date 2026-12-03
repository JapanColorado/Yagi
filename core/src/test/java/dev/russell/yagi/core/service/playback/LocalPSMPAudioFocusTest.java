package dev.russell.yagi.core.service.playback;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.media.AudioManager;

import org.junit.Test;

public class LocalPSMPAudioFocusTest {

    @Test
    public void ringingAndOngoingCallsAreCalls() {
        assertTrue(LocalPSMPAudioFocus.isCallMode(AudioManager.MODE_RINGTONE));
        assertTrue(LocalPSMPAudioFocus.isCallMode(AudioManager.MODE_IN_CALL));
        assertTrue(LocalPSMPAudioFocus.isCallMode(AudioManager.MODE_IN_COMMUNICATION));
        assertFalse(LocalPSMPAudioFocus.isCallMode(AudioManager.MODE_NORMAL));
    }

    @Test
    public void resumeAfterCallOnlyMattersAfterACall() {
        // the default: everything resumes, as before the setting was honoured
        assertTrue(LocalPSMPAudioFocus.shouldResume(true, true));
        assertTrue(LocalPSMPAudioFocus.shouldResume(false, true));
        // switched off: a navigation prompt still resumes, a call does not
        assertTrue(LocalPSMPAudioFocus.shouldResume(false, false));
        assertFalse(LocalPSMPAudioFocus.shouldResume(true, false));
    }
}
