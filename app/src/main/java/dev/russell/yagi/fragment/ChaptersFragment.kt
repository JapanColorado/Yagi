package dev.russell.yagi.fragment

import dev.russell.yagi.R
import dev.russell.yagi.adapter.ChaptersListAdapter
import dev.russell.yagi.core.util.ChapterUtils
import dev.russell.yagi.core.util.playback.PlaybackController
import dev.russell.yagi.event.playback.PlaybackPositionEvent
import dev.russell.yagi.model.feed.Chapter
import dev.russell.yagi.model.playback.Playable
import dev.russell.yagi.playback.base.PlayerStatus
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.russell.yagi.theme.util.scroll.ThemedFastScroller.create
import com.faltenreich.skeletonlayout.Skeleton
import com.faltenreich.skeletonlayout.applySkeleton
import io.reactivex.Maybe
import io.reactivex.MaybeEmitter
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

class ChaptersFragment constructor() : Fragment() {
    private var adapter: ChaptersListAdapter? = null
    private var controller: PlaybackController? = null
    private var disposable: Disposable? = null
    private var focusedChapter: Int = -1
    private var media: Playable? = null
    private lateinit var layoutManager: LinearLayoutManager
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyView: View
    private lateinit var skeleton: Skeleton
    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val root: View = inflater.inflate(R.layout.chapters_list_fragment, null, false)
        val recyclerView: RecyclerView = root.findViewById(R.id.recyclerView)
        progressBar = root.findViewById(R.id.progLoading)
        emptyView = root.findViewById(R.id.chaptersEmpty)
        layoutManager = LinearLayoutManager(activity)
        recyclerView.layoutManager = layoutManager
        create(recyclerView)
        adapter = ChaptersListAdapter(requireContext(),object : ChaptersListAdapter.Callback{
            override fun onPlayChapterButtonClicked(position: Int) {
                val controller = this@ChaptersFragment.controller ?: return
                if (controller.status != PlayerStatus.PLAYING) {
                    controller.playPause()
                }
                val chapter: Chapter = adapter?.getItem(position) ?: return
                controller.seekTo(chapter.start.toInt())
                updateChapterSelection(position, true)
            }

        })
        recyclerView.adapter = adapter
        //switching to item_small_recyclerview_skeleton here only shows 3 rows (reason unknown)
        skeleton = recyclerView.applySkeleton(R.layout.simplechapter_item, 15)
        skeleton.showSkeleton()

        return root
    }

    override fun onStart() {
        super.onStart()
        val controller = object : PlaybackController(requireActivity()) {
            override fun loadMediaInfo() {
                this@ChaptersFragment.loadMediaInfo()
            }

            override fun onPositionObserverUpdate() {
                adapter?.notifyDataSetChanged()
            }
        }
        this.controller = controller
        controller.init()
        EventBus.getDefault().register(this)
        loadMediaInfo()
    }

    override fun onStop() {
        super.onStop()
        disposable?.dispose()
        controller?.release()
        controller = null
        EventBus.getDefault().unregister(this)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: PlaybackPositionEvent) {
        updateChapterSelection(getCurrentChapter(media), false)
        adapter?.notifyTimeChanged(event.getPosition().toLong())
    }

    private fun getCurrentChapter(media: Playable?): Int {
        val controller = this.controller ?: return -1
        return ChapterUtils.getCurrentChapterIndex(media, controller.getPosition())
    }

    private fun loadMediaInfo() {
        disposable?.dispose()
        disposable = Maybe.create { emitter: MaybeEmitter<Any> ->
            val media: Playable? = controller?.media
            if (media != null) {
                ChapterUtils.loadChapters(media, context)
                emitter.onSuccess(media)
            } else {
                emitter.onComplete()
            }
        }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { media: Any -> onMediaChanged(media as Playable) },
                { error: Throwable? -> Log.e(TAG, Log.getStackTraceString(error)) }
            )
    }

    private fun onMediaChanged(media: Playable) {
        this.media = media
        focusedChapter = -1
        val adapter = this.adapter ?: return
        progressBar.visibility = View.GONE
        skeleton.showOriginal()
        emptyView.visibility = if (media.chapters.isNullOrEmpty()) View.VISIBLE else View.GONE
        adapter.setMedia(media)
        val positionOfCurrentChapter: Int = getCurrentChapter(media)
        updateChapterSelection(positionOfCurrentChapter, true)
    }

    private fun updateChapterSelection(position: Int, scrollTo: Boolean) {
        val adapter = this.adapter ?: return
        if (position != -1 && focusedChapter != position) {
            focusedChapter = position
            adapter.notifyChapterChanged(focusedChapter)
            if (scrollTo && ((layoutManager.findFirstCompletelyVisibleItemPosition() >= position
                        || layoutManager.findLastCompletelyVisibleItemPosition() <= position))
            ) {
                layoutManager.scrollToPositionWithOffset(position, 100)
            }
        }
    }

    companion object {
        const val TAG: String = "ChaptersFragment"
    }
}