package dev.russell.yagi.common.common.prefs.supportv7

import dev.russell.yagi.common.R
import android.content.Context
import android.util.AttributeSet
import androidx.preference.CheckBoxPreference

/**
 * A settings row with a Material 3 switch at the end. The rows that name a layout
 * (list_item_view_switch*.xml) carry the switch themselves; the widget layout is for rows that
 * only have a widget frame.
 *
 * @author Aidan Follestad (afollestad)
 */
class ATESwitchPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = -1,
    defStyleRes: Int = -1
) :
    CheckBoxPreference(context, attrs, defStyleAttr, defStyleRes) {

    init {
        widgetLayoutResource = R.layout.ate_preference_switch_support
    }
}
