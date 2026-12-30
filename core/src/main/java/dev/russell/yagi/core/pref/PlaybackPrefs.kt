package dev.russell.yagi.core.pref

import dev.russell.yagi.core.pref.PrefsStore.TAG
import dev.russell.yagi.core.pref.PrefsStore.getString
import dev.russell.yagi.core.pref.PrefsStore.prefs
import dev.russell.yagi.model.feed.Playlist
import dev.russell.yagi.model.feed.SortOrder
import dev.russell.yagi.model.playback.ClearVoiceLevel
import dev.russell.yagi.model.playback.MediaType
import dev.russell.yagi.model.playback.VolumeLeveling
import android.util.Log
import android.view.KeyEvent
import androidx.annotation.VisibleForTesting
import org.json.JSONArray
import org.json.JSONException
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Arrays
import java.util.Locale

/**
 * Owns how an episode plays: the audio and video speeds (and the speed chooser list), skip
 * silence, fast-forward / rewind step sizes, the headset, bluetooth, phone-call and audio-focus
 * behaviour, the hardware media button mapping, the "keep episode" rules, and the queue's
 * locked / keep-sorted state. It reads and writes through [PrefsStore]; [Prefs] exposes every
 * member of it unchanged.
 */
internal object PlaybackPrefs {

    private const val PREF_UNPAUSE_ON_BLUETOOTH_RECONNECT = "pref_play_when_bluetooth_reconnect"
    private const val PREF_FAVORITE_KEEPS_EPISODE = "pref_keeps_favorite_episodes"
    private const val PREF_PLAYBACK_SPEED_ARRAY = "pref_playback_speed_list"
    private const val PREF_RESUME_AFTER_CALL = "pref_replay_after_call"
    private const val PREF_TIME_RESPECTS_SPEED = "pref_respects_playbacktime_for_speed"
    private const val PREF_PLAYBACK_SPEED = "pref_globa_playback_speed"
    private const val PREF_VIDEO_PLAYBACK_SPEED = "pref_global_video_playback_speed"
    private const val PREF_FAST_FORWARD_SECS = "pref_global_fast_forward_secs"
    private const val PREF_REWIND_SECS = "pref_global_rewind_secs"
    private const val PREF_QUEUE_LOCKED = "pref_queue_Locked"

    val isPauseOnHeadsetDisconnect: Boolean
        get() = prefs.getBoolean(Prefs.PREF_PAUSE_ON_HEADSET_DISCONNECT, true)

    val isUnpauseOnHeadsetReconnect: Boolean
        get() = prefs.getBoolean(Prefs.PREF_UNPAUSE_ON_HEADSET_RECONNECT, true)

    val isUnpauseOnBluetoothReconnect: Boolean
        get() = prefs.getBoolean(PREF_UNPAUSE_ON_BLUETOOTH_RECONNECT, false)

    val hardwareForwardButton: Int
        get() = getString(
            Prefs.PREF_HARDWARE_FORWARD_BUTTON,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD.toString()
        ).toInt()

    val hardwarePreviousButton: Int
        get() = getString(
            Prefs.PREF_HARDWARE_PREVIOUS_BUTTON,
            KeyEvent.KEYCODE_MEDIA_REWIND.toString()
        ).toInt()

    /**
     * Set to true to enable Continuous Playback
     */
    @set:VisibleForTesting
    var isFollowQueue: Boolean
        get() = prefs.getBoolean(Prefs.PREF_FOLLOW_QUEUE, true)
        set(value) {
            prefs.edit().putBoolean(Prefs.PREF_FOLLOW_QUEUE, value).apply()
        }

    fun shouldSkipKeepEpisode(): Boolean {
        return prefs.getBoolean(Prefs.PREF_SKIP_KEEPS_EPISODE, true)
    }

    fun shouldFavoriteKeepEpisode(): Boolean {
        return prefs.getBoolean(PREF_FAVORITE_KEEPS_EPISODE, true)
    }

    val smartMarkAsPlayedSecs: Int
        get() = getString(Prefs.PREF_SMART_MARK_AS_PLAYED_SECS, "30").toInt()

    fun getPlaybackSpeed(mediaType: MediaType?): Float {
        return if (mediaType == MediaType.VIDEO) {
            videoPlaybackSpeed
        } else {
            audioPlaybackSpeed
        }
    }

