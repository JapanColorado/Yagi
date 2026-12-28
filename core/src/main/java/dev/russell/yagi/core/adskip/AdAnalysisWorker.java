package dev.russell.yagi.core.adskip;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;

import dev.russell.yagi.core.ClientConfig;
import dev.russell.yagi.core.R;
import dev.russell.yagi.core.feed.util.AdSkipUtils;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.util.ChapterUtils;
import dev.russell.yagi.core.util.ui.NotificationUtils;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.DBWriter;
import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.Chapter;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import io.reactivex.Completable;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;

/**
 * Runs ad detection over one episode in the background and stores the result: the chapters, the
 * published transcript ({@link TranscriptAdAnalysis}) and, for a downloaded episode, the audio
 * ({@link AdAnalyzer}). A streamed episode with a transcript gets the first two.
 *
 * <p>This class owns the <em>scheduling</em> side of ad detection: when analysis is worth running
 * ({@link #enqueue}, {@link #enqueueOnPlayback}), how it is identified to WorkManager (one unique
 * work name per media id) and how its output is split by {@link AdSegment.Source} into the rows
 * the storage layer keeps separate. It owns none of the detection itself.
 *
 * <p>Detected segments are stored with whatever confidence the detector reported, deliberately
 * unfiltered: the user's sensitivity setting is applied at playback time, so lowering it does not
 * require a re-analysis. Analysis is best effort: a file that cannot be decoded fails without a
 * retry, and a run that the system stops is tried again a few times ({@link #MAX_ATTEMPTS});
 * after that the next playback or a manual request from the UI picks the episode up.
 */
public class AdAnalysisWorker extends Worker {

    private static final String TAG = "AdAnalysisWorker";

    /** Input data key: the id of the {@link FeedMedia} to analyse. */
    public static final String PARAM_MEDIA_ID = "mediaId";

    /**
     * Input data key: whether to listen to a download even when its chapters and seams seem to say
     * enough. The user's own request does.
     */
    private static final String PARAM_THOROUGH = "thorough";

    /** Tag on every request, so the UI can observe or cancel all analysis work at once. */
    public static final String WORK_TAG = "ad-analysis";

    private static final String WORK_NAME_PREFIX = "ad-analysis-";

    /** Progress key: what the running analysis is doing, one of the {@code STAGE_*} values. */
    public static final String PROGRESS_STAGE = "stage";
    /** Reading the chapters and the transcript (seconds; a request to Claude at most). */
    public static final String STAGE_READING = "reading";
    /** Decoding the downloaded audio for the music-bed detector (minutes for a long episode). */
    public static final String STAGE_LISTENING = "listening";
    /** As {@link #STAGE_LISTENING}, with the phone also transcribing the words. */
    public static final String STAGE_TRANSCRIBING = "transcribing";

    /** Id of the foreground notification shown while an episode is being analysed. */
    private static final int NOTIFICATION_ID = 0xAD5C1F;

    /**
     * How often a run that the system stopped is tried again. A run that could not become a
     * foreground service is stopped after about ten minutes, and a long episode transcribed on a
     * slow phone takes longer than that; the next try may come while the app is open.
     */
    private static final int MAX_ATTEMPTS = 3;

    /**
     * Media ids whose analysis was queued by a finished download and has not yet tried to become
     * a foreground service. The download service waits for them before it leaves the foreground
     * ({@link #awaitForegroundStarts}): while it is in the foreground the app may start another
     * foreground service, a moment later it may not, and the analysis then runs as ordinary
     * background work, which the system stops after about ten minutes.
     */
    private static final Set<Long> AWAITING_FOREGROUND = ConcurrentHashMap.newKeySet();
    private static final Object FOREGROUND_LOCK = new Object();

    public AdAnalysisWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @Override
    @NonNull
    public Result doWork() {
        long mediaId = getInputData().getLong(PARAM_MEDIA_ID, 0);
        try {
            Result result = analyse(mediaId);
            if (isStopped() && getRunAttemptCount() + 1 < MAX_ATTEMPTS) {
                // Stopped by the system (time limit, battery, ...): try again later rather than
                // leave the episode unanalysed until it is played. (WorkManager ignores the
                // result of a run that was cancelled.)
                Log.i(TAG, "Analysis of media " + mediaId + " was stopped, trying again later");
                return Result.retry();
            }
            return result;
        } finally {
            foregroundAttempted(mediaId);
        }
    }

