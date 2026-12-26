package dev.russell.yagi.core.appsync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

/** The sync cycle against a fake server: idempotent application, results, snapshot uploads. */
@RunWith(RobolectricTestRunner.class)
public class AppSyncEngineTest {

    private static final long HOUR = 60L * 60 * 1000;
    private static final long T0 = 1_800_000_000_000L;

    /** A server with a list of pending changes that records what the app sends. */
    private static final class FakeServer implements Interceptor {
        String changes = "{\"changes\": []}";
        int resultsStatus = 200;
        final List<String> calls = new ArrayList<>();
        final List<String> resultBodies = new ArrayList<>();
        int snapshots;

        @NonNull
        @Override
        public Response intercept(Chain chain) throws IOException {
            Request request = chain.request();
            String path = request.url().encodedPath();
            calls.add(request.method() + " " + path);
            int code = 200;
            String body = "{\"ok\": true}";
            if (path.endsWith("/changes")) {
                body = changes;
            } else if (path.endsWith("/changes/results")) {
                Buffer buffer = new Buffer();
                request.body().writeTo(buffer);
                resultBodies.add(buffer.readString(StandardCharsets.UTF_8));
                code = resultsStatus;
            } else if (path.endsWith("/snapshot")) {
                snapshots++;
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(code).message("x")
                    .body(ResponseBody.create(body, MediaType.get("application/json"))).build();
        }
    }

    /** How many favourite changes reached the library. */
    private static final class CountingApplier {
        int applied;
    }

    private FakeServer server;
    private AppSyncSettings settings;
    private CountingApplier counter;
    private JsonObject snapshot;
    private AppSyncEngine engine;

    @Before
    public void setUp() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        context.getSharedPreferences(AppSyncSettings.FILE, Context.MODE_PRIVATE).edit().clear().commit();
        settings = AppSyncSettings.of(context);
        settings.setServer("https://sync.example.com", "token");
        server = new FakeServer();
        counter = new CountingApplier();
        snapshot = JsonParser.parseString("{\"feeds\": [], \"episodes\": []}").getAsJsonObject();
        AppSyncClient client = new AppSyncClient(
                new OkHttpClient.Builder().addInterceptor(server).build(), settings.getServerUrl(), "token");
        engine = new AppSyncEngine(client, settings, new ChangeApplier(new NoLibrary() {
            @Override
            public void setFavorite(long episodeId, boolean favorite) {
                counter.applied++;
            }
        }), () -> snapshot, "1.0");
    }

    private static final String FAVORITE_17 = "{\"id\": 17, \"type\": \"favorite\", "
            + "\"args\": {\"episode\": {\"guid\": \"g\"}, \"favorite\": true}}";

    @Test
    public void appliesReportsAndUploadsThenSkipsAnUnchangedSnapshot() throws Exception {
        server.changes = "{\"changes\": [" + FAVORITE_17 + ", {\"id\": 18, \"type\": \"nope\", \"args\": {}}]}";

        AppSyncEngine.Outcome outcome = engine.run(T0);

        assertEquals(1, outcome.applied);
        assertEquals(1, outcome.failed);
        assertTrue(outcome.uploaded);
        assertEquals(1, counter.applied);
        assertEquals(List.of("GET /v1/yagi/changes", "POST /v1/yagi/changes/results", "PUT /v1/yagi/snapshot"),
                server.calls);
        JsonObject results = JsonParser.parseString(server.resultBodies.get(0)).getAsJsonObject();
        assertEquals(17, results.getAsJsonArray("results").get(0).getAsJsonObject().get("id").getAsLong());
        assertEquals("unsupported change type", results.getAsJsonArray("results").get(1)
                .getAsJsonObject().get("message").getAsString());
        assertEquals(T0, settings.getLastSuccessAt());
        assertNull(settings.getLastError());

        server.changes = "{\"changes\": []}";
        server.calls.clear();
        AppSyncEngine.Outcome second = engine.run(T0 + HOUR);
        assertFalse("nothing changed: no upload", second.uploaded);
        assertEquals(List.of("GET /v1/yagi/changes"), server.calls);

        snapshot.add("queue", JsonParser.parseString("[1]"));
        assertTrue("the snapshot changed", engine.run(T0 + 2 * HOUR).uploaded);
        assertFalse(engine.run(T0 + 3 * HOUR).uploaded);
        assertTrue("re-uploaded after a day", engine.run(T0 + 27 * HOUR).uploaded);
    }

