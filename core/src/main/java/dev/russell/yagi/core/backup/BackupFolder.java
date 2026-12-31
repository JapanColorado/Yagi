package dev.russell.yagi.core.backup;

import android.net.Uri;

import androidx.annotation.NonNull;

import java.io.IOException;
import java.util.Map;

/** What {@link FolderBackup} does with the folder the backups go to. */
interface BackupFolder {

    /** Name and URI of everything directly in the folder. */
    @NonNull
    Map<String, Uri> list() throws IOException;

    /** Creates an empty file. */
    @NonNull
    Uri create(@NonNull String name) throws IOException;

    void rename(@NonNull Uri file, @NonNull String newName) throws IOException;

    void delete(@NonNull Uri file) throws IOException;
}
