package dev.russell.yagi.fragment.player

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bumptech.glide.request.RequestOptions
import com.google.android.material.bottomsheet.BottomSheetBehavior
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.common.util.TopSnackbarUtil
import dev.russell.yagi.core.feed.util.ImageResourceUtils
import dev.russell.yagi.core.glide.ApGlideSettings
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.core.storage.UpNext
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.PlayerQueueHeaderBinding
import dev.russell.yagi.databinding.PlayerQueueItemBinding
import dev.russell.yagi.databinding.PlayerQueuePageBinding
import dev.russell.yagi.fragment.FeedItemlistFragment
import dev.russell.yagi.fragment.PlaylistFragment
import dev.russell.yagi.fragment.QueueFragment
import dev.russell.yagi.menuprocess.QueuePlacementUi
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.util.PlaylistPlayback
import dev.russell.yagi.util.SortOrderNames

/**
 * The player's Up next page: what plays after this episode, in that order: the rest of the queue,
 * then the playlist or podcast that goes on, each under a heading that says where its episodes
 * come from and opens that page ([PlaybackOrder]). A tap plays an episode. The one that is next
 * can be passed over ("Not this one"), and any other can be made the next.
 */
class QueuePageFragment : Fragment() {
    private var binding: PlayerQueuePageBinding? = null
    private var controller: PlaybackController? = null
    private val loader = UpNextLoader { playingItemId, upNext -> show(playingItemId, upNext) }
    private val adapter = QueueAdapter()
    private var playingItemId = 0L

    /** A line of the list. */
    private sealed class Row {
        /** [listId]: what the episode is started from. */
        class Episode(val item: FeedItem, val listId: Long, val isNext: Boolean) : Row()

        /** [listId]: the queue or playlist that can be shuffled here; none for a podcast. */
        class Header(val title: String, val why: String, val listId: Long, val open: (MainActivity) -> Unit) : Row()
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val binding = PlayerQueuePageBinding.inflate(inflater, container, false)
        this.binding = binding
        binding.queueList.layoutManager = LinearLayoutManager(requireContext())
        binding.queueList.adapter = adapter
        return binding.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding?.queueList?.adapter = null
        binding = null
    }

    override fun onStart() {
        super.onStart()
        // Only used to hear that another episode started playing.
        val controller = object : PlaybackController(requireActivity()) {
            override fun loadMediaInfo() {
                loader.load()
            }
        }
        this.controller = controller
        controller.init()
        loader.start()
    }

    override fun onStop() {
        super.onStop()
        loader.stop()
        controller?.release()
        controller = null
    }

    private fun show(playingItemId: Long, upNext: UpNext) {
        val binding = this.binding ?: return
        this.playingItemId = playingItemId
        val rows = mutableListOf<Row>()
        if (Prefs.isFollowQueue) {
            if (upNext.queue.isNotEmpty()) {
                rows.add(queueHeader(upNext.queue.size))
                upNext.queue.mapTo(rows) { Row.Episode(it, Playlist.QUEUE_ID, it === upNext.first()) }
            }
            if (upNext.fromSource.isNotEmpty()) {
                rows.add(sourceHeader(upNext))
                upNext.fromSource.take(MAX_FROM_SOURCE)
                    .mapTo(rows) { Row.Episode(it, upNext.sourceListId(), it === upNext.first()) }
            }
            binding.txtvQueueEmpty.setText(R.string.up_next_empty)
        } else {
            binding.txtvQueueEmpty.setText(R.string.up_next_off)
        }
        binding.txtvQueueEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        adapter.show(rows)
    }

    private fun queueHeader(count: Int): Row.Header {
        val why = if (PlaybackOrder.isShuffled(Playlist.QUEUE_ID)) R.string.up_next_why_queue_shuffled
        else R.string.up_next_why_queue
        return Row.Header(
            getString(R.string.up_next_from, getString(R.string.queue_label), count),
            getString(why), Playlist.QUEUE_ID
        ) { it.loadFragment(QueueFragment.TAG, null) }
    }

    private fun sourceHeader(upNext: UpNext): Row.Header {
        val name = upNext.sourceName.orEmpty()
        val title = getString(R.string.up_next_from, name, upNext.fromSource.size)
        if (upNext.source == UpNext.Source.PODCAST) {
            val sort = SortOrderNames.of(requireContext(), upNext.sourceSort)
            return Row.Header(title, getString(R.string.up_next_why_podcast, sort), Playlist.NO_PLAYLIST) {
                it.loadChildFragment(FeedItemlistFragment.newInstance(upNext.sourceId))
            }
        }
        val why = if (PlaybackOrder.isShuffled(upNext.sourceId)) R.string.up_next_why_playlist_shuffled
        else R.string.up_next_why_playlist
        return Row.Header(title, getString(why), upNext.sourceId) {
            it.loadChildFragment(PlaylistFragment.newInstance(upNext.sourceId, name))
        }
    }

