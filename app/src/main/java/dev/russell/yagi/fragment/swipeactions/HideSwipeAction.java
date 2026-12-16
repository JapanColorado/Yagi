package dev.russell.yagi.fragment.swipeactions;

import android.content.Context;

import androidx.fragment.app.Fragment;

import dev.russell.yagi.R;
import dev.russell.yagi.menuprocess.FeedItemMenuProcess;
import dev.russell.yagi.model.feed.FeedItem;
import dev.russell.yagi.model.feed.FeedItemFilter;

/**
 * Hides the episode, or unhides it where the list shows hidden ones. Offered only on the lists
 * that leave hidden episodes out (All Episodes and a podcast's episodes), where the row always
 * goes away, so the swipe runs all the way out.
 */
public class HideSwipeAction implements SwipeAction {

    @Override
    public String getId() {
        return HIDE;
    }

    @Override
    public int getActionIcon() {
        return R.drawable.ic_visibility_off;
    }

    @Override
    public int getActionColor() {
        return R.attr.icon_gray;
    }

    @Override
    public String getTitle(Context context) {
        return context.getString(R.string.hide_episode_label);
    }

    @Override
    public void performAction(FeedItem item, Fragment fragment, FeedItemFilter filter) {
        FeedItemMenuProcess.setHiddenWithUndo(fragment, item, !item.isHidden());
    }

    @Override
    public boolean willRemove(FeedItemFilter filter) {
        return true;
    }
}
