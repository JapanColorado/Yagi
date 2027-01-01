package dev.russell.yagi.fragment.player

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.common.extensions.textColorPrimary
import dev.russell.yagi.common.extensions.textColorSecondary
import dev.russell.yagi.common.util.TopSnackbarUtil
import dev.russell.yagi.core.feed.util.PlaybackSpeedUtils
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.core.util.TimeSpeedConverter
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.PlayerDockBinding
import dev.russell.yagi.dialog.AdSegmentsDialog
import dev.russell.yagi.dialog.BookmarkNoteDialog
import dev.russell.yagi.dialog.PlaySpeedDialog
import dev.russell.yagi.dialog.PlaybackControlsDialog
import dev.russell.yagi.dialog.SleepTimerDialog
import dev.russell.yagi.event.playback.SleepTimerMode
import dev.russell.yagi.event.playback.SleepTimerUpdatedEvent
import dev.russell.yagi.model.feed.AdSegment
import dev.russell.yagi.model.feed.Bookmark
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.FeedMedia
import dev.russell.yagi.model.playback.Playable
import java.text.DecimalFormat
import java.util.Locale

/**
 * The labelled tool row at the bottom of the player's dock:
 *
 * - **Speed** shows the speed itself and opens the speed sheet.
 * - **Sleep** opens the sleep timer and shows the time left while it runs.
 * - **Effects** opens the audio effects (voice, volume leveling, skip silence, mono, detect ads).
 * - **Bookmark** bookmarks this moment; a long press asks for a note first.
 * - **Ads** opens the episode's ad segments and shows how many are drawn on the position bar. A
 *   long press (or "Mark ad start" in the overflow menu) marks where an ad starts by hand; the
 *   tool then reads "End ad" until it is tapped again at the end of the ad.
 *
 * Tools that do not apply to what is playing are dimmed, never hidden.
 */
