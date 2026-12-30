package dev.russell.yagi.util

import android.content.Context
import dev.russell.yagi.R
import dev.russell.yagi.core.feed.util.PlaybackSpeedUtils
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.util.Converter
import dev.russell.yagi.model.feed.FeedItem

/** How long a list of episodes is, for the line under its name: "12 episodes · 9h 40m". */
object ListLength {

    /** The number of episodes and the time left to play in them, at their speed if that is a setting. */
    fun describe(context: Context, items: List<FeedItem>): String {
        val count = context.resources.getQuantityString(R.plurals.num_episodes, items.size, items.size)
        val respectsSpeed = Prefs.timeRespectsSpeed()
        val timeLeft = items.mapNotNull { it.media }.sumOf { media ->
            val speed = if (respectsSpeed) PlaybackSpeedUtils.getCurrentPlaybackSpeed(media) else 1f
            ((media.duration - media.position).coerceAtLeast(0) / speed).toLong()
        }
        return if (timeLeft == 0L) count else context.getString(
            R.string.player_dot_separated, count, Converter.getDurationStringLocalized(context, timeLeft)
        )
    }
}
