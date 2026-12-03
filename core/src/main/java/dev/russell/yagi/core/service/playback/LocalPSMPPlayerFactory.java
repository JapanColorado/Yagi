package dev.russell.yagi.core.service.playback;

import android.media.AudioManager;
import android.os.PowerManager;
import android.util.Log;

import org.antennapod.audio.MediaPlayer;
import org.greenrobot.eventbus.EventBus;

import dev.russell.yagi.core.util.playback.IPlayer;
import dev.russell.yagi.core.util.playback.MediaPlayerError;
import dev.russell.yagi.event.PlayerErrorEvent;
import dev.russell.yagi.event.playback.BufferUpdateEvent;
import dev.russell.yagi.model.playback.Playable;

/**
 * Creates the concrete {@link IPlayer} that {@link LocalPSMP} plays with - an
 * {@link ExoPlayerWrapper} - configures it and wires up every player listener (completion, seek complete, buffering,
 * info and error), translating those callbacks into {@link EventBus} events and calls back into
 * {@link LocalPSMP}. It also detaches the listeners again before the player is released.
 */
class LocalPSMPPlayerFactory {
    private static final String TAG = "LocalMediaPlayer";

    private final LocalPSMP player;

    LocalPSMPPlayerFactory(LocalPSMP player) {
        this.player = player;
    }

    /**
     * Creates the player for the given media and attaches the listeners to it. The already released
     * {@code current} player is passed in for the caller's convenience and not used.
     */
    IPlayer createAndWire(IPlayer current, Playable media) {
        IPlayer mediaPlayer = new ExoPlayerWrapper(player.playerContext());

        mediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mediaPlayer.setWakeMode(player.playerContext(), PowerManager.PARTIAL_WAKE_LOCK);
        setMediaPlayerListeners(mediaPlayer, media);
        return mediaPlayer;
    }

    private void setMediaPlayerListeners(IPlayer mp, Playable media) {
        if (mp == null || media == null) {
            return;
        }
        if (mp instanceof ExoPlayerWrapper) {
            ExoPlayerWrapper ap = (ExoPlayerWrapper) mp;
            ap.setOnCompletionListener(audioCompletionListener);
            ap.setOnSeekCompleteListener(audioSeekCompleteListener);
            ap.setOnBufferingUpdateListener(audioBufferingUpdateListener);
            ap.setOnErrorListener(message -> EventBus.getDefault().postSticky(new PlayerErrorEvent(message)));
            ap.setOnInfoListener(audioInfoListener);
        } else {
            Log.w(TAG, "Unknown media player: " + mp);
        }
    }

    void clearMediaPlayerListeners(IPlayer mediaPlayer) {
        if (mediaPlayer instanceof ExoPlayerWrapper) {
            ExoPlayerWrapper ap = (ExoPlayerWrapper) mediaPlayer;
            ap.setOnCompletionListener(x -> { });
            ap.setOnSeekCompleteListener(x -> { });
            ap.setOnBufferingUpdateListener((arg0, percent) -> { });
            ap.setOnErrorListener(x -> { });
            ap.setOnInfoListener((arg0, what, extra) -> false);
        }
    }

    private final MediaPlayer.OnCompletionListener audioCompletionListener =
            mp -> genericOnCompletion();

    private void genericOnCompletion() {
        player.onPlaybackCompletedByPlayer();
    }

    private final MediaPlayer.OnBufferingUpdateListener audioBufferingUpdateListener =
            (mp, percent) -> EventBus.getDefault().post(BufferUpdateEvent.progressUpdate(0.01f * percent));

    private final MediaPlayer.OnInfoListener audioInfoListener =
            (mp, what, extra) -> genericInfoListener(what);

    private boolean genericInfoListener(int what) {
        switch (what) {
            case android.media.MediaPlayer.MEDIA_INFO_BUFFERING_START:
                EventBus.getDefault().post(BufferUpdateEvent.started());
                return true;
            case android.media.MediaPlayer.MEDIA_INFO_BUFFERING_END:
                EventBus.getDefault().post(BufferUpdateEvent.ended());
                return true;
            default:
                return true;
        }
    }

    @SuppressWarnings("unused")
    private final MediaPlayer.OnErrorListener audioErrorListener =
            (mp, what, extra) -> {
                if (mp != null && mp.canFallback()) {
                    mp.fallback();
                    return true;
                } else {
                    return genericOnError(mp, what, extra);
                }
            };

    private boolean genericOnError(Object inObj, int what, int extra) {
        EventBus.getDefault().postSticky(
                new PlayerErrorEvent(MediaPlayerError.getErrorString(player.playerContext(), what)));
        return true;
    }

    private final MediaPlayer.OnSeekCompleteListener audioSeekCompleteListener =
            mp -> genericSeekCompleteListener();

    private void genericSeekCompleteListener() {
        player.onSeekComplete();
    }
}
