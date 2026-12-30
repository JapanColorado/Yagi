package dev.russell.yagi.core.appsync;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import dev.russell.yagi.core.R;
import dev.russell.yagi.core.pref.PlaybackPreferences;
import dev.russell.yagi.core.service.download.DownloadRequest;
import dev.russell.yagi.core.service.download.DownloadRequestCreator;
import dev.russell.yagi.core.service.download.HttpDownloader;
import dev.russell.yagi.core.service.download.handler.FeedSyncTask;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.DBWriter;
import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.model.download.DownloadStatus;
import dev.russell.yagi.model.feed.Bookmark;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedMedia;
import dev.russell.yagi.model.feed.Playlist;

/**
 * The {@link Library} of the real app: {@link DBReader} and {@link DBWriter}, waiting for each
 * write. A subscription downloads and parses the feed right here on the sync worker's thread
 * rather than through the {@code DownloadService}, so it also works while the app is in the
 * background (Android 12+ refuses to start the foreground service from there) and its outcome is
 * known before the result is reported.
 */
@WorkerThread
public final class DbLibrary implements Library {

    private static final String TAG = "AppSyncLibrary";

    @NonNull
    private final Context context;

    public DbLibrary(@NonNull Context context) {
        this.context = context.getApplicationContext();
    }

    @Nullable
    @Override
    public Episode findEpisode(@Nullable String guid, @Nullable String url, @Nullable String feedUrl) {
        FeedItem item = null;
        if (feedUrl != null) {
            Feed feed = feedWithUrl(feedUrl);
            if (feed != null) {
                item = match(DBReader.getFeedItemList(feed), guid, url);
            }
        }
        if (item == null && guid != null) {
            // with a guid the lookup matches on the guid alone; the URL is not read
            item = DBReader.getFeedItemByGuidOrEpisodeUrl(guid, "");
        }
        if (item == null && url != null) {
            item = DBReader.getFeedItemByGuidOrEpisodeUrl(null, url);
        }
        if (item == null) {
            return null;
        }
        FeedMedia media = item.getMedia();
        return new Episode(item.getId(), item.getTitle(), media == null ? 0 : Math.max(0, media.getDuration()));
    }

    @Nullable
    private static FeedItem match(@NonNull List<FeedItem> items, @Nullable String guid,
                                  @Nullable String url) {
        if (guid != null) {
            for (FeedItem item : items) {
                if (guid.equals(item.getItemIdentifier())) {
                    return item;
                }
            }
        }
        if (url != null) {
            for (FeedItem item : items) {
                FeedMedia media = item.getMedia();
                if (media != null && url.equals(media.getDownload_url())) {
                    return item;
                }
            }
        }
        return null;
    }

    @Nullable
    private static Feed feedWithUrl(@NonNull String url) {
        for (Feed feed : DBReader.getAllFeedList()) {
            if (url.equals(feed.getDownload_url())) {
                return feed;
            }
        }
        return null;
    }

    @Nullable
    @Override
    public String subscribe(@NonNull String url) throws ChangeFailure {
        Feed known = feedWithUrl(url);
        if (known != null && known.isSubscribed()) {
            return "already subscribed";
        }
        if (known != null) {
            // previewed before: its episodes are already there, only the flag is missing
            await(DBWriter.subscribeFeed(known, context), "subscribing");
            return null;
        }
        Feed feed = new Feed(url, null);
        feed.setNeedAutoSubscribe(true);
        DownloadRequest request = DownloadRequestCreator.create(feed).build();
        HttpDownloader downloader = new HttpDownloader(context, request);
        downloader.call();
        DownloadStatus status = downloader.getResult();
        if (!status.isSuccessful()) {
            throw new ChangeFailure("could not download the feed " + url + ": "
                    + describe(status));
        }
        FeedSyncTask sync = new FeedSyncTask(context, request);
        if (!sync.run()) {
            throw new ChangeFailure("could not read the feed " + url + ": "
                    + describe(sync.getDownloadStatus()));
        }
        Feed saved = sync.getSavedFeed();
        String redirect = downloader.permanentRedirectUrl != null ? downloader.permanentRedirectUrl
                : sync.getRedirectUrl();
        if (redirect != null && !redirect.equals(request.getSource())) {
            await(DBWriter.updateFeedDownloadURL(request.getSource(), redirect), "storing the feed's new URL");
        }
        if (saved != null && !saved.isSubscribed()) {
            // the feed matched one known under another URL that was only previewed
            await(DBWriter.subscribeFeed(saved, context), "subscribing");
        }
        Log.i(TAG, "subscribed to " + url);
        return saved == null || saved.getTitle() == null ? null : "subscribed to \"" + saved.getTitle() + "\"";
    }

    @NonNull
    private static String describe(@NonNull DownloadStatus status) {
        String detail = status.getReasonDetailed();
        String reason = status.getReason() == null ? "unknown error" : status.getReason().name();
        return detail == null || detail.isEmpty() ? reason : reason + " (" + detail + ")";
    }

    @Nullable
    @Override
    public String unsubscribe(@NonNull String url) throws ChangeFailure {
        Feed feed = feedWithUrl(url);
        if (feed == null || !feed.isSubscribed()) {
            throw new ChangeFailure("not subscribed to a feed with the URL " + url);
        }
        await(DBWriter.deleteFeed(context, feed.getId()), "removing the podcast");
        return null;
    }

