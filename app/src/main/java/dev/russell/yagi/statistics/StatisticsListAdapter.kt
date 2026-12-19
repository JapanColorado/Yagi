package dev.russell.yagi.statistics

import dev.russell.yagi.R
import dev.russell.yagi.core.glide.ApGlideSettings
import dev.russell.yagi.core.storage.StatisticsItem
import android.content.Context
import android.util.Pair
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.request.RequestOptions

/**
 * Parent Adapter for the playback and download statistics list.
 */
abstract class StatisticsListAdapter protected constructor(protected val context: Context) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var statisticsData: List<StatisticsItem> = emptyList()
    protected var pieChartData: StatisticsData? = null
    override fun getItemCount(): Int {
        return statisticsData.size + 1
    }

    override fun getItemViewType(position: Int): Int {
        return if (position == 0) TYPE_HEADER else TYPE_FEED
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(context)
        return if (viewType == TYPE_HEADER) {
            HeaderHolder(inflater.inflate(R.layout.statistics_listitem_total, parent, false))
        } else StatisticsHolder(inflater.inflate(R.layout.statistics_listitem, parent, false))
    }

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
        if (getItemViewType(position) == TYPE_HEADER) {
            val holder = h as HeaderHolder
            val pair = headerValue
            holder.totalTime1.text = listOf(pair.first, pair.second)
                .map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
            holder.totalTime2.text = headerCaption
        } else {
            val holder = h as StatisticsHolder
            val statsItem = statisticsData[position - 1]
            Glide.with(context)
                .load(statsItem.feed.imageUrl)
                .apply(
                    RequestOptions()
                        .diskCacheStrategy(ApGlideSettings.AP_DISK_CACHE_STRATEGY)
                        .transform(CenterCrop())
                        .dontAnimate()
                )
                .into(holder.image)
            holder.title.text = statsItem.feed.title
            onBindFeedViewHolder(holder, statsItem)
        }
    }

    fun update(statistics: List<StatisticsItem>) {
        statisticsData = statistics
        pieChartData = generateChartData(statistics)
        notifyDataSetChanged()
    }

    /** The summary card: the total time played and the period it covers. */
    internal class HeaderHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val totalTime1: TextView = itemView.findViewById(R.id.total_time1)
        val totalTime2: TextView = itemView.findViewById(R.id.total_time2)
    }

    class StatisticsHolder internal constructor(itemView: View) :
        RecyclerView.ViewHolder(itemView) {
        var image: ImageView
        var title: TextView
        var value: TextView

        init {
            image = itemView.findViewById(R.id.imgvCover)
            title = itemView.findViewById(R.id.txtvTitle)
            value = itemView.findViewById(R.id.txtvValue)
        }
    }

    protected abstract val headerCaption: String
    protected abstract val headerValue: Pair<String, String>
    protected abstract fun generateChartData(statisticsData: List<StatisticsItem>): StatisticsData
    protected abstract fun onBindFeedViewHolder(holder: StatisticsHolder, item: StatisticsItem)

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_FEED = 1
    }
}