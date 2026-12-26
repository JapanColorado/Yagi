package dev.russell.yagi.core.storage;

import android.content.Context;
import androidx.annotation.NonNull;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;

import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.model.feed.FeedItem;

/**
 * A cleanup algorithm that removes played episodes that are in neither the queue nor a playlist
 * and aren't favorites, but only if space is needed. An episode that has not been played is never
 * a candidate: downloading one puts it in no playlist, so being outside them says nothing about
 * whether the user still wants it.
 */
public class APQueueCleanupAlgorithm extends EpisodeCleanupAlgorithm {

    private static final String TAG = "APQueueCleanupAlgorithm";

    /**
     * @return the number of episodes that *could* be cleaned up, if needed
     */
    public int getReclaimableItems()
    {
        return getCandidates().size();
    }

    @Override
    public int performCleanup(Context context, int numberOfEpisodesToDelete) {
        List<FeedItem> candidates = getCandidates();
        List<FeedItem> delete;

        // in the absence of better data, we'll sort by item publication date
        Collections.sort(candidates, (lhs, rhs) -> {
            Date l = lhs.getPubDate();
            Date r = rhs.getPubDate();

            if (l == null) {
                l = new Date();
            }
            if (r == null) {
                r = new Date();
            }
            return l.compareTo(r);
        });

        if (candidates.size() > numberOfEpisodesToDelete) {
            delete = candidates.subList(0, numberOfEpisodesToDelete);
        } else {
            delete = candidates;
        }

        for (FeedItem item : delete) {
            try {
                DBWriter.deleteFeedMediaOfItem(context, item.getMedia().getId()).get();
            } catch (InterruptedException | ExecutionException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                // Safe to continue with the next candidate: this is a best-effort cache cleanup and
                // a file that could not be deleted now is simply offered again on the next run.
                Log.e(TAG, "Failed to delete media of item " + item.getId(), e);
            }
        }

        int counter = delete.size();


        Log.i(TAG, String.format(Locale.US,
                "Auto-delete deleted %d episodes (%d requested)", counter,
                numberOfEpisodesToDelete));

        return counter;
    }

    @NonNull
    private List<FeedItem> getCandidates() {
        List<FeedItem> candidates = new ArrayList<>();
        List<FeedItem> downloadedItems = DBReader.getDownloadedItems();
        // an episode waiting in any playlist is kept, not only one in the queue
        LongList inPlaylists = DBReader.getItemIdsInAnyPlaylist();
        // the episode loaded in the player keeps its file
        long playingMediaId = PlaybackPreferences.getCurrentlyPlayingFeedMediaId();
        for (FeedItem item : downloadedItems) {
            if (item.hasMedia()
                    && item.getMedia().isDownloaded()
                    && item.isPlayed()
                    && item.getMedia().getId() != playingMediaId
                    && !inPlaylists.contains(item.getId())
                    && !item.isTagged(FeedItem.TAG_FAVORITE)) {
                candidates.add(item);
            }
        }
        return candidates;
    }

    @Override
    public int getDefaultCleanupParameter() {
        return getNumEpisodesToCleanup(0);
    }
}
