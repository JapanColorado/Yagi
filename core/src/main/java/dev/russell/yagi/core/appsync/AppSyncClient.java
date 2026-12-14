package dev.russell.yagi.core.appsync;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * The three calls of the app sync protocol ({@code APP_SYNC.md} in the user's claude-setup repo)
 * for Yagi: fetch the changes Claude queued, report what became of them, and upload the snapshot.
 * Every call carries the app token as a bearer token. Plain OkHttp, so tests can inject a client.
 */
public final class AppSyncClient {

    static final String APP = "yagi";

    private static final MediaType JSON = MediaType.get("application/json");

    @NonNull
    private final OkHttpClient http;
    @NonNull
    private final HttpUrl base;
    @NonNull
    private final String token;

    /**
     * @throws AppSyncException when the server URL is not an http(s) URL
     */
    public AppSyncClient(@NonNull OkHttpClient http, @NonNull String serverUrl, @NonNull String token)
            throws AppSyncException {
        HttpUrl parsed = parseServerUrl(serverUrl);
        if (parsed == null) {
            throw new AppSyncException("The server URL is not a valid http(s) URL: " + serverUrl,
                    AppSyncException.NO_STATUS, null);
        }
        this.http = http.newBuilder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(120, TimeUnit.SECONDS)
                .build();
        this.base = parsed;
        this.token = token.trim();
    }

    /** The URL as entered, or null when it is not an http(s) URL. */
    @Nullable
    public static HttpUrl parseServerUrl(@NonNull String serverUrl) {
        String url = serverUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return HttpUrl.parse(url);
    }

    /** The pending changes, oldest first. */
    @WorkerThread
    @NonNull
    public List<Change> fetchChanges() throws AppSyncException {
        Request request = authorized(new Request.Builder().url(url("changes")).get()).build();
        String body = execute(request, "fetching changes");
        try {
            JsonElement parsed = JsonParser.parseString(body);
            JsonElement changes = parsed.isJsonObject() ? parsed.getAsJsonObject().get("changes") : null;
            if (changes == null || !changes.isJsonArray()) {
                throw new AppSyncException("The server's list of changes has no \"changes\"",
                        AppSyncException.NO_STATUS, null);
            }
            List<Change> out = new ArrayList<>();
            for (JsonElement element : changes.getAsJsonArray()) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject change = element.getAsJsonObject();
                JsonElement id = change.get("id");
                JsonElement type = change.get("type");
                JsonElement args = change.get("args");
                if (id == null || !id.isJsonPrimitive() || !id.getAsJsonPrimitive().isNumber()) {
                    continue;
                }
                out.add(new Change(id.getAsLong(),
                        type != null && type.isJsonPrimitive() ? type.getAsString() : "",
                        args != null && args.isJsonObject() ? args.getAsJsonObject() : new JsonObject()));
            }
            out.sort((a, b) -> Long.compare(a.getId(), b.getId()));
            return out;
        } catch (JsonParseException | IllegalStateException | NumberFormatException e) {
            throw new AppSyncException("The server's list of changes is not valid JSON",
                    AppSyncException.NO_STATUS, e);
        }
    }

    /** Reports what became of the changes. */
    @WorkerThread
    public void postResults(@NonNull List<ChangeResult> results) throws AppSyncException {
        JsonArray array = new JsonArray();
        for (ChangeResult result : results) {
            array.add(result.toJson());
        }
        JsonObject body = new JsonObject();
        body.add("results", array);
        Request request = authorized(new Request.Builder().url(url("changes/results"))
                .post(RequestBody.create(body.toString(), JSON))).build();
        execute(request, "reporting results");
    }

    /** Uploads the snapshot, already gzipped. */
    @WorkerThread
    public void putSnapshot(@NonNull byte[] gzippedJson, @NonNull String appVersion)
            throws AppSyncException {
        Request request = authorized(new Request.Builder().url(url("snapshot"))
                .header("Content-Encoding", "gzip")
                .header("X-App-Version", appVersion)
                .put(RequestBody.create(gzippedJson, JSON))).build();
        execute(request, "uploading the snapshot");
    }

    @NonNull
    private HttpUrl url(@NonNull String path) {
        return base.newBuilder().addPathSegment("v1").addPathSegment(APP)
                .addPathSegments(path).build();
    }

    @NonNull
    private Request.Builder authorized(@NonNull Request.Builder builder) {
        return builder.header("Authorization", "Bearer " + token);
    }

    @NonNull
    private String execute(@NonNull Request request, @NonNull String what) throws AppSyncException {
        try (Response response = http.newCall(request).execute()) {
            String text = response.body().string();
            if (response.isSuccessful()) {
                return text;
            }
            int code = response.code();
            throw new AppSyncException(describeFailure(what, code, text), code, null);
        } catch (IOException e) {
            String detail = e.getMessage();
            throw new AppSyncException("Could not reach the sync server while " + what
                    + (detail == null || detail.isEmpty() ? "" : ": " + detail),
                    AppSyncException.NO_STATUS, e);
        }
    }

    @NonNull
    static String describeFailure(@NonNull String what, int code, @Nullable String body) {
        if (code == 401 || code == 403) {
            return "The sync server refused the token (HTTP " + code + ")";
        }
        if (code == 404) {
            return "The sync server has no Yagi endpoint at this URL (HTTP 404)";
        }
        String error = null;
        if (body != null) {
            try {
                JsonElement parsed = JsonParser.parseString(body);
                if (parsed.isJsonObject() && parsed.getAsJsonObject().has("error")) {
                    error = parsed.getAsJsonObject().get("error").getAsString();
                }
            } catch (JsonParseException | IllegalStateException | UnsupportedOperationException e) {
                error = null;
            }
        }
        return "The sync server answered HTTP " + code + " while " + what
                + (error == null ? "" : ": " + error);
    }
}
