package dev.russell.yagi.core.pref

import android.content.Context
import android.content.SharedPreferences
import dev.russell.yagi.core.pref.PrefsStore.getString
import dev.russell.yagi.core.pref.PrefsStore.prefs

/**
 * Owns the global ad auto-skip settings: the default on/off state (a feed can override it, see
 * `AdSkipUtils`), how sure the detector has to be before a segment is skipped (the "sensitivity"
 * list preference and the confidence threshold derived from it), how much of an ad plays before it
 * is skipped, whether a finished download queues an analysis run, and whether the player
 * announces a skip with a snackbar. It reads and writes through [PrefsStore]; [Prefs] exposes
 * every member of it unchanged.
 *
 * The feature is opt-in ([isAdSkipEnabled] defaults to false) because detection is heuristic.
 * The threshold only ever gates [dev.russell.yagi.model.feed.AdSegment.Source.DETECTED]
 * segments: chapter-derived and hand-marked ones are exact and always skip.
 *
 * The user's Anthropic API key (for transcript analysis by Claude) is kept in its own
 * [SharedPreferences] file, [CLAUDE_KEY_FILE], so that the settings backup and Android Auto
 * Backup can leave exactly that file out.
 */
internal object AdSkipPrefs {

    /** Name of the SharedPreferences file that holds only the Anthropic API key. */
    const val CLAUDE_KEY_FILE = "anthropic"

    private const val CLAUDE_KEY = "api_key"

    /** Require a very sure detection: only segments at 0.75 confidence or above are skipped. */
    const val SENSITIVITY_LOW = "low"

    /** The default: skip from 0.60 confidence upwards. */
    const val SENSITIVITY_MEDIUM = "medium"

    /** Skip eagerly, from 0.45 confidence upwards, accepting more false positives. */
    const val SENSITIVITY_HIGH = "high"

    /** Seconds of an ad that play before it is skipped, unless the user chose otherwise. */
    const val DEFAULT_DELAY_SECS = 3

    private const val MIN_CONFIDENCE_LOW = 0.75f
    private const val MIN_CONFIDENCE_MEDIUM = 0.60f
    private const val MIN_CONFIDENCE_HIGH = 0.45f

    var isAdSkipEnabled: Boolean
        get() = prefs.getBoolean(Prefs.PREF_AD_SKIP_ENABLED, false)
        set(enabled) {
            prefs.edit().putBoolean(Prefs.PREF_AD_SKIP_ENABLED, enabled).apply()
        }

    /** One of [SENSITIVITY_LOW], [SENSITIVITY_MEDIUM], [SENSITIVITY_HIGH]. */
    var adSkipSensitivity: String
        get() = getString(Prefs.PREF_AD_SKIP_SENSITIVITY, SENSITIVITY_MEDIUM)
        set(sensitivity) {
            prefs.edit().putString(Prefs.PREF_AD_SKIP_SENSITIVITY, sensitivity).apply()
        }

    /**
     * The lowest confidence a detected segment may have and still be skipped. An unknown stored
     * value reads as the medium threshold rather than throwing, so a hand-edited or migrated
     * preference cannot break playback.
     */
    val adSkipMinConfidence: Float
        get() = when (adSkipSensitivity) {
            SENSITIVITY_LOW -> MIN_CONFIDENCE_LOW
            SENSITIVITY_HIGH -> MIN_CONFIDENCE_HIGH
            else -> MIN_CONFIDENCE_MEDIUM
        }

    /**
     * How much of an ad plays before it is skipped, in milliseconds of the episode (so at double
     * speed it takes half as long). Stored in seconds, as the string a list preference writes;
     * an unusable stored value reads as the default. It only moves the start of a skip: where
     * the skip lands and which ads count as one break do not depend on it.
     */
    val adSkipDelayMs: Long
        get() {
            val secs = getString(Prefs.PREF_AD_SKIP_DELAY_SECS, DEFAULT_DELAY_SECS.toString())
                .toIntOrNull()?.takeIf { it >= 0 } ?: DEFAULT_DELAY_SECS
            return secs * 1000L
        }

    var isAdSkipAnalyzeOnDownload: Boolean
        get() = prefs.getBoolean(Prefs.PREF_AD_SKIP_ANALYZE_ON_DOWNLOAD, true)
        set(analyze) {
            prefs.edit().putBoolean(Prefs.PREF_AD_SKIP_ANALYZE_ON_DOWNLOAD, analyze).apply()
        }

    var isAdSkipShowSnackbar: Boolean
        get() = prefs.getBoolean(Prefs.PREF_AD_SKIP_SHOW_SNACKBAR, true)
        set(show) {
            prefs.edit().putBoolean(Prefs.PREF_AD_SKIP_SHOW_SNACKBAR, show).apply()
        }

    /**
     * Whether the audio analysis has completed for a media id. The result of an analysis is a
     * set of segments, and "none found" is indistinguishable from "never run" in that table, so
     * completion is remembered here. It only gates the analysis that playback of a downloaded
     * episode triggers; a fresh download and the "analyse this episode" action always run.
     *
     * The two writers of these string sets read, copy and store; they are synchronized because
     * several analysis workers can finish at the same time and one would drop the other's entry.
     */
    fun isAdAnalyzed(mediaId: Long): Boolean =
        prefs.getStringSet(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA, emptySet())
            ?.contains(mediaId.toString()) == true

