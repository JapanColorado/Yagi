package dev.russell.yagi.core.view

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import androidx.appcompat.widget.Toolbar
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.shape.MaterialShapeDrawable
import dev.russell.yagi.common.databinding.YagiTopBarBinding

/**
 * The top bar of every screen: one pinned toolbar with the screen's name at the start. It has the
 * page's colour and takes the panel colour once the content scrolls under it.
 */
class TopAppBarLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = com.google.android.material.R.attr.appBarLayoutStyle,
) : AppBarLayout(context, attrs, defStyleAttr) {
    private val binding = YagiTopBarBinding.inflate(LayoutInflater.from(context), this, true)

    init {
        isLiftOnScroll = true
        statusBarForeground = MaterialShapeDrawable.createWithElevationOverlay(context)
    }

    val toolbar: Toolbar
        get() = binding.toolbar

    var title: String
        get() = binding.toolbar.title?.toString().orEmpty()
        set(value) {
            binding.toolbar.title = value
        }
}