    @NonNull
    private Result analyse(long mediaId) {
        ClientConfig.ensureInitialized(getApplicationContext());

        FeedMedia media = DBReader.getFeedMedia(mediaId);
        if (media == null) {
            Log.e(TAG, "No media with id " + mediaId + ", nothing to analyse");
            return Result.failure();
        }
        FeedItem item = media.getItem();
        if (item == null) {
            Log.e(TAG, "Media " + mediaId + " has no episode, nothing to analyse");
            return Result.failure();
        }
        String filePath = media.getFile_url();
        boolean downloaded = media.isDownloaded() && filePath != null && new File(filePath).exists();
        setStage(STAGE_READING);
        if (downloaded) {
            // Decoding a two hour episode takes minutes of CPU. A plain background job is stopped
            // by the system after about ten minutes, and sooner on some devices when the app is
            // not in front, so promote the run to a foreground service for its duration; from the
            // start, so the notification shows that it runs while the transcript is read too.
            promoteToForeground(media);
        }
        foregroundAttempted(mediaId);

        // Publish whatever the chapters already say before spending minutes on the audio, so that
        // an episode played right after its download can skip labelled breaks immediately.
        List<Chapter> chapters = loadChapters(item);
        storeChapterSegments(item, chapters);
        boolean hasChapters = chapters != null && !chapters.isEmpty();

        // Ads stitched into the file show in its bytes. That takes a second, not minutes, and is
        // exact, so it too is published before anything slow starts.
        List<AdSegment> spliced = downloaded ? findSpliced(filePath, item, this::isStopped) : null;
        List<AdSegment> adChapters = ChapterAdMatcher.match(chapters, media.getDuration(), item.getId());
        boolean enough = spliced != null && AdCombination.isEnough(adChapters, spliced)
                && !getInputData().getBoolean(PARAM_THOROUGH, false) && !Prefs.isAdSkipSelfPromo();
        if (spliced != null && !store(item, AdSegmentMerger.merge(join(spliced, adChapters)),
                enough ? SETTLED_SOURCES : SPLICED_SOURCES, media)) {
            return Result.failure();
        }
        if (enough) {
            Prefs.markAdAnalyzed(mediaId);
            Prefs.setTranscriptAdMethod(mediaId, TranscriptReading.METHOD_NOT_NEEDED);
            Log.i(TAG, "Analysed " + media.getEpisodeTitle() + " without listening to it");
            return Result.success();
        }

        // The transcript is quick to read (a download and at most one request to Claude), and for
        // a streamed episode it is all there is; its findings are published before the audio's.
        Context context = getApplicationContext();
        boolean wantsWords = TranscriptAdAnalysis.wantedMethod() != null;
        // What the phone heard in this very file beats a published transcript: the published
        // text never has the ads the host inserts into each download, and its times are off by
        // their length after the first of them (docs/AD_SKIP_TUNING.md).
        List<TranscriptLine> heard = wantsWords && downloaded
                ? GeneratedTranscripts.load(context, item.getId()) : null;
        boolean hearWords = wantsWords && downloaded && heard == null
                && Prefs.isAdSkipOnDeviceTranscripts() && SpeechModel.understands(item.getFeed());
        boolean canHear = hearWords && SpeechModel.isInstalled(context);
        // When the phone is about to listen, the published text is read only if that fails:
        // its mistimed findings would otherwise be skipped until the listening is done.
        TranscriptReading transcript = heard != null
                ? TranscriptAdAnalysis.readLines(context, heard, null, item, this::isStopped)
                : canHear ? null
                : TranscriptAdAnalysis.read(context, item, media.getDuration(), this::isStopped);
        if (transcript != null
                && !storeTranscriptSegments(item, transcript, chapters, spliced, media)) {
            return Result.failure();
        }
        if (!downloaded) {
            if (transcript == null) {
                Log.d(TAG, "Media " + mediaId + " is not downloaded and has no readable"
                        + " transcript, nothing to analyse");
                return Result.failure();
            }
            Prefs.setTranscriptAdMethod(mediaId, transcript.getMethod());
            Log.i(TAG, "Read the transcript of " + media.getEpisodeTitle() + " ("
                    + transcript.getMethod() + "): " + transcript.getSegments().size() + " segments");
            return Result.success();
        }
        if (transcript != null && transcript.getWords() != null) {
            // The words and the seams are known; decoding the audio would add nothing.
            if (isStopped()) {
                return Result.failure();
            }
            Prefs.markAdAnalyzed(mediaId);
            Prefs.setTranscriptAdMethod(mediaId, transcript.getMethod());
            Log.i(TAG, "Analysed " + media.getEpisodeTitle() + " from its transcript");
            return Result.success();
        }

        long started = System.currentTimeMillis();
        // The phone listens for the words itself while the audio is decoded for the music-bed
        // detector anyway.
        OnDeviceTranscriber transcriber = null;
        if (hearWords && !canHear) {
            // On by default, but the model is fetched on Wi-Fi only; until it is there the
            // episode gets the audio pass, and its next playback hears the words.
            SpeechModelWorker.enqueueOnWifi(context);
        } else if (hearWords) {
            try {
                transcriber = OnDeviceTranscriber.open(context);
            } catch (IOException e) {
                // Not going to work next time either (no recognizer for this ABI, a broken
                // model): switch it off rather than fail the same way on every episode.
                Log.e(TAG, "Cannot transcribe on this phone, switching it off: " + e.getMessage());
                Prefs.setAdSkipOnDeviceTranscripts(false);
                SpeechModel.delete(context);
            }
        }
        setStage(transcriber != null ? STAGE_TRANSCRIBING : STAGE_LISTENING);
        List<AdSegment> detected;
        try {
            detected = new AdAnalyzer().detectAudio(filePath, item.getId(), media.getDuration(),
                    transcriber, this::isStopped);
        } catch (DecodeException e) {
            Log.e(TAG, "Could not analyse " + media.getEpisodeTitle(), e);
            if (transcriber != null) {
                transcriber.close();
            }
            return Result.failure();
        }
        boolean nothingHeard = false;
        if (transcriber != null) {
            RecognizedSpeech speech = detected != null ? transcriber.finish() : null;
            transcriber.close();
            nothingHeard = detected != null && !isStopped() && (speech == null || speech.isEmpty());
            if (speech != null && !speech.isEmpty() && !isStopped()) {
                GeneratedTranscripts.save(context, item.getId(), speech.toVtt());
                Log.i(TAG, "Transcribed " + media.getEpisodeTitle() + " on the phone in "
                        + (System.currentTimeMillis() - started) / 1000 + " s");
                transcript = TranscriptAdAnalysis.readLines(context,
                        TranscriptLines.of(speech.toTranscript()), speech.toReaderWords(), item,
                        this::isStopped);
            }
        }
        if (canHear && transcript == null && !isStopped() && detected != null) {
            // Listening failed or heard nothing: the published transcript is better than none.
            transcript = TranscriptAdAnalysis.read(context, item, media.getDuration(),
                    this::isStopped);
        }
        long elapsedMs = System.currentTimeMillis() - started;

        if (isStopped() || detected == null) {
            // Half the file was decoded at best. Dropping the run is better than storing segments
            // derived from a truncated episode; doWork queues another try.
            Log.w(TAG, "Analysis of " + media.getEpisodeTitle() + " was stopped after "
                    + elapsedMs / 1000 + " s");
            return Result.failure();
        }

        List<AdSegment> segments = AdAnalyzer.combine(detected, transcript,
                ChapterAdMatcher.match(chapters, media.getDuration(), item.getId()),
                spliced != null ? spliced : new ArrayList<>());
        AdSegment.Source[] stored = transcript != null ? ALL_ANALYSED_SOURCES : AUDIO_SOURCES;
        if (!hasChapters) {
            // Chapters this run could not see (read from a streamed file by the player) keep
            // the segments the player stored for them.
            stored = without(stored, AdSegment.Source.CHAPTER);
        }
        if (spliced != null) {
            // The words can overrule a seam.
            stored = with(stored, AdSegment.Source.SPLICED);
        }
        if (!store(item, segments, stored, media)) {
            return Result.failure();
        }
        Prefs.markAdAnalyzed(mediaId);
        // A transcript that could not be fetched is not tried again for this download: playing
        // the episode would otherwise repeat the whole audio analysis each time.
        if (nothingHeard) {
            Prefs.setTranscriptAdMethod(mediaId, TranscriptReading.METHOD_NOTHING_HEARD);
        } else if (transcript != null) {
            Prefs.setTranscriptAdMethod(mediaId, transcript.getMethod());
        } else if (TranscriptAdAnalysis.wantedMethod() != null) {
            Prefs.setTranscriptAdMethod(mediaId, TranscriptReading.METHOD_NONE);
        }
        Log.i(TAG, "Analysed " + media.getEpisodeTitle() + " in " + elapsedMs / 1000 + " s: "
                + segments.size() + " segments");
        return Result.success();
    }

