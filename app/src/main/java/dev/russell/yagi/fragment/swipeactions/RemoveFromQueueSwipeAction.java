package dev.russell.yagi.fragment.swipeactions;

import android.content.Context;

import androidx.fragment.app.Fragment;

import com.google.android.material.snackbar.Snackbar;

import dev.russell.yagi.R;
import dev.russell.yagi.activity.MainActivity;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.DBWriter;
import dev.russell.yagi.fragment.OrderedEpisodesFragment;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedItemFilter;
import dev.russell.yagi.model.feed.Playlist;

/**
 * Takes the row's episode out of the list its page shows: the queue or a playlist. It is offered
 * on those pages only.
 */
public class RemoveFromQueueSwipeAction implements SwipeAction {

    @Override
    public String getId() {
        return REMOVE_FROM_QUEUE;
    }

    @Override
    public int getActionIcon() {
        return R.drawable.ic_playlist_remove;
    }

    @Override
    public int getActionColor() {
        return R.attr.colorAccent;
    }

    @Override
    public String getTitle(Context context) {
        return context.getString(R.string.remove_from_list_label);
    }

    @Override
    public void performAction(FeedItem item, Fragment fragment, FeedItemFilter filter) {
        long playlistId = fragment instanceof OrderedEpisodesFragment
                ? ((OrderedEpisodesFragment) fragment).getListId() : Playlist.QUEUE_ID;
        remove(item, fragment, playlistId, true);
    }

    static void remove(FeedItem item, Fragment fragment, long playlistId, boolean offerUndo) {
        int position = DBReader.getPlaylistItemIds(playlistId).indexOf(item.getId());

        DBWriter.removeFromPlaylist(fragment.requireActivity(), playlistId, true, item.getId());

        if (offerUndo) {
            ((MainActivity) fragment.requireActivity()).showSnackbarAbovePlayer(
                    fragment.getResources().getQuantityString(playlistId == Playlist.QUEUE_ID
                            ? R.plurals.removed_from_queue_batch_label
                            : R.plurals.removed_from_playlist_batch_label, 1, 1),
                    Snackbar.LENGTH_LONG)
                    .setAction(fragment.getString(R.string.undo), v ->
                            DBWriter.insertIntoPlaylist(playlistId, item.getId(), position));
        }
    }

    @Override
    public boolean willRemove(FeedItemFilter filter) {
        return true;
    }
}
