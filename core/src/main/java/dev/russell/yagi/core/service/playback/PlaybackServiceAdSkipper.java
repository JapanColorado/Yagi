package dev.russell.yagi.core.service.playback;

import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import org.greenrobot.eventbus.EventBus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.russell.yagi.core.adskip.AdAnalysisWorker;
import dev.russell.yagi.core.adskip.ChapterAdMatcher;
import dev.russell.yagi.core.feed.util.AdSkipUtils;
import dev.russell.yagi.core.feed.util.VideoModeUtils;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.event.adskip.AdSkipUndoEvent;
import dev.russell.yagi.event.adskip.AdSkipUndoneEvent;
import dev.russell.yagi.event.adskip.AdSkippedEvent;
import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.playback.Playable;
import io.reactivex.Completable;
import io.reactivex.Single;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;

/**
 * Skips the stored ad segments of the episode {@link PlaybackService} is playing.
 *
 * <p>It owns the segments of the current episode (loaded off the main thread whenever the
 * playable changes or the stored segments change), the set of segments that must not be skipped
 * again during this playback, and the decision the one-second ticker asks it for every second.
 *
 * <p>Skips leave a margin at both ends, so a boundary that is a few seconds off (a description
 * timestamp, dynamically inserted ads, the detector's estimate) costs a little ad rather than a
 * little show. At the start it is the listener's choice ({@link Prefs#getAdSkipDelayMs()}, "Wait
 * before skipping"): the skip is due that far into the segment. At the end it is always
 * {@link #END_MARGIN_MS}: the skip lands that far before the segment's end
 * ({@link #SPLICED_END_MARGIN_MS} when the end is a seam in the file). A segment too short
 * to leave {@link #MIN_SKIP_MS} between the two margins plays.
 *
 * <p>Segments that overlap or follow each other within {@link #CHAIN_GAP_MS} (one break found by
 * several sources, or spots back to back) are skipped as one, so a break costs one jump.
 *
 * <p>Three rules keep the feature from fighting the listener. A segment is only skipped when
 * playback <em>ran into</em> it: it played on from before the segment without a jump
 * ({@link #playedInto}), or is within {@link #ENTRY_WINDOW_MS} (scaled by the playback speed) of the
 * point where the skip is due. Seeking into the middle of a segment is taken as "I want to hear this"
 * and suppresses it instead. A skipped stretch is suppressed immediately
 * (as a time range, see {@link SuppressedRanges}), so undoing a skip cannot be undone again by the
 * next tick, by another segment of the same break, or by an analysis that replaces the segments
 * meanwhile. And going back into a stretch that was just skipped, with any rewind control (the
 * notification, a headset, a car, the lock screen or the app) within {@link #UNDO_WINDOW_MS} of
 * the skip, undoes it: playback returns to where the skip happened.
 *
 * <p>It also keeps the episode's chapter ad segments in step with the chapters the service
 * loaded (the feed's, the file's, the Podcasting 2.0 chapter file's or the description's), so
 * labelled breaks are skipped in streamed episodes and episodes analysed before their chapters
 * were known.
 *
 * <p>Ads that a host stitched in are only right for the bytes they were found in, and a stream and
 * a download of one episode carry different ones. When playback goes on in the downloaded file
 * everything is loaded afresh ({@link #onMediaChanged}); while a stream goes on after its episode was
 * downloaded, the stream keeps its own ads ({@link #fitToStream}).
 *
 * <p>This class never shows UI. It posts {@link AdSkippedEvent} and the app layer decides whether
 * to show a snackbar with an Undo action.
 */
class PlaybackServiceAdSkipper {
    private static final String TAG = "PlaybackService";

    /**
     * How far past the point where a segment's skip is due playback may be and still count as
     * having just run into it. Scaled by the playback speed because the ticker runs in wall-clock
     * seconds while positions advance in media time.
     */
    @VisibleForTesting
    static final long ENTRY_WINDOW_MS = 3000;

    /**
     * How much of the end of a segment is played: a skip lands this far before it. In media time.
     * Independent of the delay before a skip, which the listener chooses.
     */
    @VisibleForTesting
    static final long END_MARGIN_MS = 3000;

