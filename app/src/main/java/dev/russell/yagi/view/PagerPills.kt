package dev.russell.yagi.view

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.viewpager2.widget.ViewPager2
import dev.russell.yagi.R

/**
 * The pages of a pager as a row of pills under the top bar (the current page filled), in place of
 * a tab strip: Downloads, Statistics, online search (layout/collapsing_pager_fragment.xml).
 */
object PagerPills {

    /** Fills [row] with one pill per label and keeps the selection in step with [pager]. */
    @JvmStatic
    fun bind(row: ViewGroup, pager: ViewPager2, @StringRes labels: List<Int>) {
        row.removeAllViews()
        val inflater = LayoutInflater.from(row.context)
        labels.forEachIndexed { position, label ->
            val pill = inflater.inflate(R.layout.yagi_pager_pill, row, false) as TextView
            pill.setText(label)
            pill.setOnClickListener { pager.setCurrentItem(position, true) }
            row.addView(pill)
        }
        select(row, pager.currentItem)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                select(row, position)
            }
        })
    }

    private fun select(row: ViewGroup, position: Int) {
        for (i in 0 until row.childCount) {
            row.getChildAt(i).isSelected = i == position
        }
    }
}
