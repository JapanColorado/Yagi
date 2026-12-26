package dev.russell.yagi.model.feed;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import android.text.TextUtils;

import java.io.Serializable;
import java.util.HashSet;
import java.util.Set;

import dev.russell.yagi.model.playback.ClearVoiceLevel;
import dev.russell.yagi.model.playback.VolumeLeveling;

/**
 * Contains preferences for a single feed.
 */
public class FeedPreferences implements Serializable {

    public static final float SPEED_USE_GLOBAL = -1;
    public static final String TAG_ROOT = "#root";
    public static final String TAG_SEPARATOR = "\u001e";

    public enum AutoDeleteAction {
        GLOBAL,
        YES,
        NO
    }

    @NonNull
    private FeedFilter filter;
    private long feedID;

    public boolean isSkipSilence() {
        return skipSilence;
    }

    public void setSkipSilence(boolean skipSilence) {
        this.skipSilence = skipSilence;
    }

    /** This feed's own Clear voice strength (a {@code ClearVoiceLevel}); only used with {@link #isUseFeedEffect()}. */
    public int getClearVoiceLevel() {
        return clearVoiceLevel;
    }

    public void setClearVoiceLevel(int clearVoiceLevel) {
        this.clearVoiceLevel = ClearVoiceLevel.sanitize(clearVoiceLevel);
    }

    /** This feed's own Volume leveling mode (a {@code VolumeLeveling}); only used with {@link #isUseFeedEffect()}. */
    public int getVolumeLeveling() {
        return volumeLeveling;
    }

    public void setVolumeLeveling(int volumeLeveling) {
        this.volumeLeveling = VolumeLeveling.sanitize(volumeLeveling);
    }

    public boolean isMono() {
        return mono;
    }

    public void setMono(boolean mono) {
        this.mono = mono;
    }

    private boolean autoDownload;
    private boolean skipSilence;
    private int clearVoiceLevel;
    private int volumeLeveling = VolumeLeveling.OFF;
    private boolean mono;

    public boolean isUseFeedEffect() {
        return useFeedEffect;
    }

    public void setUseFeedEffect(boolean useFeedEffect) {
        this.useFeedEffect = useFeedEffect;
    }

    private boolean useFeedEffect;
    private boolean keepUpdated;
    private AutoDeleteAction autoDeleteAction;
    private VolumeAdaptionSetting volumeAdaptionSetting;
    private String username;
    private String password;
    private float feedPlaybackSpeed;
    private int feedSkipIntro;
    private int feedSkipEnding;
    private boolean showEpisodeNotification;
    /**
     * This feed's own choice for ad detection and skipping, or null to follow the global default
     * ({@code Prefs.isAdSkipEnabled()}). Never read this as the effective value; the core helper
     * {@code AdSkipUtils.isAdSkipEnabled(FeedPreferences)} resolves it against the default.
     */
    @Nullable
    private Boolean adSkipOverride = null;
    /**
     * This feed's own choice for how its video episodes play: TRUE as video, FALSE as audio only,
     * null to follow the global default ({@code Prefs.isPlayVideoAsVideo()}). Never read this as
     * the effective value; {@code VideoModeUtils.isVideoPreferred(FeedPreferences)} resolves it.
     */
    @Nullable
    private Boolean videoOverride = null;
    private boolean queueNewEpisodes = false;
    private final Set<String> tags = new HashSet<>();

    /**
     * @return TRUE or FALSE when the user chose ad skipping for this feed, null when the feed
     *         follows the global default.
     */
    @Nullable
    public Boolean getAdSkipOverride() {
        return adSkipOverride;
    }

    /** @param override TRUE or FALSE for this feed's own choice, null to follow the default. */
    public void setAdSkipOverride(@Nullable Boolean override) {
        this.adSkipOverride = override;
    }

    /**
     * @return TRUE (video) or FALSE (audio only) when the user chose how this feed's video
     *         episodes play, null when the feed follows the global default.
     */
    @Nullable
    public Boolean getVideoOverride() {
        return videoOverride;
    }

    /** @param override TRUE or FALSE for this feed's own choice, null to follow the default. */
    public void setVideoOverride(@Nullable Boolean override) {
        this.videoOverride = override;
    }

    /** Whether episodes this feed publishes from now on are added to the queue by themselves. */
    public boolean isQueueNewEpisodes() {
        return queueNewEpisodes;
    }

    public void setQueueNewEpisodes(boolean queueNewEpisodes) {
        this.queueNewEpisodes = queueNewEpisodes;
    }

    public FeedPreferences(long feedID, boolean autoDownload, AutoDeleteAction autoDeleteAction,
                           VolumeAdaptionSetting volumeAdaptionSetting, String username, String password) {
        this(feedID, autoDownload, true, autoDeleteAction, volumeAdaptionSetting,
                username, password, new FeedFilter(), SPEED_USE_GLOBAL, 0, 0, false, new HashSet<>(), false,
                ClearVoiceLevel.OFF, false, false);
    }