    private fun passOver(item: FeedItem) {
        DBWriter.passOverNext(requireContext().applicationContext, playingItemId)
        TopSnackbarUtil.showSnack(
            activity, getString(R.string.up_next_passed_over, item.title.orEmpty()), Toast.LENGTH_SHORT
        )
    }

    private inner class QueueAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        init {
            setHasStableIds(true)
        }

        fun show(rows: List<Row>) {
            this.rows = rows
            // the list is short and changes rarely, so there is no diffing
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun getItemId(position: Int): Long = when (val row = rows[position]) {
            is Row.Episode -> row.item.id
            // -1 is RecyclerView.NO_ID
            is Row.Header -> if (row.listId == Playlist.QUEUE_ID) -2L else -3L
        }

        override fun getItemViewType(position: Int): Int =
            if (rows[position] is Row.Header) TYPE_HEADER else TYPE_EPISODE

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_HEADER) {
                HeaderHolder(PlayerQueueHeaderBinding.inflate(inflater, parent, false))
            } else {
                QueueHolder(PlayerQueueItemBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            if (holder is HeaderHolder && row is Row.Header) {
                holder.bind(row)
            } else if (holder is QueueHolder && row is Row.Episode) {
                holder.bind(row)
            }
        }
    }

    private inner class HeaderHolder(private val header: PlayerQueueHeaderBinding) :
        RecyclerView.ViewHolder(header.root) {

        fun bind(row: Row.Header) {
            header.txtvSource.text = row.title
            header.txtvWhy.text = row.why
            val canShuffle = row.listId != Playlist.NO_PLAYLIST
            header.butShuffleList.visibility = if (canShuffle) View.VISIBLE else View.GONE
            if (canShuffle) {
                val shuffled = PlaybackOrder.isShuffled(row.listId)
                header.butShuffleList.isChecked = shuffled
                header.butShuffleList.setOnClickListener {
                    // the list answers with an event, which draws the button again
                    header.butShuffleList.isChecked = shuffled
                    DBWriter.setShuffled(row.listId, !shuffled)
                }
            }
            header.butOpenSource.setOnClickListener {
                val activity = activity as? MainActivity ?: return@setOnClickListener
                activity.bottomSheet.setState(BottomSheetBehavior.STATE_COLLAPSED)
                row.open(activity)
            }
        }
    }

    private inner class QueueHolder(private val row: PlayerQueueItemBinding) :
        RecyclerView.ViewHolder(row.root) {

        fun bind(episode: Row.Episode) {
            val item = episode.item
            val context = row.root.context
            row.txtvTitle.text = item.title
            val podcast = item.feed?.title
            val duration = item.media?.duration ?: 0
            val length = if (duration > 0) Converter.getDurationStringLocalized(context, duration.toLong()) else null
            row.txtvMeta.text = when {
                podcast.isNullOrBlank() -> length.orEmpty()
                length == null -> podcast
                else -> context.getString(R.string.player_dot_separated, podcast, length)
            }
            val options = RequestOptions()
                .placeholder(R.drawable.ic_podcast_background_round)
                .error(R.drawable.ic_podcast_background_round)
                .diskCacheStrategy(ApGlideSettings.AP_DISK_CACHE_STRATEGY)
                .transform(CenterCrop(), RoundedCorners((COVER_RADIUS_DP * context.resources.displayMetrics.density).toInt()))
                .dontAnimate()
            Glide.with(this@QueuePageFragment)
                .load(ImageResourceUtils.getEpisodeListImageLocation(item))
                .error(
                    Glide.with(this@QueuePageFragment)
                        .load(ImageResourceUtils.getFallbackImageLocation(item))
                        .apply(options)
                )
                .apply(options)
                .into(row.imgvCover)
            row.root.setOnClickListener {
                activity?.let { PlaylistPlayback.play(it, item, episode.listId) }
            }
            if (episode.isNext) {
                row.butSwap.setIconResource(R.drawable.ic_close)
                row.butSwap.contentDescription = context.getString(R.string.up_next_not_this_one)
                row.butSwap.setOnClickListener { passOver(item) }
            } else {
                row.butSwap.setIconResource(R.drawable.ic_round_play_next_24)
                row.butSwap.contentDescription = context.getString(R.string.play_next_label)
                row.butSwap.setOnClickListener { QueuePlacementUi.playNext(requireActivity(), item) }
            }
            // in a sorted queue an episode has its place already
            row.butSwap.visibility =
                if (episode.isNext || QueuePlacementUi.canPlace(item)) View.VISIBLE else View.INVISIBLE
        }
    }

    private companion object {
        const val COVER_RADIUS_DP = 10
        const val TYPE_EPISODE = 0
        const val TYPE_HEADER = 1

        /** A long-running podcast can have hundreds left; the heading has their number. */
        const val MAX_FROM_SOURCE = 100
    }
}
