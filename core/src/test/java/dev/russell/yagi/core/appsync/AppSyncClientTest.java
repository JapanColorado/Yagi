package dev.russell.yagi.core.appsync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.zip.GZIPInputStream;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

/** The sync client against canned responses: an interceptor answers every call. */
public class AppSyncClientTest {

    private static final String SERVER = "https://sync.example.com/";

    /** Answers calls from a queue of canned responses and remembers the requests. */
    private static final class Canned implements Interceptor {
        final Deque<Object> responses = new ArrayDeque<>();
        final List<Request> requests = new ArrayList<>();
        final List<byte[]> bodies = new ArrayList<>();

        Canned then(int code, String json) {
            responses.add(new Response.Builder()
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(code == 200 ? "OK" : "Error")
                    .body(ResponseBody.create(json, MediaType.get("application/json"))));
            return this;
        }

        Canned thenFail(IOException e) {
            responses.add(e);
            return this;
        }

        @Override
        public Response intercept(Chain chain) throws IOException {
            Request request = chain.request();
            requests.add(request);
            if (request.body() != null) {
                Buffer buffer = new Buffer();
                request.body().writeTo(buffer);
                bodies.add(buffer.readByteArray());
            } else {
                bodies.add(null);
            }
            Object next = responses.poll();
            if (next instanceof IOException) {
                throw (IOException) next;
            }
            if (next == null) {
                throw new IOException("no canned response left");
            }
            return ((Response.Builder) next).request(request).build();
        }

        AppSyncClient client() throws AppSyncException {
            return new AppSyncClient(new OkHttpClient.Builder().addInterceptor(this).build(),
                    SERVER, " secret-token ");
        }
    }

    @Test
    public void fetchChangesParsesAndSortsByIdWithBearerToken() throws Exception {
        Canned canned = new Canned().then(200, "{\"changes\": ["
                + "{\"id\": 18, \"type\": \"favorite\", \"args\": {\"favorite\": true}, \"created_at\": \"x\"},"
                + "{\"id\": 17, \"type\": \"queue_add\", \"args\": {\"position\": \"next\"}},"
                + "{\"id\": \"bad\", \"type\": \"queue_add\"},"
                + "{\"id\": 19, \"type\": \"subscribe\"}]}");

        List<Change> changes = canned.client().fetchChanges();

        assertEquals(3, changes.size());
        assertEquals(17, changes.get(0).getId());
        assertEquals("queue_add", changes.get(0).getType());
        assertEquals("next", changes.get(0).getArgs().get("position").getAsString());
        assertEquals(18, changes.get(1).getId());
        assertEquals(19, changes.get(2).getId());
        assertEquals(0, changes.get(2).getArgs().size());
        Request request = canned.requests.get(0);
        assertEquals("GET", request.method());
        assertEquals("https://sync.example.com/v1/yagi/changes", request.url().toString());
        assertEquals("Bearer secret-token", request.header("Authorization"));
    }

