package dev.russell.yagi.core.storage;

import android.app.backup.BackupManager;
import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.util.Consumer;


import org.greenrobot.eventbus.EventBus;

import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import dev.russell.yagi.common.util.Timber;
import dev.russell.yagi.core.R;
import dev.russell.yagi.core.adskip.GeneratedTranscripts;
import dev.russell.yagi.core.event.DownloadLogEvent;
import dev.russell.yagi.core.feed.FeedEvent;
import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.pref.Prefs;
import dev.russell.yagi.core.service.download.DownloadService;
import dev.russell.yagi.core.service.playback.PlaybackService;
import dev.russell.yagi.core.sync.queue.SynchronizationQueueSink;
import dev.russell.yagi.core.util.FeedItemPermutors;
import dev.russell.yagi.core.util.IntentUtils;
import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.core.util.Permutor;
import dev.russell.yagi.core.util.playback.PlayableUtils;
import dev.russell.yagi.event.BookmarksChangedEvent;
import dev.russell.yagi.event.FavoritesEvent;
import dev.russell.yagi.event.FeedItemEvent;
import dev.russell.yagi.event.FeedListUpdateEvent;
import dev.russell.yagi.event.PlaylistsChangedEvent;
import dev.russell.yagi.event.QueueEvent;
import dev.russell.yagi.event.RatingsChangedEvent;
import dev.russell.yagi.event.UnreadItemsUpdateEvent;
import dev.russell.yagi.event.adskip.AdSegmentsChangedEvent;
import dev.russell.yagi.event.playback.PlaybackHistoryEvent;
import dev.russell.yagi.model.download.DownloadStatus;
import dev.russell.yagi.model.feed.AdSegment;
import dev.russell.yagi.model.feed.Bookmark;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.FeedPreferences;
import dev.russell.yagi.model.feed.Playlist;
import dev.russell.yagi.model.feed.SortOrder;
import dev.russell.yagi.model.playback.Playable;
import dev.russell.yagi.storage.db.Db;
import dev.russell.yagi.sync.model.EpisodeAction;

/**
 * Provides methods for writing data to database.
 * In general, DBWriter-methods will be executed on an internal ExecutorService.
 * Some methods return a Future-object which the caller can use for waiting for the method's completion. The returned Future's
 * will NOT contain any results.
 */
public class DBWriter {

    private static final String TAG = "DBWriter";

    private static final ExecutorService dbExec;

