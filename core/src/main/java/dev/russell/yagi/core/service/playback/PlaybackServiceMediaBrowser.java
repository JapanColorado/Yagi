package dev.russell.yagi.core.service.playback;

import android.content.ContentResolver;
import android.net.Uri;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaDescriptionCompat;
import android.util.Log;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.media.MediaBrowserServiceCompat;

import java.util.ArrayList;
import java.util.List;

import dev.russell.yagi.core.R;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.PlaybackOrder;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedItemFilter;
import dev.russell.yagi.model.feed.Playlist;
import io.reactivex.Completable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.schedulers.Schedulers;

/**
 * Answers the media browser tree that {@link PlaybackService} exposes to Android Auto and other
 * {@link MediaBrowserServiceCompat} clients: the top-level "queue / downloads / episodes" browsable
 * items plus one item per subscribed feed, and the episode lists behind them, loaded off the main
 * thread. The service keeps the {@code onGetRoot}/{@code onLoadChildren} overrides and forwards
 * the work here.
 */
class PlaybackServiceMediaBrowser {
    private static final String TAG = "PlaybackService";
    private static final String PLAYLIST_ID_PREFIX = "PlaylistId:";

    private final PlaybackService service;

    PlaybackServiceMediaBrowser(PlaybackService service) {
        this.service = service;
    }

    void onLoadChildren(@NonNull String parentId,
                        @NonNull MediaBrowserServiceCompat.Result<List<MediaBrowserCompat.MediaItem>> result) {
        result.detach();

        service.addServiceDisposable(Completable.create(emitter -> {
            result.sendResult(loadChildrenSynchronous(parentId));
            emitter.onComplete();
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                    () -> {
                    }, e -> {
                        Log.e(TAG, "Failed to load media browser children", e);
                        result.sendResult(null);
                    }));
    }

    private MediaBrowserCompat.MediaItem createBrowsableMediaItem(
            @StringRes int title, @DrawableRes int icon, int numEpisodes) {
        String label = service.getResources().getString(title);
        return createBrowsableMediaItem(label, label, icon, numEpisodes);
    }

    private MediaBrowserCompat.MediaItem createBrowsableMediaItem(
            @NonNull String mediaId, @NonNull String title, @DrawableRes int icon, int numEpisodes) {
        Uri uri = new Uri.Builder()
                .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                .authority(service.getResources().getResourcePackageName(icon))
                .appendPath(service.getResources().getResourceTypeName(icon))
                .appendPath(service.getResources().getResourceEntryName(icon))
                .build();

        MediaDescriptionCompat description = new MediaDescriptionCompat.Builder()
                .setIconUri(uri)
                .setMediaId(mediaId)
                .setTitle(title)
                .setSubtitle(service.getResources().getQuantityString(R.plurals.num_episodes,
                        numEpisodes, numEpisodes))
                .build();
        return new MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_BROWSABLE);
    }

    /** The episode's media item under an id that also says which playlist it was picked from. */
    private static MediaBrowserCompat.MediaItem inPlaylist(
            @NonNull MediaBrowserCompat.MediaItem mediaItem, long playlistId) {
        MediaDescriptionCompat description = mediaItem.getDescription();
        return new MediaBrowserCompat.MediaItem(new MediaDescriptionCompat.Builder()
                .setMediaId(PLAYLIST_ID_PREFIX + playlistId + ":" + description.getMediaId())
                .setTitle(description.getTitle())
                .setSubtitle(description.getSubtitle())
                .setDescription(description.getDescription())
                .setIconUri(description.getIconUri())
                .setMediaUri(description.getMediaUri())
                .setExtras(description.getExtras())
                .build(), mediaItem.getFlags());
    }

    /**
     * Reads the id of a playable item: the playlist it was picked from
     * ({@link Playlist#NO_PLAYLIST} for none) and the {@code FeedMedia} id.
     *
     * @throws NumberFormatException when it is not the id of a playable item
     */
    static long[] parsePlayableId(@NonNull String mediaId) {
        if (!mediaId.startsWith(PLAYLIST_ID_PREFIX)) {
            return new long[]{Playlist.NO_PLAYLIST, Long.parseLong(mediaId)};
        }
        String[] parts = mediaId.substring(PLAYLIST_ID_PREFIX.length()).split(":");
        if (parts.length != 2) {
            throw new NumberFormatException("not a playable id: " + mediaId);
        }
        return new long[]{Long.parseLong(parts[0]), Long.parseLong(parts[1])};
    }