internal class PlayerTools(
    private val fragment: Fragment,
    private val binding: PlayerDockBinding,
    private val controller: () -> PlaybackController?,
    /** The ad mark was set or cleared, so the menu entry has to be renamed. */
    private val onAdMarkChanged: () -> Unit,
) {
    private var media: Playable? = null
    private var adSegmentCount = 0

    /** Where the user said an ad starts, until they mark its end. */
    private var pendingAdStartMs = NO_PENDING_AD_START

    private var sleepTimerShownMinutes = SLEEP_TIMER_IDLE
    private var sleepTimerShownMode: SleepTimerMode? = null

    val isAdMarkPending: Boolean
        get() = pendingAdStartMs != NO_PENDING_AD_START

    init {
        binding.toolSpeed.setOnClickListener {
            PlaySpeedDialog().show(fragment.childFragmentManager, null)
        }
        binding.toolSleep.setOnClickListener {
            SleepTimerDialog().show(fragment.childFragmentManager, "SleepTimerDialog")
        }
        binding.toolEffects.setOnClickListener {
            PlaybackControlsDialog.newInstance(shownItem()?.feedId ?: 0)
                .show(fragment.childFragmentManager, "playback_controls")
        }
        binding.toolBookmark.setOnClickListener { addBookmark(withNote = false) }
        binding.toolBookmark.setOnLongClickListener {
            addBookmark(withNote = true)
            true
        }
        ViewCompat.replaceAccessibilityAction(
            binding.toolBookmark, AccessibilityActionCompat.ACTION_LONG_CLICK,
            fragment.getString(R.string.bookmark_add_note), null
        )
        binding.toolAds.setOnClickListener {
            if (isAdMarkPending) markAd() else showAdSegments()
        }
        binding.toolAds.setOnLongClickListener {
            markAd()
            true
        }
        showAds()
    }

    fun restoreState(state: Bundle?) {
        pendingAdStartMs = state?.getLong(KEY_PENDING_AD_START, NO_PENDING_AD_START) ?: NO_PENDING_AD_START
    }

    fun saveState(state: Bundle) {
        state.putLong(KEY_PENDING_AD_START, pendingAdStartMs)
    }

    fun show(media: Playable) {
        val before = shownItem()?.id
        this.media = media
        if (before != null && before != shownItem()?.id) {
            // a mark belongs to the episode it was set in
            pendingAdStartMs = NO_PENDING_AD_START
            onAdMarkChanged()
        }
        showSpeed(PlaybackSpeedUtils.getCurrentPlaybackSpeed(media))
        showAds()
        val isEpisode = shownItem() != null
        setToolEnabled(binding.toolBookmark, isEpisode)
        setToolEnabled(binding.toolAds, isEpisode)
        // The timer events are not sticky, so the tool learns the current state here.
        controller()?.let { showSleepTimer(it.sleepTimerActive(), it.sleepTimerTimeLeft, it.sleepTimerMode) }
    }

    fun showSpeed(speed: Float) {
        val value = fragment.getString(R.string.player_speed_value, DecimalFormat("0.0#").format(speed.toDouble()))
        binding.txtvPlaybackSpeed.text = value
        // the value is not read on its own (importantForAccessibility="no"), so say it here
        binding.toolSpeed.contentDescription = fragment.getString(R.string.playback_speed) + ", " + value
    }

    fun showAdSegmentCount(count: Int) {
        adSegmentCount = count
        showAds()
    }

    private fun shownItem(): FeedItem? = (media as? FeedMedia)?.item

    private fun setToolEnabled(tool: View, enabled: Boolean) {
        tool.isEnabled = enabled
        tool.alpha = if (enabled) 1f else DISABLED_ALPHA
    }

    // ----- sleep timer -----

    fun onSleepTimerUpdate(event: SleepTimerUpdatedEvent) {
        showSleepTimer(!event.isCancelled && !event.isOver, event.timeLeft, event.mode)
    }

    /**
     * Idle: the moon over "Sleep". Running: the moon in the accent colour over the time left. For
     * "end of episode" / "end of chapter" that is the wall-clock time to that point (already
     * divided by the speed); "--:--" while it is unknown.
     */
    private fun showSleepTimer(active: Boolean, timeLeftMs: Long, mode: SleepTimerMode?) {
        val context = fragment.context ?: return
        val unknown = timeLeftMs == SleepTimerUpdatedEvent.TIME_LEFT_UNKNOWN
                && mode != null && mode != SleepTimerMode.DURATION
        if (!active || (timeLeftMs <= 0 && !unknown)) {
            if (sleepTimerShownMinutes != SLEEP_TIMER_IDLE) {
                sleepTimerShownMinutes = SLEEP_TIMER_IDLE
                sleepTimerShownMode = null
                binding.toolSleep.contentDescription = fragment.getString(R.string.sleep_timer_label)
            }
            binding.txtvSleep.setText(R.string.player_tool_sleep)
            binding.txtvSleep.setTextColor(context.textColorSecondary())
            ImageViewCompat.setImageTintList(binding.imgSleep, ColorStateList.valueOf(context.textColorPrimary()))
            return
        }
        val minutes = if (unknown) SLEEP_TIMER_UNKNOWN else (timeLeftMs + MINUTE_MS - 1) / MINUTE_MS
        if (minutes != sleepTimerShownMinutes || mode != sleepTimerShownMode) {
            // TalkBack is only told when the whole minutes change, not every second
            sleepTimerShownMinutes = minutes
            sleepTimerShownMode = mode
            val description = StringBuilder(fragment.getString(R.string.sleep_timer_label))
            if (mode == SleepTimerMode.END_OF_EPISODE) {
                description.append(", ").append(fragment.getString(R.string.sleep_timer_stops_end_of_episode))
            } else if (mode == SleepTimerMode.END_OF_CHAPTER) {
                description.append(", ").append(fragment.getString(R.string.sleep_timer_stops_end_of_chapter))
            }
            if (!unknown) {
                description.append(", ").append(
                    fragment.resources.getQuantityString(
                        R.plurals.time_minutes_quantified, minutes.toInt(), minutes.toInt()
                    )
                )
            }
            binding.toolSleep.contentDescription = description
        }
        val accent = PlayerColors.accent(context)
        binding.txtvSleep.text = if (unknown) "--:--" else formatSleepTimeLeft(timeLeftMs)
        binding.txtvSleep.setTextColor(accent)
        ImageViewCompat.setImageTintList(binding.imgSleep, ColorStateList.valueOf(accent))
    }

    /** Remaining time as mm:ss, or h:mm:ss from an hour up, rounded up to the next second. */
    private fun formatSleepTimeLeft(timeLeftMs: Long): String {
        val seconds = (timeLeftMs + 999) / 1000
        val hours = seconds / 3600
        val minutes = seconds % 3600 / 60
        val rest = seconds % 60
        return if (hours > 0) {
            String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, rest)
        } else {
            String.format(Locale.getDefault(), "%02d:%02d", minutes, rest)
        }
    }

    // ----- ads -----

    private fun showAdSegments() {
        val item = shownItem() ?: return
        AdSegmentsDialog.newInstance(item.id).show(fragment.childFragmentManager, AdSegmentsDialog.TAG)
    }

    /** The first call remembers where the ad starts, the second one stores the segment. */
    fun markAd() {
        val controller = controller() ?: return
        val item = shownItem() ?: return
        if (!isAdMarkPending) {
            pendingAdStartMs = controller.position.toLong()
            val shownStart = TimeSpeedConverter(controller.currentPlaybackSpeedMultiplier)
                .convert(pendingAdStartMs.toInt())
            showShortMessage(
                fragment.getString(R.string.ad_mark_start_set, Converter.getDurationStringLong(shownStart))
            )
        } else {
            finishAdMark(item, controller.position.toLong())
        }
        showAds()
        onAdMarkChanged()
    }

    /**
     * Closes a hand-marked ad segment. The two marks may be set in either order, so they are
     * sorted here; a range under [MIN_MANUAL_AD_LENGTH_MS] is treated as a mis-tap and dropped.
     * Either way the pending mark is cleared.
     */
    private fun finishAdMark(item: FeedItem, end: Long) {
        val start = pendingAdStartMs
        pendingAdStartMs = NO_PENDING_AD_START
        val from = minOf(start, end)
        val to = maxOf(start, end)
        if (to - from < MIN_MANUAL_AD_LENGTH_MS) {
            showShortMessage(fragment.getString(R.string.ad_mark_too_short))
            return
        }
        DBWriter.addAdSegment(AdSegment(item.id, from, to, AdSegment.Source.MANUAL, 1f))
        showShortMessage(fragment.getString(R.string.ad_mark_saved))
    }

    private fun showAds() {
        val context = binding.root.context
        val pending = isAdMarkPending
        binding.imgAds.setImageResource(if (pending) R.drawable.ic_flag else R.drawable.ic_sound_waves)
        ImageViewCompat.setImageTintList(
            binding.imgAds,
            ColorStateList.valueOf(if (pending) PlayerColors.accent(context) else context.textColorPrimary())
        )
        binding.txtvAds.setTextColor(if (pending) PlayerColors.accent(context) else context.textColorSecondary())
        binding.txtvAds.text = when {
            pending -> fragment.getString(R.string.player_tool_end_ad)
            adSegmentCount > 0 -> fragment.getString(R.string.player_tool_ads_count, adSegmentCount)
            else -> fragment.getString(R.string.player_tool_ads)
        }
        // with the count the label shows ("Ads · 2")
        binding.toolAds.contentDescription = when {
            pending -> fragment.getString(R.string.mark_ad_end_label)
            adSegmentCount > 0 -> fragment.getString(R.string.ad_segments_title) + ", " + adSegmentCount
            else -> fragment.getString(R.string.ad_segments_title)
        }
        ViewCompat.replaceAccessibilityAction(
            binding.toolAds, AccessibilityActionCompat.ACTION_LONG_CLICK,
            fragment.getString(if (pending) R.string.mark_ad_end_label else R.string.mark_ad_start_label), null
        )
    }

    // ----- bookmarks -----

    /**
     * Bookmarks the position being played, at once or (with [withNote]) through the note dialog.
     * An instant bookmark offers "Add note" on its confirmation snackbar.
     */
    private fun addBookmark(withNote: Boolean) {
        val controller = controller() ?: return
        val context = fragment.context ?: return
        val itemId = (controller.media as? FeedMedia)?.itemId ?: 0
        if (itemId <= 0) {
            showShortMessage(fragment.getString(R.string.bookmark_unavailable))
            return
        }
        val position = controller.position.coerceAtLeast(0).toLong()
        if (withNote) {
            BookmarkNoteDialog.show(context, R.string.bookmark_add, position, null) { note ->
                DBWriter.addBookmark(Bookmark(itemId, position, note, System.currentTimeMillis()))
                showSnackbar(fragment.getString(R.string.bookmark_added), null)
            }
            return
        }
        val bookmark = Bookmark(itemId, position, null, System.currentTimeMillis())
        DBWriter.addBookmark(bookmark)
        showSnackbar(fragment.getString(R.string.bookmark_added)) {
            fragment.context?.let { ctx ->
                BookmarkNoteDialog.show(ctx, R.string.bookmark_add_note, position, null) { note ->
                    DBWriter.setBookmarkNote(bookmark, note)
                }
            }
        }
    }

    private fun showSnackbar(text: String, addNote: View.OnClickListener?) {
        val snackbar = showPlayerSnackbar(fragment, text) ?: return
        if (addNote != null) {
            snackbar.setAction(fragment.getString(R.string.bookmark_add_note), addNote)
        }
    }

    private fun showShortMessage(message: String) {
        TopSnackbarUtil.showSnack(fragment.activity, message, Toast.LENGTH_SHORT)
    }

    companion object {
        private const val KEY_PENDING_AD_START = "dev.russell.yagi.pendingAdStartMs"
        private const val NO_PENDING_AD_START = -1L

        /** A hand-marked ad shorter than this is a mis-tap. */
        private const val MIN_MANUAL_AD_LENGTH_MS = 2000L
        private const val SLEEP_TIMER_IDLE = -1L
        private const val SLEEP_TIMER_UNKNOWN = -2L
        private const val MINUTE_MS = 60_000L
        private const val DISABLED_ALPHA = 0.38f

        /**
         * A long snackbar from the player: above the player sheet in the main activity, on the
         * fragment's own view elsewhere (the lock screen). Null when the fragment has no view.
         */
        fun showPlayerSnackbar(fragment: Fragment, text: String, duration: Int = Snackbar.LENGTH_LONG): Snackbar? {
            if (!fragment.isAdded) {
                return null
            }
            val activity = fragment.activity
            if (activity is MainActivity) {
                return activity.showSnackbarAbovePlayer(text, duration)
            }
            val root = fragment.view ?: return null
            return Snackbar.make(root, text, duration).also { it.show() }
        }

        /**
         * How long the "Skipped an ad" snackbar offers Undo. Long enough to notice and reach;
         * rewinding into the skipped stretch undoes the skip too, for as long as the service
         * allows (PlaybackServiceAdSkipper.UNDO_WINDOW_MS).
         */
        const val AD_SKIPPED_SNACKBAR_MS = 10_000
    }
}