    /**
     * {@link #END_MARGIN_MS} for a break that ends at a seam in the file
     * ({@link AdSegment.Source#SPLICED}): the show starts right there, not a few seconds around it.
     */
    @VisibleForTesting
    static final long SPLICED_END_MARGIN_MS = 300;

    /** A jump shorter than this is not worth doing; such a segment simply plays. */
    @VisibleForTesting
    static final long MIN_SKIP_MS = 3000;

    /** Segments closer than this are one break: one jump, from the first lead-in to the last end. */
    @VisibleForTesting
    static final long CHAIN_GAP_MS = 6000;

    /**
     * For this long (wall clock) after a skip, seeking back into the skipped stretch undoes the
     * skip instead, so the rewind button works as Undo wherever the listener is.
     */
    @VisibleForTesting
    static final long UNDO_WINDOW_MS = 30_000;

    /** Differences between two looks at the position that do not make a jump. */
    private static final long FOLLOW_SLACK_MS = 2500;

    /** How long after playback starts or resumes the ticker looks at it for the first time. */
    private static final long FIRST_LOOK_MS = 1000;

    /** Never seek to within this of the end of the episode; that is what skipping is for. */
    private static final long END_GUARD_MS = 1000;

    private final PlaybackService service;

    /** The segments of {@link #segmentsItemId}, earliest first. Never null. */
    @NonNull
    private List<AdSegment> segments = Collections.emptyList();

    /** The episode {@link #segments} belongs to, or 0 when nothing is loaded. */
    private long segmentsItemId = 0;

    /** Whether {@link #segments} were loaded for a stream of the episode or for its file. */
    private boolean segmentsStreamed;

    /** Stretches that must not be skipped again while this episode plays. */
    private final SuppressedRanges suppressed = new SuppressedRanges();

    /**
     * Where playback has run on from without a jump, or -1 before the first look. 0 after a change
     * from the stream to the file: wherever that lands, the listener did not choose the place.
     */
    private long playedFromMs = -1;
    private long lastPositionMs = -1;
    private long lastLookElapsedMs;
    /** Playback was paused since the last look, so the time in between was not played. */
    private boolean pausedSinceLook;

    /** The last skip of this episode, for rewind-to-undo; null when there is none to undo. */
    @Nullable
    private Skip lastSkip;

    /** One skip that may still be undone. */
    @VisibleForTesting
    static final class Skip {
        final long itemId;
        /** Where playback was when it jumped, and where it landed. */
        final long fromMs;
        final long toMs;
        /** The stretch that was skipped (the segments' own edges). */
        final long rangeStartMs;
        final long rangeEndMs;
        /** {@link android.os.SystemClock#elapsedRealtime()} of the jump. */
        final long atElapsedMs;

        Skip(long itemId, long fromMs, long toMs, long rangeStartMs, long rangeEndMs,
             long atElapsedMs) {
            this.itemId = itemId;
            this.fromMs = fromMs;
            this.toMs = toMs;
            this.rangeStartMs = rangeStartMs;
            this.rangeEndMs = rangeEndMs;
            this.atElapsedMs = atElapsedMs;
        }
    }

    @Nullable
    private Disposable segmentLoader;

    @Nullable
    private Disposable chapterSegmentWriter;

    PlaybackServiceAdSkipper(PlaybackService service) {
        this.service = service;
    }

    /**
     * Loads the segments of a newly selected playable. Repeated calls for the episode that is
     * already loaded do nothing, so resuming playback does not forget which segments the user
     * asked to keep; unless it now plays from its download instead of a stream, or the other way
     * round: other segments fit then.
     */
    void onMediaChanged(@Nullable Playable playable) {
        long itemId = itemIdOf(playable);
        if (itemId == 0) {
            reset();
            return;
        }
        boolean streamed = service.isStreaming();
        if (itemId == segmentsItemId) {
            if (streamed == segmentsStreamed) {
                return;
            }
            if (VideoModeUtils.isAudioOnlyDownload(playable)) {
                // The file is the sound of the very same video: every time stays right.
                segmentsStreamed = streamed;
                load(itemId);
                return;
            }
            Log.d(TAG, "Now playing " + (streamed ? "a stream" : "the download") + ", loading its ads");
            boolean chosen = suppressed.contains(lastPositionMs);
            reset();
            playedFromMs = chosen ? -1 : 0;
        } else {
            reset();
        }
        segmentsItemId = itemId;
        segmentsStreamed = streamed;
        load(itemId);
        enqueueAnalysisIfNeeded(playable);
        onChaptersLoaded(playable);
    }

