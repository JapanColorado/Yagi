package dev.russell.yagi.dialog

import android.annotation.SuppressLint
import android.app.Activity
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import dev.russell.yagi.R
import dev.russell.yagi.common.util.TopSnackbarUtil.showSnack
import dev.russell.yagi.common.views.AccentMaterialDialog
import dev.russell.yagi.core.storage.DBReader
import dev.russell.yagi.core.storage.DBWriter
import dev.russell.yagi.databinding.EditTextDialogBinding
import dev.russell.yagi.model.feed.Playlist
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.schedulers.Schedulers

/**
 * The dialogs around several playlists: asking for a name (new or renamed, never one another
 * playlist already has), making a playlist, and "Add to playlist…" for one or more episodes.
 */
object PlaylistDialogs {
    private const val TAG = "PlaylistDialogs"

    fun displayName(activity: Activity, playlist: Playlist): String =
        playlist.getDisplayName(activity.getString(R.string.playlist_label))

    /**
     * Asks for a playlist name. [onName] gets the trimmed name; the dialog stays open while the
     * name is blank or belongs to a playlist other than [ownId].
     */
    fun askName(
        activity: Activity, title: Int, initial: String, playlists: List<Playlist>, ownId: Long,
        onName: (String) -> Unit
    ) {
        val content = View.inflate(activity, R.layout.edit_text_dialog, null)
        val binding = EditTextDialogBinding.bind(content)
        binding.urlEditText.setText(initial)
        binding.urlEditText.setHint(R.string.playlist_name_hint)
        binding.urlEditText.setSelection(initial.length)
        val dialog = AccentMaterialDialog(activity, R.style.MaterialAlertDialogTheme)
            .setView(content)
            .setTitle(title)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(dev.russell.yagi.core.R.string.cancel_label, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = binding.urlEditText.text?.toString()?.trim().orEmpty()
            if (name.isEmpty()) {
                return@setOnClickListener
            }
            val defaultName = activity.getString(R.string.playlist_label)
            if (Playlist.withName(playlists, name, defaultName).any { it.id != ownId }) {
                binding.urlEditText.error = activity.getString(R.string.playlist_name_taken)
                return@setOnClickListener
            }
            dialog.dismiss()
            onName(name)
        }
    }

    /** Loads the playlists off the main thread, then hands them to [then]. */
    @SuppressLint("CheckResult") // fire-and-forget: short DB read with its own onError; nothing to dispose
    fun withPlaylists(activity: Activity, then: (List<Playlist>) -> Unit) {
        Observable.fromCallable { DBReader.getPlaylists() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ playlists ->
                if (!activity.isFinishing) {
                    then(playlists)
                }
            }) { error -> Log.e(TAG, "could not load the playlists", error) }
    }

    /** Asks for a name, makes the playlist and gives its id to [then] on the main thread. */
    fun create(activity: Activity, playlists: List<Playlist>, then: (Long) -> Unit) {
        askName(activity, R.string.playlist_new, "", playlists, -1) { name -> createNamed(name) { then(it) } }
    }

    @SuppressLint("CheckResult") // fire-and-forget: app-scoped DB write with its own onError; nothing to dispose
    private fun createNamed(name: String, then: (Long) -> Unit) {
        Observable.fromCallable { DBWriter.createPlaylist(name).get() }
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ id -> if (id >= 0) then(id) }) { error ->
                Log.e(TAG, "could not create the playlist", error)
            }
    }

    /**
     * "Add to playlist…": a list of every playlist (the active one marked) and "New playlist…";
     * the episodes are added to the end of the one picked.
     */
    fun addToPlaylist(activity: Activity, itemIds: LongArray) {
        if (itemIds.isEmpty()) {
            return
        }
        withPlaylists(activity) { playlists ->
            val labels = playlists.map { p ->
                val name = displayName(activity, p)
                if (p.isActive) "$name ${activity.getString(R.string.playlist_active_suffix)}" else name
            } + activity.getString(R.string.playlist_new_ellipsis)
            AccentMaterialDialog(activity, R.style.MaterialAlertDialogTheme)
                .setTitle(R.string.add_to_playlist_label)
                .setItems(labels.toTypedArray()) { _, which ->
                    if (which < playlists.size) {
                        add(activity, playlists[which].id, displayName(activity, playlists[which]), itemIds)
                    } else {
                        askName(activity, R.string.playlist_new, "", playlists, -1) { name ->
                            createNamed(name) { id -> add(activity, id, name, itemIds) }
                        }
                    }
                }
                .setNegativeButton(dev.russell.yagi.core.R.string.cancel_label, null)
                .show()
        }
    }

    private fun add(activity: Activity, playlistId: Long, name: String, itemIds: LongArray) {
        DBWriter.addToPlaylist(activity, playlistId, *itemIds)
        showSnack(activity, activity.getString(R.string.added_to_playlist, name), Toast.LENGTH_SHORT)
    }
}
