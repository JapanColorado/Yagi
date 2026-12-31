package dev.russell.yagi.core.backup;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The folder of the automatic backup and how the last one went, in a SharedPreferences file of
 * their own ({@link #FILE}) that {@code PreferencesBackup} leaves out of exports: the permission
 * to write to the folder belongs to this installation.
 */
public final class FolderBackupSettings {
    static final String FILE = "folder_backup";

    private static final String KEY_FOLDER = "folder";
    private static final String KEY_FOLDER_NAME = "folder_name";
    private static final String KEY_LAST_SUCCESS = "last_success_at";
    private static final String KEY_LAST_ERROR = "last_error";
    private static final String KEY_LAST_ERROR_AT = "last_error_at";

    @NonNull
    private final SharedPreferences prefs;

    private FolderBackupSettings(@NonNull SharedPreferences prefs) {
        this.prefs = prefs;
    }

    @NonNull
    public static FolderBackupSettings of(@NonNull Context context) {
        return new FolderBackupSettings(context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE));
    }

    /** The tree URI of the chosen folder; null while the automatic backup is off. */
    @Nullable
    public Uri getFolder() {
        String folder = prefs.getString(KEY_FOLDER, null);
        return folder == null ? null : Uri.parse(folder);
    }

    @NonNull
    public String getFolderName() {
        return prefs.getString(KEY_FOLDER_NAME, "");
    }

    /** Sets the folder, or turns the automatic backup off with null; forgets how the last one went. */
    void setFolder(@Nullable Uri folder, @Nullable String name) {
        SharedPreferences.Editor editor = prefs.edit().clear();
        if (folder != null) {
            editor.putString(KEY_FOLDER, folder.toString()).putString(KEY_FOLDER_NAME, name);
        }
        editor.commit();
    }

    /** When the last backup was completed, in ms since the epoch; 0 if none was. */
    public long getLastSuccessAt() {
        return prefs.getLong(KEY_LAST_SUCCESS, 0);
    }

    /** The error of the last attempt, or null when it succeeded. */
    @Nullable
    public String getLastError() {
        return prefs.getString(KEY_LAST_ERROR, null);
    }

    public long getLastErrorAt() {
        return prefs.getLong(KEY_LAST_ERROR_AT, 0);
    }

    void recordSuccess(long now) {
        prefs.edit().putLong(KEY_LAST_SUCCESS, now).remove(KEY_LAST_ERROR).remove(KEY_LAST_ERROR_AT)
                .commit();
    }

    void recordError(@NonNull String message, long now) {
        prefs.edit().putString(KEY_LAST_ERROR, message).putLong(KEY_LAST_ERROR_AT, now).commit();
    }
}