    /**
     * Stores the ad segments the playable's loaded chapters call for (chapters titled "Sponsor",
     * "Ad break" and so on), replacing the episode's chapter segments when they differ. Does
     * nothing until the chapters are loaded, or when ads are off for the episode.
     */
    void onChaptersLoaded(@Nullable Playable playable) {
        long itemId = itemIdOf(playable);
        if (playable == null || itemId == 0 || playable.getChapters() == null
                || playable.getChapters().isEmpty() || !AdSkipUtils.isAdSkipEnabled(playable)) {
            return;
        }
        List<AdSegment> wanted = ChapterAdMatcher.match(new ArrayList<>(playable.getChapters()),
                playable.getDuration(), itemId);
        if (chapterSegmentWriter != null) {
            chapterSegmentWriter.dispose();
        }
        chapterSegmentWriter = Completable
                .fromAction(() -> AdAnalysisWorker.replaceChapterSegmentsIfChanged(itemId, wanted))
                .subscribeOn(Schedulers.io())
                .subscribe(() -> { }, error -> Log.e(TAG,
                        "Could not store the chapter ad segments of episode " + itemId, error));
        service.addServiceDisposable(chapterSegmentWriter);
    }

    /**
     * A downloaded episode that predates the feature (or slipped past the download hook, or whose
     * feed only just had detection switched on) is analysed while it plays; results arrive through
     * AdSegmentsChangedEvent. Does nothing when ads are off for the episode or it was analysed.
     */
    private void enqueueAnalysisIfNeeded(@Nullable Playable playable) {
        if (!(playable instanceof FeedMedia)) {
            return;
        }
        Disposable analysis = AdAnalysisWorker.enqueueOnPlayback(service, (FeedMedia) playable);
        if (analysis != null) {
            service.addServiceDisposable(analysis);
        }
    }

    /** Playback was paused: the time until the next look is not time played. */
    void onPlaybackPaused() {
        pausedSinceLook = true;
    }

    /** Re-reads the segments of the current episode after they changed in the database. */
    void onSegmentsChanged(long feedItemId) {
        if (feedItemId != 0 && feedItemId == segmentsItemId) {
            load(feedItemId);
        }
    }

    /**
     * Seeks back to where the skip started. The skipped stretch stays suppressed (it was
     * suppressed before the skip was posted), so playback is not thrown forward again a second
     * later.
     */
    void onUndo(@NonNull AdSkipUndoEvent event) {
        if (event.getFeedItemId() != segmentsItemId) {
            return;
        }
        suppressed.add(event.getFromMs(), event.getFromMs() + 1);
        Skip skip = lastSkip;
        if (skip != null && skip.itemId == event.getFeedItemId()) {
            suppressed.add(skip.rangeStartMs, skip.rangeEndMs);
        }
        lastSkip = null;
        service.seekTo((int) event.getFromMs());
    }

    /**
     * Where a seek from {@code positionMs} to {@code targetMs} should really go: back to where the
     * last skip happened when the listener rewinds into the stretch it just skipped (rewind as
     * Undo), otherwise {@code targetMs} itself.
     */
    long redirectSeek(long positionMs, long targetMs) {
        long target = undoTarget(lastSkip, segmentsItemId, positionMs, targetMs,
                android.os.SystemClock.elapsedRealtime());
        if (target == targetMs) {
            return targetMs;
        }
        Skip skip = lastSkip;
        if (skip != null) {
            suppressed.add(skip.rangeStartMs, skip.rangeEndMs);
            Log.d(TAG, "Rewind into a skipped ad: back to " + skip.fromMs);
            EventBus.getDefault().post(new AdSkipUndoneEvent(skip.itemId));
        }
        lastSkip = null;
        return target;
    }

