package dev.russell.yagi.core.appsync;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * Claude sync's settings and bookkeeping, in their own private SharedPreferences file
 * ({@link #FILE}): the server URL and the app token, the time of the last successful sync and the
 * last error, what the last snapshot upload was, and the results of the last
 * {@link #REMEMBERED_RESULTS} changes applied. The file is left out of the settings export
 * ({@code PreferencesBackup}) and of Android Auto Backup ({@code backup_rules.xml},
 * {@code data_extraction_rules.xml}), so the token never leaves the phone.
 */
public final class AppSyncSettings {

    /** Name of the SharedPreferences file. */
    public static final String FILE = "appsync";

    /** How many applied changes are remembered, so that a change sent again is not applied twice. */
    static final int REMEMBERED_RESULTS = 200;

    private static final String KEY_URL = "server_url";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_LAST_SUCCESS = "last_success_at";
    private static final String KEY_LAST_ERROR = "last_error";
    private static final String KEY_LAST_ERROR_AT = "last_error_at";
    private static final String KEY_UPLOAD_HASH = "last_upload_hash";
    private static final String KEY_UPLOAD_AT = "last_upload_at";
    private static final String KEY_RESULTS = "results";

    @NonNull
    private final SharedPreferences prefs;

    public AppSyncSettings(@NonNull SharedPreferences prefs) {
        this.prefs = prefs;
    }

    @NonNull
    public static AppSyncSettings of(@NonNull Context context) {
        return new AppSyncSettings(context.getApplicationContext()
                .getSharedPreferences(FILE, Context.MODE_PRIVATE));
    }

    /** The server URL, without a trailing slash; empty when none was stored. */
    @NonNull
    public String getServerUrl() {
        String url = prefs.getString(KEY_URL, null);
        url = url == null ? "" : url.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    @Nullable
    public String getToken() {
        String token = prefs.getString(KEY_TOKEN, null);
        return token == null || token.trim().isEmpty() ? null : token.trim();
    }

    /** Sync runs only with both a server URL and a token. */
    public boolean isConfigured() {
        return getToken() != null && !getServerUrl().isEmpty();
    }

    /**
     * Stores the server URL and token; sync is off while either is blank. Changing either forgets the upload bookkeeping, so the next sync uploads a snapshot.
     */
    public void setServer(@Nullable String url, @Nullable String token) {
        String cleanUrl = url == null ? "" : url.trim();
        String cleanToken = token == null ? "" : token.trim();
        SharedPreferences.Editor editor = prefs.edit();
        if (cleanUrl.isEmpty()) {
            editor.remove(KEY_URL);
        } else {
            editor.putString(KEY_URL, cleanUrl);
        }
        if (cleanToken.isEmpty()) {
            editor.remove(KEY_TOKEN);
        } else {
            editor.putString(KEY_TOKEN, cleanToken);
        }
        editor.remove(KEY_UPLOAD_HASH).remove(KEY_UPLOAD_AT).remove(KEY_LAST_ERROR)
                .remove(KEY_LAST_ERROR_AT).commit();
    }

    /** When the last sync cycle completed, in ms since the epoch; 0 if none ever did. */
    public long getLastSuccessAt() {
        return prefs.getLong(KEY_LAST_SUCCESS, 0);
    }

    /** The error of the last sync attempt, or null when it succeeded. */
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

    @Nullable
    String getLastUploadHash() {
        return prefs.getString(KEY_UPLOAD_HASH, null);
    }

    long getLastUploadAt() {
        return prefs.getLong(KEY_UPLOAD_AT, 0);
    }

    void recordUpload(@NonNull String hash, long now) {
        prefs.edit().putString(KEY_UPLOAD_HASH, hash).putLong(KEY_UPLOAD_AT, now).commit();
    }

    /** The result reported earlier for a change id, or null if this phone never applied it. */
    @Nullable
    ChangeResult rememberedResult(long changeId) {
        for (ChangeResult result : readResults()) {
            if (result.getId() == changeId) {
                return result;
            }
        }
        return null;
    }

    /** Remembers a result, dropping the oldest beyond {@link #REMEMBERED_RESULTS}. */
    void remember(@NonNull ChangeResult result) {
        List<ChangeResult> results = readResults();
        for (int i = results.size() - 1; i >= 0; i--) {
            if (results.get(i).getId() == result.getId()) {
                results.remove(i);
            }
        }
        results.add(result);
        while (results.size() > REMEMBERED_RESULTS) {
            results.remove(0);
        }
        JsonArray array = new JsonArray();
        for (ChangeResult r : results) {
            array.add(r.toJson());
        }
        // commit, not apply: the result must be on disk before the change is reported, or a
        // crash in between would apply the change a second time
        prefs.edit().putString(KEY_RESULTS, array.toString()).commit();
    }

    @NonNull
    private List<ChangeResult> readResults() {
        List<ChangeResult> out = new ArrayList<>();
        String stored = prefs.getString(KEY_RESULTS, null);
        if (stored == null) {
            return out;
        }
        try {
            JsonElement parsed = JsonParser.parseString(stored);
            if (parsed.isJsonArray()) {
                for (JsonElement element : parsed.getAsJsonArray()) {
                    ChangeResult result = element.isJsonObject()
                            ? ChangeResult.fromJson(element.getAsJsonObject()) : null;
                    if (result != null) {
                        out.add(result);
                    }
                }
            }
        } catch (JsonParseException | IllegalStateException e) {
            // A damaged list is dropped; the worst case is one change applied a second time.
            return new ArrayList<>();
        }
        return out;
    }
}
