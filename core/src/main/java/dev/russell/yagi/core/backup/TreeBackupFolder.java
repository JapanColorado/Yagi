package dev.russell.yagi.core.backup;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import androidx.annotation.NonNull;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** A folder picked with the system folder picker. */
final class TreeBackupFolder implements BackupFolder {
    /** A stricter type makes the storage provider add an ending of its own to the name. */
    private static final String MIME_TYPE = "application/octet-stream";

    private final ContentResolver resolver;
    private final Uri tree;
    private final String folderId;

    TreeBackupFolder(@NonNull Context context, @NonNull Uri tree) {
        this.resolver = context.getContentResolver();
        this.tree = tree;
        this.folderId = DocumentsContract.getTreeDocumentId(tree);
    }

    @NonNull
    @Override
    public Map<String, Uri> list() throws IOException {
        Map<String, Uri> files = new HashMap<>();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId);
        try (Cursor cursor = resolver.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (cursor == null) {
                throw new IOException("Unable to list the folder");
            }
            while (cursor.moveToNext()) {
                files.put(cursor.getString(1),
                        DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)));
            }
        } catch (RuntimeException e) {
            throw failure(e);
        }
        return files;
    }

    @NonNull
    @Override
    public Uri create(@NonNull String name) throws IOException {
        try {
            Uri file = DocumentsContract.createDocument(resolver,
                    DocumentsContract.buildDocumentUriUsingTree(tree, folderId), MIME_TYPE, name);
            if (file == null) {
                throw new IOException("Unable to create a file in the folder");
            }
            return file;
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    @Override
    public void rename(@NonNull Uri file, @NonNull String newName) throws IOException {
        try {
            DocumentsContract.renameDocument(resolver, file, newName);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    @Override
    public void delete(@NonNull Uri file) throws IOException {
        try {
            DocumentsContract.deleteDocument(resolver, file);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    /** Providers report a missing folder, a lost permission or an unsupported call as these. */
    private static IOException failure(RuntimeException e) {
        return new IOException(e.getMessage() == null ? e.toString() : e.getMessage(), e);
    }
}
