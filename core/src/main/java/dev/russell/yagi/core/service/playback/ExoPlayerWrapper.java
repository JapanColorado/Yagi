package dev.russell.yagi.core.service.playback;

import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.view.SurfaceHolder;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.util.Consumer;
import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.DefaultLoadControl;
import com.google.android.exoplayer2.DefaultRenderersFactory;
import com.google.android.exoplayer2.ExoPlaybackException;
import com.google.android.exoplayer2.Format;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.PlaybackParameters;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.SeekParameters;
import com.google.android.exoplayer2.SimpleExoPlayer;
import com.google.android.exoplayer2.audio.AudioAttributes;
import com.google.android.exoplayer2.audio.AudioCapabilities;
import com.google.android.exoplayer2.audio.AudioSink;
import com.google.android.exoplayer2.audio.DefaultAudioSink;
import com.google.android.exoplayer2.ext.okhttp.OkHttpDataSource;
import com.google.android.exoplayer2.extractor.DefaultExtractorsFactory;
import com.google.android.exoplayer2.extractor.mp3.Mp3Extractor;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.source.TrackGroupArray;
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector;
import com.google.android.exoplayer2.trackselection.ExoTrackSelection;
import com.google.android.exoplayer2.trackselection.MappingTrackSelector;
import com.google.android.exoplayer2.trackselection.TrackSelectionArray;
import com.google.android.exoplayer2.ui.DefaultTrackNameProvider;
import com.google.android.exoplayer2.ui.TrackNameProvider;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DefaultDataSourceFactory;

import com.google.android.exoplayer2.upstream.HttpDataSource;
import com.google.android.exoplayer2.video.VideoSize;

import dev.russell.yagi.core.ClientConfig;
import dev.russell.yagi.core.R;
import dev.russell.yagi.core.dsp.ClearVoiceAudioProcessor;
import dev.russell.yagi.core.dsp.PlayerAudioProcessorChain;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.service.download.PodcastHttpClient;
import dev.russell.yagi.core.service.download.HttpCredentialEncoder;
import dev.russell.yagi.core.util.NetworkUtils;
import dev.russell.yagi.core.util.playback.DownMixAudioProcessor;
import dev.russell.yagi.core.util.playback.IPlayer;
import dev.russell.yagi.event.playback.VideoFirstFrameEvent;
import dev.russell.yagi.event.playback.VideoSizeChangedEvent;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.playback.ClearVoiceLevel;
import dev.russell.yagi.model.playback.VolumeLeveling;
import dev.russell.yagi.playback.base.PlaybackServiceMediaPlayer;
import io.reactivex.Observable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;
import org.antennapod.audio.MediaPlayer;
import org.greenrobot.eventbus.EventBus;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

public class ExoPlayerWrapper implements IPlayer {
    private static final String TAG = "ExoPlayerWrapper";
    public static final int ERROR_CODE_OFFSET = 1000;
    private final Context context;
    private final Disposable bufferingUpdateDisposable;
    private SimpleExoPlayer exoPlayer;
    private MediaSource mediaSource;
    private MediaPlayer.OnSeekCompleteListener audioSeekCompleteListener;
    private MediaPlayer.OnCompletionListener audioCompletionListener;
    private Consumer<String> audioErrorListener;
    private MediaPlayer.OnBufferingUpdateListener bufferingUpdateListener;
    private PlaybackParameters playbackParameters;
    private MediaPlayer.OnInfoListener infoListener;
    private DefaultTrackSelector trackSelector;
    /** Last size reported by {@code onVideoSizeChanged}; 0 until the first video frame. */
    private volatile int videoWidth = 0;
    private volatile int videoHeight = 0;
    public DownMixAudioProcessor downMixAudioProcessor = null;
    private ClearVoiceAudioProcessor clearVoiceAudioProcessor = null;
    /** Kept here so that a player rebuilt by {@link #reset()} starts with the same level. */
    private volatile int clearVoiceLevel = ClearVoiceLevel.OFF;
    private volatile int volumeLeveling = VolumeLeveling.OFF;
    /** Kept so that a player made again by {@link #reset()} holds the same wake lock. */
    @C.WakeMode
    private int wakeMode = C.WAKE_MODE_NONE;
    /** The stream that is searched for ads while it plays; null for anything else. */
    @Nullable
    private StreamFile streamFile;


    ExoPlayerWrapper(Context context) {
        this.context = context;
        createPlayer();
        playbackParameters = exoPlayer.getPlaybackParameters();
        bufferingUpdateDisposable = Observable.interval(2, TimeUnit.SECONDS)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(tickNumber -> {
                    if (bufferingUpdateListener != null) {
                        bufferingUpdateListener.onBufferingUpdate(null, exoPlayer.getBufferedPercentage());
                    }
                }, error -> Log.e(TAG, "Buffering update timer failed", error));
    }

