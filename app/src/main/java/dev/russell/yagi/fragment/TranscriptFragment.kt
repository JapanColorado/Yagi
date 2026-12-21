package dev.russell.yagi.fragment

import dev.russell.yagi.R
import dev.russell.yagi.adapter.TranscriptAdapter
import dev.russell.yagi.core.adskip.GeneratedTranscripts
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.util.TranscriptUtils
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.TranscriptFragmentBinding
import dev.russell.yagi.event.adskip.AdSegmentsChangedEvent
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.transcript.Transcript
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import io.reactivex.Single
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * The Transcript page of the player's episode sheet ([FeedItemExtraInfoFragment]). Shows the
 * transcript of the episode that is playing, fetching it when the page is first shown and nothing
 * is cached yet; follows
 * playback by highlighting the line being spoken and scrolling to it, unless the user scrolled
 * in the last [USER_SCROLL_PAUSE_MS]; tapping a line seeks there. An untimed transcript is
 * shown as text only.
 *
 * The transcript the phone made while analysing a download for ads ([GeneratedTranscripts]) is
 * shown when the episode has no published one, and instead of the published one while the episode
 * plays from its download: it was heard in that very file, so its times stay right past the ads
 * the host inserted into it, which the published text does not have.
 */
class TranscriptFragment : Fragment() {

    private var _binding: TranscriptFragmentBinding? = null
    private val adapter = TranscriptAdapter { index -> seekToLine(index) }
    private lateinit var layoutManager: LinearLayoutManager
    private var controller: PlaybackController? = null
    private var disposable: Disposable? = null
    private var transcript: Transcript = Transcript.empty()
    /** Id of the episode whose transcript is shown, 0 for none. */
    private var shownItemId: Long = 0
    /** Whether the transcript shown is the one the phone made ([GeneratedTranscripts]). */
    private var shownGenerated = false
    /** An ad analysis of the episode finished while the page was not shown: read it again. */
    private var reloadOnResume = false
    private var lastUserScrollAt: Long = 0
    private var userDragging = false

