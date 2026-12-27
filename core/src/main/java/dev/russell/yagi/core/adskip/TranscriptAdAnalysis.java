package dev.russell.yagi.core.adskip;

import android.content.Context;
import android.content.res.AssetManager;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.jsoup.Jsoup;

import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.service.download.PodcastHttpClient;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.util.TranscriptUtils;
import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.transcript.Transcript;

/**
 * Reads an episode's published transcript for ads, the way the settings ask: by Claude when the
 * user has stored an Anthropic API key, otherwise on the phone ({@link AdReader}). A failed call to
 * Claude falls back to the phone, so a busy service or an expired key never leaves an episode
 * unread.
 */
public final class TranscriptAdAnalysis {

    private static final String TAG = "TranscriptAdAnalysis";
    /** The reader's network and vocabulary, in the app's assets. */
    private static final String READER_MODEL = "adreader/model.bin";
    private static final String READER_VOCABULARY = "adreader/vocab.txt";

    private TranscriptAdAnalysis() {
    }

    /**
     * The reading method the settings ask for now, or null when transcripts are not to be read.
     */
    @Nullable
    public static String wantedMethod() {
        if (!Prefs.isAdSkipUseTranscripts()) {
            return null;
        }
        return Prefs.hasClaudeApiKey() ? TranscriptReading.METHOD_CLAUDE
                : TranscriptReading.METHOD_READER;
    }

    /**
     * Whether {@code item} has a transcript the current settings want read that has not been read
     * that way yet. Reads only preferences and the item, so it is cheap enough for playback start.
     */
    public static boolean needsReading(@Nullable FeedItem item, @NonNull FeedMedia media) {
        if (item == null || !item.hasTranscript()) {
            return false;
        }
        return !TranscriptReading.satisfies(methodDone(media), wantedMethod());
    }

    /**
     * How the words of an episode were read, null when they were not. That they were not needed
     * holds for the download only, and not when the show's own promotions are wanted, which only
     * the words give away.
     */
    @Nullable
    static String methodDone(@NonNull FeedMedia media) {
        String done = Prefs.getTranscriptAdMethod(media.getId());
        boolean undecided = TranscriptReading.METHOD_NOT_NEEDED.equals(done)
                && (!media.isDownloaded() || Prefs.isAdSkipSelfPromo());
        return undecided ? null : done;
    }

    /**
     * Reads the transcript of {@code item}. Blocks on the network.
     *
     * @return the reading; {@link TranscriptReading#none()} when the episode has no usable
     *         transcript; null when transcripts are switched off, or the transcript could not be
     *         fetched (so that a later run tries again)
     */
    @WorkerThread
    @Nullable
    public static TranscriptReading read(@NonNull Context context, @NonNull FeedItem item,
                                         long durationMs, @NonNull Cancellation cancelled) {
        String wanted = wantedMethod();
        if (wanted == null) {
            return null;
        }
        if (!item.hasTranscript()) {
            return TranscriptReading.none();
        }
        Transcript transcript;
        try {
            transcript = TranscriptUtils.load(item);
        } catch (IOException e) {
            Log.w(TAG, "Could not load the transcript of " + item.getTitle() + ": " + e.getMessage());
            return null;
        }
        List<TranscriptLine> lines = TranscriptLines.of(transcript);
        if (lines.isEmpty()) {
            return TranscriptReading.none();
        }
        if (!TranscriptLines.fitsEpisode(lines, durationMs)) {
            Log.i(TAG, "The transcript of " + item.getTitle() + " does not match the audio's length;"
                    + " not reading it for ads");
            return TranscriptReading.none();
        }
        return readLines(context, lines, null, item, cancelled);
    }