    private MediaBrowserCompat.MediaItem createBrowsableMediaItemForFeed(Feed feed) {
        MediaDescriptionCompat.Builder builder = new MediaDescriptionCompat.Builder()
                .setMediaId("FeedId:" + feed.getId())
                .setTitle(feed.getTitle())
                .setDescription(feed.getDescription())
                .setSubtitle(feed.getCustomTitle());
        if (feed.getImageUrl() != null) {
            builder.setIconUri(Uri.parse(feed.getImageUrl()));
        }
        if (feed.getLink() != null) {
            builder.setMediaUri(Uri.parse(feed.getLink()));
        }
        MediaDescriptionCompat description = builder.build();
        return new MediaBrowserCompat.MediaItem(description,
                MediaBrowserCompat.MediaItem.FLAG_BROWSABLE);
    }

    private List<MediaBrowserCompat.MediaItem> loadChildrenSynchronous(@NonNull String parentId)
            throws InterruptedException {
        List<MediaBrowserCompat.MediaItem> mediaItems = new ArrayList<>();
        if (parentId.equals(service.getResources().getString(R.string.app_name))) {
            String queueName = service.getResources().getString(R.string.queue_label);
            mediaItems.add(createBrowsableMediaItem(PLAYLIST_ID_PREFIX + Playlist.QUEUE_ID, queueName,
                    R.drawable.ic_queue, DBReader.getQueueIDList().size()));
            for (Playlist playlist : DBReader.getPlaylists()) {
                mediaItems.add(createBrowsableMediaItem(PLAYLIST_ID_PREFIX + playlist.getId(),
                        playlist.getDisplayName(queueName), R.drawable.ic_playlist, playlist.getSize()));
            }
            mediaItems.add(createBrowsableMediaItem(R.string.downloads_label, R.drawable.ic_download,
                    DBReader.getDownloadedItems().size()));
            mediaItems.add(createBrowsableMediaItem(R.string.episodes_label, R.drawable.ic_episodes,
                    DBReader.getTotalEpisodeCount(new FeedItemFilter(FeedItemFilter.UNPLAYED))));
            List<Feed> feeds = DBReader.getFeedList();
            for (Feed feed : feeds) {
                mediaItems.add(createBrowsableMediaItemForFeed(feed));
            }
            return mediaItems;
        }

        List<FeedItem> feedItems;
        long playlistId = Playlist.NO_PLAYLIST;
        if (parentId.startsWith(PLAYLIST_ID_PREFIX)) {
            playlistId = Long.parseLong(parentId.substring(PLAYLIST_ID_PREFIX.length()));
            feedItems = PlaybackOrder.itemsInPlayOrder(playlistId);
        } else if (parentId.equals(service.getResources().getString(R.string.downloads_label))) {
            feedItems = DBReader.getDownloadedItems();
        } else if (parentId.equals(service.getResources().getString(R.string.episodes_label))) {
            feedItems = DBReader.getRecentlyPublishedEpisodes(0,
                    PlaybackService.MAX_ANDROID_AUTO_EPISODES_PER_FEED,
                    new FeedItemFilter(FeedItemFilter.UNPLAYED));
        } else if (parentId.startsWith("FeedId:")) {
            long feedId = Long.parseLong(parentId.split(":")[1]);
            // what the podcast's episode list shows: its filter, and no hidden episodes
            Feed feed = DBReader.getFeed(feedId, true);
            feedItems = feed != null && feed.getItems() != null ? feed.getItems() : new ArrayList<>();
        } else {
            Log.e(TAG, "Parent ID not found: " + parentId);
            return null;
        }
        int count = 0;
        for (FeedItem feedItem : feedItems) {
            if (feedItem.getMedia() != null && feedItem.getMedia().getMediaItem() != null) {
                MediaBrowserCompat.MediaItem mediaItem = feedItem.getMedia().getMediaItem();
                mediaItems.add(playlistId == Playlist.NO_PLAYLIST
                        ? mediaItem : inPlaylist(mediaItem, playlistId));
                if (++count >= PlaybackService.MAX_ANDROID_AUTO_EPISODES_PER_FEED) {
                    break;
                }
            }
        }
        return mediaItems;
    }
}
