package dev.russell.yagi.fragment

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.children
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.google.android.material.tabs.TabLayoutMediator.TabConfigurationStrategy
import dev.russell.yagi.R
import dev.russell.yagi.core.util.FeedItemUtil
import dev.russell.yagi.core.util.IntentUtils
import dev.russell.yagi.model.feed.FeedItem

class FeedItemExtraInfoFragment
/**
 * Constructor
 */
    : BottomSheetDialogFragment() {

    private lateinit var bottomSheet:  ViewGroup
    private lateinit var bottomSheetBehavior: BottomSheetBehavior<*>
    private lateinit var tabLayout: TabLayout
    private lateinit var viewPager: ViewPager2
    private var selectedPosition = 0


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    override fun onStart() {
        super.onStart()
        bottomSheet = requireDialog()
            .findViewById(com.google.android.material.R.id.design_bottom_sheet) as ViewGroup
        bottomSheetBehavior = BottomSheetBehavior.from(bottomSheet)
    }


    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        // Inflate the layout for this fragment
        val root = inflater.inflate(R.layout.feed_into_extra_layout_bottom_sheet, container, false)
//        root.findViewById<View>(R.id.toolbar).visibility = View.GONE
        viewPager = root.findViewById(R.id.viewpager)
        viewPager.setOffscreenPageLimit(3)
        val showTranscript = arguments?.getBoolean(ARG_SHOW_TRANSCRIPT, false) == true
        viewPager.setAdapter(PagerAdapter(this, showTranscript))

        //without this only the first item scrolls correctly, unless every scrollable child of every item has isNestedScrollingEnabled set to false
        viewPager.children.find { it is RecyclerView }?.let {
            (it as RecyclerView).isNestedScrollingEnabled = false
        }

        if (selectedPosition == TRANSCRIPT_POS && !showTranscript) {
            selectedPosition = DESC_POS
        }
        if(selectedPosition > 0){
            viewPager.setCurrentItem(selectedPosition,false)
        }
        val websiteLink = arguments?.getString(ARG_WEBSITE_LINK)
        val visitWebsite = root.findViewById<View>(R.id.visitWebsiteButton)
        if (websiteLink != null) {
            visitWebsite.visibility = View.VISIBLE
            TooltipCompat.setTooltipText(visitWebsite, getString(R.string.visit_website_label))
            visitWebsite.setOnClickListener { IntentUtils.openInBrowser(requireContext(), websiteLink) }
        }
        tabLayout = root.findViewById(R.id.sliding_tabs)
        TabLayoutMediator(
            tabLayout,
            viewPager,
            TabConfigurationStrategy { tab: TabLayout.Tab, position: Int ->
                when (position) {
                    0 -> tab.setText(R.string.description_label)
                    1 -> tab.setText(R.string.chapters_label)
                    BOOKMARKS_POS -> tab.setText(R.string.bookmarks_label)
                    TRANSCRIPT_POS -> tab.setText(R.string.transcript_label)
                    else -> {}
                }
            }).attach()

        return root
    }

    fun scrollToPage(page: Int):FeedItemExtraInfoFragment {
        selectedPosition = page
        return this
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    class PagerAdapter internal constructor(fragment: Fragment, private val showTranscript: Boolean) :
        FragmentStateAdapter(fragment) {
        override fun createFragment(position: Int): Fragment {
            return when (position) {
                DESC_POS -> FeedItemDescriptionFragment()
                CHAPTERS_POS -> ChaptersFragment()
                BOOKMARKS_POS -> EpisodeBookmarksFragment()
                TRANSCRIPT_POS -> TranscriptFragment()
                else -> FeedItemDescriptionFragment()
            }
        }

        override fun getItemCount(): Int {
            return if (showTranscript) 4 else 3
        }
    }

    companion object {
        const val DESC_POS = 0
        const val CHAPTERS_POS = 1
        const val BOOKMARKS_POS = 2
        /** Only present when the sheet was created with a transcript ([newInstance]). */
        const val TRANSCRIPT_POS = 3
        private const val ARG_SHOW_TRANSCRIPT = "show_transcript"
        private const val ARG_WEBSITE_LINK = "website_link"

        /**
         * The sheet for the episode that is playing, [item]: it has a Transcript tab when the
         * episode offers one ([FeedItem.hasTranscript]) and a "Visit website" button when it has
         * a web page (its own link, else the podcast's; never for local files).
         */
        @JvmStatic
        fun newInstance(item: FeedItem?): FeedItemExtraInfoFragment {
            val websiteLink = item
                ?.takeIf { it.feed?.isLocalFeed == false }
                ?.let { FeedItemUtil.getLinkWithFallback(it) }
            val fragment = FeedItemExtraInfoFragment()
            fragment.arguments = Bundle().apply {
                putBoolean(ARG_SHOW_TRANSCRIPT, item?.hasTranscript() == true)
                putString(ARG_WEBSITE_LINK, websiteLink)
            }
            return fragment
        }
    }
}