    static {
        dbExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r);
            t.setName("DatabaseExecutor");
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
    }

    private DBWriter() {
    }

    /**
     * Wait until all threads are finished to avoid the "Illegal connection pointer" error of
     * Robolectric. Call this method only for unit tests.
     */
    public static void tearDownTests() {
        try {
            dbExec.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            // Test-only helper: the wait is best effort, so an interruption just ends it early.
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Deletes a downloaded FeedMedia file from the storage device.
     *
     * @param context A context that is used for opening a database connection.
     * @param mediaId ID of the FeedMedia object whose downloaded file should be deleted.
     */
    public static Future<?> deleteFeedMediaOfItem(@NonNull final Context context,
                                                  final long mediaId) {
        return dbExec.submit(() -> {
            final FeedMedia media = DBReader.getFeedMedia(mediaId);
            if (media != null) {
                boolean result = deleteFeedMediaSynchronous(context, media);

                if (result && Prefs.shouldDeleteRemoveFromQueue()) {
                    DBWriter.removeQueueItemSynchronous(context, ACTIVE, false, media.getItem().getId());
                }
            }
        });
    }

    /**
     * Deletes the downloaded files of every played episode that {@link PlayedDownloadSelector}
     * allows: favourites, local folder files and the episode loaded in the player are kept. Runs as
     * one task on the database executor, so the candidates are read from the current state.
     *
     * @return the number of episodes whose file was deleted
     */
    @NonNull
    public static Future<Integer> deletePlayedDownloads(@NonNull final Context context) {
        return dbExec.submit(() -> {
            List<FeedItem> candidates = PlayedDownloadSelector.select(DBReader.getDownloadedItems(),
                    PlaybackPreferences.getCurrentlyPlayingFeedMediaId());
            List<Long> dequeue = new ArrayList<>();
            int deleted = 0;
            for (FeedItem item : candidates) {
                FeedMedia media = item.getMedia();
                if (media != null && deleteFeedMediaSynchronous(context, media)) {
                    deleted++;
                    dequeue.add(item.getId());
                }
            }
            if (!dequeue.isEmpty() && Prefs.shouldDeleteRemoveFromQueue()) {
                long[] ids = new long[dequeue.size()];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = dequeue.get(i);
                }
                removeQueueItemSynchronous(context, ACTIVE, false, ids);
            }
            return deleted;
        });
    }

    /**
     * Deletes the downloads of one row of the storage overview: a podcast, or with
     * {@link StorageUsage#UNSUBSCRIBED_BUCKET} every podcast the user is not subscribed to. The
     * candidates are picked by {@link StorageUsage#selectForDeletion} from the current state, so
     * they match the counts the overview showed: missing files and local folder files are not
     * touched, the episode loaded in the player is kept, and "played only" keeps favourites when
     * the "favourites keep episodes" preference is on. Deleting everything includes favourites.
     *
     * @return the number of episodes whose file was deleted
     */
    @NonNull
    public static Future<Integer> deleteStorageBucket(@NonNull final Context context,
                                                      final long bucketId,
                                                      final boolean playedOnly) {
        return dbExec.submit(() -> {
            List<StorageUsage.Entry> entries = StorageUsage.measure(DBReader.getDownloadedMediaWithFeed());
            List<Long> mediaIds = StorageUsage.selectForDeletion(entries, bucketId, playedOnly,
                    Prefs.shouldFavoriteKeepEpisode(),
                    PlaybackPreferences.getCurrentlyPlayingFeedMediaId());
            List<Long> dequeue = new ArrayList<>();
            int deleted = 0;
            for (long mediaId : mediaIds) {
                FeedMedia media = DBReader.getFeedMedia(mediaId);
                if (media != null && deleteFeedMediaSynchronous(context, media)) {
                    deleted++;
                    FeedItem item = media.getItem();
                    if (item != null) {
                        dequeue.add(item.getId());
                    }
                }
            }
            if (!dequeue.isEmpty() && Prefs.shouldDeleteRemoveFromQueue()) {
                long[] ids = new long[dequeue.size()];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = dequeue.get(i);
                }
                removeQueueItemSynchronous(context, ACTIVE, false, ids);
            }
            return deleted;
        });
    }

    private static boolean deleteFeedMediaSynchronous(
            @NonNull Context context, @NonNull FeedMedia media) {
        Log.d(TAG, String.format(Locale.US, "requested to delete FeedMedia %d, %s, %s",
                media.getId(), media.getEpisodeTitle(), media.isDownloaded()));
        // Delete whenever a local file path is recorded, not only when the downloaded flag is
        // set: partially downloaded files must be removed too. Files of local folder feeds are
        // referenced by content:// URIs and belong to the user, so they are never touched.
        final boolean wasDownloaded = media.isDownloaded();
        if (media.isContentUri()) {
            // never delete the user's own file, but keep the row consistent with the request
            media.setDownloaded(false);
            media.setFile_url(null);
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedMediaDownloadState(media);
            adapter.close();
        } else if (media.getFile_url() != null) {
            File mediaFile = new File(media.getFile_url());
            if (mediaFile.exists() && !mediaFile.delete()) {
                // This is a silent delete anyway, so reporting the failure to the user is pointless
//                MessageEvent evt = new MessageEvent(context.getString(R.string.delete_failed));
//                EventBus.getDefault().post(evt);
                Log.e(TAG, "delete feed media file failed: " + media.getFile_url());
                // let list rows re-read the (unchanged) state instead of assuming success
                EventBus.getDefault().post(FeedItemEvent.updated(media.getItem()));
                return false;
            }
            media.setDownloaded(false);
            media.setFile_url(null);
            media.setHasEmbeddedPicture(false);
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setMedia(media);
            adapter.close();

            if (media.getId() == PlaybackPreferences.getCurrentlyPlayingFeedMediaId()) {
                PlaybackPreferences.writeNoMediaPlaying();
                IntentUtils.sendLocalBroadcast(context, PlaybackService.ACTION_SHUTDOWN_PLAYBACK_SERVICE);

                NotificationManagerCompat nm = NotificationManagerCompat.from(context);
                nm.cancel(R.id.notification_playing);
            }

            if (wasDownloaded) {
                // Gpodder: queue delete action for synchronization
                FeedItem item = media.getItem();
                EpisodeAction action = new EpisodeAction.Builder(item, EpisodeAction.DELETE)
                        .currentTimestamp()
                        .build();
                SynchronizationQueueSink.enqueueEpisodeActionIfSynchronizationIsActive(context, action);
            }
        }
        EventBus.getDefault().post(FeedItemEvent.updated(media.getItem()));
        return true;
    }

    /**
     * Deletes a Feed and all downloaded files of its components like images and downloaded episodes.
     *
     * @param context A context that is used for opening a database connection.
     * @param feedId  ID of the Feed that should be deleted.
     */
    public static Future<?> deleteFeed(final Context context, final long feedId) {
        return dbExec.submit(() -> {
            final Feed feed = DBReader.getFeed(feedId);
            if (feed == null) {
                return;
            }

            // delete stored media files and mark them as read
            if (feed.getItems() == null) {
                DBReader.getFeedItemList(feed);
            }
            deleteFeedItemsSynchronous(context, feed.getItems());

            // delete feed
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.removeFeed(feed);
            adapter.close();

            if (!feed.isLocalFeed()) {
                SynchronizationQueueSink.enqueueFeedRemovedIfSynchronizationIsActive(context, feed.getDownload_url());
            }
            EventBus.getDefault().post(new FeedListUpdateEvent(feed));
        });
    }

    /**
     * Remove the listed items and their FeedMedia entries.
     * Deleting media also removes the download log entries.
     */
    @NonNull
    public static Future<?> deleteFeedItems(@NonNull Context context, @NonNull List<FeedItem> items) {
        return dbExec.submit(() -> deleteFeedItemsSynchronous(context, items));
    }

    /**
     * Remove the listed items and their FeedMedia entries.
     * Deleting media also removes the download log entries.
     */
    private static void deleteFeedItemsSynchronous(@NonNull Context context, @NonNull List<FeedItem> items) {
        List<FeedItem> queue = DBReader.getQueue();
        List<FeedItem> removedFromQueue = new ArrayList<>();
        List<Long> removedMediaIds = new ArrayList<>();
        for (FeedItem item : items) {
            if (queue.remove(item)) {
                removedFromQueue.add(item);
            }
            if (item.getMedia() != null) {
                removedMediaIds.add(item.getMedia().getId());
                if (item.getMedia().getId() == PlaybackPreferences.getCurrentlyPlayingFeedMediaId()) {
                    // Applies to both downloaded and streamed media
                    PlaybackPreferences.writeNoMediaPlaying();
                    IntentUtils.sendLocalBroadcast(context, PlaybackService.ACTION_SHUTDOWN_PLAYBACK_SERVICE);
                }
                if (item.getMedia().getFile_url() != null && !item.getMedia().isContentUri()) {
                    deleteFeedMediaSynchronous(context, item.getMedia());
                }
                DownloadService.cancel(context, item.getMedia().getDownload_url());
            }
        }

        Db adapter = Db.getInstance();
        adapter.open();
        if (!removedFromQueue.isEmpty()) {
            adapter.setQueue(queue);
        }
        adapter.removeFeedItems(items);
        adapter.close();
        Prefs.forgetAdAnalysis(removedMediaIds);
        List<Long> removedItemIds = new ArrayList<>(items.size());
        for (FeedItem item : items) {
            removedItemIds.add(item.getId());
        }
        GeneratedTranscripts.delete(context, removedItemIds);

        for (FeedItem item : removedFromQueue) {
            EventBus.getDefault().post(QueueEvent.irreversibleRemoved(item));
        }

        // we assume we also removed download log entries for the feed or its media files.
        // especially important if download or refresh failed, as the user should not be able
        // to retry these
        EventBus.getDefault().post(DownloadLogEvent.listUpdated());

        BackupManager backupManager = new BackupManager(context);
        backupManager.dataChanged();
    }

    /**
     * Deletes the entire playback history.
     */
    public static Future<?> clearPlaybackHistory() {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.clearPlaybackHistory();
            adapter.close();
            EventBus.getDefault().post(PlaybackHistoryEvent.listUpdated());
        });
    }

    /**
     * Deletes the playback history of one feed: its episodes disappear from the playback
     * history screen and from the playback statistics. Positions and played flags are kept.
     */
    @NonNull
    public static Future<?> clearPlaybackHistory(long feedId) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.clearPlaybackHistoryForFeed(feedId);
            adapter.close();
            EventBus.getDefault().post(PlaybackHistoryEvent.listUpdated());
        });
    }

    /**
     * Deletes the entire download log.
     */
    public static Future<?> clearDownloadLog() {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.clearDownloadLog();
            adapter.close();
            EventBus.getDefault().post(DownloadLogEvent.listUpdated());
        });
    }


    /**
     * Adds a FeedMedia object to the playback history. A FeedMedia object is in the playback history if
     * its playback completion date is set to a non-null value. This method will set the playback completion date to the
     * current date regardless of the current value.
     *
     * @param media FeedMedia that should be added to the playback history.
     */
    public static Future<?> addItemToPlaybackHistory(final FeedMedia media) {
        return dbExec.submit(() -> {
            Log.d(TAG, "Adding new item to playback history");
            media.setPlaybackCompletionDate(new Date());

            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedMediaPlaybackCompletionDate(media);
            adapter.close();
            EventBus.getDefault().post(PlaybackHistoryEvent.listUpdated());

        });
    }

    /**
     * Adds a Download status object to the download log.
     *
     * @param status The DownloadStatus object.
     */
    public static Future<?> addDownloadStatus(final DownloadStatus status) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setDownloadStatus(status);
            adapter.close();
            EventBus.getDefault().post(DownloadLogEvent.listUpdated());
        });

    }

    /**
     * Never logs this feed warning again and removes it from the log. Only a warning that carries a
     * key (see {@link FeedWarningKeys}) can be dismissed; real failures are ignored here.
     */
    @NonNull
    public static Future<?> dismissFeedWarning(@NonNull final DownloadStatus status) {
        return dbExec.submit(() -> {
            String key = status.getWarningKey();
            if (key == null || status.getFeedfileType() != Feed.FEEDFILETYPE_FEED) {
                Log.w(TAG, "Refusing to dismiss a download status without a warning key: " + status);
                return;
            }
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.dismissFeedWarning(status.getFeedfileId(), status.getReason().getCode(), key,
                    status.getTitle());
            adapter.close();
            EventBus.getDefault().post(DownloadLogEvent.listUpdated());
        });
    }

    /**
     * Undoes {@link #dismissFeedWarning}: forgets the dismissal and puts the log row back.
     */
    @NonNull
    public static Future<?> undoDismissFeedWarning(@NonNull final DownloadStatus status) {
        return dbExec.submit(() -> {
            String key = status.getWarningKey();
            if (key == null) {
                return;
            }
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.undismissFeedWarning(status.getFeedfileId(), status.getReason().getCode(), key);
            // the row was deleted by the dismissal; insert it again as a new row
            status.setId(0);
            adapter.setDownloadStatus(status);
            adapter.close();
            EventBus.getDefault().post(DownloadLogEvent.listUpdated());
        });
    }

    /**
     * Lets every warning dismissed for this feed show up again from its next refresh.
     */
    @NonNull
    public static Future<?> resetDismissedWarnings(final long feedId) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.resetDismissedFeedWarnings(feedId);
            adapter.close();
            EventBus.getDefault().post(DownloadLogEvent.listUpdated());
        });
    }

    /**
     * Inserts a FeedItem in the queue at the specified index. The 'read'-attribute of the FeedItem will be set to
     * true. If the FeedItem is already in the queue, the queue will not be modified.
     *
     * @param context             A context that is used for opening a database connection.
     * @param itemId              ID of the FeedItem that should be added to the queue.
     * @param index               Destination index; brought into the range 0..queue.size()
     * @param performAutoDownload True if an auto-download process should be started after the operation
     */
    public static Future<?> addQueueItemAt(final Context context, final long itemId,
                                           final int index, final boolean performAutoDownload) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            final List<FeedItem> queue = DBReader.getQueue(adapter);
            FeedItem item;

            if (queue != null) {
                if (!itemListContains(queue, itemId)) {
                    item = DBReader.getFeedItem(itemId);
                    if (item != null) {
                        // The caller's index may be stale (an "undo" after the queue shrank, or
                        // -1 for "not found"); out of range, the item would silently stay out.
                        final int position = Math.max(0, Math.min(index, queue.size()));
                        queue.add(position, item);
                        adapter.setQueue(queue);
                        item.addTag(FeedItem.TAG_QUEUE);
                        EventBus.getDefault().post(QueueEvent.added(item, position));
                        EventBus.getDefault().post(FeedItemEvent.updated(item));
                        if (item.isNew()) {
                            DBWriter.markItemPlayed(FeedItem.UNPLAYED, item.getId());
                        }
                    }
                }
            }

            adapter.close();
            if (performAutoDownload) {
                DBTasks.autodownloadUndownloadedItems(context);
            }

        });

    }

    public static Future<?> addQueueItem(final Context context, final FeedItem... items) {
        return addQueueItem(context, true, items);
    }

    public static Future<?> addQueueItem(final Context context, boolean markAsUnplayed, final FeedItem... items) {
        LongList itemIds = new LongList(items.length);
        for (FeedItem item : items) {
            itemIds.add(item.getId());
            item.addTag(FeedItem.TAG_QUEUE);
        }
        return addQueueItem(context, false, markAsUnplayed, itemIds.toArray());
    }

    /**
     * Appends FeedItem objects to the end of the queue. The 'read'-attribute of all items will be set to true.
     * If a FeedItem is already in the queue, the FeedItem will not change its position in the queue.
     *
     * @param context             A context that is used for opening a database connection.
     * @param performAutoDownload true if an auto-download process should be started after the operation.
     * @param itemIds             IDs of the FeedItem objects that should be added to the queue.
     */
    public static Future<?> addQueueItem(final Context context, final boolean performAutoDownload,
                                         final long... itemIds) {
        return addQueueItem(context, performAutoDownload, true, itemIds);
    }

    /**
     * Appends FeedItem objects to the end of the queue. The 'read'-attribute of all items will be set to true.
     * If a FeedItem is already in the queue, the FeedItem will not change its position in the queue.
     *
     * @param context             A context that is used for opening a database connection.
     * @param performAutoDownload true if an auto-download process should be started after the operation.
     * @param markAsUnplayed      true if the items should be marked as unplayed when enqueueing
     * @param itemIds             IDs of the FeedItem objects that should be added to the queue.
     */
    public static Future<?> addQueueItem(final Context context, final boolean performAutoDownload,
                                         final boolean markAsUnplayed, final long... itemIds) {
        return dbExec.submit(() -> addQueueItemSynchronous(context, performAutoDownload, markAsUnplayed, itemIds));
    }

    /**
     * Files episodes the user did not put in a playlist themselves: a download that starts, or an
     * episode that is played from outside the playlists. They go to the default playlist, never to
     * another one, whichever is active: a playlist the user made holds only what was put there on
     * purpose. An episode that already is in some playlist stays where it is, and with the default
     * playlist deleted nothing is added.
     *
     * @param markAsUnplayed whether episodes that are new stop being new
     */
    public static Future<?> addAutomatically(final Context context, final boolean markAsUnplayed,
                                             final long... itemIds) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            final boolean defaultIsActive = adapter.getActivePlaylistId() == Db.DEFAULT_PLAYLIST_ID;
            final boolean defaultExists = adapter.playlistExists(Db.DEFAULT_PLAYLIST_ID);
            if (defaultIsActive) {
                // already on dbExec: run the active-playlist path inline, not as another task
                addQueueItemSynchronous(context, false, markAsUnplayed, itemIds);
            } else if (defaultExists) {
                LongList inPlaylists = DBReader.getItemIdsInAnyPlaylist();
                LongList homeless = new LongList();
                for (long itemId : itemIds) {
                    if (!inPlaylists.contains(itemId)) {
                        homeless.add(itemId);
                    }
                }
                appendToInactivePlaylist(adapter, Db.DEFAULT_PLAYLIST_ID, markAsUnplayed,
                        homeless.toArray());
            }
            adapter.close();
        });
    }

    /** Takes back {@link #addAutomatically} for one episode, when its download is cancelled. */
    public static Future<?> undoAutomaticAdd(final Context context, final long itemId) {
        return removeFromPlaylist(context, Db.DEFAULT_PLAYLIST_ID, itemId);
    }

    private static void addQueueItemSynchronous(final Context context, final boolean performAutoDownload,
                                                final boolean markAsUnplayed, final long... itemIds) {
        if (itemIds.length < 1) {
            return;
        }

        final Db adapter = Db.getInstance();
        adapter.open();
        final List<FeedItem> queue = DBReader.getQueue(adapter);

        boolean queueModified = false;
        LongList markAsUnplayedIds = new LongList();
        List<QueueEvent> events = new ArrayList<>();
        List<FeedItem> updatedItems = new ArrayList<>();
        ItemEnqueuePositionCalculator positionCalculator =
                new ItemEnqueuePositionCalculator(Prefs.getEnqueueLocation());
        Playable currentlyPlaying = PlayableUtils.createInstanceFromPreferences(context);
        int insertPosition = positionCalculator.calcPosition(queue, currentlyPlaying);
        for (long itemId : itemIds) {
            if (!itemListContains(queue, itemId)) {
                final FeedItem item = DBReader.getFeedItem(itemId);
                if (item != null) {
                    queue.add(insertPosition, item);
                    events.add(QueueEvent.added(item, insertPosition));

                    item.addTag(FeedItem.TAG_QUEUE);
                    updatedItems.add(item);
                    queueModified = true;
                    if (item.isNew()) {
                        markAsUnplayedIds.add(item.getId());
                    }
                    insertPosition++;
                }
            }
        }
        if (queueModified) {
            applySortOrder(queue, events);
            adapter.setQueue(queue);
            for (QueueEvent event : events) {
                EventBus.getDefault().post(event);
            }
            EventBus.getDefault().post(FeedItemEvent.updated(updatedItems));
            if (markAsUnplayed && markAsUnplayedIds.size() > 0) {
                DBWriter.markItemPlayed(FeedItem.UNPLAYED, markAsUnplayedIds.toArray());
            }
        }
        adapter.close();
        if (performAutoDownload) {
            DBTasks.autodownloadUndownloadedItems(context);
        }
    }

    /**
     * "Play next": puts the items, in the given order, right after the episode that is currently
     * loaded in the player, or at the front of the queue when nothing is loaded or the current
     * episode is not queued. Unlike {@link #addQueueItem}, this ignores the enqueue-location
     * preference, and items that are already queued are moved rather than left where they are.
     * The currently loaded episode itself is skipped. When the queue is kept sorted
     * ({@link #isQueueOrderAutomatic()}) the sort still wins, exactly as it does for
     * {@link #addQueueItem}, so the call then only enqueues.
     *
     * @param performAutoDownload true if an auto-download process should be started afterwards
     */
    public static Future<?> playNext(final Context context, final boolean performAutoDownload,
                                     final long... itemIds) {
        return dbExec.submit(() -> placeInQueueSynchronous(context, ACTIVE, true, performAutoDownload, itemIds));
    }

    /**
     * "Play last": puts the items, in the given order, at the end of the queue, moving any that
     * are already queued. Same rules as {@link #playNext} otherwise.
     */
    public static Future<?> playLast(final Context context, final boolean performAutoDownload,
                                     final long... itemIds) {
        return dbExec.submit(() -> placeInQueueSynchronous(context, ACTIVE, false, performAutoDownload, itemIds));
    }

    /**
     * {@link #playNext} ({@code next}) or {@link #playLast} for any playlist: in one that is not
     * active, "next" is the top unless the episode in the player is in it.
     */
    public static Future<?> placeInPlaylist(final Context context, final long playlistId, final boolean next,
                                            final boolean performAutoDownload, final long... itemIds) {
        return dbExec.submit(() -> placeInQueueSynchronous(context, playlistId, next, performAutoDownload, itemIds));
    }

    /** Stands for "the active playlist" where a playlist id is expected. */
    public static final long ACTIVE = -1;

    private static long resolve(Db adapter, long playlistId) {
        return playlistId == ACTIVE ? adapter.getActivePlaylistId() : playlistId;
    }

    private static void placeInQueueSynchronous(final Context context, final long requestedPlaylistId,
                                                final boolean next,
                                                final boolean performAutoDownload,
                                                final long... itemIds) {
        if (itemIds.length < 1) {
            return;
        }
        final Db adapter = Db.getInstance();
        adapter.open();
        final long playlistId = resolve(adapter, requestedPlaylistId);
        final boolean active = playlistId == adapter.getActivePlaylistId();
        final List<FeedItem> queue = DBReader.getPlaylistItems(adapter, playlistId);
        final long currentMediaId = PlaybackPreferences.getCurrentlyPlayingFeedMediaId();

        List<FeedItem> placed = new ArrayList<>();
        List<FeedItem> added = new ArrayList<>();
        LongList markAsUnplayedIds = new LongList();
        boolean movedExisting = false;
        for (long itemId : itemIds) {
            if (itemListContains(placed, itemId)) {
                continue;
            }
            final int index = indexInItemList(queue, itemId);
            final FeedItem item = index >= 0 ? queue.get(index) : DBReader.getFeedItem(itemId);
            if (item == null || item.getMedia() == null) {
                continue;
            }
            if (currentMediaId != PlaybackPreferences.NO_MEDIA_PLAYING
                    && item.getMedia().getId() == currentMediaId) {
                // the episode in the player can be neither after itself nor behind the rest
                continue;
            }
            if (index >= 0) {
                queue.remove(index);
                movedExisting = true;
            } else {
                if (active) {
                    item.addTag(FeedItem.TAG_QUEUE);
                }
                added.add(item);
                if (item.isNew()) {
                    markAsUnplayedIds.add(item.getId());
                }
            }
            placed.add(item);
        }
        if (placed.isEmpty()) {
            adapter.close();
            return;
        }

        int insertPosition = queue.size();
        if (next) {
            insertPosition = 0;
            for (int i = 0; i < queue.size(); i++) {
                FeedMedia media = queue.get(i).getMedia();
                if (media != null && media.getId() == currentMediaId) {
                    insertPosition = i + 1;
                    break;
                }
            }
        }
        queue.addAll(insertPosition, placed);

        List<QueueEvent> events = new ArrayList<>();
        if (movedExisting) {
            // a mix of moves and inserts is simplest to show as the new queue as a whole
            events.add(QueueEvent.sorted(queue));
        } else {
            for (int i = 0; i < placed.size(); i++) {
                events.add(QueueEvent.added(placed.get(i), insertPosition + i));
            }
        }
        applySortOrder(queue, events);
        adapter.setQueue(playlistId, queue);
        adapter.close();
        if (active) {
            for (QueueEvent event : events) {
                EventBus.getDefault().post(event);
            }
            if (!added.isEmpty()) {
                EventBus.getDefault().post(FeedItemEvent.updated(added));
            }
        } else {
            EventBus.getDefault().post(new PlaylistsChangedEvent());
        }
        if (markAsUnplayedIds.size() > 0) {
            DBWriter.markItemPlayed(FeedItem.UNPLAYED, markAsUnplayedIds.toArray());
        }
        if (performAutoDownload && !added.isEmpty()) {
            DBTasks.autodownloadUndownloadedItems(context);
        }
    }

    /**
     * True when the queue is kept sorted by a fixed order, so every change to it is re-sorted and
     * neither the enqueue location nor "play next" / "play last" decides where an episode lands.
     * A random keep-sorted order is not re-applied on every change, so it does not count.
     */
    public static boolean isQueueOrderAutomatic() {
        if (!Prefs.isPlaylistKeepSorted()) {
            return false;
        }
        SortOrder sortOrder = Prefs.getQueueKeepSortedOrder();
        return sortOrder != SortOrder.RANDOM && sortOrder != SortOrder.RANDOM_FAKE;
    }

    /**
     * Sorts the queue depending on the configured sort order.
     * If the queue is not in keep sorted mode, nothing happens.
     *
     * @param queue  The queue to be sorted.
     * @param events Replaces the events by a single SORT event if the list has to be sorted automatically.
     */
    private static void applySortOrder(List<FeedItem> queue, List<QueueEvent> events) {
        if (!isQueueOrderAutomatic()) {
            // queue is not in keep sorted mode (or shuffled once), there's nothing to do
            return;
        }

        // Sort queue by configured sort order
        SortOrder sortOrder = Prefs.getQueueKeepSortedOrder();
        Permutor<FeedItem> permutor = FeedItemPermutors.getPermutor(sortOrder);
        permutor.reorder(queue);

        // Replace ADDED events by a single SORTED event
        events.clear();
        events.add(QueueEvent.sorted(queue));
    }

    /**
     * Removes all FeedItem objects from the queue.
     */
    public static Future<?> clearQueue() {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.clearQueue();
            adapter.close();

            EventBus.getDefault().post(QueueEvent.cleared());
        });
    }

    /**
     * Removes a FeedItem object from the queue.
     *
     * @param context             A context that is used for opening a database connection.
     * @param performAutoDownload true if an auto-download process should be started after the operation.
     * @param item                FeedItem that should be removed.
     */
    public static Future<?> removeQueueItem(final Context context,
                                            final boolean performAutoDownload, final FeedItem item) {
        return dbExec.submit(() -> removeQueueItemSynchronous(context, ACTIVE, performAutoDownload, item.getId()));
    }

    public static Future<?> removeQueueItem(final Context context, final boolean performAutoDownload,
                                            final long... itemIds) {
        return dbExec.submit(() -> removeQueueItemSynchronous(context, ACTIVE, performAutoDownload, itemIds));
    }

    /** Removes the episodes from one playlist, active or not. */
    public static Future<?> removeFromPlaylist(final Context context, final long playlistId,
                                               final long... itemIds) {
        return dbExec.submit(() -> removeQueueItemSynchronous(context, playlistId, false, itemIds));
    }

    private static void removeQueueItemSynchronous(final Context context, final long requestedPlaylistId,
                                                   final boolean performAutoDownload,
                                                   final long... itemIds) {
        if (itemIds.length < 1) {
            return;
        }
        final Db adapter = Db.getInstance();
        adapter.open();
        final long playlistId = resolve(adapter, requestedPlaylistId);
        final boolean active = playlistId == adapter.getActivePlaylistId();
        final List<FeedItem> queue = DBReader.getPlaylistItems(adapter, playlistId);

        if (queue != null) {
            boolean queueModified = false;
            List<QueueEvent> events = new ArrayList<>();
            List<FeedItem> updatedItems = new ArrayList<>();
            for (long itemId : itemIds) {
                int position = indexInItemList(queue, itemId);
                if (position >= 0) {
                    // the queue's own copy, fully loaded; reading the item again cost several
                    // whole-table queries for each removed episode
                    final FeedItem item = queue.remove(position);
                    if (active) {
                        item.removeTag(FeedItem.TAG_QUEUE);
                    }
                    events.add(QueueEvent.removed(item));
                    updatedItems.add(item);
                    queueModified = true;
                } else {
                    Log.v(TAG, "removeQueueItem - item  not in queue:" + itemId);
                }
            }
            if (queueModified) {
                adapter.setQueue(playlistId, queue);
                if (active) {
                    for (QueueEvent event : events) {
                        EventBus.getDefault().post(event);
                    }
                    EventBus.getDefault().post(FeedItemEvent.updated(updatedItems));
                } else {
                    EventBus.getDefault().post(new PlaylistsChangedEvent());
                }
            } else {
                Log.w(TAG, "Queue was not modified by call to removeQueueItem");
            }
        } else {
            Log.e(TAG, "removeQueueItem: Could not load queue");
        }
        adapter.close();
        if (performAutoDownload) {
            DBTasks.autodownloadUndownloadedItems(context);
        }
    }

    /**
     * "Add to playlist": appends the episodes that are not in it yet to the end of the playlist.
     * For the active playlist this is {@link #addQueueItem}, which follows the enqueue location.
     */
    public static Future<?> addToPlaylist(final Context context, final long playlistId, final long... itemIds) {
        return dbExec.submit(() -> {
            if (itemIds.length < 1) {
                return;
            }
            final Db adapter = Db.getInstance();
            adapter.open();
            final long id = resolve(adapter, playlistId);
            if (id == adapter.getActivePlaylistId()) {
                adapter.close();
                // already on dbExec: run the active-playlist path inline, not as another task
                addQueueItemSynchronous(context, true, true, itemIds);
                return;
            }
            final boolean modified = appendToInactivePlaylist(adapter, id, true, itemIds);
            adapter.close();
            if (modified) {
                DBTasks.autodownloadUndownloadedItems(context);
            }
        });
    }

    /**
     * Appends the episodes that are not in it yet to a playlist that is not active, and announces
     * the change.
     *
     * @return true if any was added
     */
    private static boolean appendToInactivePlaylist(final Db adapter, final long playlistId,
                                                    final boolean markAsUnplayed, final long... itemIds) {
        final List<FeedItem> list = DBReader.getPlaylistItems(adapter, playlistId);
        LongList markAsUnplayedIds = new LongList();
        boolean modified = false;
        for (long itemId : itemIds) {
            if (itemListContains(list, itemId)) {
                continue;
            }
            FeedItem item = DBReader.getFeedItem(itemId);
            if (item != null) {
                list.add(item);
                modified = true;
                if (item.isNew()) {
                    markAsUnplayedIds.add(itemId);
                }
            }
        }
        if (!modified) {
            return false;
        }
        applySortOrder(list, new ArrayList<>());
        adapter.setQueue(playlistId, list);
        EventBus.getDefault().post(new PlaylistsChangedEvent());
        if (markAsUnplayed && markAsUnplayedIds.size() > 0) {
            DBWriter.markItemPlayed(FeedItem.UNPLAYED, markAsUnplayedIds.toArray());
        }
        return true;
    }

    /** Makes an empty playlist and returns its id; it does not become active. */
    public static Future<Long> createPlaylist(@Nullable final String name) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            long id = adapter.createPlaylist(name == null ? null : name.trim());
            adapter.close();
            EventBus.getDefault().post(new PlaylistsChangedEvent());
            return id;
        });
    }

    /** Renames a playlist; a blank name gives the default playlist back its default name. */
    public static Future<?> renamePlaylist(final long playlistId, @Nullable final String name) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            String trimmed = name == null || name.trim().isEmpty() ? null : name.trim();
            adapter.renamePlaylist(playlistId, trimmed);
            adapter.close();
            EventBus.getDefault().post(new PlaylistsChangedEvent());
        });
    }

    /**
     * Deletes a playlist and its entries (the episodes stay in the library). The last playlist
     * cannot be deleted. If it was active, the oldest remaining one becomes active.
     */
    public static Future<?> deletePlaylist(final Context context, final long playlistId) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            if (!adapter.playlistExists(playlistId) || DBReader.getPlaylists().size() <= 1) {
                adapter.close();
                return;
            }
            boolean wasActive = playlistId == adapter.getActivePlaylistId();
            List<FeedItem> before = wasActive ? DBReader.getPlaylistItems(adapter, playlistId) : null;
            adapter.deletePlaylist(playlistId);
            adapter.close();
            if (before != null) {
                announceActiveSwitch(before);
            }
            EventBus.getDefault().post(new PlaylistsChangedEvent());
        });
    }

    /**
     * Makes another playlist the active one. The episode that is playing keeps playing; when it
     * was in the playlist being left, that is remembered so that, once it ends, it leaves that
     * playlist and playback continues with the top of the new one
     * ({@link PlaybackPreferences#getPlaylistLeftFor}).
     */
    public static Future<?> setActivePlaylist(final long playlistId) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            final long oldId = adapter.getActivePlaylistId();
            if (oldId == playlistId || !adapter.playlistExists(playlistId)) {
                adapter.close();
                return;
            }
            List<FeedItem> before = DBReader.getPlaylistItems(adapter, oldId);
            long playingMediaId = PlaybackPreferences.getCurrentlyPlayingFeedMediaId();
            if (playingMediaId != PlaybackPreferences.NO_MEDIA_PLAYING) {
                for (FeedItem item : before) {
                    if (item.getMedia() != null && item.getMedia().getId() == playingMediaId) {
                        PlaybackPreferences.writePlaylistLeft(oldId, playingMediaId);
                        break;
                    }
                }
            }
            adapter.setActivePlaylist(playlistId);
            adapter.close();
            announceActiveSwitch(before);
            EventBus.getDefault().post(new PlaylistsChangedEvent());
        });
    }

    /**
     * Tells the queue's listeners that another playlist is active: the new queue as a whole, and
     * the episodes whose queue mark changed.
     */
    private static void announceActiveSwitch(@NonNull List<FeedItem> previousQueue) {
        List<FeedItem> queue = DBReader.getQueue();
        List<FeedItem> changed = new ArrayList<>(queue);
        for (FeedItem item : previousQueue) {
            if (!itemListContains(queue, item.getId())) {
                item.removeTag(FeedItem.TAG_QUEUE);
                changed.add(item);
            }
        }
        EventBus.getDefault().post(QueueEvent.setQueue(queue));
        if (!changed.isEmpty()) {
            EventBus.getDefault().post(FeedItemEvent.updated(changed));
        }
    }

    /**
     * Removes an episode that finished playing from the playlist it was played from: the active
     * playlist if it is in it, otherwise the playlist that was active when it started, if the user
     * switched playlists while it played, otherwise the default playlist, where an episode played
     * from outside the playlists is filed ({@link #addAutomatically}).
     */
    public static Future<?> removeFinishedFromPlaylist(final Context context, final boolean performAutoDownload,
                                                       final FeedItem item) {
        return dbExec.submit(() -> {
            long playlistId = ACTIVE;
            if (!DBReader.getQueueIDList().contains(item.getId()) && item.getMedia() != null) {
                long left = PlaybackPreferences.getPlaylistLeftFor(item.getMedia().getId());
                playlistId = left > 0 ? left : Db.DEFAULT_PLAYLIST_ID;
            }
            removeQueueItemSynchronous(context, playlistId, performAutoDownload, item.getId());
        });
    }

    public static Future<?> toggleFavoriteItem(final FeedItem item) {
        if (item.isTagged(FeedItem.TAG_FAVORITE)) {
            return removeFavoriteItem(item);
        } else {
            return addFavoriteItem(item);
        }
    }

    public static Future<?> addFavoriteItem(final FeedItem item) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance().open();
            adapter.addFavoriteItem(item);
            adapter.close();
            item.addTag(FeedItem.TAG_FAVORITE);
            EventBus.getDefault().post(new FavoritesEvent());
            EventBus.getDefault().post(FeedItemEvent.updated(item));
        });
    }

    /**
     * Hides episodes from the episode lists, search, the new-episode counts and automatic
     * downloads, or shows them again. Nothing else about them changes. Posts the updated items
     * (so open lists drop or keep their rows) and an {@link UnreadItemsUpdateEvent} (counters,
     * list reloads and the Claude sync).
     */
    public static Future<?> setItemsHidden(final boolean hidden, final long... itemIds) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance().open();
            adapter.setFeedItemsHidden(hidden, itemIds);
            adapter.close();
            List<FeedItem> updated = new ArrayList<>(itemIds.length);
            for (long id : itemIds) {
                FeedItem item = DBReader.getFeedItem(id);
                if (item != null) {
                    updated.add(item);
                }
            }
            if (!updated.isEmpty()) {
                EventBus.getDefault().post(FeedItemEvent.updated(updated));
            }
            EventBus.getDefault().post(new UnreadItemsUpdateEvent());
        });
    }

    /**
     * Rates episodes: {@link FeedItem#RATING_UP}, {@link FeedItem#RATING_DOWN} or
     * {@link FeedItem#RATING_NONE}. Posts the updated items and a {@link RatingsChangedEvent}.
     */
    public static Future<?> setItemsRating(final int rating, final long... itemIds) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance().open();
            adapter.setFeedItemsRating(rating, itemIds);
            adapter.close();
            List<FeedItem> updated = new ArrayList<>(itemIds.length);
            for (long id : itemIds) {
                FeedItem item = DBReader.getFeedItem(id);
                if (item != null) {
                    updated.add(item);
                }
            }
            if (!updated.isEmpty()) {
                EventBus.getDefault().post(FeedItemEvent.updated(updated));
            }
            EventBus.getDefault().post(new RatingsChangedEvent());
        });
    }

    /** Records a fragment of playback that just ended (see {@code Db.recordListen}). */
    public static Future<?> recordListen(final long feedItemId, final long startedAt, final long endedAt,
                                         final long fromMs, final long toMs, final long playedMs,
                                         final boolean completed) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance().open();
            adapter.recordListen(feedItemId, startedAt, endedAt, fromMs, toMs, playedMs, completed);
            adapter.close();
        });
    }

    public static Future<?> removeFavoriteItem(final FeedItem item) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance().open();
            adapter.removeFavoriteItem(item);
            adapter.close();
            item.removeTag(FeedItem.TAG_FAVORITE);
            EventBus.getDefault().post(new FavoritesEvent());
            EventBus.getDefault().post(FeedItemEvent.updated(item));
        });
    }

    /**
     * Moves the specified item to the top of the queue.
     *
     * @param itemId          The item to move to the top of the queue
     * @param broadcastUpdate true if this operation should trigger a QueueUpdateBroadcast. This option should be set to
     */
    public static Future<?> moveQueueItemToTop(final long itemId, final boolean broadcastUpdate) {
        return dbExec.submit(() -> {
            LongList queueIdList = DBReader.getQueueIDList();
            int index = queueIdList.indexOf(itemId);
            if (index >= 0) {
                moveQueueItemHelper(ACTIVE, index, 0, broadcastUpdate);
            } else {
                Log.e(TAG, "moveQueueItemToTop: item not found");
            }
        });
    }

    /**
     * Moves the specified item to the bottom of the queue.
     *
     * @param itemId          The item to move to the bottom of the queue
     * @param broadcastUpdate true if this operation should trigger a QueueUpdateBroadcast. This option should be set to
     */
    public static Future<?> moveQueueItemToBottom(final long itemId,
                                                  final boolean broadcastUpdate) {
        return dbExec.submit(() -> {
            LongList queueIdList = DBReader.getQueueIDList();
            int index = queueIdList.indexOf(itemId);
            if (index >= 0) {
                moveQueueItemHelper(ACTIVE, index, queueIdList.size() - 1,
                        broadcastUpdate);
            } else {
                Log.e(TAG, "moveQueueItemToBottom: item not found");
            }
        });
    }

    /**
     * Changes the position of a FeedItem in the queue.
     *
     * @param from            Source index. Must be in range 0..queue.size()-1.
     * @param to              Destination index. Must be in range 0..queue.size()-1.
     * @param broadcastUpdate true if this operation should trigger a QueueUpdateBroadcast. This option should be set to
     *                        false if the caller wants to avoid unexpected updates of the GUI.
     * @throws IndexOutOfBoundsException if (to < 0 || to >= queue.size()) || (from < 0 || from >= queue.size())
     */
    public static Future<?> moveQueueItem(final int from,
                                          final int to, final boolean broadcastUpdate) {
        return dbExec.submit(() -> moveQueueItemHelper(ACTIVE, from, to, broadcastUpdate));
    }

    /** Moves an episode of one playlist, active or not, from index {@code from} to {@code to}. */
    public static Future<?> movePlaylistItem(final long playlistId, final int from, final int to) {
        return dbExec.submit(() -> moveQueueItemHelper(playlistId, from, to, true));
    }

    /**
     * Changes the position of a FeedItem in the queue.
     * <p/>
     * This function must be run using the ExecutorService (dbExec).
     *
     * @param from            Source index. Must be in range 0..queue.size()-1.
     * @param to              Destination index. Must be in range 0..queue.size()-1.
     * @param broadcastUpdate true if this operation should trigger a QueueUpdateBroadcast. This option should be set to
     *                        false if the caller wants to avoid unexpected updates of the GUI.
     * @throws IndexOutOfBoundsException if (to < 0 || to >= queue.size()) || (from < 0 || from >= queue.size())
     */
    private static void moveQueueItemHelper(final long requestedPlaylistId, final int from,
                                            final int to, final boolean broadcastUpdate) {
        final Db adapter = Db.getInstance();
        adapter.open();
        final long playlistId = resolve(adapter, requestedPlaylistId);
        final boolean active = playlistId == adapter.getActivePlaylistId();
        final List<FeedItem> queue = DBReader.getPlaylistItems(adapter, playlistId);

        if (queue != null) {
            if (from >= 0 && from < queue.size() && to >= 0 && to < queue.size()) {
                final FeedItem item = queue.remove(from);
                queue.add(to, item);

                adapter.setQueue(playlistId, queue);
                if (broadcastUpdate) {
                    EventBus.getDefault().post(active ? QueueEvent.moved(item, to) : new PlaylistsChangedEvent());
                }
            }
        } else {
            Log.e(TAG, "moveQueueItemHelper: Could not load queue");
        }
        adapter.close();
    }

    /*
     * Sets the 'read'-attribute of all specified FeedItems
     *
     * @param played  New value of the 'read'-attribute, one of FeedItem.PLAYED, FeedItem.NEW,
     *                FeedItem.UNPLAYED
     * @param itemIds IDs of the FeedItems.
     */
    public static Future<?> markItemPlayed(final int played, final long... itemIds) {
        return markItemPlayed(played, true, itemIds);
    }

    /*
     * Sets the 'read'-attribute of all specified FeedItems
     *
     * @param played  New value of the 'read'-attribute, one of FeedItem.PLAYED, FeedItem.NEW,
     *                FeedItem.UNPLAYED
     * @param broadcastUpdate true if this operation should trigger a UnreadItemsUpdate broadcast.
     *        This option is usually set to true
     * @param itemIds IDs of the FeedItems.
     */
    public static Future<?> markItemPlayed(final int played, final boolean broadcastUpdate,
                                           final long... itemIds) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItemRead(played, itemIds);
            adapter.close();
            if (broadcastUpdate) {
                EventBus.getDefault().post(new UnreadItemsUpdateEvent());
            }
        });
    }


    /**
     * Sets the 'read'-attribute of a FeedItem to the specified value.
     *
     * @param item               The FeedItem object
     * @param played             New value of the 'read'-attribute one of FeedItem.PLAYED,
     *                           FeedItem.NEW, FeedItem.UNPLAYED
     * @param resetMediaPosition true if this method should also reset the position of the FeedItem's FeedMedia object.
     */
    @NonNull
    public static Future<?> markItemPlayed(FeedItem item, int played, boolean resetMediaPosition) {
        long mediaId = (item.hasMedia()) ? item.getMedia().getId() : 0;
        return markItemPlayed(item.getId(), played, mediaId, resetMediaPosition);
    }

    @NonNull
    private static Future<?> markItemPlayed(final long itemId,
                                            final int played,
                                            final long mediaId,
                                            final boolean resetMediaPosition) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItemRead(played, itemId, mediaId,
                    resetMediaPosition);
            adapter.close();

            EventBus.getDefault().post(new UnreadItemsUpdateEvent());
        });
    }

    /**
     * Sets the 'read'-attribute of all NEW FeedItems of a specific Feed to UNPLAYED.
     *
     * @param feedId ID of the Feed.
     */
    public static Future<?> removeFeedNewFlag(final long feedId) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItems(FeedItem.NEW, FeedItem.UNPLAYED, feedId);
            adapter.close();

            EventBus.getDefault().post(new UnreadItemsUpdateEvent());
        });
    }

    /**
     * Sets the 'read'-attribute of all FeedItems of a specific Feed to PLAYED.
     *
     * @param feedId ID of the Feed.
     */
    public static Future<?> markFeedRead(final long feedId) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItems(FeedItem.PLAYED, feedId);
            adapter.close();

            EventBus.getDefault().post(new UnreadItemsUpdateEvent());
        });
    }

    /**
     * Sets the 'read'-attribute of all FeedItems to PLAYED.
     */
    public static Future<?> markAllItemsRead() {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItems(FeedItem.PLAYED);
            adapter.close();

            EventBus.getDefault().post(new UnreadItemsUpdateEvent());
        });
    }

    /**
     * Sets the 'read'-attribute of all NEW FeedItems to UNPLAYED.
     */
    public static Future<?> removeAllNewFlags() {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItems(FeedItem.NEW, FeedItem.UNPLAYED);
            adapter.close();

            EventBus.getDefault().post(new UnreadItemsUpdateEvent());
        });
    }

    public static Future<?> addNewFeed(final Context context, final Feed... feeds) {
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            adapter.setCompleteFeed(feeds);
            adapter.close();

            for (Feed feed : feeds) {
                if (!feed.isLocalFeed()) {
                    SynchronizationQueueSink.enqueueFeedAddedIfSynchronizationIsActive(context, feed.getDownload_url());
                }
            }

            BackupManager backupManager = new BackupManager(context);
            backupManager.dataChanged();
        });
    }

    /** Saves an already stored feed after a refresh, see {@link Db#setRefreshedFeed}. */
    static Future<?> setRefreshedFeed(final Feed feed, final boolean credentialsChanged) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setRefreshedFeed(feed, credentialsChanged);
            adapter.close();
        });
    }

    public static Future<?> setItemList(final List<FeedItem> items) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.storeFeedItemlist(items);
            adapter.close();
            EventBus.getDefault().post(FeedItemEvent.updated(items));
        });
    }

    /**
     * Saves a FeedMedia object in the database. This method will save all attributes of the FeedMedia object. The
     * contents of FeedComponent-attributes (e.g. the FeedMedia's 'item'-attribute) will not be saved.
     *
     * @param media The FeedMedia object.
     */
    public static Future<?> setFeedMedia(final FeedMedia media) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setMedia(media);
            adapter.close();
        });
    }

    /**
     * Saves the 'position', 'duration' and 'last played time' attributes of a FeedMedia object
     *
     * @param media The FeedMedia object.
     */
    /**
     * Saves only the 'downloaded', 'file_url' and 'has embedded picture' attributes of a FeedMedia
     * object. Use this instead of {@link #setFeedMedia} when un-flagging a missing file, so a
     * concurrent playback-position write is not overwritten by a stale snapshot.
     */
    public static Future<?> setFeedMediaDownloadState(final FeedMedia media) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedMediaDownloadState(media);
            adapter.close();
        });
    }

    public static Future<?> setFeedMediaPlaybackInformation(final FeedMedia media) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedMediaPlaybackInformation(media);
            adapter.close();
        });
    }

    /**
     * Saves a FeedItem object in the database. This method will save all attributes of the FeedItem object including
     * the content of FeedComponent-attributes.
     *
     * @param item The FeedItem object.
     */
    public static Future<?> setFeedItem(final FeedItem item) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setSingleFeedItem(item);
            adapter.close();
            EventBus.getDefault().post(FeedItemEvent.updated(item));
        });
    }

    public static Future<?> setFeedItemExcludeFeed(final FeedItem item) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setSingleFeedItemExcludeFeed(item);
            adapter.close();
            EventBus.getDefault().post(FeedItemEvent.updated(item));
        });
    }

    /**
     * Updates download URL of a feed
     */
    public static Future<?> updateFeedDownloadURL(final String original, final String updated) {
        Log.d(TAG, "updateFeedDownloadURL(original: " + original + ", updated: " + updated + ")");
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedDownloadUrl(original, updated);
            adapter.close();
        });
    }

    /**
     * Changes some fields of a feed's stored preferences: the current row is read on the database
     * thread, {@code change} is applied to it and the result is written back. Use this instead of
     * {@link #setFeedPreferences(FeedPreferences)} when the caller's FeedPreferences object may be
     * older than the database (the playback service keeps one for the whole episode), so settings
     * changed elsewhere in the meantime are not overwritten with stale values.
     */
    public static Future<?> updateFeedPreferences(final long feedId,
                                                  @NonNull final Consumer<FeedPreferences> change) {
        return updateFeedPreferences(feedId, change, null);
    }

    /**
     * Like {@link #updateFeedPreferences(long, Consumer)}, then posts {@code afterWrite} (if not
     * null) once the row is stored, so subscribers that re-read the preferences from the database
     * see the new values.
     */
    public static Future<?> updateFeedPreferences(final long feedId,
                                                  @NonNull final Consumer<FeedPreferences> change,
                                                  @Nullable final Object afterWrite) {
        return dbExec.submit(() -> {
            FeedPreferences stored = DBReader.getFeedPreferences(feedId);
            if (stored == null) {
                Log.w(TAG, "updateFeedPreferences: feed " + feedId + " has no preferences");
                return;
            }
            change.accept(stored);
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedPreferences(stored);
            adapter.close();
            EventBus.getDefault().post(new FeedListUpdateEvent(feedId));
            if (afterWrite != null) {
                EventBus.getDefault().post(afterWrite);
            }
        });
    }

    /**
     * Saves a FeedPreferences object in the database. The Feed ID of the FeedPreferences-object MUST NOT be 0.
     *
     * @param preferences The FeedPreferences object.
     */
    public static Future<?> setFeedPreferences(final FeedPreferences preferences) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedPreferences(preferences);
            adapter.close();
            EventBus.getDefault().post(new FeedListUpdateEvent(preferences.getFeedID()));
        });
    }

    // ---------------------------------------------------------------------------------------
    // Ad segments
    // ---------------------------------------------------------------------------------------

    /**
     * Replaces the ad segments that one producer contributed for an episode. Segments from the
     * other sources are left alone, so a re-run of the detector never discards manual marks.
     *
     * @param feedItemId the episode the segments belong to
     * @param source     the producer whose segments are being replaced
     * @param segments   the new segments; an empty list simply clears that source
     */
    public static Future<?> replaceAdSegments(final long feedItemId,
                                              @NonNull final AdSegment.Source source,
                                              @NonNull final List<AdSegment> segments) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.replaceAdSegments(feedItemId, source, segments);
            adapter.close();
            EventBus.getDefault().post(new AdSegmentsChangedEvent(feedItemId));
        });
    }

    /**
     * Caches the downloaded transcript of an episode, replacing any earlier copy.
     *
     * @param raw  the download as received
     * @param text the parsed transcript as plain text, for the episode search
     */
    public static Future<?> setTranscript(final long feedItemId, @Nullable final String url,
                                          @Nullable final String type, @NonNull final String raw,
                                          @NonNull final String text) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setTranscript(feedItemId, url, type, raw, text, System.currentTimeMillis());
            adapter.close();
        });
    }

    /**
     * Stores a single ad segment, typically one the user marked by hand in the player.
     */
    public static Future<?> addAdSegment(@NonNull final AdSegment segment) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.insertAdSegment(segment);
            adapter.close();
            EventBus.getDefault().post(new AdSegmentsChangedEvent(segment.getFeedItemId()));
        });
    }

    /**
     * Switches one ad segment on or off. A disabled segment stays stored but is never skipped.
     */
    public static Future<?> setAdSegmentEnabled(final long id, final long feedItemId,
                                                final boolean enabled) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setAdSegmentEnabled(id, enabled);
            adapter.close();
            EventBus.getDefault().post(new AdSegmentsChangedEvent(feedItemId));
        });
    }

    /**
     * Removes one ad segment for good: a guessed one leaves a marker behind so that analysing
     * the episode again does not bring it back.
     *
     * @param id         the segment to delete
     * @param feedItemId the episode it belonged to, needed for the change event
     */
    public static Future<?> deleteAdSegment(final long id, final long feedItemId) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.deleteAdSegment(id);
            adapter.close();
            EventBus.getDefault().post(new AdSegmentsChangedEvent(feedItemId));
        });
    }

    /**
     * Stores a bookmark. Its id is set on the object once stored; a bookmark that already has an
     * id (one being restored after a delete) keeps it.
     */
    public static Future<?> addBookmark(@NonNull final Bookmark bookmark) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.insertBookmark(bookmark);
            adapter.close();
            EventBus.getDefault().post(new BookmarksChangedEvent(bookmark.getFeedItemId()));
        });
    }

    /**
     * Replaces the note of a bookmark; a blank note removes it. The id is read on the database
     * thread, so this may follow {@link #addBookmark} for the same object at once.
     */
    public static Future<?> setBookmarkNote(@NonNull final Bookmark bookmark, @Nullable final String note) {
        final String cleaned = note == null || note.trim().isEmpty() ? null : note.trim();
        return dbExec.submit(() -> {
            bookmark.setNote(cleaned);
            if (bookmark.getId() <= 0) {
                return;
            }
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setBookmarkNote(bookmark.getId(), cleaned);
            adapter.close();
            EventBus.getDefault().post(new BookmarksChangedEvent(bookmark.getFeedItemId()));
        });
    }

    /** Removes one bookmark; {@link #addBookmark} with the same object puts it back. */
    public static Future<?> deleteBookmark(@NonNull final Bookmark bookmark) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.deleteBookmark(bookmark.getId());
            adapter.close();
            EventBus.getDefault().post(new BookmarksChangedEvent(bookmark.getFeedItemId()));
        });
    }

    private static boolean itemListContains(List<FeedItem> items, long itemId) {
        return indexInItemList(items, itemId) >= 0;
    }

    private static int indexInItemList(List<FeedItem> items, long itemId) {
        for (int i = 0; i < items.size(); i++) {
            FeedItem item = items.get(i);
            if (item.getId() == itemId) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Saves if a feed's last update failed
     *
     * @param lastUpdateFailed true if last update failed
     */
    public static Future<?> setFeedLastUpdateFailed(final long feedId,
                                                    final boolean lastUpdateFailed) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedLastUpdateFailed(feedId, lastUpdateFailed);
            adapter.close();
            EventBus.getDefault().post(new FeedListUpdateEvent(feedId));
        });
    }

    public static Future<?> setFeedCustomTitle(Feed feed) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedCustomTitle(feed.getId(), feed.getCustomTitle());
            adapter.close();
            EventBus.getDefault().post(new FeedListUpdateEvent(feed));
        });
    }

    public static Future<?> setFeedItunesId(Feed feed) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItunesId(feed.getId(), feed.getItunesId());
            adapter.close();
            EventBus.getDefault().post(new FeedListUpdateEvent(feed));
        });
    }



    /**
     * Subscribes to a feed.
     * @param feed
     * @return
     */
    public static Future<?> subscribeFeed(Feed feed, Context context) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.subscribeFeed(feed.getId());
            adapter.close();
            EventBus.getDefault().post(new FeedListUpdateEvent(feed));

        });
    }



    /**
     * Sort the FeedItems in the queue with the given the named sort order.
     *
     * @param broadcastUpdate <code>true</code> if this operation should trigger a
     *                        QueueUpdateBroadcast. This option should be set to <code>false</code>
     *                        if the caller wants to avoid unexpected updates of the GUI.
     */
    public static Future<?> reorderQueue(@Nullable SortOrder sortOrder, final boolean broadcastUpdate) {
        if (sortOrder == null) {
            Log.w(TAG, "reorderQueue() - sortOrder is null. Do nothing.");
            return dbExec.submit(() -> { });
        }
        final Permutor<FeedItem> permutor = FeedItemPermutors.getPermutor(sortOrder);
        return dbExec.submit(() -> {
            final Db adapter = Db.getInstance();
            adapter.open();
            final List<FeedItem> queue = DBReader.getQueue(adapter);

            if (queue != null) {
                permutor.reorder(queue);
                adapter.setQueue(queue);
                if (broadcastUpdate) {
                    EventBus.getDefault().post(QueueEvent.sorted(queue));
                }
            } else {
                Log.e(TAG, "reorderQueue: Could not load queue");
            }
            adapter.close();
        });
    }

    /**
     * Set filter of the feed
     *
     * @param feedId       The feed's ID
     * @param filterValues Values that represent properties to filter by
     */
    public static Future<?> setFeedItemsFilter(final long feedId,
                                               final Set<String> filterValues) {
        Log.d(TAG, "setFeedItemsFilter() called with: " + "feedId = [" + feedId + "], filterValues = [" + filterValues + "]");
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItemFilter(feedId, filterValues);
            adapter.close();
            EventBus.getDefault().post(new FeedEvent(FeedEvent.Action.FILTER_CHANGED, feedId));
        });
    }

    /**
     * Set item sort order of the feed
     *
     */
    public static Future<?> setFeedItemSortOrder(long feedId, @Nullable SortOrder sortOrder) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.setFeedItemSortOrder(feedId, sortOrder);
            adapter.close();
            EventBus.getDefault().post(new FeedEvent(FeedEvent.Action.SORT_ORDER_CHANGED, feedId));
        });
    }

    /**
     * Resets the podcast playback durations stored in the database.
     */
    @NonNull
    public static Future<?> resetStatistics() {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.resetAllMediaPlayedDuration();
            adapter.close();
        });
    }

    /**
     * Resets the playback durations of every episode of one feed, so that the feed
     * disappears from the playback statistics.
     */
    @NonNull
    public static Future<?> resetStatistics(long feedId) {
        return dbExec.submit(() -> {
            Db adapter = Db.getInstance();
            adapter.open();
            adapter.resetMediaPlayedDurationForFeed(feedId);
            adapter.close();
        });
    }
}
