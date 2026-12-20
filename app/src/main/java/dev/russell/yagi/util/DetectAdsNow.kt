package dev.russell.yagi.util

import android.content.Context
import androidx.annotation.WorkerThread
import dev.russell.yagi.core.adskip.AdAnalysisWorker
import dev.russell.yagi.core.adskip.TranscriptAdAnalysis
import dev.russell.yagi.model.feed.FeedItem

/**
 * "Detect ads now" in the Ad segments dialog. A downloaded episode gets the full analysis
 * through WorkManager, and so does a streamed one with a transcript to read (chapters and
 * transcript only); any other streamed one can only be matched against its chapter titles.
 */
object DetectAdsNow {

    /** What a tap started. */
    enum class Started {
        /** The analysis job, whose progress can be followed under [AdAnalysisWorker.workName]. */
        ANALYSIS,
        /** Only the chapter titles were matched (a streamed episode without a transcript). */
        CHAPTERS_ONLY,
        /** Nothing: the episode has no media. */
        NOTHING,
    }

    /** Touches the database, so call it off the main thread. */
    @JvmStatic
    @WorkerThread
    fun start(context: Context, item: FeedItem): Started {
        val media = item.media ?: return Started.NOTHING
        return if (media.isDownloaded
            || (item.hasTranscript() && TranscriptAdAnalysis.wantedMethod() != null)
        ) {
            AdAnalysisWorker.enqueue(context.applicationContext, media.id, true)
            Started.ANALYSIS
        } else {
            AdAnalysisWorker.applyChapterSegments(item)
            Started.CHAPTERS_ONLY
        }
    }
}
