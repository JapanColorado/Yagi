package dev.russell.yagi.dialog

import dev.russell.yagi.common.util.TopSnackbarUtil.showSnack
import dev.russell.yagi.common.views.ItemOffsetDecoration
import dev.russell.yagi.R
import dev.russell.yagi.core.feed.util.PlayableFeedPreferences
import dev.russell.yagi.core.feed.util.PlaybackSpeedUtils
import dev.russell.yagi.core.pref.Prefs
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.databinding.SpeedSelectDialogBinding
import dev.russell.yagi.event.playback.SpeedChangedEvent
import dev.russell.yagi.model.playback.MediaType
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.util.Consumer
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.*

/**
 * Speed sheet with the (global) list of speed presets as tiles; the preset in use is filled and a
 * long press removes one. Opened from the player it changes the
 * speed of what is playing, which for an episode of a subscribed podcast becomes that podcast's
 * own speed; while the podcast has one, a card offers "Reset to default" (follow the default
 * again) and "Set as default" (make this speed the default, then follow it). Opened with
 * [newGlobalDefaultInstance] from Settings it edits the global default speed instead and does not
 * touch the playing podcast's own speed.
 */
class PlaySpeedDialog : PlayerSheetDialogFragment() {
    private lateinit var adapter: SpeedSelectionAdapter
    private val speedFormat: DecimalFormat
    private var controller: PlaybackController? = null
    private val selectedSpeeds: MutableList<Float>

    /** The speed shown as in use; its preset tile is drawn selected. */
    private var currentSpeed = 0f
    private var _binding: SpeedSelectDialogBinding? = null
    private val uiHandler = Handler(Looper.getMainLooper())

    /** The slider also reports programmatic updates; those must not be stored as a user choice. */
    private var ignoreSliderChanges = false

    private val globalDefaultMode: Boolean
        get() = arguments?.getBoolean(ARG_GLOBAL_DEFAULT) == true

    override fun onStart() {
        super.onStart()
        if (globalDefaultMode) {
            return
        }
        val playbackController = object : PlaybackController(requireActivity()) {
            override fun loadMediaInfo() {
                showSpeedOfPlayingMedia()
            }
        }
        controller = playbackController
        playbackController.init()
        EventBus.getDefault().register(this)
        showSpeedOfPlayingMedia()
    }

    override fun onStop() {
        super.onStop()
        controller?.release()
        controller = null
        if (EventBus.getDefault().isRegistered(this)) {
            EventBus.getDefault().unregister(this)
        }
    }