    @NonNull
    @Override
    public List<PlaylistInfo> playlists() {
        String queueName = context.getString(R.string.queue_label);
        List<PlaylistInfo> out = new ArrayList<>();
        for (Playlist playlist : DBReader.getQueueAndPlaylists()) {
            out.add(new PlaylistInfo(playlist.getId(), playlist.getDisplayName(queueName),
                    playlist.isQueue() ? playlist.getName() : null, playlist.isCurrent()));
        }
        return out;
    }

    @NonNull
    @Override
    public List<Long> queue(long playlistId) {
        LongList ids = DBReader.getPlaylistItemIds(playlistId);
        List<Long> out = new ArrayList<>(ids.size());
        for (long id : ids.toArray()) {
            out.add(id);
        }
        return out;
    }

    @Override
    public void enqueue(long playlistId, long episodeId, boolean next) throws ChangeFailure {
        await(DBWriter.placeInPlaylist(context, playlistId, next, true, episodeId), "adding to the playlist");
    }

    @Override
    public void dequeue(long playlistId, long episodeId) throws ChangeFailure {
        await(DBWriter.removeFromPlaylist(context, playlistId, false, episodeId), "removing from the playlist");
    }

    @Override
    public void moveInQueue(long playlistId, long episodeId, int index) throws ChangeFailure {
        int from = DBReader.getPlaylistItemIds(playlistId).indexOf(episodeId);
        if (from < 0) {
            throw new ChangeFailure("episode " + episodeId + " is not in that playlist");
        }
        if (from != index) {
            await(DBWriter.movePlaylistItem(playlistId, from, index), "moving in the playlist");
        }
    }

    @Override
    public long createPlaylist(@NonNull String name) throws ChangeFailure {
        try {
            Long id = DBWriter.createPlaylist(name).get();
            if (id == null || id < 0) {
                throw new ChangeFailure("the database refused the new playlist");
            }
            return id;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new ChangeFailure("failed while creating the playlist: " + cause, cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChangeFailure("interrupted while creating the playlist", e);
        }
    }

    @Override
    public void renamePlaylist(long playlistId, @NonNull String name) throws ChangeFailure {
        await(DBWriter.renamePlaylist(playlistId, name), "renaming the playlist");
    }

    @Override
    public void deletePlaylist(long playlistId) throws ChangeFailure {
        await(DBWriter.deletePlaylist(playlistId), "deleting the playlist");
    }

    @Override
    public void activatePlaylist(long playlistId) throws ChangeFailure {
        // from where it was, unless it had been played to its end
        long resume = PlaybackPreferences.getPlaylistResume(playlistId);
        await(DBWriter.setCurrentPlaylist(playlistId, resume == PlaybackPreferences.PLAYLIST_RESUME_ENDED
                        ? PlaybackPreferences.PLAYLIST_RESUME_FIRST : resume),
                "switching the current playlist");
    }

    @Override
    public void setPlayed(long episodeId, boolean played) throws ChangeFailure {
        FeedItem item = requireItem(episodeId);
        await(played ? DBWriter.markItemPlayed(item, FeedItem.PLAYED, true)
                : DBWriter.markItemPlayed(item, FeedItem.UNPLAYED, false), "marking");
    }

    @Override
    public boolean isFavorite(long episodeId) {
        return DBReader.getFavoriteIDList().contains(episodeId);
    }

    @Override
    public void setFavorite(long episodeId, boolean favorite) throws ChangeFailure {
        FeedItem item = requireItem(episodeId);
        await(favorite ? DBWriter.addFavoriteItem(item) : DBWriter.removeFavoriteItem(item),
                "changing the favorites");
    }

    @Override
    public boolean isHidden(long episodeId) {
        FeedItem item = DBReader.getFeedItem(episodeId);
        return item != null && item.isHidden();
    }

    @Override
    public void setHidden(long episodeId, boolean hidden) throws ChangeFailure {
        requireItem(episodeId);
        await(DBWriter.setItemsHidden(hidden, episodeId), hidden ? "hiding the episode" : "showing the episode");
    }

    @Override
    public int getRating(long episodeId) {
        FeedItem item = DBReader.getFeedItem(episodeId);
        return item != null ? item.getRating() : FeedItem.RATING_NONE;
    }

    @Override
    public void setRating(long episodeId, int rating) throws ChangeFailure {
        requireItem(episodeId);
        await(DBWriter.setItemsRating(rating, episodeId), "rating the episode");
    }

    @Override
    public void addBookmark(long episodeId, long positionMs, @Nullable String note) throws ChangeFailure {
        await(DBWriter.addBookmark(new Bookmark(episodeId, positionMs, note, System.currentTimeMillis())),
                "adding the bookmark");
    }

    @NonNull
    private static FeedItem requireItem(long episodeId) throws ChangeFailure {
        FeedItem item = DBReader.getFeedItem(episodeId);
        if (item == null) {
            throw new ChangeFailure("episode " + episodeId + " no longer exists");
        }
        return item;
    }

    private static void await(@NonNull Future<?> future, @NonNull String what) throws ChangeFailure {
        try {
            future.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new ChangeFailure("failed while " + what + ": " + cause, cause);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChangeFailure("interrupted while " + what, e);
        }
    }
}