    /** What an audio analysis without a transcript reading replaces. */
    private static final AdSegment.Source[] AUDIO_SOURCES = {
            AdSegment.Source.DETECTED, AdSegment.Source.CHAPTER};
    /** What an audio analysis with a transcript reading replaces. */
    private static final AdSegment.Source[] ALL_ANALYSED_SOURCES = {
            AdSegment.Source.DETECTED, AdSegment.Source.CHAPTER, AdSegment.Source.TRANSCRIPT,
            AdSegment.Source.SELF_PROMO};
    /** What reading the file's seams replaces. */
    private static final AdSegment.Source[] SPLICED_SOURCES = {AdSegment.Source.SPLICED};
    /** What seams and chapters replace when nothing else is going to look at the episode. */
    private static final AdSegment.Source[] SETTLED_SOURCES = {
            AdSegment.Source.SPLICED, AdSegment.Source.DETECTED, AdSegment.Source.TRANSCRIPT,
            AdSegment.Source.SELF_PROMO};
    /** What a transcript reading replaces. */
    private static final AdSegment.Source[] TRANSCRIPT_SOURCES = {
            AdSegment.Source.TRANSCRIPT, AdSegment.Source.SELF_PROMO};

    /**
     * The ads the hosting platform stitched into the downloaded file, or null when the file could
     * not be read or the run was stopped.
     */
    @Nullable
    private static List<AdSegment> findSpliced(@NonNull String filePath, @NonNull FeedItem item,
                                               @NonNull Cancellation cancelled) {
        try {
            List<AdSegment> found = SpliceAdDetector.detect(new File(filePath), cancelled)
                    .toSegments(item.getId());
            Log.i(TAG, "Found " + found.size() + " stitched-in breaks in " + item.getTitle());
            return cancelled.isCancelled() ? null : found;
        } catch (IOException | RuntimeException e) {
            // A broken file must not take the download or the rest of the analysis down.
            Log.w(TAG, "Could not look for seams in " + item.getTitle(), e);
            return null;
        }
    }