    private void createPlayer() {
        downMixAudioProcessor = new DownMixAudioProcessor();
        clearVoiceAudioProcessor = new ClearVoiceAudioProcessor();
        clearVoiceAudioProcessor.setLevel(clearVoiceLevel);
        clearVoiceAudioProcessor.setVolumeLeveling(volumeLeveling);
        DefaultLoadControl.Builder loadControl = new DefaultLoadControl.Builder();
        loadControl.setBufferDurationsMs(30000, 120000,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS);
        loadControl.setBackBuffer(Prefs.getRewindSecs() * 1000 + 500, true);
        // The byte budget would otherwise follow the selected tracks: 13 MB with the video track
        // switched off, against 144 MB with it on. A progressive video file still downloads its
        // video samples when the track is off, so audio-only playback of a streamed video got
        // well under the 30 s minimum buffer and stalled on every network dip. A fixed budget
        // sized for muxed audio+video fixes that; audio files reach the 120 s max duration long
        // before they reach it, and the allocator only grows as data actually arrives.
        loadControl.setTargetBufferBytes(DefaultLoadControl.DEFAULT_MUXED_BUFFER_SIZE);
        trackSelector = new DefaultTrackSelector(context);
        // No surface yet: decode no video until one is attached (see setDisplay).
        trackSelector.setParameters(trackSelector.buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true));
        exoPlayer = new SimpleExoPlayer.Builder(context, new DownMixRenderFactory(context))
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl.build())
                .build();
        exoPlayer.setSeekParameters(SeekParameters.EXACT);
        exoPlayer.setWakeMode(wakeMode);
        exoPlayer.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(@Player.State int playbackState) {
                if (audioCompletionListener != null && playbackState == Player.STATE_ENDED) {
                    audioCompletionListener.onCompletion(null);
                } else if (infoListener != null && playbackState == Player.STATE_BUFFERING) {
                    infoListener.onInfo(null, android.media.MediaPlayer.MEDIA_INFO_BUFFERING_START, 0);
                } else if (infoListener != null) {
                    infoListener.onInfo(null, android.media.MediaPlayer.MEDIA_INFO_BUFFERING_END, 0);
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                if (audioErrorListener != null) {
                    if (NetworkUtils.wasDownloadBlocked(error)) {
                        audioErrorListener.accept(context.getString(R.string.download_error_blocked));
                    } else {
                        Throwable cause = error.getCause();
                        if (cause instanceof HttpDataSource.HttpDataSourceException) {
                            if (cause.getCause() != null) {
                                cause = cause.getCause();
                            }
                        }
                        if (cause != null && "Source error".equals(cause.getMessage())) {
                            cause = cause.getCause();
                        }
                        audioErrorListener.accept(cause != null ? cause.getMessage() : error.getMessage());
                    }
                }
            }

            @Override
            public void onVideoSizeChanged(@NonNull VideoSize size) {
                if (size.width <= 0 || size.height <= 0) {
                    return;
                }
                videoWidth = Math.round(size.width * size.pixelWidthHeightRatio);
                videoHeight = size.height;
                EventBus.getDefault().post(new VideoSizeChangedEvent(videoWidth, videoHeight));
            }

            @Override
            public void onRenderedFirstFrame() {
                EventBus.getDefault().post(new VideoFirstFrameEvent());
            }

            @Override
            public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition,
                                                @NonNull Player.PositionInfo newPosition,
                                                @Player.DiscontinuityReason int reason) {
                if (audioSeekCompleteListener != null && reason == Player.DISCONTINUITY_REASON_SEEK) {
                    audioSeekCompleteListener.onSeekComplete(null);
                }
            }
        });
    }

    public class DownMixRenderFactory extends DefaultRenderersFactory {
        public DownMixRenderFactory(Context context) {
            super(context);
        }

        @Override
        public AudioSink buildAudioSink(Context context, boolean z, boolean z2, boolean z3) {
            return new DefaultAudioSink.Builder()
                    .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                    .setAudioProcessorChain(new PlayerAudioProcessorChain(
                            ExoPlayerWrapper.this.downMixAudioProcessor,
                            ExoPlayerWrapper.this.clearVoiceAudioProcessor))
                    .build();
        }
    }

    @Override
    public boolean canDownmix() {
        return true;
    }

    @Override
    public int getCurrentPosition() {
        return (int) exoPlayer.getCurrentPosition();
    }

    @Override
    public float getCurrentSpeedMultiplier() {
        return playbackParameters.speed;
    }

    @Override
    public int getDuration() {
        if (exoPlayer.getDuration() == C.TIME_UNSET) {
            return PlaybackServiceMediaPlayer.INVALID_TIME;
        }
        return (int) exoPlayer.getDuration();
    }

    @Override
    public boolean isPlaying() {
        return exoPlayer.getPlayWhenReady();
    }

    @Override
    public void pause() {
        exoPlayer.pause();
    }

    @Override
    public void prepare() throws IllegalStateException {
        exoPlayer.setMediaSource(mediaSource, false);
        exoPlayer.prepare();
    }

    @Override
    public void release() {
        bufferingUpdateDisposable.dispose();
        if (exoPlayer != null) {
            exoPlayer.release();
        }
        closeStreamFile();
        audioSeekCompleteListener = null;
        audioCompletionListener = null;
        audioErrorListener = null;
        bufferingUpdateListener = null;
    }

    @Override
    public void reset() {
        exoPlayer.release();
        closeStreamFile();
        createPlayer();
    }

    @Override
    public void seekTo(int i) throws IllegalStateException {
        exoPlayer.seekTo(i);
        if (audioSeekCompleteListener != null) {
            audioSeekCompleteListener.onSeekComplete(null);
        }
    }

    @Override
    public void setAudioStreamType(int i) {
        AudioAttributes a = exoPlayer.getAudioAttributes();
        AudioAttributes.Builder b = new AudioAttributes.Builder();
        b.setContentType(i);
        b.setFlags(a.flags);
        b.setUsage(a.usage);
        exoPlayer.setAudioAttributes(b.build(), false);
    }

    public void setDataSource(String s, String user, String password)
            throws IllegalArgumentException, IllegalStateException {
        Log.d(TAG, "setDataSource -> " + s);
        closeStreamFile();
        StreamAds.forget();
        setMediaSource(new DefaultDataSourceFactory(context, null, httpDataSourceFactory(user, password)), s);
    }

    private static OkHttpDataSource.Factory httpDataSourceFactory(String user, String password) {
        final OkHttpDataSource.Factory httpDataSourceFactory =
                new OkHttpDataSource.Factory(PodcastHttpClient.getHttpClient())
                        .setUserAgent(ClientConfig.USER_AGENT);

        if (!TextUtils.isEmpty(user) && !TextUtils.isEmpty(password)) {
            final HashMap<String, String> requestProperties = new HashMap<>();
            requestProperties.put(
                    "Authorization",
                    HttpCredentialEncoder.encode(user, password, "ISO-8859-1")
            );
            httpDataSourceFactory.setDefaultRequestProperties(requestProperties);
        }
        return httpDataSourceFactory;
    }

    private void setMediaSource(DataSource.Factory dataSourceFactory, String s) {
        DefaultExtractorsFactory extractorsFactory = new DefaultExtractorsFactory();
        extractorsFactory.setConstantBitrateSeekingEnabled(true);
        extractorsFactory.setMp3ExtractorFlags(Mp3Extractor.FLAG_DISABLE_ID3_METADATA);
        ProgressiveMediaSource.Factory f = new ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory);
        final MediaItem mediaItem = MediaItem.fromUri(Uri.parse(s));
        mediaSource = f.createMediaSource(mediaItem);
    }

    @Override
    public void setDataSource(String s) throws IllegalArgumentException, IllegalStateException {
        setDataSource(s, null, null);
    }

    /**
     * Streams an episode through a temporary file in which {@link StreamAdFinder} looks for ads
     * while it plays. Falls back to plain streaming when that file cannot be made.
     */
    void setSearchedStream(@NonNull FeedMedia media, String user, String password) {
        DataSource.Factory network = httpDataSourceFactory(user, password);
        StreamFile file;
        try {
            file = new StreamFile(context.getCacheDir(), network, Uri.parse(media.getStreamUrl()),
                    NetworkUtils::isNetworkRestricted);
        } catch (IOException e) {
            Log.w(TAG, "Streaming without a look for ads", e);
            setDataSource(media.getStreamUrl(), user, password);
            return;
        }
        closeStreamFile();
        streamFile = file;
        file.start();
        StreamAdFinder.start(file, media);
        setMediaSource(() -> new StreamFileDataSource(file, network), media.getStreamUrl());
    }

    private void closeStreamFile() {
        if (streamFile != null) {
            streamFile.close();
            streamFile = null;
        }
    }

    /**
     * Attaches the video player's surface, or detaches it (null) when the episode goes on as audio
     * only. Without a surface the video track is switched off as well: ExoPlayer would otherwise
     * keep decoding video into a placeholder surface, which costs battery and makes a video the
     * device cannot decode fail an episode that is only being listened to.
     */
    @Override
    public void setDisplay(SurfaceHolder sh) {
        exoPlayer.setVideoSurfaceHolder(sh);
        trackSelector.setParameters(trackSelector.buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, sh == null));
    }

    @Override
    public void setPlaybackParams(float speed, boolean skipSilence) {
        playbackParameters = new PlaybackParameters(speed, playbackParameters.pitch);
        exoPlayer.setSkipSilenceEnabled(skipSilence);
        exoPlayer.setPlaybackParameters(playbackParameters);
    }

    @Override
    public void setDownmix(boolean enable) {
        downMixAudioProcessor.setEnable(enable);
    }

    @Override
    public void setClearVoiceLevel(int level) {
        clearVoiceLevel = level;
        clearVoiceAudioProcessor.setLevel(level);
    }

    @Override
    public void setVolumeLeveling(int mode) {
        volumeLeveling = mode;
        clearVoiceAudioProcessor.setVolumeLeveling(mode);
    }

    @Override
    public void setVolume(float v, float v1) {
        exoPlayer.setVolume(v);
    }

    @Override
    public void setWakeMode(Context context, int i) {
        // Without a wake lock the CPU sleeps once the screen is off and playback stops after a
        // while ("Optimized" battery use makes that quick). ExoPlayer holds a partial wake lock
        // only while it is playing. Streams also need the Wi-Fi awake, which LocalPSMP's own
        // Wi-Fi lock (acquireWifiLockIfNecessary) already covers.
        wakeMode = C.WAKE_MODE_LOCAL;
        exoPlayer.setWakeMode(wakeMode);
    }

    @Override
    public void start() {
        exoPlayer.play();
        // Can't set params when paused - so always set it on start in case they changed
        exoPlayer.setPlaybackParameters(playbackParameters);
    }

    @Override
    public void stop() {
        exoPlayer.stop();
    }

    @Override
    public List<String> getAudioTracks() {
        List<String> trackNames = new ArrayList<>();
        TrackNameProvider trackNameProvider = new DefaultTrackNameProvider(context.getResources());
        for (Format format : getFormats()) {
            trackNames.add(trackNameProvider.getTrackName(format));
        }
        return trackNames;
    }

    private List<Format> getFormats() {
        List<Format> formats = new ArrayList<>();
        MappingTrackSelector.MappedTrackInfo trackInfo = trackSelector.getCurrentMappedTrackInfo();
        if (trackInfo == null) {
            return Collections.emptyList();
        }
        TrackGroupArray trackGroups = trackInfo.getTrackGroups(getAudioRendererIndex());
        for (int i = 0; i < trackGroups.length; i++) {
            formats.add(trackGroups.get(i).getFormat(0));
        }
        return formats;
    }

    @Override
    public void setAudioTrack(int track) {
        MappingTrackSelector.MappedTrackInfo trackInfo = trackSelector.getCurrentMappedTrackInfo();
        if (trackInfo == null) {
            return;
        }
        TrackGroupArray trackGroups = trackInfo.getTrackGroups(getAudioRendererIndex());
        DefaultTrackSelector.SelectionOverride override = new DefaultTrackSelector.SelectionOverride(track, 0);
        DefaultTrackSelector.Parameters.Builder params = trackSelector.buildUponParameters()
                .setSelectionOverride(getAudioRendererIndex(), trackGroups, override);
        trackSelector.setParameters(params);
    }

    private int getAudioRendererIndex() {
        for (int i = 0; i < exoPlayer.getRendererCount(); i++) {
            if (exoPlayer.getRendererType(i) == C.TRACK_TYPE_AUDIO) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public int getSelectedAudioTrack() {
        TrackSelectionArray trackSelections = exoPlayer.getCurrentTrackSelections();
        List<Format> availableFormats = getFormats();
        for (int i = 0; i < trackSelections.length; i++) {
            ExoTrackSelection track = (ExoTrackSelection) trackSelections.get(i);
            if (track == null) {
                continue;
            }
            if (availableFormats.contains(track.getSelectedFormat())) {
                return availableFormats.indexOf(track.getSelectedFormat());
            }
        }
        return -1;
    }

    void setOnCompletionListener(MediaPlayer.OnCompletionListener audioCompletionListener) {
        this.audioCompletionListener = audioCompletionListener;
    }

    void setOnSeekCompleteListener(MediaPlayer.OnSeekCompleteListener audioSeekCompleteListener) {
        this.audioSeekCompleteListener = audioSeekCompleteListener;
    }

    void setOnErrorListener(Consumer<String> audioErrorListener) {
        this.audioErrorListener = audioErrorListener;
    }

    /** The display width of the video (non-square pixels applied), or 0 before the first frame. */
    int getVideoWidth() {
        return videoWidth;
    }

    int getVideoHeight() {
        return videoHeight;
    }

    void setOnBufferingUpdateListener(MediaPlayer.OnBufferingUpdateListener bufferingUpdateListener) {
        this.bufferingUpdateListener = bufferingUpdateListener;
    }

    public void setOnInfoListener(MediaPlayer.OnInfoListener infoListener) {
        this.infoListener = infoListener;
    }

    public int getAudioSessionId() {
        return exoPlayer.getAudioSessionId();
    }
}
