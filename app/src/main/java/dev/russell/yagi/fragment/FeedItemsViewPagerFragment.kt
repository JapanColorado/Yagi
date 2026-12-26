package dev.russell.yagi.fragment

import dev.russell.yagi.common.util.Timber
import dev.russell.yagi.core.view.TopAppBarLayout
import dev.russell.yagi.common.util.MenuIconUtil.showToolbarMenuIcon
import dev.russell.yagi.fragment.FeedItemFragment.Companion.newInstance
import dev.russell.yagi.model.feed.FeedItem
import dev.russell.yagi.model.feed.Playlist
import io.reactivex.disposables.Disposable
import android.os.Bundle
import org.greenrobot.eventbus.ThreadMode
import dev.russell.yagi.event.FeedItemEvent
import dev.russell.yagi.event.UnreadItemsUpdateEvent
import dev.russell.yagi.R
import dev.russell.yagi.menuprocess.FeedItemMenuProcess
import dev.russell.yagi.core.storage.DBReader
import android.view.*
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe

/**
 * Displays information about a list of FeedItems: one [FeedItemFragment] per episode, swiped
 * through under one top bar. The bar has the favourite as an icon and the episode's other actions
 * in the overflow ([FeedItemMenuProcess]); it follows the episode on screen.
 */
class FeedItemsViewPagerFragment : Fragment(), Toolbar.OnMenuItemClickListener {
    private lateinit var pager: ViewPager2
    private var feedItems: LongArray = LongArray(0)
    private var item: FeedItem? = null
    private var disposable: Disposable? = null
    private lateinit var toolbar: Toolbar

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        super.onCreateView(inflater, container, savedInstanceState)
        val layout = inflater.inflate(R.layout.feeditem_pager_fragment, container, false)
        toolbar = layout.findViewById<TopAppBarLayout>(R.id.appBarLayout).toolbar
        toolbar.setTitle("")
        toolbar.inflateMenu(R.menu.feeditem_options)
        toolbar.setNavigationOnClickListener(View.OnClickListener { v: View? -> parentFragmentManager.popBackStack() })
        toolbar.setOnMenuItemClickListener(this)
        showToolbarMenuIcon(toolbar)
        feedItems = requireArguments().getLongArray(ARG_FEEDITEMS) ?: LongArray(0)
        val feedItemPos = Math.max(0, requireArguments().getInt(ARG_FEEDITEM_POS))
        pager = layout.findViewById(R.id.pager)
        // FragmentStatePagerAdapter documentation:
        // > When using FragmentStatePagerAdapter the host ViewPager must have a valid ID set.
        // When opening multiple ItemPagerFragments by clicking "item" -> "visit podcast" -> "item" -> etc,
        // the ID is no longer unique and FragmentStatePagerAdapter does not display any pages.
        var newId = View.generateViewId()
        if (savedInstanceState != null && savedInstanceState.getInt(KEY_PAGER_ID, 0) != 0) {
            // Restore state by using the same ID as before. ID collisions are prevented in MainActivity.
            newId = savedInstanceState.getInt(KEY_PAGER_ID, 0)
        }
        pager.setId(newId)
        pager.setAdapter(ItemPagerAdapter(this))
        pager.setCurrentItem(feedItemPos, false)
        pager.setOffscreenPageLimit(1)
        feedItems.getOrNull(feedItemPos)?.let { loadItem(it) }
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                feedItems.getOrNull(position)?.let { loadItem(it) }
            }
        })
        EventBus.getDefault().register(this)
        return layout
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_PAGER_ID, pager.id)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        EventBus.getDefault().unregister(this)
        disposable?.dispose()
    }

    private fun loadItem(itemId: Long) {
        disposable?.dispose()
        disposable = Observable.fromCallable { DBReader.getFeedItem(itemId) }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ result: FeedItem? ->
                item = result
                refreshToolbarState()
            }) { error: Throwable -> Timber.e(error, "loading the episode for the pager failed") }
    }

    fun refreshToolbarState() {
        val item = this.item ?: return
        if (item.hasMedia()) {
            FeedItemMenuProcess.onPrepareMenu(toolbar.menu, item)
        } else {
            // these are already available via button1 and button2
            FeedItemMenuProcess.onPrepareMenu(
                toolbar.menu, item,
                R.id.mark_read_item, R.id.visit_website_item
            )
        }
    }

    override fun onMenuItemClick(menuItem: MenuItem): Boolean {
        val item = this.item ?: return false
        return FeedItemMenuProcess.onMenuItemClicked(this, menuItem.itemId, item)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: FeedItemEvent) {
        val currentId = this.item?.id ?: return
        for (item in event.items) {
            if (currentId == item.id) {
                this.item = item
                refreshToolbarState()
                return
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onUnreadItemsChanged(event: UnreadItemsUpdateEvent?) {
        refreshToolbarState()
    }

    private inner class ItemPagerAdapter internal constructor(fragment: Fragment) :
        FragmentStateAdapter(fragment) {
        override fun createFragment(position: Int): Fragment {
            return newInstance(feedItems[position], requireArguments().getLong(ARG_PLAYLIST_ID))
        }

        override fun getItemCount(): Int {
            return feedItems.size
        }
    }

    companion object {
        private const val ARG_FEEDITEMS = "feeditems"
        private const val ARG_FEEDITEM_POS = "feeditem_pos"
        private const val ARG_PLAYLIST_ID = "playlist_id"
        private const val KEY_PAGER_ID = "pager_id"

        /**
         * Creates a new instance of an ItemPagerFragment.
         *
         * @param feeditems   The IDs of the FeedItems that belong to the same list
         * @param feedItemPos The position of the FeedItem that is currently shown
         * @param playlistId  The playlist the list is, if it is one: playing an episode from its
         *                    page counts as playing it from there
         * @return The ItemFragment instance
         */
        fun newInstance(
            feeditems: LongArray?, feedItemPos: Int, playlistId: Long = Playlist.NO_PLAYLIST
        ): FeedItemsViewPagerFragment {
            val fragment = FeedItemsViewPagerFragment()
            val args = Bundle()
            args.putLongArray(ARG_FEEDITEMS, feeditems)
            args.putInt(ARG_FEEDITEM_POS, Math.max(0, feedItemPos))
            args.putLong(ARG_PLAYLIST_ID, playlistId)
            fragment.arguments = args
            return fragment
        }
    }
}