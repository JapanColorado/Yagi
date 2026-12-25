package dev.russell.yagi.util

import dev.russell.yagi.R
import dev.russell.yagi.activity.MainActivity
import dev.russell.yagi.common.util.TopSnackbarUtil.showSnack
import dev.russell.yagi.core.feed.LocalFeedCreator
import dev.russell.yagi.fragment.FeedItemlistFragment
import dev.russell.yagi.model.feed.Feed
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.schedulers.Schedulers

/**
 * Adds a folder from the device's own storage as one local podcast (see `LocalFeedCreator`), which
 * opens once it is stored. A failure is shown as a snackbar.
 *
 * The picker is registered in the constructor, and a fragment may only register before it is
 * created, so create this as a field initializer (or in `onCreate`), not in a click handler.
 * Call [dispose] from the fragment's `onDestroy`.
 */
class LocalFeedImporter(private val fragment: Fragment) {

    private val disposables = CompositeDisposable()

    private val folderLauncher =
        fragment.registerForActivityResult(OpenFolder()) { uri: Uri? ->
            if (uri != null) add(uri)
        }

    /** Picks a folder and adds it. */
    fun addFromDevice() {
        launch { folderLauncher.launch(null) }
    }

    fun dispose() {
        disposables.dispose()
    }

    private fun launch(start: () -> Unit) {
        try {
            start()
        } catch (ignored: ActivityNotFoundException) {
            // no document picker on this device
            showSnack(fragment.activity, R.string.unable_to_start_system_file_manager, Toast.LENGTH_LONG)
        }
    }

    private fun add(uri: Uri) {
        val context = fragment.context?.applicationContext ?: return
        disposables.add(
            Observable.fromCallable { LocalFeedCreator.addLocalFolder(context, uri) }
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe({ feed -> show(feed) }, { error: Throwable ->
                    Log.e(TAG, "adding $uri failed", error)
                    showSnack(fragment.activity, error.localizedMessage, Toast.LENGTH_LONG)
                })
        )
    }

    private fun show(feed: Feed) {
        val activity = fragment.activity as? MainActivity ?: return
        activity.loadChildFragment(FeedItemlistFragment.newInstance(feed.id))
    }

    private class OpenFolder : ActivityResultContracts.OpenDocumentTree() {
        override fun createIntent(context: Context, input: Uri?): Intent {
            return super.createIntent(context, input)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private companion object {
        private const val TAG = "LocalFeedImporter"
    }
}