    @NonNull
    private static List<AdSegment> join(@NonNull List<AdSegment> a, @NonNull List<AdSegment> b) {
        List<AdSegment> all = new ArrayList<>(a);
        all.addAll(b);
        return all;
    }

    @NonNull
    private static AdSegment.Source[] with(@NonNull AdSegment.Source[] sources,
                                           @NonNull AdSegment.Source added) {
        AdSegment.Source[] all = Arrays.copyOf(sources, sources.length + 1);
        all[sources.length] = added;
        return all;
    }

    @NonNull
    private static AdSegment.Source[] without(@NonNull AdSegment.Source[] sources,
                                              @NonNull AdSegment.Source dropped) {
        List<AdSegment.Source> kept = new ArrayList<>(sources.length);
        for (AdSegment.Source source : sources) {
            if (source != dropped) {
                kept.add(source);
            }
        }
        return kept.toArray(new AdSegment.Source[0]);
    }

    /** Stores the transcript's findings, trimmed where chapters and seams overrule them. */
    private static boolean storeTranscriptSegments(@NonNull FeedItem item,
                                                   @NonNull TranscriptReading transcript,
                                                   @Nullable List<Chapter> chapters,
                                                   @Nullable List<AdSegment> spliced,
                                                   @NonNull FeedMedia media) {
        long durationMs = media.getDuration();
        List<AdSegment> merged = AdAnalyzer.combine(new ArrayList<>(), transcript,
                ChapterAdMatcher.match(chapters, durationMs, item.getId()),
                spliced != null ? spliced : new ArrayList<>());
        AdSegment.Source[] stored = TRANSCRIPT_SOURCES;
        if (spliced != null) {
            stored = with(stored, AdSegment.Source.SPLICED);
        }
        if (transcript.getWords() != null) {
            // What the audio gave an earlier run is overruled too, see AdAnalyzer.combine.
            stored = with(stored, AdSegment.Source.DETECTED);
        }
        return store(item, merged, stored, media);
    }