    public FeedPreferences(long feedID, boolean autoDownload, boolean keepUpdated,
                            AutoDeleteAction autoDeleteAction, VolumeAdaptionSetting volumeAdaptionSetting,
                            String username, String password, @NonNull FeedFilter filter, float feedPlaybackSpeed,
                            int feedSkipIntro, int feedSkipEnding, boolean showEpisodeNotification,
                            Set<String> tags, boolean skipSilence, int clearVoiceLevel, boolean mono, boolean isUseFeedEffect) {
        this.feedID = feedID;
        this.autoDownload = autoDownload;
        this.keepUpdated = keepUpdated;
        this.autoDeleteAction = autoDeleteAction;
        this.volumeAdaptionSetting = volumeAdaptionSetting;
        this.username = username;
        this.password = password;
        this.filter = filter;
        this.feedPlaybackSpeed = feedPlaybackSpeed;
        this.feedSkipIntro = feedSkipIntro;
        this.feedSkipEnding = feedSkipEnding;
        this.showEpisodeNotification = showEpisodeNotification;
        this.skipSilence = skipSilence;
        this.clearVoiceLevel = ClearVoiceLevel.sanitize(clearVoiceLevel);
        this.mono = mono;
        this.useFeedEffect = isUseFeedEffect;
        this.tags.addAll(tags);
    }

    /**
     * @return the filter for this feed
     */
    @NonNull public FeedFilter getFilter() {
        return filter;
    }

    public void setFilter(@NonNull FeedFilter filter) {
        this.filter = filter;
    }

    /**
     * @return true if this feed should be refreshed when everything else is being refreshed
     *         if false the feed should only be refreshed if requested directly.
     */
    public boolean getKeepUpdated() {
        return keepUpdated;
    }

    public void setKeepUpdated(boolean keepUpdated) {
        this.keepUpdated = keepUpdated;
    }

    /**
     * Compare another FeedPreferences with this one. The feedID, autoDownload and AutoDeleteAction attribute are excluded from the
     * comparison.
     *
     * @return True if the two objects are different.
     */
    public boolean compareWithOther(FeedPreferences other) {
        if (other == null) {
            return true;
        }
        if (!TextUtils.equals(username, other.username)) {
            return true;
        }
        if (!TextUtils.equals(password, other.password)) {
            return true;
        }
        return false;
    }

    /**
     * Update this FeedPreferences object from another one. The feedID, autoDownload and AutoDeleteAction attributes are excluded
     * from the update.
     */
    public void updateFromOther(FeedPreferences other) {
        if (other == null)
            return;
        this.username = other.username;
        this.password = other.password;
    }

    public long getFeedID() {
        return feedID;
    }

    public void setFeedID(long feedID) {
        this.feedID = feedID;
    }

    public boolean getAutoDownload() {
        return autoDownload;
    }

    public void setAutoDownload(boolean autoDownload) {
        this.autoDownload = autoDownload;
    }

    public AutoDeleteAction getAutoDeleteAction() {
        return autoDeleteAction;
    }

    /**
     * Volume reduction setting.
     * @return
     */
    public VolumeAdaptionSetting getVolumeAdaptionSetting() {
        return volumeAdaptionSetting;
    }

    public void setAutoDeleteAction(AutoDeleteAction autoDeleteAction) {
        this.autoDeleteAction = autoDeleteAction;
    }

    public void setVolumeAdaptionSetting(VolumeAdaptionSetting volumeAdaptionSetting) {
        this.volumeAdaptionSetting = volumeAdaptionSetting;
    }

    public AutoDeleteAction getCurrentAutoDelete() {
        return autoDeleteAction;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public float getFeedPlaybackSpeed() {
        return feedPlaybackSpeed;
    }

    public void setFeedPlaybackSpeed(float playbackSpeed) {
        feedPlaybackSpeed = playbackSpeed;
    }

    public void setFeedSkipIntro(int skipIntro) {
        feedSkipIntro = skipIntro;
    }

    public int getFeedSkipIntro() {
        return feedSkipIntro;
    }

    public void setFeedSkipEnding(int skipEnding) {
        feedSkipEnding = skipEnding;
    }

    public int getFeedSkipEnding() {
        return feedSkipEnding;
    }

    public Set<String> getTags() {
        return tags;
    }

    public String getTagsAsString() {
        return TextUtils.join(TAG_SEPARATOR, tags);
    }

    /**
     * getter for preference if notifications should be display for new episodes.
     * @return true for displaying notifications
     */
    public boolean getShowEpisodeNotification() {
        return showEpisodeNotification;
    }

    public void setShowEpisodeNotification(boolean showEpisodeNotification) {
        this.showEpisodeNotification = showEpisodeNotification;
    }
}
