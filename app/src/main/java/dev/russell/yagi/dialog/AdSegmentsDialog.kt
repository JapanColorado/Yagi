package dev.russell.yagi.dialog

import dev.russell.yagi.R
import dev.russell.yagi.core.feed.util.AdSkipUtils
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.TimeSpeedConverter
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.AdSegmentListItemBinding
import dev.russell.yagi.databinding.AdSegmentsDialogBinding
import dev.russell.yagi.event.adskip.AdSegmentsChangedEvent
import dev.russell.yagi.event.playback.SpeedChangedEvent
import dev.russell.yagi.model.feed.AdSegment
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.util.DetectAdsNow
import dev.russell.yagi.core.adskip.AdAnalysisWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.util.UUID
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.reactivex.Maybe
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import kotlin.math.roundToInt

/**
 * Lists one episode's ad segments and lets the user curate them: each row can be
 * switched off (it is then kept but never skipped) or deleted outright, and tapping a row seeks
 * the player to the start of that segment when the episode in question is the one playing.
 *
 * The list holds what the position bar marks: the segments that clear the sensitivity setting
 * ([AdSkipUtils.segmentsMeetingThreshold]). Weaker guesses are stored too, but are never skipped.
 * Times follow the playback speed like the position bar's ([TimeSpeedConverter]).
 *
 * "Detect ads now" starts detection for the episode ([DetectAdsNow]) and leaves the sheet open,
 * so the segments it finds appear as they are stored. A status line under the title follows the
 * episode's analysis job (waiting, reading, listening, done with what it found, or stopped). The dialog reads through [DBReader], writes
 * through [DBWriter] and reloads whenever a write (its own or the analyser's) posts an
 * [AdSegmentsChangedEvent].
 */
class AdSegmentsDialog : PlayerSheetDialogFragment() {

