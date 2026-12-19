package dev.russell.yagi.adapter

import dev.russell.yagi.R
import dev.russell.yagi.core.feed.util.ImageResourceUtils
import dev.russell.yagi.core.util.BookmarkUtils
import dev.russell.yagi.databinding.BookmarkListItemBinding
import dev.russell.yagi.model.feed.Bookmark
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors

/**
 * Rows of bookmarks. With [showEpisode] (the Bookmarks screen) each row also shows the episode's
 * cover and title and the podcast's name; without it (the player's per-episode tab) only the
 * position and the note. Tapping a row and its overflow button are handed to [listener].
 */
class BookmarkAdapter(
    private val showEpisode: Boolean,
    private val listener: Listener
) : RecyclerView.Adapter<BookmarkAdapter.Holder>() {

    interface Listener {
        fun onBookmarkClicked(bookmark: Bookmark)
        fun onBookmarkMenu(bookmark: Bookmark, anchor: View)
    }

    private var bookmarks: List<Bookmark> = emptyList()

    init {
        setHasStableIds(true)
    }

    fun setBookmarks(bookmarks: List<Bookmark>) {
        this.bookmarks = bookmarks
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = bookmarks.size

    override fun getItemId(position: Int): Long = bookmarks[position].id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(BookmarkListItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(bookmarks[position])
    }

    /** "time · podcast" with the time in the accent, the rest in the row's meta colour. */
    private fun positionLine(context: Context, time: String, podcast: String?): CharSequence {
        val line = SpannableStringBuilder(time)
        line.setSpan(
            ForegroundColorSpan(MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0)),
            0, time.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        if (!podcast.isNullOrBlank()) {
            line.append(" · ").append(podcast)
        }
        return line
    }

    inner class Holder(private val binding: BookmarkListItemBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(bookmark: Bookmark) {
            val context = binding.root.context
            val item = bookmark.item
            val time = BookmarkUtils.formatPosition(bookmark.positionMs)
            val podcast = item?.feed?.title
            if (showEpisode && item != null) {
                binding.bookmarkCover.visibility = View.VISIBLE
                binding.bookmarkEpisodeTitle.visibility = View.VISIBLE
                binding.bookmarkEpisodeTitle.text = item.title
                binding.bookmarkPosition.text = positionLine(context, time, podcast)
                CoverLoader()
                    .withUri(ImageResourceUtils.getEpisodeListImageLocation(item))
                    .withFallbackUri(item.feed?.imageUrl)
                    .withCoverView(binding.bookmarkCover)
                    .load()
            } else {
                binding.bookmarkCover.visibility = View.GONE
                binding.bookmarkEpisodeTitle.visibility = View.GONE
                binding.bookmarkPosition.text = positionLine(context, time, null)
            }
            val note = bookmark.note
            if (bookmark.hasNote() && note != null) {
                binding.bookmarkNote.visibility = View.VISIBLE
                binding.bookmarkNote.text = note
            } else {
                binding.bookmarkNote.visibility = View.GONE
            }

            // read as one item: "episode, 12:34 · podcast, note"
            val parts = mutableListOf<String>()
            if (showEpisode && item != null) {
                item.title?.let { parts.add(it) }
            }
            parts.add(binding.bookmarkPosition.text.toString())
            if (bookmark.hasNote() && note != null) {
                parts.add(note)
            }
            binding.root.contentDescription = parts.reduce { acc, part ->
                context.getString(R.string.bookmark_row_description, acc, part)
            }
            binding.root.setOnClickListener { listener.onBookmarkClicked(bookmark) }
            binding.bookmarkMenu.setOnClickListener { listener.onBookmarkMenu(bookmark, it) }
            ViewCompat.replaceAccessibilityAction(
                binding.root, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                context.getString(R.string.transcript_seek_action), null
            )
        }
    }
}
