package dev.russell.yagi.core.storage;

import android.database.Cursor;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.collection.ArrayMap;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import dev.russell.yagi.core.feed.EpisodeFilterOptions;
import dev.russell.yagi.core.feed.SubscriptionsFilter;
import dev.russell.yagi.core.feed.util.AudiobookUtils;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.core.util.comparator.DownloadStatusComparator;
import dev.russell.yagi.core.util.comparator.FeedItemPubdateComparator;
import dev.russell.yagi.core.util.comparator.PlaybackCompletionDateComparator;
import dev.russell.yagi.model.download.DownloadStatus;
import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.AudiobookProgress;
import dev.russell.yagi.model.feed.Bookmark;
import dev.russell.yagi.model.feed.Chapter;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.Listen;
import dev.russell.yagi.model.feed.FeedItemFilter;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.Playlist;
import dev.russell.yagi.model.feed.PodcastingJson;
import dev.russell.yagi.model.transcript.CachedTranscript;
import dev.russell.yagi.storage.db.Db;
import dev.russell.yagi.storage.db.LongIntMap;
import dev.russell.yagi.storage.db.mapper.AdSegmentCursorMapper;
import dev.russell.yagi.storage.db.mapper.BookmarkCursorMapper;
import dev.russell.yagi.storage.db.mapper.ChapterCursorMapper;
import dev.russell.yagi.storage.db.mapper.DownloadStatusCursorMapper;
import dev.russell.yagi.storage.db.mapper.FeedCursorMapper;
import dev.russell.yagi.storage.db.mapper.FeedItemCursorMapper;
import dev.russell.yagi.storage.db.mapper.FeedMediaCursorMapper;
import dev.russell.yagi.storage.db.mapper.FeedPreferencesCursorMapper;

/**
 * Provides methods for reading data from the database.
 * In general, all database calls in DBReader-methods are executed on the caller's thread.
 * This means that the caller should make sure that DBReader-methods are not executed on the GUI-thread.
 */
public final class DBReader {

    private static final String TAG = "DBReader";


    /**
     * Maximum size of the list returned by {@link #getDownloadLog()}.
     */
    private static final int DOWNLOAD_LOG_SIZE = 200;

    /** Episodes looked up per query where a list of ids can grow long, under the IN operator's limit. */
    private static final int ITEM_ID_CHUNK = 500;


    private DBReader() {
    }