    /** What loading found for the episode that is playing. */
    private class Loaded(val itemId: Long, val transcript: Transcript?, val generated: Boolean = false)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val binding = TranscriptFragmentBinding.inflate(inflater, container, false)
        _binding = binding
        layoutManager = LinearLayoutManager(requireContext())
        binding.transcriptList.layoutManager = layoutManager
        binding.transcriptList.adapter = adapter
        binding.transcriptList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    userDragging = true
                    lastUserScrollAt = SystemClock.elapsedRealtime()
                } else if (newState == RecyclerView.SCROLL_STATE_IDLE && userDragging) {
                    // the pause counts from when the list came to rest
                    userDragging = false
                    lastUserScrollAt = SystemClock.elapsedRealtime()
                }
            }
        })
        binding.transcriptRetry.setOnClickListener {
            shownItemId = 0
            shownGenerated = false
            loadTranscript()
        }
        return binding.root
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    override fun onStart() {
        super.onStart()
        val controller = object : PlaybackController(requireActivity()) {
            override fun loadMediaInfo() {
                // the pager keeps this page alive next to the others; fetch only once it is shown
                if (isResumed) {
                    this@TranscriptFragment.loadTranscript()
                }
            }
        }
        this.controller = controller
        controller.init()
        EventBus.getDefault().register(this)
    }

    override fun onResume() {
        super.onResume()
        loadTranscript(reloadOnResume)
        reloadOnResume = false
    }

    override fun onStop() {
        super.onStop()
        disposable?.dispose()
        controller?.release()
        controller = null
        EventBus.getDefault().unregister(this)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: PlaybackPositionEvent) {
        updateCurrentLine(event.position.toLong(), false)
    }

    /**
     * An ad analysis stores its segments right after the transcript it made, so this is when a
     * transcript made on the phone may have appeared for the episode.
     */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: AdSegmentsChangedEvent) {
        val playing = (controller?.media as? FeedMedia)?.itemId ?: return
        if (event.feedItemId != playing || shownGenerated) {
            return
        }
        if (isResumed) {
            loadTranscript(reload = true)
        } else {
            reloadOnResume = true
        }
    }

    /** With [reload], reads the episode's transcript again even when it is the one shown. */
    private fun loadTranscript(reload: Boolean = false) {
        val controller = this.controller ?: return
        disposable?.dispose()
        if (shownItemId == 0L) {
            showProgress()
        }
        // read on the main thread, where they are written
        val currentItemId = if (reload) 0L else shownItemId
        val currentTranscript = transcript
        val context = requireContext().applicationContext
        disposable = Single.fromCallable { load(context, controller, currentItemId, currentTranscript) }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { loaded: Loaded -> onLoaded(loaded) },
                { error: Throwable ->
                    Log.w(TAG, "could not load the transcript", error)
                    shownItemId = 0
                    showMessage(R.string.transcript_error, true)
                }
            )
    }

    /** Runs off the main thread. The transcript is null when the episode offers none. */
    private fun load(context: Context, controller: PlaybackController, currentItemId: Long,
                     currentTranscript: Transcript): Loaded {
        val media = controller.media as? FeedMedia ?: return Loaded(0, null)
        val item: FeedItem = media.item ?: DBReader.getFeedItem(media.itemId) ?: return Loaded(0, null)
        if (item.id == currentItemId) {
            return Loaded(item.id, currentTranscript, shownGenerated) // same episode, already shown
        }
        val published = item.hasTranscript() || DBReader.loadCachedTranscript(item.id) != null
        if (!published || media.localFileAvailable()) {
            GeneratedTranscripts.loadForDisplay(context, item.id)?.let { return Loaded(item.id, it, true) }
        }
        if (!published) {
            return Loaded(item.id, null)
        }
        return Loaded(item.id, TranscriptUtils.load(item))
    }

    private fun onLoaded(loaded: Loaded) {
        val loadedTranscript = loaded.transcript
        if (loadedTranscript == null) {
            shownItemId = 0
            shownGenerated = false
            showMessage(R.string.transcript_none, false)
            return
        }
        if (loaded.itemId == shownItemId && (loadedTranscript === transcript
                    || (!loaded.generated && !shownGenerated))) {
            return // the same one, possibly read again after an ad analysis
        }
        shownItemId = loaded.itemId
        shownGenerated = loaded.generated
        transcript = loadedTranscript
        if (loadedTranscript.isEmpty) {
            showMessage(R.string.transcript_empty, false)
            return
        }
        val binding = _binding ?: return
        binding.transcriptProgress.visibility = View.GONE
        binding.transcriptMessageContainer.visibility = View.GONE
        binding.transcriptList.visibility = View.VISIBLE
        adapter.setTranscript(loadedTranscript)
        lastUserScrollAt = 0
        val position = controller?.position ?: -1
        if (position >= 0) {
            updateCurrentLine(position.toLong(), true)
        }
    }

    private fun updateCurrentLine(positionMs: Long, jump: Boolean) {
        if (!transcript.isTimed || _binding == null) {
            return
        }
        val index = transcript.indexAt(positionMs)
        if (index == adapter.currentIndex) {
            return
        }
        adapter.setCurrentIndex(index)
        if (index >= 0 && SystemClock.elapsedRealtime() - lastUserScrollAt >= USER_SCROLL_PAUSE_MS) {
            scrollToLine(index, jump)
        }
    }

    private fun seekToLine(index: Int) {
        val controller = this.controller ?: return
        val segment = transcript.segments.getOrNull(index) ?: return
        if (!segment.isTimed) {
            return
        }
        controller.seekTo(segment.startMs.toInt())
        adapter.setCurrentIndex(index)
    }

    /** Puts the line a third of the way down the list: smoothly when it is near, at once otherwise. */
    private fun scrollToLine(index: Int, jump: Boolean) {
        val list = _binding?.transcriptList ?: return
        val first = layoutManager.findFirstVisibleItemPosition()
        if (jump || first == RecyclerView.NO_POSITION || kotlin.math.abs(index - first) > MAX_SMOOTH_SCROLL_LINES) {
            layoutManager.scrollToPositionWithOffset(index, list.height / 3)
            return
        }
        val scroller = object : LinearSmoothScroller(list.context) {
            override fun calculateDtToFit(viewStart: Int, viewEnd: Int, boxStart: Int, boxEnd: Int,
                                          snapPreference: Int): Int =
                boxStart + (boxEnd - boxStart) / 3 - viewStart
        }
        scroller.targetPosition = index
        layoutManager.startSmoothScroll(scroller)
    }

    private fun showProgress() {
        val binding = _binding ?: return
        binding.transcriptList.visibility = View.GONE
        binding.transcriptMessageContainer.visibility = View.GONE
        binding.transcriptProgress.visibility = View.VISIBLE
    }

    private fun showMessage(message: Int, retry: Boolean) {
        val binding = _binding ?: return
        binding.transcriptList.visibility = View.GONE
        binding.transcriptProgress.visibility = View.GONE
        binding.transcriptMessageContainer.visibility = View.VISIBLE
        binding.transcriptMessage.setText(message)
        binding.transcriptRetry.visibility = if (retry) View.VISIBLE else View.GONE
    }

    companion object {
        private const val TAG = "TranscriptFragment"
        /** How long after the user scrolled the list stops following playback. */
        const val USER_SCROLL_PAUSE_MS = 5_000L
        /** Further than this the list jumps instead of scrolling smoothly. */
        private const val MAX_SMOOTH_SCROLL_LINES = 20
    }
}
