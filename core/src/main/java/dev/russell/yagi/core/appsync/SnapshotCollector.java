package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;

import java.util.ArrayList;
import java.util.List;

import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.model.feed.FeedItem;

/**
 * Reads what the snapshot describes from the database: every feed, the episodes with state of the
 * listener's own plus the newest {@link #NEWEST_PER_FEED} of each subscribed feed, the queue, the
 * favourites, the bookmarks, and the start of each episode's description (never a transcript).
 */
public final class SnapshotCollector {

    /** Newest episodes of each subscribed feed that are included even without any state. */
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
    public static SnapshotBuilder.Data collect() {
        List<Long> ids = DBReader.getAppSyncItemIds(NEWEST_PER_FEED);
        List<FeedItem> items = DBReader.getFeedItemsWithoutExtras(ids);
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
        return new SnapshotBuilder.Data(DBReader.getAllFeedList(), items, queueIds, favoriteIds,
                DBReader.getAllBookmarksWithItems(),
                DBReader.getDescriptionPrefixes(ids, DESCRIPTION_PREFIX));
    }
}