    /**
     * Replaces the episode's segments of each of {@code sources} with those in {@code segments}.
     * A segment the listener switched off stays off when the same range comes back, so analysing
     * an episode again (after its download, or with a newly added API key) does not undo that.
     */
    private static boolean store(@NonNull FeedItem item, @NonNull List<AdSegment> found,
                                 @NonNull AdSegment.Source[] sources, @NonNull FeedMedia media) {
        List<AdSegment> segments = withoutDismissed(
                DBReader.loadDismissedAdSegmentsOfFeedItem(item.getId()), found);
        keepSwitchedOff(DBReader.loadAdSegmentsOfFeedItem(item.getId()), segments);
        try {
            for (AdSegment.Source source : sources) {
                DBWriter.replaceAdSegments(item.getId(), source, segmentsOf(segments, source)).get();
            }
            return true;
        } catch (InterruptedException e) {
            Log.e(TAG, "Interrupted while storing ad segments");
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            Log.e(TAG, "Could not store the ad segments of " + media.getEpisodeTitle(), e);
            return false;
        }
    }

    /**
     * Replaces the episode's stitched-in ads with those of the file that was just downloaded: what
     * is stored may come from a stream of the episode, or from an earlier download, and would skip
     * the show in this one. The analysis does the same, but may have to wait for minutes behind
     * others that transcribe, or for the battery to be charged. Takes about a second.
     *
     * <p>Stores an empty list when the file is not to be searched. Reads the file and the database
     * on the caller's thread.
     */
    public static void refreshSpliced(@NonNull FeedMedia media, boolean search) {
        FeedItem item = media.getItem();
        String filePath = media.getFile_url();
        if (item == null || filePath == null) {
            return;
        }
        List<AdSegment> found = search && AdSkipUtils.isAdSkipEnabled(media)
                ? findSpliced(filePath, item, Cancellation.NEVER) : null;
        storeSpliced(item.getId(), found != null ? found : new ArrayList<>());
    }

    /**
     * {@link #refreshSpliced} for a downloaded episode that starts to play before any analysis got
     * to it, so that its stitched-in ads are skipped at once.
     */
    private static void findSplicedNow(long mediaId) {
        FeedMedia media = DBReader.getFeedMedia(mediaId);
        if (media == null || !media.isDownloaded() || media.getItem() == null
                || media.getFile_url() == null || !new File(media.getFile_url()).exists()
                || !segmentsOf(DBReader.loadAdSegmentsOfFeedItem(media.getItem().getId()),
                        AdSegment.Source.SPLICED).isEmpty()) {
            return;
        }
        List<AdSegment> found = findSpliced(media.getFile_url(), media.getItem(), Cancellation.NEVER);
        // An analysis that finished meanwhile knows better: the words can overrule a seam.
        if (found != null && !Prefs.isAdAnalyzed(mediaId)) {
            storeSpliced(media.getItem().getId(), found);
        }
    }

    /**
     * Makes {@code found} the episode's {@link AdSegment.Source#SPLICED} segments, for a stream that
     * is searched while it plays. Segments the listener deleted or switched off stay so. Reads
     * the database on the caller's thread: call it off the main thread.
     */
    public static void storeSpliced(long feedItemId, @NonNull List<AdSegment> found) {
        List<AdSegment> wanted = withoutDismissed(
                DBReader.loadDismissedAdSegmentsOfFeedItem(feedItemId), found);
        List<AdSegment> current = segmentsOf(DBReader.loadAdSegmentsOfFeedItem(feedItemId),
                AdSegment.Source.SPLICED);
        if (sameRanges(current, wanted)) {
            return;
        }
        keepSwitchedOff(current, wanted);
        DBWriter.replaceAdSegments(feedItemId, AdSegment.Source.SPLICED, wanted);
    }