    private var binding: AdSegmentsDialogBinding? = null
    private var disposable: Disposable? = null
    /** Not disposed with the dialog: closing it right after the tap must not cancel the start. */
    private var detectDisposable: Disposable? = null
    private var controller: PlaybackController? = null
    private val adapter = SegmentsAdapter()
    private var feedItemId: Long = 0
    private var mediaDisposable: Disposable? = null
    private var segmentCount = 0
    private var speed = 1f
    /** The latest state of this episode's analysis job, null while there is none. */
    private var workInfo: WorkInfo? = null
    /**
     * Whether a run was seen queued or running while the sheet was open (or the user started
     * one): only then is its end ("Done", "stopped") news worth showing.
     */
    private var sawRun = false
    private var chaptersOnly = false
    /** The finished run the sheet knew of when "Detect ads now" was tapped, until a new one shows. */
    private var supersededRun: UUID? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        feedItemId = requireArguments().getLong(ARG_FEED_ITEM_ID)
        val viewBinding = AdSegmentsDialogBinding.inflate(inflater, container, false)
        binding = viewBinding
        viewBinding.adSegmentsRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        viewBinding.adSegmentsRecyclerView.adapter = adapter
        viewBinding.detectAdsNowButton.setOnClickListener { detectAdsNow() }
        showSegments(emptyList())
        return viewBinding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        observeAnalysis()
    }

    /** Follows this episode's analysis job, so the sheet shows whether and how it runs. */
    private fun observeAnalysis() {
        val itemId = feedItemId
        val context = requireContext().applicationContext
        mediaDisposable = Maybe.fromCallable<Long> { DBReader.getFeedItem(itemId)?.media?.id }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ mediaId ->
                if (view == null) {
                    return@subscribe
                }
                WorkManager.getInstance(context)
                    .getWorkInfosForUniqueWorkLiveData(AdAnalysisWorker.workName(mediaId))
                    .observe(viewLifecycleOwner) { infos ->
                        // a run that is queued or running is the one that matters; otherwise the
                        // newest finished one
                        workInfo = infos.firstOrNull { !it.state.isFinished } ?: infos.lastOrNull()
                        showStatus()
                    }
            }, { error -> Log.e(TAG, "could not find the media of item $itemId", error) })
    }

    private fun showStatus() {
        val viewBinding = binding ?: return
        val info = workInfo
        // right after a tap, the old run's result is not this run's
        val waitingForNew = info != null && info.id == supersededRun
        if (!waitingForNew) {
            supersededRun = null
        }
        val state = if (waitingForNew) WorkInfo.State.ENQUEUED else info?.state
        val running = state == WorkInfo.State.ENQUEUED || state == WorkInfo.State.RUNNING
        val stage = info?.progress?.getString(AdAnalysisWorker.PROGRESS_STAGE)
        if (running) {
            sawRun = true
            chaptersOnly = false
        }
        val text: String? = when {
            state == WorkInfo.State.ENQUEUED -> getString(R.string.ad_detection_waiting)
            state == WorkInfo.State.RUNNING -> when (stage) {
                AdAnalysisWorker.STAGE_LISTENING -> getString(R.string.ad_detection_listening)
                AdAnalysisWorker.STAGE_TRANSCRIBING -> getString(R.string.ad_detection_transcribing)
                else -> getString(R.string.ad_detection_reading)
            }
            chaptersOnly -> getString(R.string.ad_detection_chapters_only)
            !sawRun -> null
            state == WorkInfo.State.SUCCEEDED -> if (segmentCount > 0) {
                resources.getQuantityString(R.plurals.ad_detection_done, segmentCount, segmentCount)
            } else {
                getString(R.string.ad_detection_done_none)
            }
            state == WorkInfo.State.FAILED -> getString(R.string.ad_detection_failed)
            else -> null
        }
        viewBinding.statusRow.visibility = if (text == null) View.GONE else View.VISIBLE
        viewBinding.statusText.text = text
        viewBinding.statusProgress.visibility = if (running) View.VISIBLE else View.GONE
        viewBinding.detectAdsNowButton.isEnabled = !running
    }

    private fun detectAdsNow() {
        val itemId = feedItemId
        val context = requireContext().applicationContext
        // shown at once; the job's own states replace it as they arrive
        sawRun = true
        supersededRun = workInfo?.takeIf { it.state.isFinished }?.id
        binding?.detectAdsNowButton?.isEnabled = false
        detectDisposable = Maybe.fromCallable<DetectAdsNow.Started> {
            DBReader.getFeedItem(itemId)?.let { DetectAdsNow.start(context, it) }
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ started ->
                if (started == DetectAdsNow.Started.CHAPTERS_ONLY) {
                    // no job runs for this one: nothing new will replace the old result
                    chaptersOnly = true
                    supersededRun = null
                }
                showStatus()
            }, { error ->
                Log.e(TAG, "could not start ad detection for item $itemId", error)
                showStatus()
            })
        binding?.let {
            it.statusRow.visibility = View.VISIBLE
            it.statusProgress.visibility = View.VISIBLE
            it.statusText.setText(R.string.ad_detection_waiting)
        }
    }

    override fun onStart() {
        super.onStart()
        val playbackController = object : PlaybackController(requireActivity()) {
            override fun loadMediaInfo() = showSpeed(currentPlaybackSpeedMultiplier)
        }
        controller = playbackController
        playbackController.init()
        EventBus.getDefault().register(this)
        loadSegments()
    }

    override fun onStop() {
        super.onStop()
        EventBus.getDefault().unregister(this)
        controller?.release()
        controller = null
        disposable?.dispose()
        disposable = null
    }

    override fun onDestroyView() {
        super.onDestroyView()
        mediaDisposable?.dispose()
        mediaDisposable = null
        binding = null
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onAdSegmentsChanged(event: AdSegmentsChangedEvent) {
        if (event.feedItemId == feedItemId) {
            loadSegments()
        }
    }

    /** The event comes before the player has the new speed, so the speed is taken from it. */
    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onSpeedChanged(event: SpeedChangedEvent) = showSpeed(event.newSpeed)

    private fun showSpeed(newSpeed: Float) {
        if (newSpeed != speed) {
            speed = newSpeed
            adapter.notifyDataSetChanged()
        }
    }

    private fun loadSegments() {
        val itemId = feedItemId
        disposable?.dispose()
        disposable = Maybe.fromCallable {
            AdSkipUtils.segmentsMeetingThreshold(DBReader.loadAdSegmentsOfFeedItem(itemId))
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { segments -> showSegments(segments) },
                { error -> Log.e(TAG, "could not load the ad segments of item $itemId", error) }
            )
    }

    private fun showSegments(segments: List<AdSegment>) {
        speed = controller?.currentPlaybackSpeedMultiplier ?: speed
        adapter.submit(segments)
        segmentCount = segments.size
        showStatus()
        val viewBinding = binding ?: return
        viewBinding.emptyView.visibility = if (segments.isEmpty()) View.VISIBLE else View.GONE
        viewBinding.adSegmentsRecyclerView.visibility =
            if (segments.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Seeks the player to a segment, but only while it is playing the episode being listed. */
    private fun seekTo(segment: AdSegment) {
        val playbackController = controller ?: return
        val media = playbackController.media as? FeedMedia ?: return
        if (media.item?.id != feedItemId) {
            return
        }
        playbackController.seekTo(segment.startMs.toInt())
    }

    private fun sourceLabel(segment: AdSegment): String = when (segment.source) {
        AdSegment.Source.DETECTED -> getString(
            R.string.ad_segment_source_detected_confidence,
            (segment.confidence * PERCENT).roundToInt()
        )
        AdSegment.Source.TRANSCRIPT -> getString(
            R.string.ad_segment_source_transcript_confidence,
            (segment.confidence * PERCENT).roundToInt()
        )
        AdSegment.Source.SELF_PROMO -> getString(
            R.string.ad_segment_source_self_promo_confidence,
            (segment.confidence * PERCENT).roundToInt()
        )
        AdSegment.Source.SPLICED -> getString(R.string.ad_segment_source_spliced)
        AdSegment.Source.CHAPTER -> getString(R.string.ad_segment_source_chapter)
        AdSegment.Source.MANUAL -> getString(R.string.ad_segment_source_manual)
        // never listed: DBReader leaves the markers of deleted segments out
        AdSegment.Source.DISMISSED -> ""
    }

    private inner class SegmentsAdapter : RecyclerView.Adapter<SegmentsAdapter.ViewHolder>() {

        private val segments = mutableListOf<AdSegment>()

        fun submit(newSegments: List<AdSegment>) {
            segments.clear()
            segments.addAll(newSegments)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
            ViewHolder(
                AdSegmentListItemBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false
                )
            )

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val segment = segments[position]
            val times = TimeSpeedConverter(speed)
            holder.binding.rangeLabel.text = getString(
                R.string.ad_segment_range,
                Converter.getDurationStringLong(times.convert(segment.startMs.toInt())),
                Converter.getDurationStringLong(times.convert(segment.endMs.toInt()))
            )
            holder.binding.detailLabel.text = getString(
                R.string.ad_segment_summary,
                Converter.getDurationStringShort(times.convert(segment.durationMs.toInt()), false),
                sourceLabel(segment)
            )
            // rebinding a recycled row must not fire the listener of the row it used to show
            holder.binding.enabledSwitch.setOnCheckedChangeListener(null)
            holder.binding.enabledSwitch.isChecked = segment.isEnabled
            holder.binding.enabledSwitch.setOnCheckedChangeListener { _, isChecked ->
                segment.isEnabled = isChecked
                DBWriter.setAdSegmentEnabled(segment.id, feedItemId, isChecked)
            }
            holder.binding.deleteButton.setOnClickListener {
                DBWriter.deleteAdSegment(segment.id, feedItemId)
            }
            holder.binding.root.setOnClickListener { seekTo(segment) }
        }

        override fun getItemCount(): Int = segments.size

        inner class ViewHolder(val binding: AdSegmentListItemBinding) :
            RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        const val TAG = "AdSegmentsDialog"
        private const val ARG_FEED_ITEM_ID = "dev.russell.yagi.extra.adSegmentsFeedItemId"
        private const val PERCENT = 100

        @JvmStatic
        fun newInstance(feedItemId: Long): AdSegmentsDialog {
            val dialog = AdSegmentsDialog()
            dialog.arguments = Bundle().apply { putLong(ARG_FEED_ITEM_ID, feedItemId) }
            return dialog
        }
    }
}
