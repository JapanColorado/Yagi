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
import dev.russell.yagi.actionbuttons.PlayActionButton
import dev.russell.yagi.actionbuttons.PlayLocalActionButton
import dev.russell.yagi.actionbuttons.StreamActionButton
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.core.feed.util.ImageResourceUtils
import dev.russell.yagi.core.glide.ApGlideSettings
import dev.russell.yagi.core.pref.PlaybackPreferences
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.PlayerQueueItemBinding
import dev.russell.yagi.databinding.PlayerQueuePageBinding
import dev.russell.yagi.event.PlaylistsChangedEvent
import dev.russell.yagi.event.QueueEvent
import dev.russell.yagi.fragment.PlaylistFragment
import dev.russell.yagi.model.feed.FeedItem
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * The player's Up next page: the episodes of the active playlist that follow the one being
 * played (all of them when the episode being played is not in that playlist). A tap plays an
 * episode; reordering and removing stay on the playlist screen, which the button in the header
 * opens.
 */
class QueuePageFragment : Fragment() {
    private var binding: PlayerQueuePageBinding? = null
    private var controller: PlaybackController? = null
    private var disposable: Disposable? = null
    private val adapter = QueueAdapter()

    /** What the page shows, read off the main thread. */
    private class Content(
        /** Null for the default playlist, which has no name of its own. */
        val playlistName: String?,
        /** True when the episode being played is in the playlist, so [items] is what follows it. */
        val followsPlaying: Boolean,
        val items: List<FeedItem>,
    )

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
            val playlistId = DBReader.getActivePlaylistId()
            val name = DBReader.getPlaylists().firstOrNull { it.id == playlistId }?.name
            val queue = DBReader.getQueue()
            val playingMediaId = PlaybackPreferences.getCurrentlyPlayingFeedMediaId()
            val index = queue.indexOfFirst { it.media?.id == playingMediaId }
            val upNext = if (index >= 0) queue.drop(index + 1) else emptyList()
            // With nothing left to play after this episode (it is the last one, or it is not in
            // the playlist), the page lists the rest of the playlist to pick from.
            if (upNext.isNotEmpty()) {
                Content(name, true, upNext)
            } else {
                Content(name, false, queue.filterIndexed { position, _ -> position != index })
            }
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ content -> show(content) },
                { error -> Log.e(TAG, "could not load the playlist", error) })
    }

    private fun show(content: Content) {
        val binding = this.binding ?: return
        binding.txtvQueueHeader.text = getString(
            if (content.followsPlaying) R.string.up_next_header else R.string.playlist_header,
            content.playlistName?.takeUnless { it.isBlank() } ?: getString(R.string.playlist_label),
            content.items.size
        )
        binding.txtvQueueEmpty.visibility = if (content.items.isEmpty()) View.VISIBLE else View.GONE
        adapter.show(content.items)
    }

    private fun play(item: FeedItem) {
        val activity = activity ?: return
        val media = item.media ?: return
        when {
            item.feed?.isLocalFeed == true -> PlayLocalActionButton(item)
            media.isDownloaded -> PlayActionButton(item)
            else -> StreamActionButton(item)
        }.onClick(activity)
    }

    private inner class QueueAdapter : RecyclerView.Adapter<QueueHolder>() {
        private var items: List<FeedItem> = emptyList()

        init {
            setHasStableIds(true)
        }

        fun show(items: List<FeedItem>) {
            this.items = items
            // the list is short and changes rarely, so there is no diffing
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = items.size

        override fun getItemId(position: Int): Long = items[position].id

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QueueHolder =
            QueueHolder(PlayerQueueItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: QueueHolder, position: Int) {
            holder.bind(items[position])
        }
    }

    private inner class QueueHolder(private val row: PlayerQueueItemBinding) :
        RecyclerView.ViewHolder(row.root) {

        fun bind(item: FeedItem) {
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
            row.root.setOnClickListener { play(item) }
        }
    }

    private companion object {
        const val TAG = "QueuePageFragment"
        const val COVER_RADIUS_DP = 10
    }
}
