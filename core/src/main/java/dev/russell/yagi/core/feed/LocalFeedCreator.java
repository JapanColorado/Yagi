package dev.russell.yagi.core.feed;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import androidx.documentfile.provider.DocumentFile;

import java.util.Collections;

import dev.russell.yagi.core.R;
import dev.russell.yagi.core.storage.DBReader;
import dev.russell.yagi.core.storage.DBTasks;
import dev.russell.yagi.model.feed.Feed;
import dev.russell.yagi.model.feed.SortOrder;

/**
 * Creates a feed from a folder on the device's own storage, picked with the storage access
 * framework. It keeps read access to the picked folder across reboots. The feed's URL is
 * {@link Feed#PREFIX_LOCAL_FOLDER} plus the tree URI; it is stored subscribed and sorted in
 * {@link SortOrder#TRACK_ORDER}, and {@link LocalFeedUpdater} then scans it, subfolders included,
 * in the download service.
 *
 * <p>It blocks on database writes, so it must not run on the main thread.</p>
 */
public final class LocalFeedCreator {

    private LocalFeedCreator() {
    }

    /**
     * Adds a folder picked with {@code ActivityResultContracts.OpenDocumentTree} as one feed. A
     * folder that already has a feed is not added again, only rescanned.
     *
     * @param treeUri the tree URI the picker returned
     * @return the new feed, or the one that already existed for the folder
     * @throws IllegalArgumentException if the folder cannot be resolved
     */
    @WorkerThread
    @NonNull
    public static synchronized Feed addLocalFolder(@NonNull Context context, @NonNull Uri treeUri) {
        context.getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        DocumentFile documentFile = DocumentFile.fromTreeUri(context, treeUri);
        if (documentFile == null) {
            throw new IllegalArgumentException("Unable to retrieve document tree");
        }

        String downloadUrl = Feed.PREFIX_LOCAL_FOLDER + treeUri;
        Feed feed = findExisting(downloadUrl);
        if (feed == null) {
            String title = documentFile.getName();
            Feed newFeed = new Feed(downloadUrl, null,
                    title != null ? title : context.getString(R.string.local_folder));
            newFeed.setItems(Collections.emptyList());
            newFeed.setSortOrder(SortOrder.TRACK_ORDER);
            newFeed.setSubscribed(true);
            feed = DBTasks.updateFeed(context, newFeed, false);
        }
        DBTasks.forceRefreshFeed(context, feed, true);
        return feed;
    }

    @Nullable
    private static Feed findExisting(@NonNull String downloadUrl) {
        String key = documentKey(downloadUrl);
        for (Feed feed : DBReader.getFeedList()) {
            if (key != null && key.equals(documentKey(feed.getDownload_url()))) {
                return feed;
            }
        }
        return null;
    }

    /**
     * Identifies the folder or file a local feed is made from, however its URL spells it: a
     * folder that was picked directly and the same folder inside another picked tree have different
     * URLs but the same document. Null for feeds that are not local.
     */
    @Nullable
    static String documentKey(@Nullable String downloadUrl) {
        if (downloadUrl == null) {
            return null;
        }
        String prefix;
        if (downloadUrl.startsWith(Feed.PREFIX_LOCAL_FILE)) {
            prefix = Feed.PREFIX_LOCAL_FILE;
        } else if (downloadUrl.startsWith(Feed.PREFIX_LOCAL_FOLDER)) {
            prefix = Feed.PREFIX_LOCAL_FOLDER;
        } else {
            return null;
        }
        try {
            Uri uri = Uri.parse(downloadUrl.substring(prefix.length()));
            return prefix + uri.getAuthority() + "|" + LocalFolderScanner.documentIdOf(uri);
        } catch (RuntimeException e) {
            // not a storage access framework URI: only equal to itself
            return downloadUrl;
        }
    }
}
