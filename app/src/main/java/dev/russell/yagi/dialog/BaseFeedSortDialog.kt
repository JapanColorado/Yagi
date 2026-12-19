package dev.russell.yagi.dialog

import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.common.views.ItemOffsetDecoration
import dev.russell.yagi.R
import dev.russell.yagi.model.feed.SortOrder
import dev.russell.yagi.model.feed.SortOrder.ASC_INDEX
import dev.russell.yagi.model.feed.SortOrder.DESC_INDEX
import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.beloo.widget.chipslayoutmanager.ChipsLayoutManager
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip

abstract class BaseFeedSortDialog(
    protected var context: Context,
    protected var lastSortOrder: SortOrder?,
) {
    private var sortItems: Array<String> = arrayOf()
    private var sortValues: Array<SortOrder> = arrayOf()
    var selectedIndex: Int = 0
    var isDesc = true
    private lateinit var adapter: OrderSelectionAdapter
    private lateinit var orderGroup: MaterialButtonToggleGroup
    fun openDialog() {

        sortItems = context.resources.getStringArray(R.array.feed_episodes_sort_options)
        val commonSortStringValues =
            context.resources.getStringArray(R.array.feed_episodes_sort_values)
        sortValues = SortOrder.valuesOf(commonSortStringValues)

        val inflater = LayoutInflater.from(context)
        val layout = inflater.inflate(R.layout.edit_feed_sort_dialog_layout, null, false)


        val orderGroup = layout.findViewById<MaterialButtonToggleGroup>(R.id.order_group)
        val recyclerView = layout.findViewById<RecyclerView>(R.id.orders)

        lastSortOrder?.run {
            selectedIndex = groupIndex
            isDesc = (code - ascBaseCode) == DESC_INDEX
        }
        orderGroup.check(if (!isDesc) R.id.asc_button else R.id.desc_button)
        this.orderGroup = orderGroup
        updateOrderGroupVisibility()

        //https://github.com/BelooS/ChipsLayoutManager
        val chipsLayoutManager = ChipsLayoutManager.newBuilder(context).build()
        recyclerView.layoutManager = chipsLayoutManager
        recyclerView.addItemDecoration(
            ItemOffsetDecoration(
                context,
                4
            )
        )
        adapter = OrderSelectionAdapter()
        adapter.setHasStableIds(true)
        recyclerView.adapter = adapter
        val dialog: AlertDialog.Builder = AccentMaterialDialog(
            context,
            R.style.MaterialAlertDialogTheme
        )
        dialog.setView(layout)
        dialog.setTitle(R.string.sort)
        dialog.setPositiveButton(android.R.string.ok) { d: DialogInterface?, input: Int ->
            val baseIndex =
                if (orderGroup.checkedButtonId == R.id.asc_button) ASC_INDEX else DESC_INDEX
            updateSort(sortValues[selectedIndex * 2 + baseIndex])
        }
        dialog.setNegativeButton(R.string.cancel_label, null)
            .show()

    }


    /** Random has no direction, so the ascending/descending toggle is hidden for it. */
    private fun updateOrderGroupVisibility() {
        orderGroup.visibility =
            if (selectedIndex == SortOrder.RANDOM.groupIndex) View.GONE else View.VISIBLE
    }

    protected abstract fun updateSort(sortOrder: SortOrder)

    inner class OrderSelectionAdapter : RecyclerView.Adapter<OrderSelectionAdapter.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            val entryView = inflater.inflate(R.layout.single_tag_chip, parent, false)
            return ViewHolder(entryView as Chip)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.chip.text = sortItems[position]
            holder.chip.isChecked = selectedIndex == position
            holder.chip.setOnClickListener {
                selectedIndex = position
                updateOrderGroupVisibility()
                notifyDataSetChanged()
            }
        }

        override fun getItemCount(): Int {
            return sortItems.size
        }

        override fun getItemId(position: Int): Long {
            return sortItems[position].hashCode().toLong()
        }

        inner class ViewHolder internal constructor(var chip: Chip) : RecyclerView.ViewHolder(
            chip
        )
    }

    companion object {
        const val TAG = "FeedsSortDialog"

    }
}