    @Synchronized
    fun markAdAnalyzed(mediaId: Long) {
        val current = prefs.getStringSet(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA, emptySet())
            ?: emptySet()
        if (mediaId.toString() in current) {
            return
        }
        // getStringSet's result must never be mutated; write a fresh copy.
        val updated = HashSet(current)
        updated.add(mediaId.toString())
        prefs.edit().putStringSet(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA, updated).apply()
    }

    /**
     * Drops what is remembered about the analysis of media that no longer exist (their episodes
     * were removed), so that the two sets do not grow for as long as the app is installed.
     */
    @Synchronized
    fun forgetAdAnalysis(mediaIds: Collection<Long>) {
        if (mediaIds.isEmpty()) {
            return
        }
        val ids = mediaIds.mapTo(HashSet()) { it.toString() }
        val analyzed = prefs.getStringSet(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA, emptySet()) ?: emptySet()
        val transcripts = prefs.getStringSet(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED, emptySet())
            ?: emptySet()
        val keptAnalyzed = analyzed.filterTo(HashSet()) { it !in ids }
        val keptTranscripts = transcripts.filterTo(HashSet()) { it.substringBefore(':') !in ids }
        if (keptAnalyzed.size == analyzed.size && keptTranscripts.size == transcripts.size) {
            return
        }
        prefs.edit()
            .putStringSet(Prefs.PREF_AD_SKIP_ANALYZED_MEDIA, keptAnalyzed)
            .putStringSet(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED, keptTranscripts)
            .apply()
    }

    /** Whether transcripts (when a podcast publishes one) are searched for sponsor reads. */
    var isAdSkipUseTranscripts: Boolean
        get() = prefs.getBoolean(Prefs.PREF_AD_SKIP_USE_TRANSCRIPTS, true)
        set(use) {
            prefs.edit().putBoolean(Prefs.PREF_AD_SKIP_USE_TRANSCRIPTS, use).apply()
        }

    /**
     * Whether episodes without a usable published transcript are transcribed on the phone (with
     * a speech model downloaded on first use) so that their words can be read for ads too.
     * On by default: most podcasts publish no transcript, and their ads are mostly host reads
     * without music that only the words give away.
     */
    var isAdSkipOnDeviceTranscripts: Boolean
        get() = prefs.getBoolean(Prefs.PREF_AD_SKIP_ON_DEVICE_TRANSCRIPTS, true)
        set(transcribe) {
            prefs.edit().putBoolean(Prefs.PREF_AD_SKIP_ON_DEVICE_TRANSCRIPTS, transcribe).apply()
        }

    /**
     * Whether the show's promotions of itself (memberships, merchandise, newsletters) are
     * skipped too. Off by default: unlike third-party ads, many listeners want to hear them.
     */
    var isAdSkipSelfPromo: Boolean
        get() = prefs.getBoolean(Prefs.PREF_AD_SKIP_SELF_PROMO, false)
        set(skip) {
            prefs.edit().putBoolean(Prefs.PREF_AD_SKIP_SELF_PROMO, skip).apply()
        }

    private val claudeKeyPrefs: SharedPreferences
        get() = PrefsStore.context.getSharedPreferences(CLAUDE_KEY_FILE, Context.MODE_PRIVATE)

    /** The stored Anthropic API key, trimmed, or null when none (or only blanks) is stored. */
    fun getClaudeApiKey(): String? =
        claudeKeyPrefs.getString(CLAUDE_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }

    /** Stores the Anthropic API key (trimmed); null or blank removes it. */
    fun setClaudeApiKey(key: String?) {
        val trimmed = key?.trim()
        val editor = claudeKeyPrefs.edit()
        if (trimmed.isNullOrEmpty()) {
            editor.remove(CLAUDE_KEY)
        } else {
            editor.putString(CLAUDE_KEY, trimmed)
        }
        editor.apply()
    }

    fun hasClaudeApiKey(): Boolean = getClaudeApiKey() != null

    /**
     * How the transcript of a media id was last analysed for ads (the method string is the
     * caller's, e.g. which detector ran), or null when it never was. Entries are stored as
     * `"<mediaId>:<method>"` in one string set.
     */
    fun getTranscriptAdMethod(mediaId: Long): String? {
        val prefix = "$mediaId:"
        return prefs.getStringSet(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED, emptySet())
            ?.firstOrNull { it.startsWith(prefix) }
            ?.substring(prefix.length)
    }

    /** Records how the transcript of a media id was analysed, replacing any earlier entry. */
    @Synchronized
    fun setTranscriptAdMethod(mediaId: Long, method: String) {
        val prefix = "$mediaId:"
        val entry = prefix + method
        val current = prefs.getStringSet(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED, emptySet())
            ?: emptySet()
        if (entry in current && current.count { it.startsWith(prefix) } == 1) {
            return
        }
        // getStringSet's result must never be mutated; write a fresh copy.
        val updated = HashSet<String>(current.size + 1)
        current.filterTo(updated) { !it.startsWith(prefix) }
        updated.add(entry)
        prefs.edit().putStringSet(Prefs.PREF_AD_SKIP_TRANSCRIPT_ANALYZED, updated).apply()
    }
}
