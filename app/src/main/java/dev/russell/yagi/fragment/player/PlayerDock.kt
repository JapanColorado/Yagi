package dev.russell.yagi.fragment.player

import android.content.res.ColorStateList
import android.util.Log
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import dev.russell.yagi.R
import dev.russell.yagi.activity.video.SeekBarMarkers
import dev.russell.yagi.common.extensions.addAccentColor
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.service.playback.PlaybackService
import dev.russell.yagi.core.util.ChapterUtils
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.IntentUtils
import dev.russell.yagi.core.util.TimeSpeedConverter
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.PlayerDockBinding
import dev.russell.yagi.dialog.SkipPrefDialog
import dev.russell.yagi.event.playback.BufferUpdateEvent
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.playback.Playable
import java.text.NumberFormat

/**
 * The upper part of the player's control dock: the chapter being played (a tap opens the
 * Chapters page, the arrows step through the chapters), the position bar with its ad segments,
 * bookmarks and chapter starts, the two times (a tap on the right one switches between the
 * length and the time left) and the transport row. The tool row below it is [PlayerTools].
 *
 * The fragment owns the [PlaybackController] and passes the media and the events on; nothing
 * here subscribes to anything.
 */
internal class PlayerDock(
    private val fragment: Fragment,
    private val binding: PlayerDockBinding,
    private val seekBubble: View,
    private val seekBubbleText: TextView,
    private val controller: () -> PlaybackController?,
    private val onOpenChapters: () -> Unit,
    onAdSegmentsShown: (Int) -> Unit,
) : SeekBar.OnSeekBarChangeListener {

    val markers = SeekBarMarkers(binding.sbPosition, onAdSegmentsShown)

    private var media: Playable? = null
    private var shownDuration = 0
    private var currentChapterIndex = NO_CHAPTER

    init {
        val context = binding.root.context
        ViewCompat.setBackgroundTintList(binding.root, ColorStateList.valueOf(PlayerColors.panel(context)))
        ViewCompat.setBackgroundTintList(binding.playCircle, ColorStateList.valueOf(PlayerColors.accent(context)))
        ImageViewCompat.setImageTintList(binding.butPlay, ColorStateList.valueOf(PlayerColors.onAccent(context)))
        binding.sbPosition.addAccentColor()
        binding.sbPosition.setOnSeekBarChangeListener(this)
        setupTransport()
        binding.txtvChapter.setOnClickListener { onOpenChapters() }
        binding.butPrevChapter.setOnClickListener { seekToPrevChapter() }
        binding.butNextChapter.setOnClickListener { seekToNextChapter() }
        binding.txtvLength.setOnClickListener {
            val controller = controller() ?: return@setOnClickListener
            Prefs.setShowRemainTimeSetting(!Prefs.shouldShowRemainingTime())
            showPosition(PlaybackPositionEvent(controller.position, controller.duration))
        }
    }

    private fun setupTransport() {
        val context = fragment.requireContext()
        binding.butRev.setOnClickListener {
            controller()?.let { it.seekTo(it.position - Prefs.rewindSecs * 1000) }
        }
        binding.butRev.setOnLongClickListener {
            SkipPrefDialog.showSkipPreference(context, SkipPrefDialog.SkipDirection.SKIP_REWIND, binding.txtvRev)
            true
        }
        binding.butPlay.setOnClickListener {
            controller()?.let {
                it.init()
                it.playPause()
            }
        }
        binding.butFF.setOnClickListener {
            controller()?.let { it.seekTo(it.position + Prefs.fastForwardSecs * 1000) }
        }
        binding.butFF.setOnLongClickListener {
            SkipPrefDialog.showSkipPreference(context, SkipPrefDialog.SkipDirection.SKIP_FORWARD, binding.txtvFF)
            true
        }
        binding.butPrev.setOnClickListener { controller()?.skipToPrevious() }
        binding.butSkip.setOnClickListener {
            IntentUtils.sendLocalBroadcast(context, PlaybackService.ACTION_SKIP_CURRENT_EPISODE)
        }
    }

    /** The skip lengths can be changed from elsewhere (settings, the mini player's long press). */
    fun showSkipLengths() {
        val numbers = NumberFormat.getInstance()
        binding.txtvRev.text = numbers.format(Prefs.rewindSecs.toLong())
        binding.txtvFF.text = numbers.format(Prefs.fastForwardSecs.toLong())
    }

    fun showPlayButton(showPlay: Boolean) {
        binding.butPlay.setIsShowPlay(showPlay)
    }

    /** Shows [media]: its length and position, its markers on the bar and its chapter. */
    fun show(media: Playable) {
        this.media = media
        shownDuration = controller()?.duration ?: media.duration
        // the player's position, not the one last saved to the database (a reloaded copy lags)
        val position = controller()?.position?.takeIf { it >= 0 } ?: media.position
        showPosition(PlaybackPositionEvent(position, media.duration))
        markers.load(media)
        showChapter(ChapterUtils.getCurrentChapterIndex(media, position), force = true)
    }

    fun showPosition(event: PlaybackPositionEvent) {
        val controller = controller() ?: return
        if (event.position == PlaybackService.INVALID_TIME || event.duration == PlaybackService.INVALID_TIME) {
            Log.w(TAG, "position update with an invalid time")
            return
        }
        val converter = TimeSpeedConverter(controller.currentPlaybackSpeedMultiplier)
        val position = converter.convert(event.position)
        val duration = converter.convert(event.duration)
        val remaining = converter.convert((event.duration - event.position).coerceAtLeast(0))
        binding.txtvPosition.text = Converter.getDurationStringLong(position)
        binding.txtvLength.text = if (Prefs.shouldShowRemainingTime()) {
            (if (remaining > 0) "-" else "") + Converter.getDurationStringLong(remaining)
        } else {
            Converter.getDurationStringLong(duration)
        }
        if (!binding.sbPosition.isPressed && event.duration > 0) {
            val progress = event.position.toFloat() / event.duration
            binding.sbPosition.progress = (progress * binding.sbPosition.max).toInt()
        }
        showChapter(ChapterUtils.getCurrentChapterIndex(media, event.position), force = false)
    }

    fun showBuffering(event: BufferUpdateEvent) {
        when {
            event.hasStarted() -> binding.progLoading.visibility = View.VISIBLE
            event.hasEnded() -> binding.progLoading.visibility = View.GONE
            controller()?.isStreaming == true ->
                binding.sbPosition.secondaryProgress = (event.progress * binding.sbPosition.max).toInt()
            else -> binding.sbPosition.secondaryProgress = 0
        }
    }

    /** The controller was released: no buffering updates will arrive, so the ring must not stay. */
    fun stop() {
        binding.progLoading.visibility = View.GONE
        markers.dispose()
    }

    /**
     * The chapter row: "3 · title" between the two arrows. It is there for every episode with
     * chapters, also while they are still being read from the file, and gone for the others.
     */
    private fun showChapter(index: Int, force: Boolean) {
        val media = this.media
        val chapters = media?.chapters
        val expected = chapters?.isNotEmpty() ?: ((media as? FeedMedia)?.item?.hasChapters() == true)
        binding.chapterRow.visibility = if (expected) View.VISIBLE else View.GONE
        if (!force && index == currentChapterIndex) {
            return
        }
        currentChapterIndex = index
        if (chapters == null || index < 0 || index >= chapters.size) {
            binding.txtvChapter.text = if (expected) fragment.getString(R.string.chapters_label) else ""
            setChapterButtonEnabled(binding.butPrevChapter, false)
            // before the first chapter starts, the next one is still a place to go
            setChapterButtonEnabled(binding.butNextChapter, !chapters.isNullOrEmpty() && index < 0)
            return
        }
        val title = chapters[index].title
        binding.txtvChapter.text = if (title.isNullOrBlank()) {
            NumberFormat.getInstance().format((index + 1).toLong())
        } else {
            fragment.getString(R.string.player_chapter_label, index + 1, title)
        }
        setChapterButtonEnabled(binding.butPrevChapter, true)
        setChapterButtonEnabled(binding.butNextChapter, index + 1 < chapters.size)
    }

    private fun setChapterButtonEnabled(button: View, enabled: Boolean) {
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    /**
     * Back to the start of the chapter, or to the chapter before it when this one has only just
     * begun (within ten seconds of listening).
     */
    private fun seekToPrevChapter() {
        val controller = controller() ?: return
        val chapters = media?.chapters ?: return
        val index = currentChapterIndex
        if (index < 0 || index >= chapters.size) {
            return
        }
        val start = chapters[index].start
        when {
            index < 1 -> controller.seekTo(0)
            controller.position - RESTART_WINDOW_MS * controller.currentPlaybackSpeedMultiplier < start ->
                controller.seekTo(chapters[index - 1].start.toInt())
            else -> controller.seekTo(start.toInt())
        }
    }

    private fun seekToNextChapter() {
        val controller = controller() ?: return
        val chapters = media?.chapters ?: return
        // -1 is the stretch before the first chapter, whose next chapter is the first
        val next = currentChapterIndex.coerceAtLeast(-1) + 1
        if (next >= chapters.size) {
            return
        }
        controller.seekTo(chapters[next].start.toInt())
    }

    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
        val controller = controller() ?: return
        val media = this.media
        if (!fromUser) {
            if (shownDuration != controller.duration && media != null) {
                // the real length only became known after playback started
                shownDuration = controller.duration
                markers.load(media)
            }
            return
        }
        val fraction = progress / seekBar.max.toFloat()
        var position = (fraction * controller.duration).toInt()
        val chapters = media?.chapters
        val chapterIndex = ChapterUtils.getCurrentChapterIndex(media, position)
        val hasChapter = chapters != null && chapterIndex > -1 && chapterIndex < chapters.size
        if (!seekBar.isPressed) {
            // Moved with the keyboard or an accessibility action: no onStopTrackingTouch follows,
            // so seek here, chapter by chapter where the step crosses into another chapter.
            if (chapters != null && hasChapter && currentChapterIndex != chapterIndex) {
                position = chapters[chapterIndex].start.toInt()
                showChapter(chapterIndex, force = false)
            }
            controller.seekTo(position)
        }
        if (chapters != null && hasChapter) {
            seekBubbleText.text = fragment.getString(
                R.string.player_seek_bubble_chapter, chapters[chapterIndex].title.orEmpty(), shownTime(position)
            )
        } else {
            seekBubbleText.text = shownTime(position)
        }
    }

    private fun shownTime(position: Int): String {
        val speed = controller()?.currentPlaybackSpeedMultiplier ?: 1f
        return Converter.getDurationStringLong(TimeSpeedConverter(speed).convert(position))
    }

    override fun onStartTrackingTouch(seekBar: SeekBar) {
        seekBubble.scaleX = BUBBLE_SMALL
        seekBubble.scaleY = BUBBLE_SMALL
        seekBubble.animate()
            .setInterpolator(FastOutSlowInInterpolator())
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(BUBBLE_ANIMATION_MS)
            .start()
    }

    override fun onStopTrackingTouch(seekBar: SeekBar) {
        controller()?.let { controller ->
            val fraction = seekBar.progress / seekBar.max.toFloat()
            controller.seekTo((fraction * controller.duration).toInt())
        }
        seekBubble.scaleX = 1f
        seekBubble.scaleY = 1f
        seekBubble.animate()
            .setInterpolator(FastOutSlowInInterpolator())
            .alpha(0f).scaleX(BUBBLE_SMALL).scaleY(BUBBLE_SMALL)
            .setDuration(BUBBLE_ANIMATION_MS)
            .start()
    }

    private companion object {
        const val TAG = "PlayerDock"
        const val NO_CHAPTER = -1
        const val DISABLED_ALPHA = 0.38f
        const val RESTART_WINDOW_MS = 10_000
        const val BUBBLE_SMALL = 0.8f
        const val BUBBLE_ANIMATION_MS = 200L
    }
}
