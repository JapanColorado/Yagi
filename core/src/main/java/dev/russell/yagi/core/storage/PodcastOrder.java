package dev.russell.yagi.core.storage;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.util.ArrayList;
import java.util.List;

import dev.russell.yagi.core.util.FeedItemPermutors;
import dev.russell.yagi.core.util.LongList;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.FeedItem;

/**
 * Plays a podcast the way its page reads: down the page in the sort chosen there, only what its
 * filter shows, passing over the episodes that have been played. There is no other setting for the
 * order, so what plays next is always the next unplayed row.
 */
final class PodcastOrder {

    final Feed feed;
    /** Every episode in the page's order, also those the page does not show: a place can be at one. */
    private final List<FeedItem> all;
    /** The episodes the page shows. */
    private final LongList shown;

    private PodcastOrder(Feed feed, List<FeedItem> all, LongList shown) {
        this.feed = feed;
        this.all = all;
        this.shown = shown;
    }

    /** Null when there is no such podcast (any more). */
    @Nullable
    @WorkerThread
    static PodcastOrder of(long feedId) {
        // its items are what the page shows
        Feed feed = DBReader.getFeed(feedId, true);
        if (feed == null) {
            return null;
        }
        LongList shown = new LongList();
        if (feed.getItems() != null) {
            for (FeedItem item : feed.getItems()) {
                shown.add(item.getId());
            }
        }
        List<FeedItem> all = DBReader.getFeedItemList(feed);
        if (feed.getSortOrder() != null) {
            FeedItemPermutors.getStablePermutor(feed.getSortOrder()).reorder(all);
        }
        return new PodcastOrder(feed, all, shown);
    }

    /**
     * The episodes that play after {@code placeId}, except {@code exceptId}. When the podcast does
     * not have {@code placeId} any more, all that are left to play.
     */
    @NonNull
    List<FeedItem> after(long placeId, long exceptId) {
        List<FeedItem> out = new ArrayList<>();
        for (int i = indexOf(placeId) + 1; i < all.size(); i++) {
            FeedItem item = all.get(i);
            if (item.getId() != exceptId && canPlay(item)) {
                out.add(item);
            }
        }
        return out;
    }

    /**
     * Where the listener left off: the episode of this podcast they last played if they are not
     * done with it, else the next one, else the first that is left to play. Null when none is.
     */
    @Nullable
    FeedItem whereLeftOff() {
        FeedItem last = null;
        for (FeedItem item : all) {
            if (item.getMedia() != null && item.getMedia().getLastPlayedTime() > 0 && (last == null
                    || item.getMedia().getLastPlayedTime() > last.getMedia().getLastPlayedTime())) {
                last = item;
            }
        }
        if (last != null && !last.isPlayed() && !last.isHidden()) {
            return last;
        }
        List<FeedItem> next = last == null ? new ArrayList<>() : after(last.getId(), last.getId());
        if (next.isEmpty()) {
            next = after(0, 0);
        }
        return next.isEmpty() ? null : next.get(0);
    }

    private boolean canPlay(@NonNull FeedItem item) {
        return item.getMedia() != null && !item.isPlayed() && !item.isHidden() && shown.contains(item.getId());
    }

    private int indexOf(long itemId) {
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).getId() == itemId) {
                return i;
            }
        }
        return -1;
    }
}