    @Test
    public void aChangeSentAgainIsReportedFromMemoryNotAppliedTwice() throws Exception {
        server.changes = "{\"changes\": [" + FAVORITE_17 + "]}";
        server.resultsStatus = 503;
        try {
            engine.run(T0);
            fail("the results could not be reported");
        } catch (AppSyncException e) {
            assertTrue(e.isTransient());
        }
        assertEquals(1, counter.applied);
        assertTrue(String.valueOf(settings.getLastError()).contains("503"));
        assertEquals(0, server.snapshots);

        server.resultsStatus = 200;
        engine.run(T0 + HOUR);

        assertEquals("not applied a second time", 1, counter.applied);
        assertEquals(2, server.resultBodies.size());
        assertEquals(server.resultBodies.get(0), server.resultBodies.get(1));
        assertNull(settings.getLastError());
        assertEquals(1, server.snapshots);
    }

    @Test
    public void rememberedResultsAreCapped() {
        for (long id = 1; id <= AppSyncSettings.REMEMBERED_RESULTS + 5; id++) {
            settings.remember(ChangeResult.applied(id));
        }
        assertNull(settings.rememberedResult(1));
        assertNull(settings.rememberedResult(5));
        assertEquals("applied", settings.rememberedResult(6).getStatus());
        settings.remember(ChangeResult.failed(300, "why"));
        assertEquals("why", settings.rememberedResult(300).getMessage());
    }

    @Test
    public void syncIsOffUntilBothUrlAndTokenAreSet() {
        settings.setServer("  ", "tok ");
        assertEquals("", settings.getServerUrl());
        assertEquals("tok", settings.getToken());
        assertFalse("no URL, no sync", settings.isConfigured());
        settings.setServer("https://sync.example.com/ ", "tok");
        assertEquals("https://sync.example.com", settings.getServerUrl());
        assertTrue(settings.isConfigured());
        settings.setServer("http://10.0.2.2:18091/", null);
        assertEquals("http://10.0.2.2:18091", settings.getServerUrl());
        assertFalse(settings.isConfigured());
    }

    /** A library that knows one episode (guid "g") and supports nothing else. */
    private static class NoLibrary implements Library {
        @Override
        public Episode findEpisode(String guid, String url, String feedUrl) {
            return "g".equals(guid) ? new Episode(1, "G", 0) : null;
        }

        @Override
        public String subscribe(@NonNull String url) throws ChangeFailure {
            throw new ChangeFailure("no");
        }

        @Override
        public String unsubscribe(@NonNull String url) throws ChangeFailure {
            throw new ChangeFailure("no");
        }

        @NonNull
        @Override
        public List<PlaylistInfo> playlists() {
            return new ArrayList<>(Collections.singletonList(new PlaylistInfo(1, "Queue", null, false)));
        }

        @NonNull
        @Override
        public List<Long> queue(long playlistId) {
            return new ArrayList<>();
        }

        @Override
        public void enqueue(long playlistId, long episodeId, boolean next) {
        }

        @Override
        public void dequeue(long playlistId, long episodeId) {
        }

        @Override
        public void moveInQueue(long playlistId, long episodeId, int index) {
        }

        @Override
        public long createPlaylist(@NonNull String name) throws ChangeFailure {
            throw new ChangeFailure("no");
        }

        @Override
        public void renamePlaylist(long playlistId, @NonNull String name) throws ChangeFailure {
            throw new ChangeFailure("no");
        }

        @Override
        public void deletePlaylist(long playlistId) throws ChangeFailure {
            throw new ChangeFailure("no");
        }

        @Override
        public void activatePlaylist(long playlistId) throws ChangeFailure {
            throw new ChangeFailure("no");
        }

        @Override
        public void setPlayed(long episodeId, boolean played) {
        }

        @Override
        public boolean isFavorite(long episodeId) {
            return false;
        }

        @Override
        public void setFavorite(long episodeId, boolean favorite) {
        }

        @Override
        public boolean isHidden(long episodeId) {
            return false;
        }

        @Override
        public void setHidden(long episodeId, boolean hidden) {
        }

        @Override
        public int getRating(long episodeId) {
            return 0;
        }

        @Override
        public void setRating(long episodeId, int rating) {
        }

        @Override
        public void addBookmark(long episodeId, long positionMs, String note) {
        }
    }
}