    /**
     * The pure decision of {@link #redirectSeek}: {@code skip.fromMs} when a backward seek lands
     * inside the stretch that skip jumped over, from at or after where it landed, within
     * {@link #UNDO_WINDOW_MS} of it; {@code targetMs} otherwise.
     */
    @VisibleForTesting
    static long undoTarget(@Nullable Skip skip, long itemId, long positionMs, long targetMs,
                           long nowElapsedMs) {
        if (skip == null || skip.itemId != itemId || targetMs >= positionMs) {
            return targetMs;
        }
        if (nowElapsedMs - skip.atElapsedMs > UNDO_WINDOW_MS || nowElapsedMs < skip.atElapsedMs) {
            return targetMs;
        }
        if (positionMs < skip.toMs - 1000 || targetMs <= skip.fromMs || targetMs >= skip.toMs) {
            return targetMs;
        }
        return skip.fromMs;
    }

    /**
     * Re-evaluates ad skipping for the playing episode after a setting changed. A feed's change
     * refreshes the in-memory override of the playing feed from the database (the event only
     * says which feed changed; reading storage keeps this from drifting from what was stored).
     * Either way, when ads are now on for the episode and it is downloaded but never analysed,
     * the analysis is queued exactly as on first play.
     *
     * @param feedId the feed whose override changed, or 0 when the global default changed
     */
    void onAdSkipSettingChanged(long feedId) {
        Playable playable = service.getPlayable();
        if (feedId == 0) {
            // skipIfNecessary resolves the default on every tick; only the analysis may be due.
            enqueueAnalysisIfNeeded(playable);
            onChaptersLoaded(playable);
            return;
        }
        FeedPreferences preferences = feedPreferencesOf(playable);
        if (preferences == null || feedIdOf(playable) != feedId) {
            return;
        }
        service.addServiceDisposable(Single.fromCallable(() -> {
                    FeedPreferences stored = DBReader.getFeedPreferences(feedId);
                    // Single cannot emit null, so the nullable override travels in a one-element array.
                    return new Boolean[]{stored != null ? stored.getAdSkipOverride()
                            : preferences.getAdSkipOverride()};
                })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(override -> {
                            preferences.setAdSkipOverride(override[0]);
                            if (playable == service.getPlayable()) {
                                enqueueAnalysisIfNeeded(playable);
                                onChaptersLoaded(playable);
                            }
                        },
                        error -> Log.e(TAG, "Could not reload the ad-skip setting of feed "
                                + feedId, error)));
    }

    /**
     * Called once a second from the position observer: skips the segment playback just ran into,
     * if any.
     */
    void skipIfNecessary() {
        Playable playable = service.getPlayable();
        long itemId = itemIdOf(playable);
        if (itemId == 0 || itemId != segmentsItemId) {
            return;
        }
        int position = service.getCurrentPosition();
        int duration = service.getDuration();
        if (position == PlaybackService.INVALID_TIME) {
            return;
        }
        followPlayback(position);
        if (segments.isEmpty() || isTailOfSkip(lastSkip, position)
                || !AdSkipUtils.isAdSkipEnabled(playable)) {
            return;
        }
        float minConfidence = Prefs.getAdSkipMinConfidence();
        AdSegment segment = findSegmentToSkip(segments, suppressed, position, playedFromMs,
                service.getCurrentPlaybackSpeed(), minConfidence, Prefs.getAdSkipDelayMs());
        if (segment == null) {
            return;
        }
        long breakEnd = chainEnd(segments, segment, minConfidence);
        // A skipped break is not suppressed: playing into it again (after rewinding to before
        // it) skips it again. Undo, by the snackbar or by rewinding into what was skipped, is
        // what lets it play.
        if (isImplausiblyLong(segment, duration)) {
            // Not an ad break: the detection misread the episode itself. Skipping it would mark
            // the episode played (and auto-delete it) without the listener hearing any of it.
            suppressed.add(segment.getStartMs(), breakEnd);
            Log.d(TAG, "Not skipping " + segment + ": it covers most of " + playable.getEpisodeTitle());
            return;
        }

        if (runsToEndOfEpisode(breakEnd, duration)) {
            Log.d(TAG, "Ad segment runs to the end of " + playable.getEpisodeTitle()
                    + ", skipping the episode");
            service.autoSkipper.markAutoSkipped(itemOf(playable));
            EventBus.getDefault().post(
                    new AdSkippedEvent(itemId, segment.getId(), position, segment.getEndMs()));
            service.mediaPlayer.skip();
            return;
        }

        long target = skipTarget(breakEnd, endMargin(segments, breakEnd), duration);
        if (target - position < MIN_SKIP_MS) {
            return;
        }
        Log.d(TAG, "Skipping ad segment " + segment + " to " + target);
        jump(itemId, segment, position, target, breakEnd);
    }