    /**
     * Returns the global audio playback speed.
     * @return
     */
    private val audioPlaybackSpeed: Float
        get() = try {
            getString(PREF_PLAYBACK_SPEED, "1.00").toFloat()
        } catch (e: NumberFormatException) {
            Log.e(TAG, Log.getStackTraceString(e))
            setPlaybackSpeed(1.0f)
            1.0f
        }

    var isPlayVideoAsVideo: Boolean
        get() = getString(Prefs.PREF_VIDEO_EPISODES_AS, Prefs.VIDEO_EPISODES_AS_VIDEO) !=
            Prefs.VIDEO_EPISODES_AS_AUDIO
        set(asVideo) {
            prefs.edit()
                .putString(
                    Prefs.PREF_VIDEO_EPISODES_AS,
                    if (asVideo) Prefs.VIDEO_EPISODES_AS_VIDEO else Prefs.VIDEO_EPISODES_AS_AUDIO
                )
                .apply()
        }

    /**
     * Returns the global video playback speed.
     * @return
     */
    var videoPlaybackSpeed: Float
        get() = try {
            getString(PREF_VIDEO_PLAYBACK_SPEED, "1.00").toFloat()
        } catch (e: NumberFormatException) {
            Log.e(TAG, Log.getStackTraceString(e))
            videoPlaybackSpeed = 1.0f
            1.0f
        }
        set(speed) {
            prefs.edit()
                .putString(PREF_VIDEO_PLAYBACK_SPEED, speed.toString())
                .apply()
        }

    fun setPlaybackSpeed(speed: Float) {
        prefs.edit()
            .putString(PREF_PLAYBACK_SPEED, speed.toString())
            .apply()
    }

    var isSkipSilence: Boolean
        get() = prefs.getBoolean(Prefs.PREF_PLAYBACK_SKIP_SILENCE, false)
        set(skipSilence) {
            prefs.edit()
                .putBoolean(Prefs.PREF_PLAYBACK_SKIP_SILENCE, skipSilence)
                .apply()
        }

    var playbackSpeedArray: List<Float>
        get() = readPlaybackSpeedArray(prefs.getString(PREF_PLAYBACK_SPEED_ARRAY, null))
        set(speeds) {
            val format = DecimalFormatSymbols(Locale.US)
            format.decimalSeparator = '.'
            val speedFormat = DecimalFormat("0.0", format)
            val jsonArray = JSONArray()
            for (speed in speeds) {
                jsonArray.put(speedFormat.format(speed.toDouble()))
            }
            prefs.edit()
                .putString(PREF_PLAYBACK_SPEED_ARRAY, jsonArray.toString())
                .apply()
        }

    private fun readPlaybackSpeedArray(valueFromPrefs: String?): List<Float> {
        if (valueFromPrefs != null) {
            try {
                val jsonArray = JSONArray(valueFromPrefs)
                val selectedSpeeds: MutableList<Float> = ArrayList()
                for (i in 0 until jsonArray.length()) {
                    selectedSpeeds.add(jsonArray.getDouble(i).toFloat())
                }
                return selectedSpeeds
            } catch (e: JSONException) {
                // Falls through to the default speed list below; a corrupt preference value
                // should not stop the player from starting.
                Log.e(TAG, "Could not read playback speeds from the stored JSON array", e)
            }
        }
        // If this preference hasn't been set yet, return the default options
        return Arrays.asList(0.8f, 1.0f, 1.2f, 1.5f, 2.0f)
    }

    fun shouldPauseForFocusLoss(): Boolean {
        return prefs.getBoolean(Prefs.PREF_PAUSE_PLAYBACK_FOR_FOCUS_LOSS, true)
    }

    fun shouldResumeAfterCall(): Boolean {
        return prefs.getBoolean(PREF_RESUME_AFTER_CALL, true)
    }

    fun timeRespectsSpeed(): Boolean {
        return prefs.getBoolean(PREF_TIME_RESPECTS_SPEED, false)
    }

    var fastForwardSecs: Int
        get() = prefs.getInt(PREF_FAST_FORWARD_SECS, 30)
        set(secs) {
            prefs.edit()
                .putInt(PREF_FAST_FORWARD_SECS, secs)
                .apply()
        }

    var rewindSecs: Int
        get() = prefs.getInt(PREF_REWIND_SECS, 10)
        set(secs) {
            prefs.edit()
                .putInt(PREF_REWIND_SECS, secs)
                .apply()
        }

    /**
     * The queue and each playlist have a lock and a sort of their own. The queue keeps the plain
     * keys; the others have the playlist's id after them.
     */
    private fun keyOf(key: String, listId: Long): String =
        if (listId == Playlist.QUEUE_ID) key else "$key.$listId"

