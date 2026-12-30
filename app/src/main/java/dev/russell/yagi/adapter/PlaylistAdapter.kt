package dev.russell.yagi.adapter

import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.fragment.swipeactions.SwipeActions
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.viewholder.EpisodeItemViewHolder
import android.annotation.SuppressLint
import android.util.Log
import android.view.ContextMenu
import android.view.ContextMenu.ContextMenuInfo
import android.view.MotionEvent
import android.view.View

/**
 * List adapter for the Queue page and the page of a playlist: the list with the id [playlistId].
 */
open class PlaylistAdapter(
    mainActivity: MainActivity,
    private val swipeActions: SwipeActions,
    override val playlistId: Long
) : EpisodeItemListAdapter(mainActivity, R.menu.playlist_action_menus) {
    private var dragDropEnabled = canMove()

    private val showsQueue: Boolean
        get() = playlistId == Playlist.QUEUE_ID

    /** Not in a locked list, nor in one whose order comes from its sort or from shuffling. */
    private fun canMove(): Boolean = !Prefs.isListLocked(playlistId)
        && !Prefs.isListKeepSorted(playlistId) && !PlaybackOrder.isShuffled(playlistId)

    fun updateDragDropEnabled() {
        dragDropEnabled = canMove()
        notifyDataSetChanged()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun afterBindViewHolder(holder: EpisodeItemViewHolder, pos: Int) {
        if (!dragDropEnabled || inActionMode()) {
            holder.dragHandle.visibility = View.GONE
            holder.dragHandle.setOnTouchListener(null)
            holder.coverHolder.setOnTouchListener(null)
        } else {
            holder.dragHandle.visibility = View.VISIBLE
            holder.dragHandle.setOnTouchListener { v1: View?, event: MotionEvent ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    swipeActions.startDrag(holder)
                }
                false
            }
            holder.coverHolder.setOnTouchListener { v1: View, event: MotionEvent ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    val isLtr = holder.itemView.layoutDirection == View.LAYOUT_DIRECTION_LTR
                    val factor: Float = if (isLtr) 1F else -1.toFloat()
                    if (factor * event.x < factor * 0.5 * v1.width) {
                        swipeActions.startDrag(holder)
                    } else {
                        Log.d(TAG, "ignore drag in right half of the image")
                    }
                }
                false
            }
        }
        if (showsQueue) {
            holder.isInQueue.visibility = View.GONE
        }
        // The page does not show sizes: stop the size lookup bind() may have started, which
        // would make the size reappear when it answers.
        holder.cancelPendingWork()
        holder.size.visibility = View.GONE
        holder.separatorSize.visibility = View.GONE
    }

    override fun onCreateContextMenu(menu: ContextMenu, v: View, menuInfo: ContextMenuInfo?) {
        val hostActivity = activity ?: return
        val inflater = hostActivity.menuInflater
        inflater.inflate(R.menu.queue_context, menu)
        super.onCreateContextMenu(menu, v, menuInfo)
        if (showsQueue) {
            // "Play last" is "Move to bottom" here; the queue keeps its own item for it
            menu.findItem(R.id.play_last_item)?.isVisible = false
        }
        menu.findItem(R.id.remove_from_playlist_item).isVisible =
            !showsQueue && !inActionMode() && longPressedItem != null
        val pressed = longPressedItem
        if (pressed == null || itemCount == 0) {
            // super already bailed out; nothing sensible to show for a vanished row
            menu.findItem(R.id.move_to_top_item).isVisible = false
            menu.findItem(R.id.move_to_bottom_item).isVisible = false
        } else if (!inActionMode()) {
            menu.findItem(R.id.multi_select).isVisible = true
            val fixedOrder = Prefs.isListKeepSorted(playlistId) || PlaybackOrder.isShuffled(playlistId)
            if (getItem(0).id == pressed.getId() || fixedOrder) {
                menu.findItem(R.id.move_to_top_item).isVisible = false
            }
            if (getItem(itemCount - 1).id == pressed.getId() || fixedOrder) {
                menu.findItem(R.id.move_to_bottom_item).isVisible = false
            }
        } else {
            menu.findItem(R.id.move_to_top_item).isVisible = false
            menu.findItem(R.id.move_to_bottom_item).isVisible = false
        }
    }

    companion object {
        private const val TAG = "QueueRecyclerAdapter"
    }
}