    /**
     * Asks WorkManager to run the rest of this job inside its foreground service, with a quiet
     * progress notification. Best effort: on Android 12 and later the system refuses to start a
     * foreground service from a background app, and the analysis then simply runs as ordinary
     * background work with the limits that implies.
     */
    private void promoteToForeground(@NonNull FeedMedia media) {
        Context context = getApplicationContext();
        Notification notification = new NotificationCompat.Builder(context,
                NotificationUtils.CHANNEL_ID_DOWNLOADING)
                .setContentTitle(context.getString(R.string.ad_analysis_notification_title))
                .setContentText(media.getEpisodeTitle())
                .setSmallIcon(R.drawable.ic_notification)
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(0, 0, true)
                .build();
        ForegroundInfo info;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            // Decoding audio is what mediaProcessing is for, and its daily time limit is separate
            // from dataSync's, so a long analysis cannot use up the time downloads need. When
            // the limit runs out, WorkManager stops this worker and isStopped() ends the run.
            info = new ForegroundInfo(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info = new ForegroundInfo(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            info = new ForegroundInfo(NOTIFICATION_ID, notification);
        }
        try {
            setForegroundAsync(info).get();
        } catch (ExecutionException | IllegalStateException e) {
            Log.w(TAG, "Could not run the ad analysis in the foreground; continuing anyway", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Queues an analysis for an episode that is starting to play: a downloaded one whose audio was
     * never analysed, or any episode with a transcript that the current settings want read and
     * that has not been read that way (a streamed episode, or a key added since), so that a library
     * from before ad skipping was switched on (globally or for its feed) still gets covered without
     * the user asking episode by episode. The first check uses the in-memory feed preferences of
     * {@code media}; the database check runs off the main thread. An episode analysed once, even
     * with nothing found, is not re-analysed by this path unless the settings now ask for more.
     *
     * @return the subscription doing the work, for the caller to own, or null when there was
     *         nothing to do.
     */
    @Nullable
    public static Disposable enqueueOnPlayback(@NonNull Context context,
                                               @Nullable FeedMedia media) {
        if (media == null || media.getId() <= 0 || !AdSkipUtils.isAdSkipEnabled(media)) {
            return null;
        }
        boolean audioPending = media.isDownloaded() && !Prefs.isAdAnalyzed(media.getId());
        boolean readingPending = TranscriptAdAnalysis.needsReading(media.getItem(), media);
        FeedItem item = media.getItem();
        // A transcript made on the phone earlier may need reading again (a key was added since);
        // whether there is one is a file check, done off the main thread below.
        String done = TranscriptAdAnalysis.methodDone(media);
        String wanted = TranscriptAdAnalysis.wantedMethod();
        boolean maybeHeard = item != null && !TranscriptReading.satisfies(done, wanted);
        // A download analysed before on-device transcription was on (or before the model was
        // there) is listened to now, unless listening found nothing before.
        final boolean wantsHearing = wanted != null && media.isDownloaded()
                && Prefs.isAdSkipOnDeviceTranscripts()
                && !TranscriptReading.METHOD_NOTHING_HEARD.equals(done)
                && !TranscriptReading.METHOD_NOT_NEEDED.equals(done)
                && item != null && SpeechModel.understands(item.getFeed());
        if (!audioPending && !readingPending && !maybeHeard && !wantsHearing) {
            return null;
        }
        final Context applicationContext = context.getApplicationContext();
        final long mediaId = media.getId();
        final long itemId = item != null ? item.getId() : 0;
        final boolean pending = audioPending || readingPending;
        return Completable.fromAction(() -> {
                    if (audioPending) {
                        findSplicedNow(mediaId);
                    }
                    if (pending || (maybeHeard && GeneratedTranscripts.exists(applicationContext, itemId))
                            || (wantsHearing && SpeechModel.isInstalled(applicationContext)
                                    && !GeneratedTranscripts.exists(applicationContext, itemId))) {
                        enqueue(applicationContext, mediaId, false);
                    }
                })
                .subscribeOn(Schedulers.io())
                .subscribe(() -> { },
                        error -> Log.e(TAG, "Could not queue the ad analysis of media "
                                + mediaId, error));
    }

    /**
     * Stores the chapter-derived ad segments of one episode without decoding any audio.
     *
     * <p>This is the cheap half of detection and the only half a streamed episode can get. It
     * reads the chapters (from the item, or from the database when the item does not carry them,
     * merged with the Podcasting 2.0 chapter file, else the chapter list in the description) and
     * replaces the episode's {@link AdSegment.Source#CHAPTER} segments; detected and manual
     * segments are untouched. Both the database read and the write run on the caller's thread and
     * the shared database executor respectively, so call this off the main thread.
     */
    public static void applyChapterSegments(@Nullable FeedItem item) {
        if (item == null) {
            return;
        }
        storeChapterSegments(item, loadChapters(item));
    }

    private static void storeChapterSegments(@NonNull FeedItem item,
                                             @Nullable List<Chapter> chapters) {
        if (chapters == null || chapters.isEmpty()) {
            // Nothing to go on here; the player stores what chapters it reads from the file.
            return;
        }
        long durationMs = item.getMedia() != null ? item.getMedia().getDuration() : 0;
        replaceChapterSegmentsIfChanged(item.getId(),
                ChapterAdMatcher.match(chapters, durationMs, item.getId()));
    }

    /**
     * Makes {@code wanted} the episode's {@link AdSegment.Source#CHAPTER} segments, unless they
     * already are (same starts and ends), so that playing an episode again does not rewrite its
     * rows and post a change. A segment the listener switched off stays off when the same range
     * comes back. Reads the database on the caller's thread: call it off the main thread.
     */
    public static void replaceChapterSegmentsIfChanged(long feedItemId,
                                                       @NonNull List<AdSegment> fromChapters) {
        List<AdSegment> wanted = withoutDismissed(
                DBReader.loadDismissedAdSegmentsOfFeedItem(feedItemId), fromChapters);
        List<AdSegment> current = new ArrayList<>();
        for (AdSegment segment : DBReader.loadAdSegmentsOfFeedItem(feedItemId)) {
            if (segment.getSource() == AdSegment.Source.CHAPTER) {
                current.add(segment);
            }
        }
        if (sameRanges(current, wanted)) {
            return;
        }
        keepSwitchedOff(current, wanted);
        DBWriter.replaceAdSegments(feedItemId, AdSegment.Source.CHAPTER, wanted);
    }

    /**
     * Switches off every segment of {@code fresh} that replaces a switched-off segment of
     * {@code stored}: one of the same source that covers the same range.
     */
    public static void keepSwitchedOff(@NonNull List<AdSegment> stored, @NonNull List<AdSegment> fresh) {
        for (AdSegment segment : fresh) {
            for (AdSegment old : stored) {
                if (!old.isEnabled() && old.getSource() == segment.getSource()
                        && old.getStartMs() == segment.getStartMs()
                        && old.getEndMs() == segment.getEndMs()) {
                    segment.setEnabled(false);
                }
            }
        }
    }

    /**
     * {@code fresh} without the segments the listener already deleted: those that share more than
     * half of their own length, or of the deleted range's, with a range in {@code dismissed}.
     * (An analysis rarely lands on the very same millisecond twice.)
     */
    @NonNull
    public static List<AdSegment> withoutDismissed(@NonNull List<AdSegment> dismissed,
                                            @NonNull List<AdSegment> fresh) {
        if (dismissed.isEmpty()) {
            return fresh;
        }
        List<AdSegment> kept = new ArrayList<>(fresh.size());
        for (AdSegment segment : fresh) {
            boolean deleted = false;
            for (AdSegment old : dismissed) {
                long overlap = Math.min(segment.getEndMs(), old.getEndMs())
                        - Math.max(segment.getStartMs(), old.getStartMs());
                if (overlap > 0 && overlap * 2 > Math.min(segment.getDurationMs(), old.getDurationMs())) {
                    deleted = true;
                    break;
                }
            }
            if (!deleted) {
                kept.add(segment);
            }
        }
        return kept;
    }

    /** True when both lists cover the same ranges, in any order. */
    public static boolean sameRanges(@NonNull List<AdSegment> a, @NonNull List<AdSegment> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (AdSegment x : a) {
            boolean found = false;
            for (AdSegment y : b) {
                if (x.getStartMs() == y.getStartMs() && x.getEndMs() == y.getEndMs()) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /**
     * Queues an analysis run for one episode: the full analysis when it is downloaded, the
     * chapters and transcript only when it is not.
     *
     * <p>Unless {@code force} is set this first checks that ad skipping is on for the episode's
     * feed (its own choice, else the global default), which reads the episode from the database;
     * call it off the main thread in that case. A
     * forced request (the UI's "analyse this episode") skips both checks and replaces any run
     * already queued for the same media, so the user's tap is not swallowed by a pending job.
     *
     * @return whether a run was queued (or one already queued is kept)
     */
    public static boolean enqueue(@NonNull Context context, long mediaId, boolean force) {
        return enqueue(context, mediaId, force,
                force ? ExistingWorkPolicy.REPLACE : ExistingWorkPolicy.KEEP);
    }

    private static boolean enqueue(@NonNull Context context, long mediaId, boolean force,
                                   @NonNull ExistingWorkPolicy existing) {
        if (!force && !shouldAnalyze(mediaId)) {
            return false;
        }
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(AdAnalysisWorker.class)
                .setInputData(new Data.Builder().putLong(PARAM_MEDIA_ID, mediaId)
                        .putBoolean(PARAM_THOROUGH, force).build())
                // the user's own tap runs now; automatic runs wait while the battery is low
                .setConstraints(new Constraints.Builder()
                        .setRequiresBatteryNotLow(!force)
                        .build())
                .addTag(WORK_TAG)
                .build();
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(workName(mediaId), existing, request);
            return true;
        } catch (IllegalStateException e) {
            // WorkManager is not initialised: a unit test, or a process that never ran the
            // Application class. Ad analysis is optional, so this must not take the caller down.
            Log.e(TAG, "Could not enqueue the ad analysis of media " + mediaId, e);
            return false;
        }
    }

    /**
     * {@link #enqueue} for an episode that has just been downloaded, by the download service while
     * it is still in the foreground. Call {@link #awaitForegroundStarts} before that service
     * leaves the foreground. Reads the database: call it off the main thread.
     *
     * <p>A run that is still queued or at work for this episode is replaced: it is about the stream,
     * or about an earlier file, and keeping it would leave the new file unanalysed.
     */
    public static void enqueueAfterDownload(@NonNull Context context, long mediaId) {
        AWAITING_FOREGROUND.add(mediaId);
        if (!enqueue(context, mediaId, false, ExistingWorkPolicy.REPLACE)) {
            foregroundAttempted(mediaId);
        }
    }

    /**
     * Blocks until every analysis queued by {@link #enqueueAfterDownload} has tried to become a
     * foreground service, or {@code timeoutMs} has passed (a run that waits for its constraints,
     * or one that was already running for that episode, never tries). Returns at once when
     * there are none.
     */
    public static void awaitForegroundStarts(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (FOREGROUND_LOCK) {
            while (!AWAITING_FOREGROUND.isEmpty()) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    Log.w(TAG, "Ad analysis of " + AWAITING_FOREGROUND + " did not start in time");
                    AWAITING_FOREGROUND.clear();
                    return;
                }
                try {
                    FOREGROUND_LOCK.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static void foregroundAttempted(long mediaId) {
        if (AWAITING_FOREGROUND.remove(mediaId)) {
            synchronized (FOREGROUND_LOCK) {
                FOREGROUND_LOCK.notifyAll();
            }
        }
    }

    /** Publishes what the run is doing, for the Ad segments sheet. Best effort. */
    private void setStage(@NonNull String stage) {
        setProgressAsync(new Data.Builder().putString(PROGRESS_STAGE, stage).build());
    }

    /** Cancels the analysis of one episode, if any is queued or running. */
    public static void cancel(@NonNull Context context, long mediaId) {
        try {
            WorkManager.getInstance(context).cancelUniqueWork(workName(mediaId));
        } catch (IllegalStateException e) {
            Log.e(TAG, "Could not cancel the ad analysis of media " + mediaId, e);
        }
    }

    /** The unique work name of one episode's analysis, for observing it. */
    @NonNull
    public static String workName(long mediaId) {
        return WORK_NAME_PREFIX + mediaId;
    }

    private static boolean shouldAnalyze(long mediaId) {
        FeedMedia media = DBReader.getFeedMedia(mediaId);
        return media != null && AdSkipUtils.isAdSkipEnabled(media);
    }

    @Nullable
    private static List<Chapter> loadChapters(@NonNull FeedItem item) {
        long durationMs = item.getMedia() != null ? item.getMedia().getDuration() : 0;
        return ChapterUtils.loadChaptersWithoutMediaFile(item, durationMs);
    }

    @NonNull
    private static List<AdSegment> segmentsOf(@NonNull List<AdSegment> segments,
                                              @NonNull AdSegment.Source source) {
        List<AdSegment> out = new ArrayList<>();
        for (AdSegment segment : segments) {
            if (segment.getSource() == source) {
                out.add(segment);
            }
        }
        return out;
    }
}
