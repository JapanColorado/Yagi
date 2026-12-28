package dev.russell.yagi.core.service.playback;

import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;

import org.greenrobot.eventbus.EventBus;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.russell.yagi.core.adskip.AdAnalysisWorker;
import dev.russell.yagi.core.adskip.SpliceAdDetector;
import dev.russell.yagi.core.feed.util.AdSkipUtils;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.event.adskip.AdSegmentsChangedEvent;
import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.playback.MediaType;

/**
 * Looks for the ads a host stitched into a streamed episode while it loads, and stores them like
 * those of a download, so that the player skips them. They are only right for the bytes this
 * stream got: they are forgotten when the episode is streamed again.
 */
final class StreamAdFinder {

    private static final String TAG = "StreamAdFinder";

    private final StreamFile file;
    private final long mediaId;
    private final long itemId;
    private List<AdSegment> stored = new ArrayList<>();

    private StreamAdFinder(StreamFile file, FeedMedia media) {
        this.file = file;
        this.mediaId = media.getId();
        this.itemId = media.getItem().getId();
    }

    /** Whether a stream of this episode can be searched: MP3 audio, with ad skipping on. */
    static boolean canSearch(@NonNull FeedMedia media) {
        String url = media.getStreamUrl();
        if (media.getId() <= 0 || media.getItem() == null || media.getItem().getId() <= 0
                || media.getMediaType() != MediaType.AUDIO || TextUtils.isEmpty(url)
                || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return false;
        }
        String type = media.getMime_type() == null ? "" : media.getMime_type().toLowerCase(Locale.US);
        return !type.contains("mp4") && !type.contains("m4a") && !type.contains("aac")
                && !type.contains("ogg") && !type.contains("opus")
                && AdSkipUtils.isAdSkipEnabled(media);
    }

    /** Searches {@code file} on a thread of its own, until it is complete or closed. */
    static void start(@NonNull StreamFile file, @NonNull FeedMedia media) {
        Thread thread = new Thread(new StreamAdFinder(file, media)::run, "stream-ads");
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    private void run() {
        // Whatever an earlier stream of the episode had was in another file.
        store(new ArrayList<>());
        try (InputStream in = file.newInputStream()) {
            SpliceAdDetector.detectWhileLoading(in, this::isOver, this::onProgress);
        } catch (IOException e) {
            Log.d(TAG, "Stopped looking for ads in the stream: " + e.getMessage());
        }
        if (file.isDifferent() && !file.isClosed()) {
            // The rest comes from another version of the episode, where the ads are elsewhere.
            store(new ArrayList<>());
        }
    }

    private boolean isOver() {
        return file.isClosed() || file.isDifferent();
    }

    private void onProgress(List<SpliceAdDetector.Stretch> stretches, long loadedMs, boolean mp3,
                            boolean complete) {
        if (isOver()) {
            return;
        }
        if (!mp3) {
            Log.d(TAG, "The stream is not an MP3 file");
            file.setFrugal();
            return;
        }
        file.setSearchedMs(loadedMs);
        List<AdSegment> found = SpliceAdDetector.toSegments(stretches, itemId);
        if (!AdAnalysisWorker.sameRanges(found, stored)) {
            Log.i(TAG, "Found " + found.size() + " stitched-in breaks in the first "
                    + loadedMs / 60_000 + " minutes of the stream");
            store(found);
        }
        if (complete) {
            Log.d(TAG, "Read the whole stream");
        }
    }

    private void store(List<AdSegment> segments) {
        stored = segments;
        StreamAds.set(itemId, segments);
        FeedMedia media = DBReader.getFeedMedia(mediaId);
        if (media == null) {
            return;
        }
        if (media.isDownloaded()) {
            // Downloaded in the meantime: the stored segments are those of the download. The player
            // takes this stream's from StreamAds.
            EventBus.getDefault().post(new AdSegmentsChangedEvent(itemId));
            return;
        }
        AdAnalysisWorker.storeSpliced(itemId, segments);
    }
}
