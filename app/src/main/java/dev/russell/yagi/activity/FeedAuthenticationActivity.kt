package dev.russell.yagi.activity

import android.annotation.SuppressLint
import dev.russell.yagi.common.activity.DialogActivity
import dev.russell.yagi.R
import dev.russell.yagi.core.service.download.DownloadRequest
import dev.russell.yagi.core.service.download.DownloadService
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.dialog.AuthenticationDialog
import dev.russell.yagi.model.feed.FeedMedia
import android.os.Bundle
import android.util.Log
import androidx.core.content.IntentCompat
import android.text.TextUtils
import io.reactivex.Completable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.schedulers.Schedulers

/**
 * Shows a username and a password text field.
 * The activity MUST be started with the ARG_DOWNlOAD_REQUEST argument set to a non-null value.
 */
class FeedAuthenticationActivity : DialogActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = IntentCompat.getParcelableExtra(
            intent, ARG_DOWNLOAD_REQUEST, DownloadRequest::class.java
        )
        if (request == null) {
            // nothing to authenticate: close instead of crashing on a notification tap
            Log.e(TAG, "started without a download request")
            finish()
            return
        }
        object : AuthenticationDialog(this, R.string.authentication_label, true, "", "") {
            @SuppressLint("CheckResult") // fire-and-forget: app-scoped DB work with its own onError; nothing to dispose
            override fun onConfirmed(username: String?, password: String?) {
                Completable.fromAction {
                    request.username = username
                    request.password = password
                    if (request.feedfileType == FeedMedia.FEEDFILETYPE_FEEDMEDIA) {
                        val mediaId = request.feedfileId
                        val media = DBReader.getFeedMedia(mediaId)
                        val item = media?.item
                        if (item != null) {
                            val preferences = item.feed.preferences
                            if (TextUtils.isEmpty(preferences.password)
                                || TextUtils.isEmpty(preferences.username)
                            ) {
                                preferences.username = username
                                preferences.password = password
                                DBWriter.setFeedPreferences(preferences)
                            }
                        }
                    }
                }
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe {
                        DownloadService.download(this@FeedAuthenticationActivity, false, request)
                        finish()
                    }
            }

            override fun onCancelled() {
                finish()
            }
        }.show()
    }

    companion object {
        private const val TAG = "FeedAuthActivity"

        /**
         * The download request object that contains information about the resource that requires a username and a password.
         */
        const val ARG_DOWNLOAD_REQUEST = "request"
    }
}