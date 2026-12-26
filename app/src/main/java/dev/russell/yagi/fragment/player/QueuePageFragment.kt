package dev.russell.yagi.fragment.player

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
import dev.russell.yagi.core.feed.util.ImageResourceUtils
import dev.russell.yagi.core.glide.ApGlideSettings
import dev.russell.yagi.core.pref.PlaybackPreferences
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.PlaybackOrder
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.PlayerQueueHeaderBinding
import dev.russell.yagi.databinding.PlayerQueueItemBinding
import dev.russell.yagi.databinding.PlayerQueuePageBinding
import dev.russell.yagi.event.PlaylistsChangedEvent
import dev.russell.yagi.event.QueueEvent
import dev.russell.yagi.fragment.PlaylistFragment
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.util.PlaylistPlayback
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * The player's Up next page: what plays after this episode, in that order: the rest of the queue,
 * then the current playlist from where it goes on ([PlaybackOrder]). A tap plays an episode;
 * reordering and removing stay on the Playlist page, which the button in the header opens.
 */
class QueuePageFragment : Fragment() {
    private var binding: PlayerQueuePageBinding? = null
    private var controller: PlaybackController? = null
    private var disposable: Disposable? = null
    private val adapter = QueueAdapter()

    /** What the page shows, read off the main thread. */
    private class Content(
        val queue: List<FeedItem>,
        /** The current playlist, null when there is none. */
        val playlist: Playlist?,
        val fromPlaylist: List<FeedItem>,
    )

    /** A line of the list: an episode and the playlist it plays from, or the playlist's header. */
    private class Row(val item: FeedItem?, val playlistId: Long, val header: String?)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val binding = PlayerQueuePageBinding.inflate(inflater, container, false)
        this.binding = binding
        binding.queueList.layoutManager = LinearLayoutManager(requireContext())
        binding.queueList.adapter = adapter
        binding.butOpenPlaylist.setOnClickListener {
            val activity = activity as? MainActivity ?: return@setOnClickListener
            activity.bottomSheet.setState(BottomSheetBehavior.STATE_COLLAPSED)
            // the Playlist page itself (top level, selected on the bar), not a copy pushed on top
            activity.loadFragment(PlaylistFragment.TAG, null)
        }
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
                load()
            }
        }
        this.controller = controller
        controller.init()
        EventBus.getDefault().register(this)
        load()
    }

    override fun onStop() {
        super.onStop()
        EventBus.getDefault().unregister(this)
        controller?.release()
        controller = null
        disposable?.dispose()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onQueueChanged(@Suppress("UNUSED_PARAMETER") event: QueueEvent) {
        load()
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onPlaylistsChanged(@Suppress("UNUSED_PARAMETER") event: PlaylistsChangedEvent) {
        load()
    }

    private fun load() {
        disposable?.dispose()
        disposable = Single.fromCallable {
            val playingItemId = DBReader.getFeedMedia(PlaybackPreferences.getCurrentlyPlayingFeedMediaId())
                ?.itemId ?: 0L
            val all = DBReader.getQueue()
            val index = all.indexOfFirst { it.id == playingItemId }
            // once the end of the queue is reached, what was before this episode is still to play
            val queue = if (index >= 0) all.drop(index + 1) + all.take(index) else all
            val queueIds = queue.map { it.id }.toSet()
            Content(
                queue,
                DBReader.getPlaylists().firstOrNull { it.isCurrent },
                PlaybackOrder.upcomingFromPlaylist(playingItemId).filter { it.id !in queueIds }
            )
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ content -> show(content) },
                { error -> Log.e(TAG, "could not load the playlist", error) })
    }

    private fun show(content: Content) {
        val binding = this.binding ?: return
        val playlist = content.playlist
        val playlistName = playlist?.getDisplayName(getString(R.string.queue_label)).orEmpty()
        val rows = content.queue.map { Row(it, Playlist.QUEUE_ID, null) }.toMutableList()
        if (rows.isEmpty() && content.fromPlaylist.isNotEmpty()) {
            binding.txtvQueueHeader.text =
                getString(R.string.up_next_header, playlistName, content.fromPlaylist.size)
        } else {
            binding.txtvQueueHeader.text =
                getString(R.string.up_next_header, getString(R.string.queue_label), content.queue.size)
            if (content.fromPlaylist.isNotEmpty()) {
                val header = getString(R.string.up_next_then_header, playlistName, content.fromPlaylist.size)
                rows.add(Row(null, Playlist.NO_PLAYLIST, header))
            }
        }
        if (playlist != null) {
            content.fromPlaylist.mapTo(rows) { Row(it, playlist.id, null) }
        }
        binding.txtvQueueEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        adapter.show(rows)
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

        override fun getItemId(position: Int): Long = rows[position].item?.id ?: HEADER_ID

        override fun getItemViewType(position: Int): Int =
            if (rows[position].item == null) TYPE_HEADER else TYPE_EPISODE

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
            val item = row.item
            if (holder is HeaderHolder) {
                holder.header.root.text = row.header
            } else if (holder is QueueHolder && item != null) {
                holder.bind(item, row.playlistId)
            }
        }
    }

    private class HeaderHolder(val header: PlayerQueueHeaderBinding) : RecyclerView.ViewHolder(header.root)

    private inner class QueueHolder(private val row: PlayerQueueItemBinding) :
        RecyclerView.ViewHolder(row.root) {

        fun bind(item: FeedItem, playlistId: Long) {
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
                activity?.let { PlaylistPlayback.play(it, item, playlistId) }
            }
        }
    }

    private companion object {
        const val TAG = "QueuePageFragment"
        const val COVER_RADIUS_DP = 10
        const val TYPE_EPISODE = 0
        const val TYPE_HEADER = 1
        const val HEADER_ID = -2L // -1 is RecyclerView.NO_ID
    }
}
