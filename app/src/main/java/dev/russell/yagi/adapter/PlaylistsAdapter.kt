package dev.russell.yagi.adapter

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import dev.russell.yagi.R
import dev.russell.yagi.core.feed.util.ImageResourceUtils
import dev.russell.yagi.databinding.PlaylistListItemBinding
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.Playlist

/** The rows of the Playlists page: a playlist, how long it is, and its play button. */
class PlaylistsAdapter(private val listener: Listener) : RecyclerView.Adapter<PlaylistsAdapter.Holder>() {

    interface Listener {
        fun onPlaylistClicked(playlist: Playlist)
        fun onPlayClicked(playlist: Playlist)
    }

    /** [goesOnWith]: the episode its play button starts, null when it has none. */
    class Row(val playlist: Playlist, val goesOnWith: FeedItem?, val length: String)

    private var rows: List<Row> = emptyList()

    init {
        setHasStableIds(true)
    }

    @SuppressLint("NotifyDataSetChanged") // a handful of rows that change rarely
    fun show(rows: List<Row>) {
        this.rows = rows
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long = rows[position].playlist.id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(PlaylistListItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position])

    inner class Holder(private val binding: PlaylistListItemBinding) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: Row) {
            val context = binding.root.context
            val name = row.playlist.getDisplayName(context.getString(R.string.queue_label))
            binding.playlistName.text = name
            binding.playlistLength.text = row.length
            val next = row.goesOnWith
            if (next == null) {
                binding.playlistCover.setImageResource(R.drawable.ic_podcast_background_round)
            } else {
                CoverLoader()
                    .withUri(ImageResourceUtils.getEpisodeListImageLocation(next))
                    .withFallbackUri(next.feed?.imageUrl)
                    .withCoverView(binding.playlistCover)
                    .load()
            }
            binding.playlistPlay.visibility = if (next == null) View.GONE else View.VISIBLE
            binding.playlistPlay.contentDescription =
                context.getString(R.string.play_playlist_description, name)
            binding.playlistPlay.setOnClickListener { listener.onPlayClicked(row.playlist) }
            binding.root.setOnClickListener { listener.onPlaylistClicked(row.playlist) }
        }
    }
}
