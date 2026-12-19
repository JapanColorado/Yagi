package dev.russell.yagi.dialog

import dev.russell.yagi.R
import dev.russell.yagi.core.util.ShareUtils
import dev.russell.yagi.databinding.ShareEpisodeDialogBinding
import dev.russell.yagi.model.feed.FeedItem
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

/** The share sheet: a link to the episode or the downloaded file, optionally at the position. */
class ShareDialog : BottomSheetDialogFragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx: Context = requireActivity()
        @Suppress("DEPRECATION") // detekt: getSerializable(String, Class) needs API 33
        val item = checkNotNull(requireArguments().getSerializable(ARGUMENT_FEED_ITEM) as FeedItem?) {
            "ShareDialog was created without a $ARGUMENT_FEED_ITEM argument"
        }
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val binding = ShareEpisodeDialogBinding.inflate(inflater, container, false)
        binding.shareDialogRadioGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            binding.shareStartAtTimerDialog.isEnabled = R.id.share_media_file_radio !in checkedIds
        }
        setupOptions(binding, item, prefs)
        binding.shareConfirm.setOnClickListener {
            val includePlaybackPosition = binding.shareStartAtTimerDialog.isChecked
            if (binding.shareLinkToEpisodeRadio.isChecked) {
                ShareUtils.shareFeedItemLinkWithDownloadLink(ctx, item, includePlaybackPosition)
            } else if (binding.shareMediaFileRadio.isChecked) {
                ShareUtils.shareFeedItemFile(ctx, item.media)
            } else {
                throw IllegalStateException("Unknown share method")
            }
            prefs.edit().putBoolean(PREF_SHARE_EPISODE_START_AT, includePlaybackPosition).apply()
            dismiss()
        }
        binding.shareCancel.setOnClickListener { dismiss() }
        return binding.root
    }

    private fun setupOptions(
        binding: ShareEpisodeDialogBinding,
        item: FeedItem,
        prefs: SharedPreferences
    ) {
        val media = item.media
        val downloaded = media != null && media.isDownloaded
        binding.shareMediaFileRadio.visibility = if (downloaded) View.VISIBLE else View.GONE
        val hasDownloadUrl = media != null && media.download_url != null
        if (!ShareUtils.hasLinkToShare(item) && !hasDownloadUrl) {
            binding.shareLinkToEpisodeRadio.visibility = View.GONE
        }
        binding.shareMediaFileRadio.isChecked = false
        binding.shareStartAtTimerDialog.isChecked =
            prefs.getBoolean(PREF_SHARE_EPISODE_START_AT, false)
    }

    companion object {
        private const val ARGUMENT_FEED_ITEM = "feedItem"
        private const val PREF_NAME = "ShareDialog"
        private const val PREF_SHARE_EPISODE_START_AT = "prefShareEpisodeStartAt"
        @JvmStatic
        fun newInstance(item: FeedItem?): ShareDialog {
            val arguments = Bundle()
            arguments.putSerializable(ARGUMENT_FEED_ITEM, item)
            val dialog = ShareDialog()
            dialog.arguments = arguments
            return dialog
        }
    }
}