    override fun onDestroyView() {
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroyView()
        _binding = null
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun updateSpeed(event: SpeedChangedEvent) {
        showSpeed(event.newSpeed)
        updateResetButton()
    }

    private fun showSpeed(speed: Float) {
        _binding?.let {
            ignoreSliderChanges = true
            try {
                it.speedSeekBar.updateSpeed(speed)
            } finally {
                ignoreSliderChanges = false
            }
        }
        showCurrentSpeed(speed)
    }

    /** The speed in use, large, and which preset tile (if any) is it. */
    private fun showCurrentSpeed(speed: Float) {
        currentSpeed = speed
        _binding?.currentSpeed?.text = getString(R.string.player_speed_value, speedFormat.format(speed.toDouble()))
        if (::adapter.isInitialized) {
            adapter.notifyDataSetChanged()
        }
    }

    /** Shows the configured speed of what is playing: its podcast's own speed or the default. */
    private fun showSpeedOfPlayingMedia() {
        val playbackController = controller ?: return
        showSpeed(PlaybackSpeedUtils.getCurrentPlaybackSpeed(playbackController.media))
        updateResetButton()
    }

    private fun updateResetButton() {
        val binding = _binding ?: return
        val feedPreferences = if (globalDefaultMode) null else PlayableFeedPreferences.of(controller?.media)
        binding.ownSettingsCard.root.visibility =
            if (PlaybackSpeedUtils.hasOwnSpeed(feedPreferences)) View.VISIBLE else View.GONE
    }

    /** Makes the playing podcast's own speed the default, then lets the podcast follow it. */
    private fun setAsDefault() {
        val playbackController = controller ?: return
        val media = playbackController.media
        if (!PlaybackSpeedUtils.hasOwnSpeed(PlayableFeedPreferences.of(media))) {
            return
        }
        PlaybackSpeedUtils.setDefaultSpeed(
            PlaybackSpeedUtils.getCurrentPlaybackSpeed(media), PlaybackSpeedUtils.speedTypeOf(media))
        playbackController.resetPlaybackSpeed()
        updateResetButton()
        Toast.makeText(requireContext(), R.string.default_updated, Toast.LENGTH_SHORT).show()
    }

    /** Stores and applies a speed the user picked. */
    private fun applySpeed(speed: Float) {
        if (globalDefaultMode) {
            // Podcasts that follow the default pick the new speed up while playing.
            PlaybackSpeedUtils.setDefaultSpeed(speed, MediaType.AUDIO)
            showCurrentSpeed(speed)
        } else {
            controller?.setPlaybackSpeed(speed)
            showCurrentSpeed(speed)
            updateResetButton()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val binding = SpeedSelectDialogBinding.inflate(inflater, container, false)
        _binding = binding
        binding.speedSeekBar.setProgressChangedListener(Consumer { multiplier: Float? ->
            if (!ignoreSliderChanges && multiplier != null) {
                applySpeed(multiplier)
            }
        })
        binding.selectedSpeedsGrid.layoutManager = GridLayoutManager(context, 4)
        binding.selectedSpeedsGrid.addItemDecoration(ItemOffsetDecoration(requireContext(), 4))
        adapter = SpeedSelectionAdapter()
        adapter.setHasStableIds(true)
        binding.selectedSpeedsGrid.adapter = adapter
        binding.addPresetButton.setOnClickListener { addCurrentSpeed() }
        binding.ownSettingsCard.ownSettingsText.setText(R.string.podcast_own_speed_applied)
        binding.ownSettingsCard.resetToDefault.setOnClickListener {
            controller?.resetPlaybackSpeed()
            updateResetButton()
        }
        binding.ownSettingsCard.setAsDefault.setOnClickListener { setAsDefault() }
        if (globalDefaultMode) {
            binding.speedDialogTitle.setText(R.string.default_playback_speed)
            showSpeed(Prefs.getPlaybackSpeed(MediaType.AUDIO))
        }
        return binding.root
    }

    private fun addCurrentSpeed() {
        val newSpeed = _binding?.speedSeekBar?.currentSpeed ?: return
        if (selectedSpeeds.contains(newSpeed)) {
            showSnack(
                activity,
                getString(R.string.preset_already_exists, newSpeed),
                Toast.LENGTH_LONG
            )
        } else {
            selectedSpeeds.add(newSpeed)
            Collections.sort(selectedSpeeds)
            Prefs.playbackSpeedArray = selectedSpeeds
            adapter.notifyDataSetChanged()
        }
    }

    inner class SpeedSelectionAdapter : RecyclerView.Adapter<SpeedSelectionAdapter.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            val entryView = inflater.inflate(R.layout.yagi_sheet_speed_preset, parent, false)
            return ViewHolder(entryView as TextView)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val speed = selectedSpeeds[position]
            holder.chip.text = speedFormat.format(speed.toDouble())
            holder.chip.isSelected = speed == currentSpeed
            holder.chip.setOnLongClickListener {
                selectedSpeeds.remove(speed)
                Prefs.playbackSpeedArray = selectedSpeeds
                notifyDataSetChanged()
                true
            }
            holder.chip.setOnClickListener {
                uiHandler.postDelayed(
                    {
                        applySpeed(speed)
                        dismiss()
                    }, 200
                )
            }
        }

        override fun getItemCount(): Int {
            return selectedSpeeds.size
        }

        override fun getItemId(position: Int): Long {
            return selectedSpeeds[position].hashCode().toLong()
        }

        inner class ViewHolder internal constructor(var chip: TextView) : RecyclerView.ViewHolder(
            chip
        )
    }

    init {
        val format = DecimalFormatSymbols(Locale.US)
        format.decimalSeparator = '.'
        speedFormat = DecimalFormat("0.0#", format)
        selectedSpeeds = ArrayList(Prefs.playbackSpeedArray)
    }

    companion object {
        private const val ARG_GLOBAL_DEFAULT = "global_default"

        /** The speed chooser for Settings: edits the global default speed for audio. */
        @JvmStatic
        fun newGlobalDefaultInstance(): PlaySpeedDialog {
            val dialog = PlaySpeedDialog()
            dialog.arguments = Bundle().apply { putBoolean(ARG_GLOBAL_DEFAULT, true) }
            return dialog
        }
    }
}