    /** Notes whether playback ran on since the last look or jumped. */
    private void followPlayback(long positionMs) {
        long now = android.os.SystemClock.elapsedRealtime();
        // Seeking forward during a long pause must not pass for playing on.
        long played = pausedSinceLook ? FIRST_LOOK_MS : now - lastLookElapsedMs;
        if (playedFromMs < 0 || lastPositionMs >= 0
                && isJump(lastPositionMs, positionMs, played, service.getCurrentPlaybackSpeed())) {
            playedFromMs = positionMs;
        }
        lastPositionMs = positionMs;
        lastLookElapsedMs = now;
        pausedSinceLook = false;
    }

    /** True when playback cannot have got from one position to the other in that time by playing. */
    @VisibleForTesting
    static boolean isJump(long fromMs, long toMs, long elapsedMs, float speed) {
        return toMs < fromMs - FOLLOW_SLACK_MS
                || toMs > fromMs + elapsedMs * Math.max(1f, speed) + FOLLOW_SLACK_MS;
    }

    /**
     * True while the last stretch of a break that was just skipped plays, between where the skip
     * landed and the end of the break. Playback is inside the segment then without having played
     * into it, which must not be taken for the listener's wish to hear the ad.
     */
    @VisibleForTesting
    static boolean isTailOfSkip(@Nullable Skip skip, long positionMs) {
        return skip != null && positionMs >= skip.toMs - 1000 && positionMs < skip.rangeEndMs;
    }

    /**
     * True when playback reached the inside of {@code segment} by playing on from before it, however
     * long ago that was. The segment was found late then, or the ticker came late.
     */
    @VisibleForTesting
    static boolean playedInto(@NonNull AdSegment segment, long playedFromMs) {
        return playedFromMs >= 0 && playedFromMs <= segment.getStartMs() + FOLLOW_SLACK_MS;
    }

    /** Seeks past a break, remembers the skip for Undo and announces it. */
    private void jump(long itemId, @NonNull AdSegment segment, long position, long target,
                      long breakEnd) {
        service.seekTo((int) target);
        lastSkip = new Skip(itemId, position, target, segment.getStartMs(), breakEnd,
                android.os.SystemClock.elapsedRealtime());
        EventBus.getDefault().post(new AdSkippedEvent(itemId, segment.getId(), position, target));
    }

