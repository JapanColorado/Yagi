package dev.russell.yagi.core.service.download.handler;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.util.Log;

import androidx.annotation.NonNull;

import org.greenrobot.eventbus.EventBus;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.ExecutionException;

import dev.russell.yagi.common.util.Timber;
import dev.russell.yagi.core.adskip.AdAnalysisWorker;
import dev.russell.yagi.core.adskip.GeneratedTranscripts;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.event.UnreadItemsUpdateEvent;
import dev.russell.yagi.core.service.download.DownloadRequest;
import dev.russell.yagi.model.download.DownloadStatus;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.DBWriter;
import dev.russell.yagi.core.sync.queue.SynchronizationQueueSink;
import dev.russell.yagi.core.util.ChapterUtils;
import dev.russell.yagi.core.util.TranscriptUtils;
import dev.russell.yagi.model.download.DownloadError;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.sync.model.EpisodeAction;

/**
 * Handles a completed media download.
 */
public class MediaDownloadedHandler implements Runnable {
    private static final String TAG = "MediaDownloadedHandler";
    private final DownloadRequest request;
    private final Context context;
    private DownloadStatus updatedStatus;

    public MediaDownloadedHandler(@NonNull Context context, @NonNull DownloadStatus status,
                                  @NonNull DownloadRequest request) {
        this.request = request;
        this.context = context;
        this.updatedStatus = status;
    }

    @Override
    public void run() {
        FeedMedia media = DBReader.getFeedMedia(request.getFeedfileId());
        if (media == null) {
            Log.e(TAG, "Could not find downloaded media object in database");
            return;
        }
        // Never mark media as downloaded unless a plausible file is actually on disk.
        File downloadedFile = new File(request.getDestination());
        long fileLength = downloadedFile.exists() ? downloadedFile.length() : -1;
        if (!isCompleteFile(downloadedFile.exists(), fileLength, request.getSize())) {
            String message = "Downloaded file missing or incomplete: exists=" + downloadedFile.exists()
                    + ", length=" + fileLength + ", expected=" + request.getSize();
            Log.e(TAG, message);
            updatedStatus = new DownloadStatus(media, media.getEpisodeTitle(),
                    DownloadError.ERROR_IO_WRONG_SIZE, false, message, request.isInitiatedByUser());
            return;
        }

        // media.setDownloaded modifies played state
        boolean broadcastUnreadStateUpdate = media.getItem() != null && media.getItem().isNew();
        media.setDownloaded(true);
        media.setFile_url(request.getDestination());
        media.setSize(fileLength);
        media.checkEmbeddedPicture(); // enforce check

        // check if file has chapters
        if (media.getItem() != null && !media.getItem().hasChapters()) {
            media.setChapters(ChapterUtils.loadChaptersFromMediaFile(media, context));
        }

        if (media.getItem() != null && media.getItem().getPodcastIndexChapterUrl() != null) {
            ChapterUtils.loadChaptersFromUrl(media.getItem().getPodcastIndexChapterUrl());
        }
        // Get duration
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        String durationStr = null;
        try {
            mmr.setDataSource(media.getFile_url());
            durationStr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            media.setDuration(Integer.parseInt(durationStr));
        } catch (NumberFormatException e) {
            Log.d(TAG, "get duration failed " + durationStr);
        } catch (Exception e) {
            Log.e(TAG, "get duration failed", e);
        } finally {
            try {
                mmr.release();
            } catch (IOException e) {
                Timber.e("mmr release exception");
            }
        }

        final FeedItem item = media.getItem();

        try {
            DBWriter.setFeedMedia(media).get();

            // we've received the media, we don't want to autodownload it again
            if (item != null) {
                item.disableAutoDownload();
                // setFeedItem() signals (via EventBus) that the item has been updated,
                // so we do it after the enclosing media has been updated above,
                // to ensure subscribers will get the updated FeedMedia as well
                DBWriter.setFeedItem(item).get();
                if (broadcastUnreadStateUpdate) {
                    EventBus.getDefault().post(new UnreadItemsUpdateEvent());
                }
            }
        } catch (InterruptedException e) {
            Log.e(TAG, "MediaHandlerThread was interrupted");
        } catch (ExecutionException e) {
            Log.e(TAG, "ExecutionException in MediaHandlerThread: " + e.getMessage());
            updatedStatus = new DownloadStatus(media, media.getEpisodeTitle(),
                    DownloadError.ERROR_DB_ACCESS_ERROR, false, e.getMessage(), request.isInitiatedByUser());
        }

        // Best effort, never fails the download: the transcript is fetched again when opened.
        TranscriptUtils.cacheQuietly(item);

        if (item != null) {
            // Heard in the previous download: a new one may carry other inserted ads.
            GeneratedTranscripts.delete(context, Collections.singletonList(item.getId()));
            // For the same reason nothing that was read from another file counts for this one: were
            // it still marked as analysed, playing it would never start an analysis.
            Prefs.forgetAdAnalysis(Collections.singletonList(media.getId()));
            AdAnalysisWorker.refreshSpliced(media, Prefs.isAdSkipAnalyzeOnDownload());
        }
        if (item != null && Prefs.isAdSkipAnalyzeOnDownload()) {
            // Best effort: enqueue is a no-op when ad skipping is off for the app or this feed.
            AdAnalysisWorker.enqueueAfterDownload(context, media.getId());
        }

        if (item != null) {
            EpisodeAction action = new EpisodeAction.Builder(item, EpisodeAction.DOWNLOAD)
                    .currentTimestamp()
                    .build();
            SynchronizationQueueSink.enqueueEpisodeActionIfSynchronizationIsActive(context, action);
        }
    }

    @NonNull
    public DownloadStatus getUpdatedStatus() {
        return updatedStatus;
    }

    /**
     * Decides whether a finished download left a usable file behind.
     *
     * @param exists       whether the destination file exists
     * @param length       the file's length in bytes (ignored when {@code exists} is false)
     * @param expectedSize the size announced by the server, or a value {@code <= 0} if unknown
     * @return true if the file exists, is non-empty and is not shorter than the expected size.
     *         A file that is larger than expected is accepted, because a server may announce
     *         a compressed size.
     */
    public static boolean isCompleteFile(boolean exists, long length, long expectedSize) {
        if (!exists || length <= 0) {
            return false;
        }
        return expectedSize <= 0 || length >= expectedSize;
    }
}
