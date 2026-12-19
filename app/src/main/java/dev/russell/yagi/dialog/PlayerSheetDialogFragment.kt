package dev.russell.yagi.dialog

import android.app.Dialog
import android.os.Bundle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/**
 * A bottom sheet opened from the player's tool row (speed, sleep timer, audio effects, ad
 * segments). It opens fully expanded and closes in one swipe, so its controls are never half
 * hidden behind a peek height, also in landscape and over the video player. The look (panel
 * colour, 28dp top corners) comes from the theme's `bottomSheetDialogTheme`; layouts start with a
 * drag handle and a `Widget.Yagi.SheetTitle`.
 */
open class PlayerSheetDialogFragment : BottomSheetDialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val dialog = super.onCreateDialog(savedInstanceState)
        (dialog as? BottomSheetDialog)?.behavior?.let { behavior ->
            behavior.skipCollapsed = true
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
        return dialog
    }
}