    /**
     * The end of the break that starts with {@code first}: its own end, extended through every
     * segment that would be skipped too and starts before the break so far ends (plus
     * {@link #CHAIN_GAP_MS}).
     */
    @VisibleForTesting
    static long chainEnd(@NonNull List<AdSegment> segments, @NonNull AdSegment first,
                         float minConfidence) {
        long end = first.getEndMs();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (AdSegment segment : segments) {
                if (!segment.isEnabled() || segment.getEndMs() <= end
                        || segment.getStartMs() > end + CHAIN_GAP_MS
                        || segment.getStartMs() < first.getStartMs()
                        || !AdSkipUtils.meetsThreshold(segment, minConfidence)) {
                    continue;
                }
                end = segment.getEndMs();
                grew = true;
            }
        }
        return end;
    }

    /**
     * True while playback is inside an enabled segment of the playing episode that the "skip ad"
     * button can skip. Unlike the automatic skip this ignores where playback entered the segment
     * and whether it was suppressed: the button is the listener asking for it.
     */
    boolean isInSkippableSegment() {
        return currentSkippableSegment() != null;
    }

    /**
     * Skips the segment playback is in, exactly as the automatic skip would (including the Undo
     * offer). Does nothing outside a segment.
     */
    void skipCurrentSegment() {
        AdSegment segment = currentSkippableSegment();
        Playable playable = service.getPlayable();
        if (segment == null || playable == null) {
            return;
        }
        int position = service.getCurrentPosition();
        int duration = service.getDuration();
        long breakEnd = chainEnd(segments, segment, Prefs.getAdSkipMinConfidence());
        if (runsToEndOfEpisode(breakEnd, duration)) {
            service.autoSkipper.markAutoSkipped(itemOf(playable));
            EventBus.getDefault().post(
                    new AdSkippedEvent(segmentsItemId, segment.getId(), position, breakEnd));
            service.mediaPlayer.skip();
            return;
        }
        long target = manualSkipTarget(breakEnd, endMargin(segments, breakEnd), position, duration);
        if (target <= position) {
            return;
        }
        Log.d(TAG, "Skipping ad segment " + segment + " on request");
        jump(segmentsItemId, segment, position, target, breakEnd);
    }

    @Nullable
    private AdSegment currentSkippableSegment() {
        Playable playable = service.getPlayable();
        long itemId = itemIdOf(playable);
        if (itemId == 0 || itemId != segmentsItemId || segments.isEmpty()
                || !AdSkipUtils.isAdSkipEnabled(playable)) {
            return null;
        }
        int position = service.getCurrentPosition();
        if (position == PlaybackService.INVALID_TIME) {
            return null;
        }
        return findSegmentAt(segments, position, Prefs.getAdSkipMinConfidence());
    }

    /**
     * The enabled segment containing {@code positionMs} that is confident enough to count as an
     * ad, or null. Suppression and the entry window do not matter here.
     */
    @Nullable
    @VisibleForTesting
    static AdSegment findSegmentAt(@NonNull List<AdSegment> segments, long positionMs,
                                   float minConfidence) {
        for (AdSegment segment : segments) {
            if (!segment.isEnabled() || !segment.contains(positionMs)) {
                continue;
            }
            if (!AdSkipUtils.meetsThreshold(segment, minConfidence)) {
                continue;
            }
            return segment;
        }
        return null;
    }

    /**
     * The whole decision of {@link #skipIfNecessary()}, without any player or database access.
     *
     * @param segments      the episode's segments
     * @param suppressed    stretches that are never skipped again; a segment the listener
     *                      seeked into the middle of is <em>added</em> here and then left alone
     * @param positionMs    the current playback position
     * @param playedFromMs  where playback has run on from without a jump, -1 when not known
     * @param speed         the current playback speed; values that are not positive read as 1
     * @param minConfidence the confidence a detected segment needs, from the sensitivity setting
     * @param delayMs       how much of a segment plays before it is skipped, in media time
     * @return the segment to skip, or null when nothing should happen
     */
    @Nullable
    @VisibleForTesting
    static AdSegment findSegmentToSkip(@NonNull List<AdSegment> segments,
                                       @NonNull SuppressedRanges suppressed, long positionMs,
                                       long playedFromMs, float speed, float minConfidence,
                                       long delayMs) {
        for (AdSegment segment : segments) {
            if (!segment.isEnabled() || suppressed.covers(segment)) {
                continue;
            }
            if (!segment.contains(positionMs)) {
                continue;
            }
            // Detected and transcript segments are guesses; chapter and manual ones are exact.
            if (!AdSkipUtils.meetsThreshold(segment, minConfidence)) {
                continue;
            }
            if (!isLongEnoughToSkip(segment, delayMs)) {
                continue;
            }
            long skipFrom = segment.getStartMs() + delayMs;
            if (positionMs < skipFrom) {
                // Still in the lead-in that is played on purpose; the skip comes once it is over.
                return null;
            }
            float effectiveSpeed = speed > 0 ? speed : 1f;
            long window = (long) (ENTRY_WINDOW_MS * effectiveSpeed);
            if (positionMs - skipFrom <= window || playedInto(segment, playedFromMs)) {
                return segment;
            }
            // The listener is in the middle of this segment without having played into it, so
            // they seeked here on purpose (or undid a skip). Let it play, this time.
            suppressed.add(segment);
            return null;
        }
        return null;
    }

    /** True when the segment leaves at least {@link #MIN_SKIP_MS} between its two margins. */
    @VisibleForTesting
    static boolean isLongEnoughToSkip(@NonNull AdSegment segment, long delayMs) {
        return segment.getDurationMs() - delayMs - endMargin(segment) >= MIN_SKIP_MS;
    }

    private static long endMargin(@NonNull AdSegment segment) {
        return segment.getSource() == AdSegment.Source.SPLICED ? SPLICED_END_MARGIN_MS : END_MARGIN_MS;
    }

    /** How long before {@code breakEnd} a skip lands: less when a seam in the file marks the end. */
    @VisibleForTesting
    static long endMargin(@NonNull List<AdSegment> segments, long breakEnd) {
        long margin = END_MARGIN_MS;
        for (AdSegment segment : segments) {
            if (segment.isEnabled() && segment.getEndMs() == breakEnd) {
                margin = Math.min(margin, endMargin(segment));
            }
        }
        return margin;
    }

    /**
     * Where to seek to in order to leave a break ending at {@code endMs} behind:
     * {@code marginMs} before its end, and never past the very end of the episode.
     */
    @VisibleForTesting
    static long skipTarget(long endMs, long marginMs, long durationMs) {
        return clampToEpisode(endMs - marginMs, durationMs);
    }

    /**
     * Where the "skip ad" button lands: like {@link #skipTarget}, except that inside the closing
     * margin (or in a segment shorter than it) it goes to the segment's end, because
     * the listener asked to get past the ad.
     */
    @VisibleForTesting
    static long manualSkipTarget(long endMs, long marginMs, long positionMs, long durationMs) {
        long target = endMs - marginMs;
        if (target <= positionMs) {
            target = endMs;
        }
        return clampToEpisode(target, durationMs);
    }

    private static long clampToEpisode(long target, long durationMs) {
        return durationMs > 0 ? Math.min(target, durationMs - END_GUARD_MS) : target;
    }

    /**
     * True for a guessed segment (detected in the audio or read from the transcript) that covers
     * more than half of the episode. No ad break is that long, so such a segment is never skipped
     * automatically; the "skip ad" button still works on it. Chapter and manual segments are the
     * publisher's or the listener's own word and are exempt.
     */
    @VisibleForTesting
    static boolean isImplausiblyLong(@NonNull AdSegment segment, long durationMs) {
        if (isExact(segment)) {
            return false;
        }
        return durationMs > 0 && segment.getDurationMs() * 2 > durationMs;
    }

    /** True when nothing but the tail of the episode is left after a break ending at endMs. */
    @VisibleForTesting
    static boolean runsToEndOfEpisode(long endMs, long durationMs) {
        return durationMs > 0 && endMs >= durationMs - END_GUARD_MS;
    }

    private void load(long itemId) {
        if (segmentLoader != null) {
            segmentLoader.dispose();
        }
        Playable playable = service.getPlayable();
        long mediaId = playable instanceof FeedMedia && service.isStreaming() ? ((FeedMedia) playable).getId() : 0;
        List<AdSegment> known = segments;
        segmentLoader = Single.fromCallable(() -> loadSegments(itemId, mediaId, known))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(loaded -> {
                    if (itemId == segmentsItemId) {
                        segments = loaded;
                        service.customActions.refreshIfChanged();
                    }
                }, error -> Log.e(TAG, "Could not load the ad segments of episode " + itemId, error));
        service.addServiceDisposable(segmentLoader);
    }

    /**
     * The segments to skip: the stored ones, except for a stream that goes on after its episode was
     * downloaded, see {@link #fitToStream}.
     *
     * @param streamedMediaId the media that is being streamed, 0 when a file is played
     * @param known           the segments in use until now
     */
    @NonNull
    private static List<AdSegment> loadSegments(long itemId, long streamedMediaId,
                                                @NonNull List<AdSegment> known) {
        List<AdSegment> stored = DBReader.loadAdSegmentsOfFeedItem(itemId);
        FeedMedia media = streamedMediaId != 0 ? DBReader.getFeedMedia(streamedMediaId) : null;
        if (media == null || !media.isDownloaded() || media.isContentUri()
                || media.isAudioOnlyDownload()) {
            return stored;
        }
        return fitToStream(stored, DBReader.loadDismissedAdSegmentsOfFeedItem(itemId), known,
                StreamAds.of(itemId));
    }

    /**
     * The segments of a stream whose episode has been downloaded meanwhile. What is stored from
     * then on was found in the download, where the host put other ads, so that everything after the
     * first of them is at another time. Of the stored segments only the chapters' and the
     * listener's own are taken; the stitched-in ads are those of this stream, and the guesses are
     * the ones known before the download was finished.
     *
     * @param stored    the segments in the database, the download's
     * @param dismissed the ranges the listener deleted
     * @param known     the segments in use until now, the stream's
     * @param stitched  the ads found in the stream itself so far
     */
    @NonNull
    @VisibleForTesting
    static List<AdSegment> fitToStream(@NonNull List<AdSegment> stored,
                                       @NonNull List<AdSegment> dismissed,
                                       @NonNull List<AdSegment> known,
                                       @NonNull List<AdSegment> stitched) {
        List<AdSegment> own = new ArrayList<>();
        for (AdSegment segment : stitched) {
            own.add(new AdSegment(segment.getFeedItemId(), segment.getStartMs(), segment.getEndMs(),
                    segment.getSource(), segment.getConfidence()));
        }
        AdAnalysisWorker.keepSwitchedOff(known, own);
        for (AdSegment segment : known) {
            if (segment.getSource() != AdSegment.Source.SPLICED && !isExact(segment)) {
                own.add(segment);
            }
        }
        List<AdSegment> fitting = new ArrayList<>(AdAnalysisWorker.withoutDismissed(dismissed, own));
        for (AdSegment segment : stored) {
            if (isExact(segment)) {
                fitting.add(segment);
            }
        }
        Collections.sort(fitting, (a, b) -> Long.compare(a.getStartMs(), b.getStartMs()));
        return fitting;
    }

    /** True for segments that somebody stated rather than an analysis found. */
    private static boolean isExact(@NonNull AdSegment segment) {
        return segment.getSource() == AdSegment.Source.MANUAL
                || segment.getSource() == AdSegment.Source.CHAPTER;
    }

    private void reset() {
        if (segmentLoader != null) {
            segmentLoader.dispose();
            segmentLoader = null;
        }
        if (chapterSegmentWriter != null) {
            chapterSegmentWriter.dispose();
            chapterSegmentWriter = null;
        }
        segments = Collections.emptyList();
        segmentsItemId = 0;
        suppressed.clear();
        lastSkip = null;
        playedFromMs = -1;
        lastPositionMs = -1;
        pausedSinceLook = false;
    }

    @Nullable
    private static FeedItem itemOf(@Nullable Playable playable) {
        if (!(playable instanceof FeedMedia)) {
            return null;
        }
        return ((FeedMedia) playable).getItem();
    }

    /** The id of the episode behind a playable, or 0 when it is not a known episode. */
    private static long itemIdOf(@Nullable Playable playable) {
        FeedItem item = itemOf(playable);
        return item != null ? item.getId() : 0;
    }

    private static long feedIdOf(@Nullable Playable playable) {
        FeedItem item = itemOf(playable);
        return item != null && item.getFeed() != null ? item.getFeed().getId() : 0;
    }

    @Nullable
    private static FeedPreferences feedPreferencesOf(@Nullable Playable playable) {
        FeedItem item = itemOf(playable);
        if (item == null || item.getFeed() == null) {
            return null;
        }
        return item.getFeed().getPreferences();
    }
}
