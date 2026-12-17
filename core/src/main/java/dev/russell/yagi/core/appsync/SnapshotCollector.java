package dev.russell.yagi.core.appsync;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import dev.russell.yagi.core.R;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.Playlist;

/**
 * Reads what the snapshot describes from the database: every feed, every episode of the
 * subscribed feeds plus the episodes of other feeds that carry state of the listener's own, the
 * queue and every playlist, the favourites, the bookmarks, the listen log, and the start of the
 * description (never a transcript) of the episodes with state and the newest
 * {@link #NEWEST_PER_FEED} of each subscribed feed.
 */
public final class SnapshotCollector {

    /** Newest episodes of each subscribed feed whose description is included even without any state. */
    static final int NEWEST_PER_FEED = 50;

    /**
     * Raw description characters read per episode. Show notes are HTML, so this is well over the
     * {@link SnapshotBuilder#MAX_DESCRIPTION} characters of plain text that are kept.
     */
    static final int DESCRIPTION_PREFIX = 16_000;

    private SnapshotCollector() {
    }

    @WorkerThread
    @NonNull
    public static SnapshotBuilder.Data collect(@NonNull Context context) {
        List<Long> described = DBReader.getAppSyncItemIds(NEWEST_PER_FEED);
        LinkedHashSet<Long> all = new LinkedHashSet<>(described);
        all.addAll(DBReader.getItemIdsOfSubscribedFeeds());
        List<FeedItem> items = DBReader.getFeedItemsWithoutExtras(new ArrayList<>(all));
        LongList queue = DBReader.getQueueIDList();
        List<Long> queueIds = new ArrayList<>(queue.size());
        for (long id : queue.toArray()) {
            queueIds.add(id);
        }
        LongList favorites = DBReader.getFavoriteIDList();
        List<Long> favoriteIds = new ArrayList<>(favorites.size());
        for (long id : favorites.toArray()) {
            favoriteIds.add(id);
        }
        String defaultName = context.getString(R.string.playlist_label);
        List<SnapshotBuilder.PlaylistEntry> playlists = new ArrayList<>();
        for (Playlist playlist : DBReader.getPlaylists()) {
            LongList entries = DBReader.getPlaylistItemIds(playlist.getId());
            List<Long> entryIds = new ArrayList<>(entries.size());
            for (long id : entries.toArray()) {
                entryIds.add(id);
            }
            playlists.add(new SnapshotBuilder.PlaylistEntry(playlist.getId(),
                    playlist.getDisplayName(defaultName), playlist.isActive(), entryIds));
        }
        return new SnapshotBuilder.Data(DBReader.getAllFeedList(), items, queueIds, favoriteIds,
                DBReader.getAllBookmarksWithItems(),
                DBReader.getDescriptionPrefixes(described, DESCRIPTION_PREFIX), playlists)
                .withListens(DBReader.getAllListens());
    }
}