    /** Whether the list's order is locked: no dragging and no swiping. */
    fun isListLocked(listId: Long): Boolean = prefs.getBoolean(keyOf(PREF_QUEUE_LOCKED, listId), false)

    fun setListLocked(listId: Long, locked: Boolean) {
        prefs.edit().putBoolean(keyOf(PREF_QUEUE_LOCKED, listId), locked).apply()
    }

    /** Whether the list is sorted again by [getListSortOrder] whenever an episode joins it. */
    fun isListKeepSorted(listId: Long): Boolean =
        prefs.getBoolean(keyOf(Prefs.PREF_QUEUE_KEEP_SORTED, listId), false)

    fun setListKeepSorted(listId: Long, keepSorted: Boolean) {
        prefs.edit().putBoolean(keyOf(Prefs.PREF_QUEUE_KEEP_SORTED, listId), keepSorted).apply()
    }

    /** The sort last chosen for the list, whether or not it is kept sorted. */
    fun getListSortOrder(listId: Long): SortOrder = SortOrder.parseWithDefault(
        prefs.getString(keyOf(Prefs.PREF_QUEUE_KEEP_SORTED_ORDER, listId), "use-default"),
        SortOrder.DATE_NEW_OLD
    )

    fun setListSortOrder(listId: Long, sortOrder: SortOrder) {
        prefs.edit().putString(keyOf(Prefs.PREF_QUEUE_KEEP_SORTED_ORDER, listId), sortOrder.name).apply()
    }

    /** Drops the settings of a playlist that was deleted. */
    fun forgetList(listId: Long) {
        prefs.edit()
            .remove(keyOf(PREF_QUEUE_LOCKED, listId))
            .remove(keyOf(Prefs.PREF_QUEUE_KEEP_SORTED, listId))
            .remove(keyOf(Prefs.PREF_QUEUE_KEEP_SORTED_ORDER, listId))
            .apply()
    }

    fun stereoToMono(): Boolean {
        return prefs.getBoolean(Prefs.PREF_STEREO_TO_MONO, false)
    }

    fun stereoToMono(enable: Boolean) {
        prefs.edit()
            .putBoolean(Prefs.PREF_STEREO_TO_MONO, enable)
            .apply()
    }

    /**
     * The default Clear voice strength (a [ClearVoiceLevel]). Stored as a string because the
     * Settings screen edits it with a ListPreference.
     */
    fun clearVoiceLevel(): Int {
        val stored = prefs.getString(Prefs.PREF_CLEAR_VOICE, null)?.toIntOrNull() ?: ClearVoiceLevel.OFF
        return ClearVoiceLevel.sanitize(stored)
    }

    fun setClearVoiceLevel(level: Int) {
        prefs.edit()
            .putString(Prefs.PREF_CLEAR_VOICE, ClearVoiceLevel.sanitize(level).toString())
            .apply()
    }

    /**
     * The default Volume leveling mode (a [VolumeLeveling]). Stored as a string because the
     * Settings screen edits it with a ListPreference.
     */
    fun volumeLeveling(): Int {
        val stored = prefs.getString(Prefs.PREF_VOLUME_LEVELING, null)?.toIntOrNull() ?: VolumeLeveling.OFF
        return VolumeLeveling.sanitize(stored)
    }

    fun setVolumeLeveling(mode: Int) {
        prefs.edit()
            .putString(Prefs.PREF_VOLUME_LEVELING, VolumeLeveling.sanitize(mode).toString())
            .apply()
    }

    /**
     * Replaces the old "vocal enhancement" switch (a fixed-gain LoudnessEnhancer) with the Clear
     * voice strength: on becomes Light, unless a strength was already chosen. Idempotent: the old
     * key is removed once read.
     */
    fun migrateLoudnessToClearVoice() {
        if (!prefs.contains(Prefs.PREF_AUDIO_LOUDNESS_LEGACY)) {
            return
        }
        val wasOn = prefs.getBoolean(Prefs.PREF_AUDIO_LOUDNESS_LEGACY, false)
        val editor = prefs.edit().remove(Prefs.PREF_AUDIO_LOUDNESS_LEGACY)
        if (wasOn && !prefs.contains(Prefs.PREF_CLEAR_VOICE)) {
            editor.putString(Prefs.PREF_CLEAR_VOICE, ClearVoiceLevel.LIGHT.toString())
        }
        editor.apply()
    }
}
