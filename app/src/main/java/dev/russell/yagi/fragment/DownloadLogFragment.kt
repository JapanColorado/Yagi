package dev.russell.yagi.fragment

import dev.russell.yagi.util.YagiSkeleton
import dev.russell.yagi.common.util.DoubleClickBackToContentTopListener.IBackToContentTopView
import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.adapter.DownloadLogAdapter
import dev.russell.yagi.core.event.DownloadEvent
import dev.russell.yagi.core.event.DownloadLogEvent
import dev.russell.yagi.core.service.download.DownloadService
import dev.russell.yagi.core.service.download.Downloader
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.core.util.download.AutoUpdateManager
import dev.russell.yagi.core.util.menuhandler.MenuItemUtils
import dev.russell.yagi.core.util.menuhandler.MenuItemUtils.UpdateRefreshMenuItemChecker
import dev.russell.yagi.model.download.DownloadStatus
import dev.russell.yagi.ui.common.PagedToolbarFragment
import dev.russell.yagi.view.EmptyViewHandler
import android.os.Bundle
import android.util.Log
import android.view.*
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import dev.russell.yagi.theme.util.scroll.ThemedFastScroller.create
import com.faltenreich.skeletonlayout.Skeleton
import com.faltenreich.skeletonlayout.applySkeleton
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * Shows the download log
 */
class DownloadLogFragment : Fragment(), IBackToContentTopView {
    private var downloadLog: List<DownloadStatus> = ArrayList()
    private var runningDownloads: List<Downloader> = ArrayList()
    private lateinit var adapter: DownloadLogAdapter
    private var disposable: Disposable? = null
    private var isUpdatingFeeds = false
    private lateinit var recyclerView: RecyclerView
    private lateinit var skeleton: Skeleton
    lateinit var emptyView: EmptyViewHandler
    override fun onStart() {
        super.onStart()
        loadDownloadLog()
    }

    override fun onStop() {
        super.onStop()
        disposable?.dispose()
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val root = inflater.inflate(R.layout.simple_list_fragment, container, false)
        recyclerView = root.findViewById(R.id.recyclerView)
        val mainActivity = requireActivity() as MainActivity
        recyclerView.setRecycledViewPool(mainActivity.recycledViewPool)
        adapter = DownloadLogAdapter(mainActivity)
        recyclerView.setAdapter(adapter)
        create(recyclerView)
        emptyView = EmptyViewHandler(activity)
        emptyView.setIcon(R.drawable.ic_download)
        emptyView.setTitle(R.string.no_log_downloads_head_label)
        emptyView.attachToRecyclerView(recyclerView)
        EventBus.getDefault().register(this)
        skeleton = YagiSkeleton.style(
            recyclerView.applySkeleton(R.layout.item_small_recyclerview_skeleton, 15), recyclerView
        )
        skeleton.showSkeleton()
        return root
    }

    override fun onDestroyView() {
        EventBus.getDefault().unregister(this)
        super.onDestroyView()
    }

    @Subscribe(threadMode = ThreadMode.MAIN) // posted from the DB executor thread
    fun onDownloadLogChanged(event: DownloadLogEvent?) {
        loadDownloadLog()
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.findItem(R.id.clear_logs_item).isVisible = !downloadLog.isEmpty()
        isUpdatingFeeds = MenuItemUtils.updateRefreshMenuItem(
            menu,
            R.id.refresh_item,
            updateRefreshMenuItemChecker
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (super.onOptionsItemSelected(item)) {
            return true
        } else if (item.itemId == R.id.clear_logs_item) {
            DBWriter.clearDownloadLog()
            return true
        } else if (item.itemId == R.id.refresh_item) {
            AutoUpdateManager.runImmediate(requireContext())
            return true
        }
        return false
    }

    @Subscribe(sticky = true, threadMode = ThreadMode.MAIN)
    fun onEventMainThread(event: DownloadEvent) {
        if (event.hasChangedFeedUpdateStatus(isUpdatingFeeds)) {
            (parentFragment as? PagedToolbarFragment)?.invalidateOptionsMenuIfActive(this)
        }
    }

    @Subscribe(sticky = true, threadMode = ThreadMode.MAIN)
    fun onEvent(event: DownloadEvent) {
        val update = event.update
        runningDownloads = update.downloaders
        adapter.setRunningDownloads(runningDownloads)
    }

    private val updateRefreshMenuItemChecker =
        UpdateRefreshMenuItemChecker { DownloadService.isRunning() && DownloadService.isDownloadingFeeds() }

    private fun loadDownloadLog() {
        disposable?.dispose()
        emptyView.hide()
        disposable = Observable.fromCallable { DBReader.getDownloadLog() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ result: List<DownloadStatus>? ->
                if (result != null) {
                    downloadLog = result
                    if (skeleton.isSkeleton()) {
                        skeleton.showOriginal()
                    }
                    adapter.setDownloadLog(downloadLog)
                    (parentFragment as? PagedToolbarFragment)?.invalidateOptionsMenuIfActive(this)
                }
            }) { error: Throwable? -> Log.e(TAG, Log.getStackTraceString(error)) }
    }

    companion object {
        private const val TAG = "DownloadLogFragment"
    }

    override fun backToContentTop() {
        recyclerView.scrollToPosition(5)
        recyclerView.post { recyclerView.smoothScrollToPosition(0) }
    }
}