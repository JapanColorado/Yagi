package dev.russell.yagi.activity.main

import android.content.res.Configuration
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.fragment.AudioPlayerFragment
import dev.russell.yagi.common.extensions.setLightStatusBarAuto
import dev.russell.yagi.common.extensions.setNavigationBarColor
import dev.russell.yagi.fragment.player.PlayerColors
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentContainerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetBehavior.BottomSheetCallback
import com.google.android.material.snackbar.Snackbar

/**
 * Owns the mini/full player bottom sheet of MainActivity: the [BottomSheetBehavior] over the
 * audio player fragment, its [BottomSheetCallback] (which tells the player how far the sheet is
 * open and pushes the collapsed/expanded system-bar colours), the margin bookkeeping that keeps
 * the main content clear of the mini player, and the snackbars that have to be anchored above
 * the sheet. Everything here is view/state manipulation on the
 * activity it is constructed with; it owns no fragments and starts no work of its own.
 *
 * [backCallback] collapses the sheet on back and is enabled only while the sheet is expanded.
 * MainActivity registers it.
 */
internal class MainPlayerSheet(
    private val activity: AppCompatActivity,
    /**
     * The navigation bar when it lies along the bottom, null for the landscape rail. The closed
     * sheet shows the mini player directly above it and slides over it as it opens.
     */
    private val bottomBar: View?
) {
    /** Unused by the callback, but [BottomSheetCallback] does not accept a null view. */
    private val anyView: View = activity.findViewById(R.id.audioplayerFragment)
    private val miniPlayerHeight =
        activity.resources.getDimension(R.dimen.external_player_height).toInt()
    private var playerVisible = false

    val bottomSheet: BottomSheetBehavior<View> =
        BottomSheetBehavior.from(activity.findViewById<View>(R.id.audioplayerFragment))

    val backCallback: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            collapse()
        }
    }

    private val bottomSheetCallback: BottomSheetCallback = object : BottomSheetCallback() {
        /**
         * Called when the state changes
         * @param view
         * @param state
         */
        override fun onStateChanged(view: View, state: Int) {
            syncBackCallback()
            if (state == BottomSheetBehavior.STATE_COLLAPSED) {
                onSlide(view, 0.0f)
                MainActivity.onPanelCollapsed(activity)
            } else if (state == BottomSheetBehavior.STATE_EXPANDED) {
                onSlide(view, 1.0f)
                onPanelExpanded()
            }
        }

        /**
         * Called while sliding
         * @param view
         * @param slideOffset
         */
        override fun onSlide(view: View, slideOffset: Float) {
            // the bar leaves downwards as the sheet comes up over it
            bottomBar?.let { it.translationY = it.height * slideOffset.coerceIn(0f, 1f) }
            val audioPlayer = activity.supportFragmentManager
                .findFragmentByTag(AudioPlayerFragment.TAG) as AudioPlayerFragment? ?: return
            audioPlayer.onSheetSlide(slideOffset)
        }
    }

    init {
        bottomSheet.setPeekHeight(miniPlayerHeight)
        // The bar's height is only known once it has its insets; everything hangs off it.
        bottomBar?.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                layoutAroundBar()
            }
        }
        bottomSheet.setHideable(false)
        bottomSheet.setBottomSheetCallback(bottomSheetCallback)
        syncBackCallback()
    }

    /**
     * Enable [backCallback] exactly while the sheet is expanded. [BottomSheetBehavior.setState]
     * before layout and state restore change the state without calling [bottomSheetCallback],
     * so those paths sync explicitly.
     */
    private fun syncBackCallback() {
        backCallback.isEnabled = bottomSheet.state == BottomSheetBehavior.STATE_EXPANDED
    }

    /**
     * The open player covers the screen: the status bar icons follow its surface colour and the
     * navigation bar takes the colour of its control dock. [MainActivity.onPanelCollapsed] puts
     * the screen underneath back in charge.
     */
    private fun onPanelExpanded() {
        activity.setLightStatusBarAuto()
        activity.setNavigationBarColor(PlayerColors.panel(activity))
    }

    /** Re-run the expanded layout after a configuration change restored an expanded sheet. */
    fun onRestoreInstanceState() {
        syncBackCallback()
        if (bottomSheet.state == BottomSheetBehavior.STATE_EXPANDED) {
            //re-open
            bottomSheetCallback.onSlide(anyView, 1.0f)
        }
    }

    /** Expand the sheet, e.g. because an intent asked for the player. */
    fun expand() {
        bottomSheet.state = BottomSheetBehavior.STATE_EXPANDED
        bottomSheetCallback.onSlide(anyView, 1.0f)
        syncBackCallback()
    }

    fun collapse() {
        bottomSheet.setState(BottomSheetBehavior.STATE_COLLAPSED)
        syncBackCallback()
    }

    fun setPlayerVisible(visible: Boolean) {
        if (visible) {
            //the first argument is unused but must not be null, so anything is passed
            bottomSheetCallback.onStateChanged(anyView, bottomSheet.state) // Update toolbar visibility
        } else {
            bottomSheet.setState(BottomSheetBehavior.STATE_COLLAPSED)
            syncBackCallback()
        }

        playerVisible = visible
        activity.findViewById<View>(R.id.audioplayerFragment).visibility =
            if (visible) View.VISIBLE else View.GONE
        layoutAroundBar()
    }

    /**
     * The closed sheet peeks out by the mini player plus the bar underneath it, and the page ends
     * where the lowest of them begins.
     */
    private fun layoutAroundBar() {
        val barHeight = bottomBar?.height ?: 0
        bottomSheet.setPeekHeight(miniPlayerHeight + barHeight)
        val mainView = activity.findViewById<FragmentContainerView>(R.id.main_view)
        val params = mainView.layoutParams as MarginLayoutParams
        val margin = barHeight + if (playerVisible) miniPlayerHeight else 0
        if (params.bottomMargin != margin) {
            params.bottomMargin = margin
            mainView.layoutParams = params
        }
    }

    /**
     * Show a snackbar above the player
     * @param text
     * @param duration
     * @return
     */
    fun showSnackbarAbovePlayer(text: CharSequence?, duration: Int): Snackbar {
        val message = text ?: ""
        val s: Snackbar
        if (bottomSheet.state == BottomSheetBehavior.STATE_COLLAPSED) {
            s = Snackbar.make(activity.findViewById(R.id.main_view), message, duration)
            if (activity.findViewById<View>(R.id.audioplayerFragment).visibility == View.VISIBLE) {
                s.anchorView = activity.findViewById(R.id.audioplayerFragment)
            } else if (bottomBar != null) {
                s.anchorView = bottomBar
            }
        } else {
            s = Snackbar.make(activity.findViewById(android.R.id.content), message, duration)
            // above the dock, so it does not cover the transport and tool rows (the ad-skip Undo
            // stays up for 10 s); in landscape the dock is a column beside the pages, so not there
            val portrait = activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            activity.findViewById<View>(R.id.player_dock)?.takeIf { portrait && it.isShown }
                ?.let { s.anchorView = it }
        }
        s.show()
        return s
    }
}
