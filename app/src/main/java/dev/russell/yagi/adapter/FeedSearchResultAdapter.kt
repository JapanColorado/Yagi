package dev.russell.yagi.adapter

import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.fragment.FeedItemlistFragment
import dev.russell.yagi.model.feed.Feed
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import java.lang.ref.WeakReference

/** The podcasts a search found, as a grid of covers with their titles beneath. */
class FeedSearchResultAdapter(mainActivity: MainActivity) :
    RecyclerView.Adapter<FeedSearchResultAdapter.Holder>() {
    private val mainActivityRef: WeakReference<MainActivity>
    private val data: MutableList<Feed> = ArrayList()
    fun updateData(newData: List<Feed>?) {
        data.clear()
        data.addAll(newData ?: emptyList())
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val convertView = LayoutInflater.from(parent.context)
            .inflate(R.layout.searchlist_item_feed, parent, false)
        return Holder(convertView)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val podcast = data[position]
        holder.itemView.contentDescription = podcast.title
        holder.title.text = podcast.title
        holder.itemView.setOnClickListener { v: View? ->
            // The activity can be gone by the time a queued click is delivered.
            mainActivityRef.get()
                ?.loadChildFragment(FeedItemlistFragment.newInstance(podcast.id))
        }
        val mainActivity = mainActivityRef.get() ?: return
        Glide.with(mainActivity)
            .load(podcast.imageUrl)
            .apply(
                RequestOptions()
                    .centerCrop()
                    .dontAnimate()
            )
            .into(holder.imageView)
    }

    override fun getItemId(position: Int): Long {
        return data[position].id
    }

    override fun getItemCount(): Int {
        return data.size
    }

    class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val imageView: ImageView = itemView.findViewById(R.id.discovery_cover)
        val title: TextView = itemView.findViewById(R.id.discovery_title)
    }

    init {
        mainActivityRef = WeakReference(mainActivity)
    }
}