    @Test
    public void postResultsSendsIdsStatusesAndMessages() throws Exception {
        Canned canned = new Canned().then(200, "{\"ok\": true, \"updated\": 2}");

        canned.client().postResults(Arrays.asList(ChangeResult.applied(17),
                ChangeResult.failed(18, "no episode matches guid g")));

        Request request = canned.requests.get(0);
        assertEquals("POST", request.method());
        assertEquals("https://sync.example.com/v1/yagi/changes/results", request.url().toString());
        JsonObject body = JsonParser.parseString(
                new String(canned.bodies.get(0), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonArray results = body.getAsJsonArray("results");
        assertEquals(2, results.size());
        JsonObject first = results.get(0).getAsJsonObject();
        assertEquals(17, first.get("id").getAsLong());
        assertEquals("applied", first.get("status").getAsString());
        assertFalse(first.has("message"));
        JsonObject second = results.get(1).getAsJsonObject();
        assertEquals("failed", second.get("status").getAsString());
        assertEquals("no episode matches guid g", second.get("message").getAsString());
        // ids are JSON integers: the server ignores results whose id is not an int
        assertEquals("17", first.get("id").toString());
    }

    @Test
    public void putSnapshotSendsGzipWithHeaders() throws Exception {
        Canned canned = new Canned().then(200, "{\"ok\": true}");
        String json = "{\"format\":1,\"feeds\":[]}";

        canned.client().putSnapshot(AppSyncEngine.gzip(json), "1.2.3");

        Request request = canned.requests.get(0);
        assertEquals("PUT", request.method());
        assertEquals("https://sync.example.com/v1/yagi/snapshot", request.url().toString());
        assertEquals("gzip", request.header("Content-Encoding"));
        assertEquals("1.2.3", request.header("X-App-Version"));
        assertTrue(request.body().contentType().toString().startsWith("application/json"));
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(canned.bodies.get(0)))) {
            assertEquals(json, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void refusedTokenIsNotTransient() throws Exception {
        Canned canned = new Canned().then(401, "{\"error\": \"unauthorized\"}");
        try {
            canned.client().fetchChanges();
            fail("expected an exception");
        } catch (AppSyncException e) {
            assertEquals(401, e.getHttpStatus());
            assertFalse(e.isTransient());
            assertTrue(e.getMessage(), e.getMessage().contains("refused the token"));
        }
    }

    @Test
    public void badRequestCarriesTheServersError() throws Exception {
        Canned canned = new Canned().then(400, "{\"error\": \"a yagi snapshot needs \\\"feeds\\\"\"}");
        try {
            canned.client().putSnapshot(AppSyncEngine.gzip("{}"), "1");
            fail("expected an exception");
        } catch (AppSyncException e) {
            assertEquals(400, e.getHttpStatus());
            assertFalse(e.isTransient());
            assertTrue(e.getMessage(), e.getMessage().contains("a yagi snapshot needs"));
        }
    }

    @Test
    public void networkFailureAndServerErrorsAreTransient() throws Exception {
        Canned canned = new Canned().thenFail(new IOException("connection refused")).then(503, "busy");
        try {
            canned.client().fetchChanges();
            fail("expected an exception");
        } catch (AppSyncException e) {
            assertTrue(e.isTransient());
            assertTrue(e.getMessage(), e.getMessage().contains("connection refused"));
        }
        try {
            canned.client().fetchChanges();
            fail("expected an exception");
        } catch (AppSyncException e) {
            assertEquals(503, e.getHttpStatus());
            assertTrue(e.isTransient());
        }
    }

    @Test
    public void answerWithoutChangesListIsAnError() throws Exception {
        Canned canned = new Canned().then(200, "<html>login</html>");
        try {
            canned.client().fetchChanges();
            fail("expected an exception");
        } catch (AppSyncException e) {
            assertFalse(e.isTransient());
        }
    }

    @Test
    public void serverUrlMustBeHttp() {
        assertNull(AppSyncClient.parseServerUrl("ftp://x"));
        assertNull(AppSyncClient.parseServerUrl("not a url"));
        assertEquals("http://10.0.2.2:18091/",
                String.valueOf(AppSyncClient.parseServerUrl("http://10.0.2.2:18091/")));
        try {
            new AppSyncClient(new OkHttpClient(), "nope", "t");
            fail("expected an exception");
        } catch (AppSyncException e) {
            assertTrue(e.getMessage().contains("nope"));
        }
    }

    @Test
    public void serverUnderAPathKeepsThePath() throws Exception {
        Canned canned = new Canned().then(200, "{\"changes\": []}");
        new AppSyncClient(new OkHttpClient.Builder().addInterceptor(canned).build(),
                "https://example.com/sync/", "t").fetchChanges();
        assertEquals("https://example.com/sync/v1/yagi/changes", canned.requests.get(0).url().toString());
    }
}