    /**
     * Returns all feeds in the database, including the ones that are not subscribed.
     * @return
     */
    @NonNull
    public static List<Feed> getAllFeedList() {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getAllFeedsCursor()) {
            List<Feed> feeds = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                Feed feed = extractFeedFromCursorRow(cursor);
                feeds.add(feed);
            }
            return feeds;
        }
    }

    /**
     * Returns a list of subscribed Feeds, sorted alphabetically by their title.
     *
     * @return A list of Feeds, sorted alphabetically by their title. A Feed-object
     * of the returned list does NOT have its list of FeedItems yet. The FeedItem-list
     * can be loaded separately with {@link #getFeedItemList(Feed)}.
     */
    @NonNull
    public static List<Feed> getFeedList() {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return getFeedList(adapter);
        } finally {
            adapter.close();
        }
    }

    @NonNull
    private static List<Feed> getFeedList(Db adapter) {
        try (Cursor cursor = adapter.getSubscribedFeedsCursor()) {
            List<Feed> feeds = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                Feed feed = extractFeedFromCursorRow(cursor);
                feeds.add(feed);
            }
            return feeds;
        }
    }

    /**
     * Returns the unsubscribed feeds that are neither in the favorites nor in the playlist.
     * @param adapter
     * @return
     */
    @NonNull
    /**
     * Returns a list with the download URLs of all feeds. Only actually subscribed feeds are
     * returned, because this is used for syncing to the cloud.
     *
     * @return A list of Strings with the download URLs of all feeds.
     */
    public static List<String> getFeedListDownloadUrls() {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getSubFeedCursorDownloadUrls()) {
            List<String> result = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                String url = cursor.getString(1);
                if (url != null && !Feed.isLocalFeedUrl(url)) {
                    result.add(url);
                }
            }
            return result;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads additional data in to the feed items from other database queries
     *
     * @param items the FeedItems who should have other data loaded
     */
    public static void loadAdditionalFeedItemListData(List<FeedItem> items) {
        loadTagsOfFeedItemList(items);
        loadFeedDataOfFeedItemList(items);
    }

    private static void loadTagsOfFeedItemList(List<FeedItem> items) {
        LongList favoriteIds = getFavoriteIDList();
        LongList queueIds = getQueueIDList();

        for (FeedItem item : items) {
            if (favoriteIds.contains(item.getId())) {
                item.addTag(FeedItem.TAG_FAVORITE);
            }
            if (queueIds.contains(item.getId())) {
                item.addTag(FeedItem.TAG_QUEUE);
            }
        }
    }

    /**
     * Takes a list of FeedItems and loads their corresponding Feed-objects from the database.
     * The feedID-attribute of a FeedItem must be set to the ID of its feed or the method will
     * not find the correct feed of an item.
     *
     * @param items The FeedItems whose Feed-objects should be loaded.
     */
    private static void loadFeedDataOfFeedItemList(List<FeedItem> items) {
        // Query all feeds instead of only the subscribed ones, because this only reads information
        List<Feed> feeds = getAllFeedList();

        Map<Long, Feed> feedIndex = new ArrayMap<>(feeds.size());
        for (Feed feed : feeds) {
            feedIndex.put(feed.getId(), feed);
        }
        for (FeedItem item : items) {
            Feed feed = feedIndex.get(item.getFeedId());
            if (feed == null) {
                Log.w(TAG, "No match found for item with ID " + item.getId() + ". Feed ID was " + item.getFeedId());
                feed = new Feed("", "", "Error: Item without feed");
            }
            item.setFeed(feed);
        }
    }

    /**
     * Loads the list of FeedItems for a certain Feed-object.
     * This method should NOT be used if the FeedItems are not used.
     *
     * @param feed The Feed whose items should be loaded
     * @return A list with the FeedItems of the Feed. The Feed-attribute of the FeedItems will already be set correctly.
     * The method does NOT change the items-attribute of the feed.
     */
    public static List<FeedItem> getFeedItemList(final Feed feed) {
        return getFeedItemList(feed, FeedItemFilter.unfiltered());
    }

    public static List<FeedItem> getFeedItemList(final Feed feed, final FeedItemFilter filter) {
        Log.d(TAG, "getFeedItemList() called with: " + "feed = [" + feed + "]");

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getItemsOfFeedCursor(feed, filter)) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            Collections.sort(items, new FeedItemPubdateComparator());
            for (FeedItem item : items) {
                item.setFeed(feed);
            }
            return items;
        } finally {
            adapter.close();
        }
    }

    /**
     * The items of the feed that its episode list shows: through the feed's item filter, and
     * without the hidden ones unless that filter asks for them. {@code adapter} must be open.
     */
    private static List<FeedItem> getVisibleFeedItemList(Db adapter, final Feed feed) {
        FeedItemFilter filter = feed.getItemFilter() != null ? feed.getItemFilter() : FeedItemFilter.unfiltered();
        try (Cursor cursor = adapter.getVisibleItemsOfFeedCursor(feed, filter)) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            Collections.sort(items, new FeedItemPubdateComparator());
            for (FeedItem item : items) {
                item.setFeed(feed);
            }
            return items;
        }
    }

    public static List<FeedItem> extractItemlistFromCursor(Cursor itemlistCursor) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return extractItemlistFromCursor(adapter, itemlistCursor);
        } finally {
            adapter.close();
        }
    }

    @NonNull
    private static List<FeedItem> extractItemlistFromCursor(Db adapter, Cursor cursor) {
        List<FeedItem> result = new ArrayList<>(cursor.getCount());
        if (cursor.moveToFirst()) {
            int indexMediaId = cursor.getColumnIndexOrThrow(Db.SELECT_KEY_MEDIA_ID);
            do {
                FeedItem item = FeedItemCursorMapper.convert(cursor);
                result.add(item);
                if (!cursor.isNull(indexMediaId)) {
                    item.setMedia(FeedMediaCursorMapper.convert(cursor));
                }
            } while (cursor.moveToNext());
        }
        return result;
    }

    static Feed extractFeedFromCursorRow(Cursor cursor) {
        Feed feed = FeedCursorMapper.convert(cursor);
        FeedPreferences preferences = FeedPreferencesCursorMapper.convert(cursor);
        feed.setPreferences(preferences);
        if (feed.getItemFilter() != null) {
            // a filter saved before the filter sheet may hold keys it no longer shows; they must
            // not hide episodes invisibly
            feed.setItemFilter(EpisodeFilterOptions.sanitize(feed.getItemFilter().getValues()));
        }
        return feed;
    }

    @NonNull
    static List<FeedItem> getQueue(Db adapter) {
        try (Cursor cursor = adapter.getQueueCursor()) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            loadAdditionalFeedItemListData(items);
            return items;
        }
    }

    /**
     * Loads the IDs of the FeedItems in the queue. This method should be preferred over
     * {@link #getQueue()} if the FeedItems of the queue are not needed.
     *
     * @return A list of IDs sorted by the same order as the queue.
     */
    public static LongList getQueueIDList() {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return getQueueIDList(adapter);
        } finally {
            adapter.close();
        }
    }

    private static LongList getQueueIDList(Db adapter) {
        try (Cursor cursor = adapter.getQueueIDCursor()) {
            LongList queueIds = new LongList(cursor.getCount());
            while (cursor.moveToNext()) {
                queueIds.add(cursor.getLong(0));
            }
            return queueIds;
        }
    }

    /** The episodes of one playlist, in order, with their feeds and tags loaded. */
    @NonNull
    public static List<FeedItem> getPlaylistItems(long playlistId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return getPlaylistItems(adapter, playlistId);
        } finally {
            adapter.close();
        }
    }

    @NonNull
    static List<FeedItem> getPlaylistItems(Db adapter, long playlistId) {
        try (Cursor cursor = adapter.getQueueCursor(playlistId)) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            loadAdditionalFeedItemListData(items);
            return items;
        }
    }

    /** The episode ids of one playlist, in order. */
    @NonNull
    public static LongList getPlaylistItemIds(long playlistId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getQueueIDCursor(playlistId)) {
            return readIds(cursor);
        } finally {
            adapter.close();
        }
    }

    /** Every playlist in the order they were made, with its size; exactly one is active. */
    @NonNull
    public static List<Playlist> getPlaylists() {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getPlaylistsCursor()) {
            List<Playlist> playlists = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                playlists.add(new Playlist(cursor.getLong(0), cursor.isNull(1) ? null : cursor.getString(1),
                        cursor.getInt(2) != 0, cursor.getInt(3)));
            }
            return playlists;
        } finally {
            adapter.close();
        }
    }

    /** The id of the playlist that playback and the queue actions follow. */
    public static long getActivePlaylistId() {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return adapter.getActivePlaylistId();
        } finally {
            adapter.close();
        }
    }

    /** The ids of the episodes that are in at least one playlist, active or not. */
    @NonNull
    public static LongList getItemIdsInAnyPlaylist() {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getItemIdsInAnyPlaylistCursor()) {
            return readIds(cursor);
        } finally {
            adapter.close();
        }
    }

    /** The ids of the playlists that hold this episode, oldest playlist first. */
    @NonNull
    public static LongList getPlaylistIdsOfItem(long feedItemId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getPlaylistIdsOfItemCursor(feedItemId)) {
            return readIds(cursor);
        } finally {
            adapter.close();
        }
    }

    @NonNull
    private static LongList readIds(@NonNull Cursor cursor) {
        LongList ids = new LongList(cursor.getCount());
        while (cursor.moveToNext()) {
            ids.add(cursor.getLong(0));
        }
        return ids;
    }

    /**
     * Loads a list of the FeedItems in the queue. If the FeedItems of the queue are not used directly, consider using
     * {@link #getQueueIDList()} instead.
     *
     * @return A list of FeedItems sorted by the same order as the queue.
     */
    @NonNull
    public static List<FeedItem> getQueue() {

        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return getQueue(adapter);
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads a list of FeedItems whose episode has been downloaded.
     *
     * @return A list of FeedItems whose episdoe has been downloaded.
     */
    @NonNull
    public static List<FeedItem> getDownloadedItems() {

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getDownloadedItemsCursor()) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            loadAdditionalFeedItemListData(items);
            Collections.sort(items, new FeedItemPubdateComparator());
            return items;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads a list of FeedItems whose episode has been played.
     *
     * @return A list of FeedItems whose episdoe has been played.
     */
    @NonNull
    public static List<FeedItem> getPlayedItems() {

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getPlayedItemsCursor()) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            loadAdditionalFeedItemListData(items);
            return items;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads a list of FeedItems that are considered new.
     * Excludes items from feeds that do not have keep updated enabled and items from
     * feeds the user is not subscribed to (feeds that were only previewed).
     *
     * @param offset The first episode that should be loaded.
     * @param limit  The maximum number of episodes that should be loaded.
     * @return A list of FeedItems that are considered new.
     */
    public static List<FeedItem> getNewItemsList(int offset, int limit) {

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getNewItemsCursor(offset, limit)) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            loadAdditionalFeedItemListData(items);
            return items;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads a list of favorite items.
     *
     * @param offset The first episode that should be loaded.
     * @param limit  The maximum number of episodes that should be loaded.
     * @return A list of FeedItems that are marked as favorite.
     */
    public static List<FeedItem> getFavoriteItemsList(int offset, int limit) {

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getFavoritesCursor(offset, limit)) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            loadAdditionalFeedItemListData(items);
            return items;
        } finally {
            adapter.close();
        }
    }

    /** The ids of the favourite episodes. */
    @NonNull
    public static LongList getFavoriteIDList() {

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getFavoritesCursor(0, Integer.MAX_VALUE)) {
            LongList favoriteIDs = new LongList(cursor.getCount());
            while (cursor.moveToNext()) {
                favoriteIDs.add(cursor.getLong(0));
            }
            return favoriteIDs;
        } finally {
            adapter.close();
        }
    }

    /**
     * The ids of the episodes the Claude sync snapshot describes: every episode with state of the
     * listener's own (played, started, downloaded, in the playback history, queued, favourite or
     * bookmarked) plus the newest {@code newestPerFeed} of each subscribed feed. Unordered.
     */
    @NonNull
    public static List<Long> getAppSyncItemIds(int newestPerFeed) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            LinkedHashSet<Long> ids = new LinkedHashSet<>();
            try (Cursor cursor = adapter.getItemIdsWithUserStateCursor()) {
                while (cursor.moveToNext()) {
                    ids.add(cursor.getLong(0));
                }
            }
            for (Feed feed : getFeedList(adapter)) {
                try (Cursor cursor = adapter.getNewestItemIdsOfFeedCursor(feed.getId(), newestPerFeed)) {
                    while (cursor.moveToNext()) {
                        ids.add(cursor.getLong(0));
                    }
                }
            }
            return new ArrayList<>(ids);
        } finally {
            adapter.close();
        }
    }

    /** Ids of every episode of every subscribed feed, for the Claude sync snapshot. Unordered. */
    @NonNull
    public static List<Long> getItemIdsOfSubscribedFeeds() {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getItemIdsOfSubscribedFeedsCursor()) {
            List<Long> ids = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0));
            }
            return ids;
        } finally {
            adapter.close();
        }
    }

    /** Every session that counts as a listen (finished, or 30 s or more played), oldest first. */
    @NonNull
    public static List<Listen> getAllListens() {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getAllListensCursor()) {
            List<Listen> listens = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                listens.add(Db.listenFromCursor(cursor));
            }
            return listens;
        } finally {
            adapter.close();
        }
    }

    /**
     * The episodes with the given ids, with their media but without their feed, tags or
     * description. Ids that do not exist are left out; the order is not kept.
     */
    @NonNull
    public static List<FeedItem> getFeedItemsWithoutExtras(@NonNull List<Long> ids) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            List<FeedItem> items = new ArrayList<>(ids.size());
            for (int from = 0; from < ids.size(); from += ITEM_ID_CHUNK) {
                try (Cursor cursor = adapter.getFeedItemCursor(toStrings(
                        ids.subList(from, Math.min(ids.size(), from + ITEM_ID_CHUNK))))) {
                    items.addAll(extractItemlistFromCursor(adapter, cursor));
                }
            }
            return items;
        } finally {
            adapter.close();
        }
    }

    /**
     * The first {@code maxChars} characters of the (HTML) description of each of the given
     * episodes, by episode id; episodes without a description are left out.
     */
    @NonNull
    public static Map<Long, String> getDescriptionPrefixes(@NonNull List<Long> ids, int maxChars) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            Map<Long, String> out = new HashMap<>(ids.size());
            for (int from = 0; from < ids.size(); from += ITEM_ID_CHUNK) {
                try (Cursor cursor = adapter.getDescriptionPrefixesCursor(toStrings(
                        ids.subList(from, Math.min(ids.size(), from + ITEM_ID_CHUNK))), maxChars)) {
                    while (cursor.moveToNext()) {
                        if (!cursor.isNull(1)) {
                            out.put(cursor.getLong(0), cursor.getString(1));
                        }
                    }
                }
            }
            return out;
        } finally {
            adapter.close();
        }
    }

    @NonNull
    private static String[] toStrings(@NonNull Collection<Long> ids) {
        String[] out = new String[ids.size()];
        int i = 0;
        for (Long id : ids) {
            out[i++] = String.valueOf(id);
        }
        return out;
    }

    /**
     * Loads a filtered list of FeedItems sorted by pubDate in descending order.
     *
     * @param offset The first episode that should be loaded.
     * @param limit  The maximum number of episodes that should be loaded.
     * @param filter The filter describing which episodes to filter out.
     */
    @NonNull
    public static List<FeedItem> getRecentlyPublishedEpisodes(int offset, int limit, FeedItemFilter filter) {

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getRecentlyPublishedItemsCursor(offset, limit, filter)) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, cursor);
            loadAdditionalFeedItemListData(items);
            return items;
        } finally {
            adapter.close();
        }
    }

    public static int getTotalEpisodeCount(FeedItemFilter filter) {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getTotalEpisodeCountCursor(filter)) {
            if (cursor.moveToFirst()) {
                return cursor.getInt(0);
            }
            return -1;
        } finally {
            adapter.close();
        }
    }

    /**
     * Number of items of a feed, ignoring the feed's item filter (subscribed or not).
     */
    public static int getFeedItemCount(long feedId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return adapter.getFeedItemCount(feedId);
        } finally {
            adapter.close();
        }
    }

    /**
     * Number of items of a feed that match {@code filter} (subscribed or not). Must not run on the
     * main thread.
     */
    public static int getFeedItemCount(long feedId, @NonNull FeedItemFilter filter) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return adapter.getFeedItemCount(feedId, filter);
        } finally {
            adapter.close();
        }
    }

    /**
     * Number of feeds of {@code kind} that {@code filter} lets through, as the Library page would
     * show them with that filter. Must not run on the main thread.
     */
    public static int getFilteredFeedCount(@NonNull FeedKind kind, @NonNull SubscriptionsFilter filter) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            final LongIntMap feedCounters = adapter.getFeedCounters(Prefs.getFeedCounterSetting());
            List<Feed> ofKind = new ArrayList<>();
            for (Feed feed : getFeedList(adapter)) {
                if (kind.matches(feed)) {
                    ofKind.add(feed);
                }
            }
            return filter.filter(ofKind, feedCounters).size();
        } finally {
            adapter.close();
        }
    }

    /**
     * Returns the number of subscribed feeds.
     * @return
     */
    public static int getSubscribedFeedsCount() {
        Db adapter = Db.getInstance();
        adapter.open();
        int subscribedFeedCount = 0;
        try (Cursor cursor = adapter.getSubscribedFeedsCountCursor()) {
            if (cursor.moveToFirst()) {
                subscribedFeedCount = cursor.getInt(0);
            }
            return subscribedFeedCount;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads the playback history from the database. A FeedItem is in the playback history if playback of the correpsonding episode
     * has been completed at least once.
     ** @param limit The maximum number of items to return.
     *      *
     * @return The playback history. The FeedItems are sorted by their media's playbackCompletionDate in descending order.
     */
    @NonNull
    public static List<FeedItem> getPlaybackHistory(int offset, int limit) {

        Db adapter = Db.getInstance();
        adapter.open();

        try {
            List<String> itemIds = new ArrayList<>();
            try (Cursor mediaCursor = adapter.getCompletedMediaCursor(offset, limit)) {
                int index = mediaCursor.getColumnIndex(Db.KEY_FEEDITEM);
                while (mediaCursor.moveToNext()) {
                    itemIds.add(Long.toString(mediaCursor.getLong(index)));
                }
            }
            // In chunks: the item query refuses more ids than the IN operator's maximum, which a
            // long history scrolled far down exceeds (the list then stopped refreshing).
            List<FeedItem> items = new ArrayList<>(itemIds.size());
            for (int from = 0; from < itemIds.size(); from += ITEM_ID_CHUNK) {
                List<String> chunk = itemIds.subList(from, Math.min(itemIds.size(), from + ITEM_ID_CHUNK));
                try (Cursor itemCursor = adapter.getFeedItemCursor(chunk.toArray(new String[0]))) {
                    items.addAll(extractItemlistFromCursor(adapter, itemCursor));
                }
            }
            loadAdditionalFeedItemListData(items);
            Collections.sort(items, new PlaybackCompletionDateComparator());
            return items;
        } finally {
            adapter.close();
        }
    }

    /**
     * Returns the items of unsubscribed feeds that are neither in the playlist nor in the favorites.
     * @return
     */
    public static List<FeedItem> getUnsubFeedItems() {
        Db adapter = Db.getInstance();
        adapter.open();

        try (Cursor mediaCursor = adapter.getUnsubFeedItemsCursor()) {
            List<FeedItem> items = extractItemlistFromCursor(adapter, mediaCursor);
            if (items.size() > 0) {
                loadAdditionalFeedItemListData(items);
            }
            return items;
        } finally {
            adapter.close();
        }
    }


    public static long getPlaybackHistoryLength() {
        Db adapter = Db.getInstance();
        adapter.open();

        try {
            return adapter.getCompletedMediaLength();
        } finally {
            adapter.close();
        }
    }
    /**
     * Loads the download log from the database.
     *
     * @return A list with DownloadStatus objects that represent the download log.
     * The size of the returned list is limited by {@link #DOWNLOAD_LOG_SIZE}.
     */
    public static List<DownloadStatus> getDownloadLog() {

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getDownloadLogCursor(DOWNLOAD_LOG_SIZE)) {
            List<DownloadStatus> downloadLog = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                downloadLog.add(DownloadStatusCursorMapper.convert(cursor));
            }
            Collections.sort(downloadLog, new DownloadStatusComparator());
            return downloadLog;
        } finally {
            adapter.close();
        }
    }

    /**
     * The number of warnings the user chose never to see again for one feed.
     */
    public static int getDismissedFeedWarningCount(long feedId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return adapter.getDismissedFeedWarningCount(feedId);
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads the download log for a particular feed from the database.
     *
     * @param feedId Feed id for which the download log is loaded
     * @return A list with DownloadStatus objects that represent the feed's download log,
     * newest events first.
     */
    public static List<DownloadStatus> getFeedDownloadLog(long feedId) {

        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getDownloadLog(Feed.FEEDFILETYPE_FEED, feedId)) {
            List<DownloadStatus> downloadLog = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                downloadLog.add(DownloadStatusCursorMapper.convert(cursor));
            }
            Collections.sort(downloadLog, new DownloadStatusComparator());
            return downloadLog;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads a specific Feed from the database.
     *
     * @param feedId The ID of the Feed
     * @return The Feed or null if the Feed could not be found. The Feeds FeedItems will also be loaded from the
     * database and the items-attribute will be set correctly.
     */
    @Nullable
    public static Feed getFeed(final long feedId) {
        return getFeed(feedId, false);
    }

    /**
     * Loads a specific Feed from the database.
     *
     * @param feedId   The ID of the Feed
     * @param filtered <code>true</code> to load only what the episode list shows: the feed filter applies and
     *                 hidden episodes are left out (unless the filter asks for them).
     * @return The Feed or null if the Feed could not be found. The Feeds FeedItems will also be loaded from the
     * database and the items-attribute will be set correctly.
     */
    @Nullable
    public static Feed getFeed(final long feedId, boolean filtered) {
        Db adapter = Db.getInstance();
        adapter.open();
        Feed feed = null;
        try (Cursor cursor = adapter.getFeedCursor(feedId)) {
            if (cursor.moveToNext()) {
                feed = extractFeedFromCursorRow(cursor);
                if (filtered) {
                    feed.setItems(getVisibleFeedItemList(adapter, feed));
                } else {
                    feed.setItems(getFeedItemList(feed));
                }
            } else {
                Log.e(TAG, "getFeed could not find feed with id " + feedId);
            }
            return feed;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads only the preferences of a feed (not its items), or null when the feed does not exist.
     */
    @Nullable
    public static FeedPreferences getFeedPreferences(final long feedId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getFeedCursor(feedId)) {
            if (cursor.moveToNext()) {
                return extractFeedFromCursorRow(cursor).getPreferences();
            }
            return null;
        } finally {
            adapter.close();
        }
    }

    @Nullable
    public static Feed getFeed(final String feedUrl, boolean filtered) {
        Db adapter = Db.getInstance();
        adapter.open();
        Feed feed = null;
        try (Cursor cursor = adapter.getFeedCursorByFeedUrl(feedUrl)) {
            if (cursor.moveToNext()) {
                feed = extractFeedFromCursorRow(cursor);
                if (filtered) {
                    feed.setItems(getVisibleFeedItemList(adapter, feed));
                } else {
                    feed.setItems(getFeedItemList(feed));
                }
            } else {
                Log.e(TAG, "getFeed could not find feed with feedUrl " + feedUrl);
            }
            return feed;
        } finally {
            adapter.close();
        }
    }

    @Nullable
    public static Feed getFeedByItunesFeedId(final String itunesFeedId, boolean filtered) {
        if(TextUtils.isEmpty(itunesFeedId)){
            // An empty itunesFeedId can never match a feed, so only query when it is not empty
            return null;
        }
        Db adapter = Db.getInstance();
        adapter.open();
        Feed feed = null;
        try (Cursor cursor = adapter.getFeedCursorByItunesFeedId(itunesFeedId)) {
            if (cursor.moveToNext()) {
                feed = extractFeedFromCursorRow(cursor);
                if (filtered) {
                    feed.setItems(getVisibleFeedItemList(adapter, feed));
                } else {
                    feed.setItems(getFeedItemList(feed));
                }
            } else {
                Log.e(TAG, "getFeed could not find feed with itunesFeedId " + itunesFeedId);
            }
            return feed;
        } finally {
            adapter.close();
        }
    }

    @Nullable
    private static FeedItem getFeedItem(final long itemId, Db adapter) {

        FeedItem item = null;
        try (Cursor cursor = adapter.getFeedItemCursor(Long.toString(itemId))) {
            if (cursor.moveToNext()) {
                List<FeedItem> list = extractItemlistFromCursor(adapter, cursor);
                if (!list.isEmpty()) {
                    item = list.get(0);
                    loadAdditionalFeedItemListData(list);
                }
            }
            return item;
        }
    }

    /**
     * Loads a specific FeedItem from the database. This method should not be used for loading more
     * than one FeedItem because this method might query the database several times for each item.
     *
     * @param itemId The ID of the FeedItem
     * @return The FeedItem or null if the FeedItem could not be found.
     */
    @Nullable
    public static FeedItem getFeedItem(final long itemId) {

        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return getFeedItem(itemId, adapter);
        } finally {
            adapter.close();
        }
    }

    /**
     * Get next feed item in queue following a particular feeditem
     *
     * @param item The FeedItem
     * @return The FeedItem next in queue or null if the FeedItem could not be found.
     */
    @Nullable
    public static FeedItem getNextInQueue(FeedItem item) {
        return getNextInPlaylist(getActivePlaylistId(), item);
    }

    /**
     * Get the feed item that follows a particular one in a playlist.
     *
     * @return The next FeedItem, or null if the item is last or not in that playlist.
     */
    @Nullable
    public static FeedItem getNextInPlaylist(long playlistId, FeedItem item) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            FeedItem nextItem = null;
            try (Cursor cursor = adapter.getNextInQueue(playlistId, item)) {
                List<FeedItem> list = extractItemlistFromCursor(adapter, cursor);
                if (!list.isEmpty()) {
                    nextItem = list.get(0);
                    loadAdditionalFeedItemListData(list);
                }
                return nextItem;
            } catch (Exception e) {
                // Returns the documented null ("no next item"). A cursor failure here only means
                // the queue lookup could not be answered; callers already handle a null result.
                Log.e(TAG, "Could not read the item following " + item.getId() + " in the queue", e);
                return null;
            }
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads a specific FeedItem from the database.
     *
     * @param guid       feed item guid
     * @param episodeUrl the feed item's url
     * @return The FeedItem or null if the FeedItem could not be found.
     * Does NOT load additional attributes like feed or queue state.
     */
    @Nullable
    private static FeedItem getFeedItemByGuidOrEpisodeUrl(final String guid, final String episodeUrl,
                                                          Db adapter) {
        try (Cursor cursor = adapter.getFeedItemCursor(guid, episodeUrl)) {
            if (!cursor.moveToNext()) {
                return null;
            }
            List<FeedItem> list = extractItemlistFromCursor(adapter, cursor);
            if (!list.isEmpty()) {
                return list.get(0);
            }
            return null;
        }
    }

    /**
     * Returns credentials based on image URL
     *
     * @param imageUrl The URL of the image
     * @return Credentials in format "Username:Password", empty String if no authorization given
     */
    public static String getImageAuthentication(final String imageUrl) {

        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return getImageAuthentication(imageUrl, adapter);
        } finally {
            adapter.close();
        }
    }

    private static String getImageAuthentication(final String imageUrl, Db adapter) {
        String credentials;
        try (Cursor cursor = adapter.getImageAuthenticationCursor(imageUrl)) {
            if (cursor.moveToFirst()) {
                String username = cursor.getString(0);
                String password = cursor.getString(1);
                if (!TextUtils.isEmpty(username) && password != null) {
                    credentials = username + ":" + password;
                } else {
                    credentials = "";
                }
            } else {
                credentials = "";
            }
        }
        return credentials;
    }

    /**
     * Loads a specific FeedItem from the database.
     *
     * @param guid       feed item guid
     * @param episodeUrl the feed item's url
     * @return The FeedItem or null if the FeedItem could not be found.
     * Does NOT load additional attributes like feed or queue state.
     */
    public static FeedItem getFeedItemByGuidOrEpisodeUrl(final String guid, final String episodeUrl) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return getFeedItemByGuidOrEpisodeUrl(guid, episodeUrl, adapter);
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads shownotes information about a FeedItem.
     *
     * @param item The FeedItem
     */
    public static void loadDescriptionOfFeedItem(final FeedItem item) {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getDescriptionOfItem(item)) {
            if (cursor.moveToFirst()) {
                int indexDescription = cursor.getColumnIndex(Db.KEY_DESCRIPTION);
                String description = cursor.getString(indexDescription);
                item.setDescriptionIfLonger(description);
            }
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads the Podcasting 2.0 people and soundbites of an episode, which the list queries leave
     * out. Either stays null when the episode has none.
     */
    public static void loadPodcastingExtrasOfFeedItem(final FeedItem item) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            loadPodcastingExtrasOfFeedItem(item, adapter);
        } finally {
            adapter.close();
        }
    }

    private static void loadPodcastingExtrasOfFeedItem(final FeedItem item, Db adapter) {
        try (Cursor cursor = adapter.getPodcastingExtrasOfItem(item.getId())) {
            if (cursor.moveToFirst()) {
                item.setPersons(PodcastingJson.personsFromJson(
                        cursor.getString(cursor.getColumnIndexOrThrow(Db.KEY_PERSONS))));
                item.setSoundbites(PodcastingJson.soundbitesFromJson(
                        cursor.getString(cursor.getColumnIndexOrThrow(Db.KEY_SOUNDBITES))));
            }
        }
    }

    /**
     * The newest episode of the feed that has soundbites, with its people and soundbites loaded;
     * null when no episode of the feed has any.
     */
    @Nullable
    public static FeedItem getNewestItemWithSoundbites(final long feedId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            long itemId = adapter.getNewestItemIdWithSoundbites(feedId);
            if (itemId == 0) {
                return null;
            }
            FeedItem item = getFeedItem(itemId, adapter);
            if (item != null) {
                loadPodcastingExtrasOfFeedItem(item, adapter);
            }
            return item;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads the list of chapters that belongs to this FeedItem if available. This method overwrites
     * any chapters that this FeedItem has. If no chapters were found in the database, the chapters
     * reference of the FeedItem will be set to null.
     *
     * @param item The FeedItem
     */
    public static List<Chapter> loadChaptersOfFeedItem(final FeedItem item) {

        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return loadChaptersOfFeedItem(adapter, item);
        } finally {
            adapter.close();
        }
    }

    private static List<Chapter> loadChaptersOfFeedItem(Db adapter, FeedItem item) {
        try (Cursor cursor = adapter.getSimpleChaptersOfFeedItemCursor(item)) {
            int chaptersCount = cursor.getCount();
            if (chaptersCount == 0) {
                item.setChapters(null);
                return null;
            }
            ArrayList<Chapter> chapters = new ArrayList<>();
            while (cursor.moveToNext()) {
                chapters.add(ChapterCursorMapper.convert(cursor));
            }
            return chapters;
        }
    }

    /**
     * The cached transcript of one episode, or null when none has been downloaded.
     */
    @Nullable
    public static CachedTranscript loadCachedTranscript(final long feedItemId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getTranscriptCursor(feedItemId)) {
            if (!cursor.moveToFirst()) {
                return null;
            }
            String raw = cursor.getString(cursor.getColumnIndexOrThrow(Db.KEY_TRANSCRIPT_RAW));
            if (raw == null) {
                return null;
            }
            return new CachedTranscript(
                    cursor.getString(cursor.getColumnIndexOrThrow(Db.KEY_TRANSCRIPT_URL)),
                    cursor.getString(cursor.getColumnIndexOrThrow(Db.KEY_TRANSCRIPT_TYPE)),
                    raw,
                    cursor.getLong(cursor.getColumnIndexOrThrow(Db.KEY_TRANSCRIPT_FETCHED_AT)));
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads the stored ad segments of one episode, earliest start first.
     *
     * @param feedItemId the id of the episode
     * @return the segments; an empty list when the episode has none
     */
    @NonNull
    public static List<AdSegment> loadAdSegmentsOfFeedItem(final long feedItemId) {
        return loadAdSegments(feedItemId, false);
    }

    /**
     * Loads the ranges of the guessed ad segments the listener deleted from one episode
     * ({@link AdSegment.Source#DISMISSED}), which an analysis must not bring back.
     */
    @NonNull
    public static List<AdSegment> loadDismissedAdSegmentsOfFeedItem(final long feedItemId) {
        return loadAdSegments(feedItemId, true);
    }

    @NonNull
    private static List<AdSegment> loadAdSegments(final long feedItemId, final boolean dismissed) {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getAdSegmentsCursor(feedItemId)) {
            List<AdSegment> segments = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                AdSegment segment = AdSegmentCursorMapper.convert(cursor);
                if ((segment.getSource() == AdSegment.Source.DISMISSED) == dismissed) {
                    segments.add(segment);
                }
            }
            return segments;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads the bookmarks of one episode, earliest position first.
     *
     * @param feedItemId the id of the episode
     * @return the bookmarks; an empty list when the episode has none
     */
    @NonNull
    public static List<Bookmark> loadBookmarksOfFeedItem(final long feedItemId) {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getBookmarksOfItemCursor(feedItemId)) {
            List<Bookmark> bookmarks = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                bookmarks.add(BookmarkCursorMapper.convert(cursor));
            }
            return bookmarks;
        } finally {
            adapter.close();
        }
    }

    /**
     * Loads every bookmark, most recently made first, each with its episode (and the episode's
     * feed) set through {@link Bookmark#setItem}. Bookmarks whose episode no longer exists are
     * left out.
     */
    @NonNull
    public static List<Bookmark> getAllBookmarksWithItems() {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            List<Bookmark> bookmarks = new ArrayList<>();
            try (Cursor cursor = adapter.getAllBookmarksCursor()) {
                while (cursor.moveToNext()) {
                    bookmarks.add(BookmarkCursorMapper.convert(cursor));
                }
            }
            List<String> itemIds = new ArrayList<>();
            for (Bookmark bookmark : bookmarks) {
                String id = String.valueOf(bookmark.getFeedItemId());
                if (!itemIds.contains(id)) {
                    itemIds.add(id);
                }
            }
            List<FeedItem> items = new ArrayList<>(itemIds.size());
            for (int from = 0; from < itemIds.size(); from += ITEM_ID_CHUNK) {
                List<String> chunk = itemIds.subList(from, Math.min(itemIds.size(), from + ITEM_ID_CHUNK));
                try (Cursor cursor = adapter.getFeedItemCursor(chunk.toArray(new String[0]))) {
                    items.addAll(extractItemlistFromCursor(adapter, cursor));
                }
            }
            loadAdditionalFeedItemListData(items);
            Map<Long, FeedItem> itemIndex = new HashMap<>(items.size());
            for (FeedItem item : items) {
                itemIndex.put(item.getId(), item);
            }
            List<Bookmark> result = new ArrayList<>(bookmarks.size());
            for (Bookmark bookmark : bookmarks) {
                FeedItem item = itemIndex.get(bookmark.getFeedItemId());
                if (item != null) {
                    bookmark.setItem(item);
                    result.add(bookmark);
                }
            }
            return result;
        } finally {
            adapter.close();
        }
    }

    /**
     * Returns the number of downloaded episodes.
     *
     * @return The number of downloaded episodes.
     */

    /**
     * Every downloaded media with its episode's played and favourite state and its feed's title,
     * cover and flags, for the storage overview. One query; the files are not touched.
     */
    @NonNull
    public static List<DownloadedMedia> getDownloadedMediaWithFeed() {
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getDownloadedMediaWithFeedCursor()) {
            int indexMediaId = cursor.getColumnIndexOrThrow(Db.STORAGE_MEDIA_ID);
            int indexFileUrl = cursor.getColumnIndexOrThrow(Db.STORAGE_FILE_URL);
            int indexSize = cursor.getColumnIndexOrThrow(Db.STORAGE_SIZE);
            int indexRead = cursor.getColumnIndexOrThrow(Db.STORAGE_READ);
            int indexFavorite = cursor.getColumnIndexOrThrow(Db.STORAGE_FAVORITE);
            int indexFeedId = cursor.getColumnIndexOrThrow(Db.STORAGE_FEED_ID);
            int indexTitle = cursor.getColumnIndexOrThrow(Db.STORAGE_FEED_TITLE);
            int indexCustomTitle = cursor.getColumnIndexOrThrow(Db.STORAGE_FEED_CUSTOM_TITLE);
            int indexImageUrl = cursor.getColumnIndexOrThrow(Db.STORAGE_FEED_IMAGE_URL);
            int indexSubscribed = cursor.getColumnIndexOrThrow(Db.STORAGE_FEED_SUBSCRIBED);
            int indexAudiobook = cursor.getColumnIndexOrThrow(Db.STORAGE_FEED_AUDIOBOOK);
            List<DownloadedMedia> result = new ArrayList<>(cursor.getCount());
            while (cursor.moveToNext()) {
                String customTitle = cursor.getString(indexCustomTitle);
                String title = TextUtils.isEmpty(customTitle) ? cursor.getString(indexTitle) : customTitle;
                result.add(new DownloadedMedia(
                        cursor.getLong(indexMediaId),
                        cursor.getString(indexFileUrl),
                        cursor.getLong(indexSize),
                        cursor.getInt(indexRead) == FeedItem.PLAYED,
                        cursor.getInt(indexFavorite) != 0,
                        cursor.getLong(indexFeedId),
                        title,
                        cursor.getString(indexImageUrl),
                        cursor.getInt(indexSubscribed) != 0,
                        cursor.getInt(indexAudiobook) != 0));
            }
            return result;
        } finally {
            adapter.close();
        }
    }

    public static int getNumberOfDownloadedEpisodes() {

        Db adapter = Db.getInstance();
        adapter.open();
        try {
            return adapter.getNumberOfDownloadedEpisodes();
        } finally {
            adapter.close();
        }
    }

    /**
     * Searches the DB for a FeedMedia of the given id.
     *
     * @param mediaId The id of the object
     * @return The found object, or null if it does not exist
     */
    @Nullable
    public static FeedMedia getFeedMedia(final long mediaId) {
        Db adapter = Db.getInstance();
        adapter.open();

        try (Cursor mediaCursor = adapter.getSingleFeedMediaCursor(mediaId)) {
            if (!mediaCursor.moveToFirst()) {
                return null;
            }

            int indexFeedItem = mediaCursor.getColumnIndex(Db.KEY_FEEDITEM);
            long itemId = mediaCursor.getLong(indexFeedItem);
            FeedMedia media = FeedMediaCursorMapper.convert(mediaCursor);
            FeedItem item = getFeedItem(itemId);
            if (item != null) {
                media.setItem(item);
                item.setMedia(media);
            }
            return media;
        } finally {
            adapter.close();
        }
    }

    public static class MonthlyStatisticsItem {
        public int year = 0;
        public int month = 0;
        public long timePlayed = 0;
    }

    @NonNull
    public static List<MonthlyStatisticsItem> getMonthlyTimeStatistics() {
        List<MonthlyStatisticsItem> months = new ArrayList<>();
        Db adapter = Db.getInstance();
        adapter.open();
        try (Cursor cursor = adapter.getMonthlyStatisticsCursor()) {
            int indexMonth = cursor.getColumnIndexOrThrow("month");
            int indexYear = cursor.getColumnIndexOrThrow("year");
            int indexTotalDuration = cursor.getColumnIndexOrThrow("total_duration");
            while (cursor.moveToNext()) {
                MonthlyStatisticsItem item = new MonthlyStatisticsItem();
                item.month = Integer.parseInt(cursor.getString(indexMonth));
                item.year = Integer.parseInt(cursor.getString(indexYear));
                item.timePlayed = cursor.getLong(indexTotalDuration);
                months.add(item);
            }
        }
        adapter.close();
        return months;
    }

    public static class StatisticsResult {
        public List<StatisticsItem> feedTime = new ArrayList<>();
        public long oldestDate = System.currentTimeMillis();
    }

    /**
     * Searches the DB for statistics over all subscribed feeds.
     *
     * @return The list of statistics objects
     */
    @NonNull
    public static StatisticsResult getStatistics(boolean includeMarkedAsPlayed,
                                                 long timeFilterFrom, long timeFilterTo) {
        Db adapter = Db.getInstance();
        adapter.open();

        StatisticsResult result = new StatisticsResult();
        List<Feed> feeds = getAllFeedList();
        for (Feed feed : feeds) {
            long feedPlayedTime = 0;
            long feedTotalTime = 0;
            long episodes = 0;
            long episodesStarted = 0;
            long totalDownloadSize = 0;
            long episodesDownloadCount = 0;
            List<FeedItem> items = getFeed(feed.getId()).getItems();
            for (FeedItem item : items) {
                FeedMedia media = item.getMedia();
                if (media == null) {
                    continue;
                }

                if (media.getLastPlayedTime() > 0 && media.getPlayedDuration() != 0) {
                    result.oldestDate = Math.min(result.oldestDate, media.getLastPlayedTime());
                }
                if (media.getLastPlayedTime() >= timeFilterFrom
                        && media.getLastPlayedTime() <= timeFilterTo) {
                    if (media.getPlayedDuration() != 0) {
                        feedPlayedTime += media.getPlayedDuration() / 1000;
                    } else if (includeMarkedAsPlayed && item.isPlayed()) {
                        feedPlayedTime += media.getDuration() / 1000;
                    }
                }

                boolean markedAsStarted = item.isPlayed() || media.getPosition() != 0;
                boolean hasStatistics = media.getPlaybackCompletionDate() != null || media.getPlayedDuration() > 0;
                if (hasStatistics || (includeMarkedAsPlayed && markedAsStarted)) {
                    episodesStarted++;
                }

                feedTotalTime += media.getDuration() / 1000;

                if (media.isDownloaded()) {
                    totalDownloadSize += new File(media.getFile_url()).length();
                    episodesDownloadCount++;
                }

                episodes++;
            }
            if(feedPlayedTime > 0){
                // Only count feeds that have actually been played
                result.feedTime.add(new StatisticsItem(feed, feedTotalTime, feedPlayedTime, episodes,
                        episodesStarted, totalDownloadSize, episodesDownloadCount));
            }

        }

        adapter.close();
        return result;
    }

    /**
     * Returns data necessary for displaying the navigation drawer. This includes
     * the list of subscriptions, the number of items in the queue and the number of unread
     * items.
     *
     * Same as {@link #getNavDrawerData(boolean, FeedKind)} with {@link FeedKind#ALL}: podcasts and
     * audiobooks together.
     *
     * @param includeNoTags true returns all feeds, false returns only the ones that have a tag
     */
    @NonNull
    public static NavDrawerData getNavDrawerData(boolean includeNoTags) {
        return getNavDrawerData(includeNoTags, FeedKind.ALL);
    }

    /**
     * Returns data necessary for displaying the navigation drawer or a subscriptions grid, limited
     * to one kind of feed: the Subscriptions page and the drawer show {@link FeedKind#PODCASTS},
     * the audiobook shelf shows {@link FeedKind#AUDIOBOOKS}. The queue, new and downloaded
     * counters are global and do not depend on {@code kind}.
     *
     * @param includeNoTags true returns all feeds, false returns only the ones that have a tag
     * @param kind          which feeds to include
     */
    @NonNull
    public static NavDrawerData getNavDrawerData(boolean includeNoTags, @NonNull FeedKind kind) {
        Db adapter = Db.getInstance();
        adapter.open();

        final LongIntMap feedCounters = adapter.getFeedCounters(Prefs.getFeedCounterSetting());
        SubscriptionsFilter subscriptionsFilter = Prefs.getSubscriptionsFilter();
        List<Feed> ofKind = new ArrayList<>();
        for (Feed feed : getFeedList(adapter)) {
            if (kind.matches(feed)) {
                ofKind.add(feed);
            }
        }
        List<Feed> feeds = subscriptionsFilter.filter(ofKind, feedCounters);

        Comparator<Feed> comparator;
        int feedOrder = Prefs.getFeedOrder();
        String orderMethod = Prefs.getFeedOrderMethod();
        if (feedOrder == Prefs.FEED_ORDER_COUNTER) {
            // by count
            comparator = (lhs, rhs) -> {
                long counterLhs = feedCounters.get(lhs.getId());
                long counterRhs = feedCounters.get(rhs.getId());
                if (Prefs.ORDER_DESC.equals(orderMethod)) {
                    if (counterLhs > counterRhs /*&& UserPreferences.ORDER_DESC.equals(orderMethod)*/) {
                        // reverse natural order: podcast with most unplayed episodes first
                        return -1;
                    } else if (counterLhs == counterRhs) {
                        return lhs.getTitle().compareToIgnoreCase(rhs.getTitle());
                    } else {
                        return 1;
                    }
                } else {
                    if (counterLhs > counterRhs /*&& UserPreferences.ORDER_DESC.equals(orderMethod)*/) {
                        // reverse natural order: podcast with most unplayed episodes first
                        return 1;
                    } else if (counterLhs == counterRhs) {
                        return lhs.getTitle().compareToIgnoreCase(rhs.getTitle());
                    } else {
                        return -1;
                    }
                }

            };
        } else if (feedOrder == Prefs.FEED_ORDER_ALPHABETICAL) {
            // by title
            comparator = (lhs, rhs) -> {
                String t1 = lhs.getTitle();
                String t2 = rhs.getTitle();
                if (t1 == null) {
                    return 1;
                } else if (t2 == null) {
                    return -1;
                } else {
                    if (Prefs.ORDER_ASC.equals(orderMethod)) {
                        return t1.compareToIgnoreCase(t2);
                    } else {
                        return t2.compareToIgnoreCase(t1);
                    }

                }
            };
        } else {
            // by publication date
            final Map<Long, Long> recentPubDates = adapter.getMostRecentItemDates();
            comparator = (lhs, rhs) -> {
                long dateLhs = recentPubDates.containsKey(lhs.getId()) ? recentPubDates.get(lhs.getId()) : 0;
                long dateRhs = recentPubDates.containsKey(rhs.getId()) ? recentPubDates.get(rhs.getId()) : 0;
                if (Prefs.ORDER_ASC.equals(orderMethod)) {
                    return Long.compare(dateLhs, dateRhs);
                } else {
                    return Long.compare(dateRhs, dateLhs);
                }

            };
        }

        Collections.sort(feeds, comparator);
        int queueSize = adapter.getQueueSize();
        int numNewItems = adapter.getNumberOfNewItems();
        int numDownloadedItems = adapter.getNumberOfDownloadedEpisodes();

        List<NavDrawerData.DrawerItem> items = new ArrayList<>();
        Map<String, NavDrawerData.TagDrawerItem> folders = new HashMap<>();
        for (Feed feed : feeds) {
            for (String tag : feed.getPreferences().getTags()) {
                NavDrawerData.FeedDrawerItem drawerItem = new NavDrawerData.FeedDrawerItem(feed, feed.getId(),
                        feedCounters.get(feed.getId()));
                if (FeedPreferences.TAG_ROOT.equals(tag)) {
                    if (feed.getPreferences().getTags().size() == 1 /* only shown when there is no custom tag */ || includeNoTags) {
                        items.add(drawerItem);
                    }
                    continue;
                }
                NavDrawerData.TagDrawerItem folder;
                if (folders.containsKey(tag)) {
                    folder = folders.get(tag);
                } else {
                    folder = new NavDrawerData.TagDrawerItem(tag);
                    folders.put(tag, folder);
                }
                drawerItem.id |= folder.id;
                folder.children.add(drawerItem);
            }
        }
        List<NavDrawerData.TagDrawerItem> foldersSorted = new ArrayList<>(folders.values());
        Collections.sort(foldersSorted, (o1, o2) -> o1.getTitle().compareToIgnoreCase(o2.getTitle()));
        items.addAll(foldersSorted);

        NavDrawerData result = new NavDrawerData(items, queueSize, numNewItems, numDownloadedItems,
                feedCounters, Prefs.getEpisodeCleanupAlgorithm().getReclaimableItems());
        adapter.close();
        return result;
    }

    /**
     * Subscribed audiobook feeds, sorted by title, with their preferences loaded (their items are
     * not loaded).
     */
    @NonNull
    public static List<Feed> getAudiobookFeeds() {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            List<Feed> result = new ArrayList<>();
            for (Feed feed : getFeedList(adapter)) {
                if (feed.isAudiobook()) {
                    result.add(feed);
                }
            }
            return result;
        } finally {
            adapter.close();
        }
    }

    /**
     * Progress of every subscribed audiobook, keyed by feed id. Reads all tracks of all audiobooks
     * in one query and computes the totals in memory ({@link AudiobookUtils#computeProgress}).
     * A book without tracks has no entry. The resume item of each entry has its media and feed set.
     * Must not run on the main thread.
     */
    @NonNull
    public static Map<Long, AudiobookProgress> getAudiobookProgress() {
        Db adapter = Db.getInstance();
        adapter.open();
        try {
            List<FeedItem> items;
            try (Cursor cursor = adapter.getAudiobookItemsCursor()) {
                items = extractItemlistFromCursor(adapter, cursor);
            }
            Map<Long, Feed> feeds = new HashMap<>();
            for (Feed feed : getFeedList(adapter)) {
                feeds.put(feed.getId(), feed);
            }
            Map<Long, List<FeedItem>> byFeed = new HashMap<>();
            for (FeedItem item : items) {
                item.setFeed(feeds.get(item.getFeedId()));
                List<FeedItem> list = byFeed.get(item.getFeedId());
                if (list == null) {
                    list = new ArrayList<>();
                    byFeed.put(item.getFeedId(), list);
                }
                list.add(item);
            }
            Map<Long, AudiobookProgress> result = new HashMap<>();
            for (Map.Entry<Long, List<FeedItem>> entry : byFeed.entrySet()) {
                result.put(entry.getKey(), AudiobookUtils.computeProgress(entry.getKey(), entry.getValue()));
            }
            return result;
        } finally {
            adapter.close();
        }
    }

    /**
     * Looks up the feed id for a download id.
     * @param downloadId
     * @return
     */
    public static int getFeedIdFromDownloadLog(int downloadId) {

        Db adapter = Db.getInstance();
        adapter.open();
        int feedId = -1;
        try (Cursor cursor = adapter.getFeedIdFromDownloadLogCursor(downloadId)) {
            while (cursor.moveToNext()) {
                int indexId = cursor.getColumnIndex(Db.KEY_FEEDFILE);
                feedId = cursor.getInt(indexId);
            }
            return feedId;
        } finally {
            adapter.close();
        }
    }
}
