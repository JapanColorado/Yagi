package dev.russell.yagi.core.service.playback;

import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import androidx.annotation.VisibleForTesting;

import androidx.media.AudioAttributesCompat;
import androidx.media.AudioFocusRequestCompat;
import androidx.media.AudioManagerCompat;

import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.playback.base.PlayerStatus;

/**
 * Owns the audio focus of {@link LocalPSMP}: the {@link AudioFocusRequestCompat} it asks for and
 * abandons, the change listener that ducks, pauses or resumes playback when another app takes the
 * focus, the "did we pause because of a transient loss" flag, and the delayed callback that turns
 * a transient loss which never came back into a real pause. {@link LocalPSMP} keeps every playback
 * operation and is called back into from here.
 */
class LocalPSMPAudioFocus {
    private static final String TAG = "LocalMediaPlayer";

    private final LocalPSMP player;
    private final AudioManager audioManager;
    private final AudioFocusRequestCompat audioFocusRequest;
    private final Handler audioFocusCanceller;

    private volatile boolean pausedBecauseOfTransientAudiofocusLoss;
    /** Whether the transient loss that paused playback was a phone or VoIP call (ringing counts). */
    private volatile boolean lostFocusToCall;
    /**
     * Set when a call outlasted the transient-loss timeout, so playback was really paused, but
     * "Resume after call" is on: the focus request is kept and playback resumes on AUDIOFOCUS_GAIN.
     */
    private volatile boolean resumeWhenCallEnds;

    LocalPSMPAudioFocus(LocalPSMP player, Context context) {
        this.player = player;
        this.audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        this.audioFocusCanceller = new Handler(Looper.getMainLooper());
        this.pausedBecauseOfTransientAudiofocusLoss = false;

        AudioAttributesCompat audioAttributes = new AudioAttributesCompat.Builder()
                .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                .setContentType(AudioAttributesCompat.CONTENT_TYPE_SPEECH)
                .build();
        audioFocusRequest = new AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
                .setAudioAttributes(audioAttributes)
                .setOnAudioFocusChangeListener(audioFocusChangeListener)
                .setWillPauseWhenDucked(true)
                .build();
    }

    int request() {
        return AudioManagerCompat.requestAudioFocus(audioManager, audioFocusRequest);
    }

    void abandon() {
        AudioManagerCompat.abandonAudioFocusRequest(audioManager, audioFocusRequest);
    }

    /** True for the audio modes of a ringing or ongoing phone or VoIP call. */
    @VisibleForTesting
    static boolean isCallMode(int audioMode) {
        return audioMode == AudioManager.MODE_RINGTONE
                || audioMode == AudioManager.MODE_IN_CALL
                || audioMode == AudioManager.MODE_IN_COMMUNICATION;
    }

    /**
     * Whether playback paused by a transient loss of audio focus starts again when focus returns:
     * always, except after a call when the user switched "Resume after Call" off.
     */
    @VisibleForTesting
    static boolean shouldResume(boolean lostFocusToCall, boolean resumeAfterCall) {
        return !lostFocusToCall || resumeAfterCall;
    }

    void clearTransientLossFlag() {
        pausedBecauseOfTransientAudiofocusLoss = false;
        resumeWhenCallEnds = false;
    }

    /**
     * The delayed "still no audio focus" callback holds the player; drop it so it cannot
     * fire (and call pause()) after the player has been torn down.
     */
    void cancelPendingLossCallback() {
        audioFocusCanceller.removeCallbacksAndMessages(null);
    }

    private final AudioManager.OnAudioFocusChangeListener audioFocusChangeListener =
            new AudioManager.OnAudioFocusChangeListener() {

        @Override
        public void onAudioFocusChange(final int focusChange) {
            if (player.isShutDown) {
                return;
            }
            if (!PlaybackService.isRunning) {
                abandon();
                Log.d(TAG, "onAudioFocusChange and PlaybackService is no longer running");
                return;
            }

            player.executor.submit(() -> {
                // locked once: a second lock() here was never unlocked, which left the lock held
                player.playerLock.lock();
                if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                    Log.d(TAG, "Lost audio focus");
                    player.pause(true, false);
                    player.notifyShouldStop();
                } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
                        && !Prefs.shouldPauseForFocusLoss()) {
                    if (player.status() == PlayerStatus.PLAYING) {
                        Log.d(TAG, "Lost audio focus temporarily. Ducking...");
                        player.setVolumeSync(0.25f, 0.25f);
                        pausedBecauseOfTransientAudiofocusLoss = false;
                    }
                } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                        || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                    if (player.status() == PlayerStatus.PLAYING) {
                        Log.d(TAG, "Lost audio focus temporarily. Pausing...");
                        player.mediaPlayer.pause(); // Pause without telling the PlaybackService
                        pausedBecauseOfTransientAudiofocusLoss = true;
                        lostFocusToCall = isCallMode(audioManager.getMode());

                        audioFocusCanceller.removeCallbacksAndMessages(null);
                        audioFocusCanceller.postDelayed(() -> {
                            if (pausedBecauseOfTransientAudiofocusLoss) {
                                // Still did not get back the audio focus. Now actually pause.
                                // A call can last much longer than this: then keep the focus
                                // request, so that its end is still announced (AUDIOFOCUS_GAIN)
                                // and playback resumes, as "Resume after call" promises.
                                boolean waitForCall = lostFocusToCall && Prefs.shouldResumeAfterCall();
                                player.pause(!waitForCall, false);
                                if (waitForCall) {
                                    // queued after the pause, which clears the flags
                                    player.executor.submit(() -> resumeWhenCallEnds = true);
                                }
                            }
                        }, 30000);
                    }
                } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
                    Log.d(TAG, "Gained audio focus");
                    audioFocusCanceller.removeCallbacksAndMessages(null);
                    if (resumeWhenCallEnds) { // a long call ended => resume the real pause
                        resumeWhenCallEnds = false;
                        if (player.status() == PlayerStatus.PAUSED) {
                            player.resume();
                        }
                    } else if (pausedBecauseOfTransientAudiofocusLoss) { // we paused => play now
                        if (player.status() == PlayerStatus.PLAYING) {
                            if (shouldResume(lostFocusToCall, Prefs.shouldResumeAfterCall())) {
                                player.mediaPlayer.start();
                            } else {
                                // "Resume after Call" is off: stay paused, and say so
                                Log.d(TAG, "Call ended, not resuming");
                                player.pause(true, false);
                            }
                        }
                    } else { // we ducked => raise audio level back
                        player.setVolumeSync(1.0f, 1.0f);
                    }
                    pausedBecauseOfTransientAudiofocusLoss = false;
                }
                player.playerLock.unlock();
            });
        }
    };
}