    /**
     * Reads already timed transcript lines of {@code item} for ads, by Claude when the settings
     * ask for it and a key is stored, else (or when Claude fails) on the phone. Blocks on the
     * network. Used for published transcripts and for those made on the phone.
     *
     * @param words the words of {@code lines} with the time of each, or null when only the lines
     *              have times
     * @return the reading, or null when {@code cancelled} stopped it
     */
    @WorkerThread
    @Nullable
    public static TranscriptReading readLines(@NonNull Context context,
                                              @NonNull List<TranscriptLine> lines,
                                              @Nullable List<AdReader.Word> words,
                                              @NonNull FeedItem item,
                                              @NonNull Cancellation cancelled) {
        String wanted = wantedMethod();
        if (lines.isEmpty()) {
            return TranscriptReading.none();
        }
        long[] span = TranscriptLines.span(lines);
        Feed feed = item.getFeed();
        String podcastTitle = feed != null ? feed.getTitle() : null;

        String key = Prefs.getClaudeApiKey();
        if (TranscriptReading.METHOD_CLAUDE.equals(wanted) && key != null) {
            try {
                ClaudeAdClient client = new ClaudeAdClient(PodcastHttpClient.getHttpClient(), key);
                String notes = showNotes(item);
                List<AdSegment> found = new ArrayList<>(client.findAds(lines, podcastTitle,
                        item.getTitle(), notes, item.getId()));
                for (int read = 2; read <= ClaudeAdClient.READS; read++) {
                    try {
                        found.addAll(client.findAds(lines, podcastTitle, item.getTitle(), notes,
                                item.getId()));
                    } catch (ClaudeException e) {
                        // The first reading stands on its own.
                        Log.w(TAG, "Claude's reading " + read + " of " + item.getTitle()
                                + " failed: " + e.getMessage());
                        break;
                    }
                }
                Log.i(TAG, "Claude found " + found.size() + " segments in " + item.getTitle()
                        + " (" + client.getInputTokens() + " input, " + client.getOutputTokens()
                        + " output tokens)");
                return new TranscriptReading(TranscriptReading.METHOD_CLAUDE, found, span,
                        AdTalk.of(lines));
            } catch (ClaudeException e) {
                Log.w(TAG, "Claude could not read the transcript of " + item.getTitle()
                        + (e.isKeyRejected() ? " (the API key was rejected)" : "")
                        + "; reading it on the phone instead: " + e.getMessage());
            } catch (RuntimeException e) {
                // An answer in a shape nobody foresaw must not cost the episode its reading.
                Log.e(TAG, "Unexpected failure reading the transcript of " + item.getTitle()
                        + " with Claude; reading it on the phone instead", e);
            }
        }
        Set<String> selfNames = TranscriptAdHeuristic.selfNames(podcastTitle,
                feed != null ? hostOf(feed.getLink()) : null);
        List<AdSegment> found = new TranscriptAdHeuristic().detect(lines, selfNames, item.getId());
        // Without the reader the audio's segments still count, see AdAnalyzer.combine.
        TranscriptReading withoutReader = new TranscriptReading(TranscriptReading.METHOD_READER,
                found, span, AdTalk.of(lines));
        if (!SpeechModel.understands(feed)) {
            return withoutReader;
        }
        AdReader.Reading reading;
        try {
            reading = readWords(context, words != null ? words : AdReader.words(lines),
                    podcastTitle, description(item), cancelled);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "The reader failed on " + item.getTitle() + "; using the older method", e);
            return withoutReader;
        }
        if (reading == null) {
            return null;
        }
        List<AdSegment> selfPromo = new ArrayList<>();
        for (AdSegment segment : found) {
            if (segment.getSource() == AdSegment.Source.SELF_PROMO) {
                selfPromo.add(segment);
            }
        }
        Log.i(TAG, "The reader found " + reading.reads.size() + " ads in " + item.getTitle());
        return TranscriptReading.byReader(reading, selfPromo, span, item.getId());
    }

    @Nullable
    private static AdReader.Reading readWords(@NonNull Context context,
                                              @NonNull List<AdReader.Word> words,
                                              @Nullable String podcastTitle, @Nullable String notes,
                                              @NonNull Cancellation cancelled) throws IOException {
        AssetManager assets = context.getAssets();
        AdReader reader;
        try (InputStream model = assets.open(READER_MODEL);
                InputStream vocabulary = assets.open(READER_VOCABULARY)) {
            reader = new AdReader(model, vocabulary);
        }
        return reader.read(words, podcastTitle, notes, cancelled);
    }

    /**
     * The episode's show notes as plain text, for Claude: they often name the episode's sponsors
     * and the shows it promotes. Null when there are none.
     */
    @WorkerThread
    @Nullable
    static String showNotes(@NonNull FeedItem item) {
        try {
            String html = description(item);
            if (html == null || html.trim().isEmpty()) {
                return null;
            }
            String text = Jsoup.parse(html).text().trim();
            return text.isEmpty() ? null : text;
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not read the show notes of " + item.getTitle() + ": " + e);
            return null;
        }
    }

    /** The episode's show notes as they are in the feed. */
    @WorkerThread
    @Nullable
    private static String description(@NonNull FeedItem item) {
        if (item.getDescription() == null) {
            DBReader.loadDescriptionOfFeedItem(item);
        }
        return item.getDescription();
    }

    @Nullable
    private static String hostOf(@Nullable String link) {
        if (link == null || link.isEmpty()) {
            return null;
        }
        try {
            return Uri.parse(link).getHost();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
