package dev.russell.yagi.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.LayoutRes
import androidx.recyclerview.widget.RecyclerView

/** One fixed view as a list item: a header above a list in a ConcatAdapter (Discover). */
class StaticViewAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount(): Int = 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(view) {}.also { it.setIsRecyclable(false) }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
}

/** [count] loading placeholder rows ([layout], e.g. item_small_recyclerview_skeleton). */
class PlaceholderRowsAdapter(private val count: Int, @LayoutRes private val layout: Int) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount(): Int = count

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        object : RecyclerView.ViewHolder(
            LayoutInflater.from(parent.context).inflate(layout, parent, false)
        ) {}

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
}
