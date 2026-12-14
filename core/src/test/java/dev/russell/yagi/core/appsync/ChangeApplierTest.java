package dev.russell.yagi.core.appsync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Argument checking and dispatch of each change type, against an in-memory library. */
@RunWith(RobolectricTestRunner.class)
public class ChangeApplierTest {

    /** Two feeds with episodes 1..3 in feed A and 4 in feed B; episode 2 shares guid "dup" with 4. */
    private static class FakeLibrary implements Library {
        final Map<Long, String[]> episodes = new LinkedHashMap<>(); // id -> guid, url, feedUrl, title
        final Set<String> subscriptions = new HashSet<>(Arrays.asList("https://a.example/feed"));
        final List<Long> queue = new ArrayList<>(Arrays.asList(1L, 3L));
        final Set<Long> favorites = new HashSet<>();
        final Map<Long, Boolean> played = new LinkedHashMap<>();
        final List<String> log = new ArrayList<>();
        String subscribeFailure;

        FakeLibrary() {
            episodes.put(1L, new String[]{"g1", "https://a.example/1.mp3", "https://a.example/feed", "One"});
            episodes.put(2L, new String[]{"dup", "https://a.example/2.mp3", "https://a.example/feed", "Two"});
            episodes.put(3L, new String[]{"g3", "https://a.example/3.mp3", "https://a.example/feed", "Three"});
            episodes.put(4L, new String[]{"dup", "https://b.example/4.mp3", "https://b.example/feed", "Four"});
        }

        @Nullable
        @Override
        public Episode findEpisode(@Nullable String guid, @Nullable String url, @Nullable String feedUrl) {
            if (feedUrl != null) {
                for (Map.Entry<Long, String[]> e : episodes.entrySet()) {
                    String[] v = e.getValue();
                    if (feedUrl.equals(v[2]) && (v[0].equals(guid) || v[1].equals(url))) {
                        return new Episode(e.getKey(), v[3], 3_600_000);
                    }
                }
            }
            for (Map.Entry<Long, String[]> e : episodes.entrySet()) {
                String[] v = e.getValue();
                if (v[0].equals(guid) || v[1].equals(url)) {
                    return new Episode(e.getKey(), v[3], 3_600_000);
                }
            }
            return null;
        }

        @Nullable
        @Override
        public String subscribe(@NonNull String url) throws ChangeFailure {
            if (subscribeFailure != null) {
                throw new ChangeFailure(subscribeFailure);
            }
            log.add("subscribe " + url);
            return subscriptions.add(url) ? null : "already subscribed";
        }

        @Nullable
        @Override
        public String unsubscribe(@NonNull String url) throws ChangeFailure {
            if (!subscriptions.remove(url)) {
                throw new ChangeFailure("not subscribed to a feed with the URL " + url);
            }
            log.add("unsubscribe " + url);
            return null;
        }

        @NonNull
        @Override
        public List<Long> queue() {
            return new ArrayList<>(queue);
        }

        @Override
        public void enqueue(long episodeId, boolean next) {
            queue.add(next ? 0 : queue.size(), episodeId);
            log.add((next ? "next " : "last ") + episodeId);
        }

        @Override
        public void dequeue(long episodeId) {
            queue.remove(episodeId);
            log.add("dequeue " + episodeId);
        }

        @Override
        public void moveInQueue(long episodeId, int index) {
            queue.remove(episodeId);
            queue.add(index, episodeId);
            log.add("move " + episodeId + " " + index);
        }

        @Override
        public void setPlayed(long episodeId, boolean isPlayed) {
            played.put(episodeId, isPlayed);
            log.add("played " + episodeId + " " + isPlayed);
        }

        @Override
        public boolean isFavorite(long episodeId) {
            return favorites.contains(episodeId);
        }

        @Override
        public void setFavorite(long episodeId, boolean favorite) {
            if (favorite) {
                favorites.add(episodeId);
            } else {
                favorites.remove(episodeId);
            }
            log.add("favorite " + episodeId + " " + favorite);
        }

        @Override
        public void addBookmark(long episodeId, long positionMs, @Nullable String note) {
            log.add("bookmark " + episodeId + " " + positionMs + " " + note);
        }
    }

    private final FakeLibrary library = new FakeLibrary();
    private final ChangeApplier applier = new ChangeApplier(library);

    private ChangeResult apply(String type, String argsJson) {
        JsonObject args = JsonParser.parseString(argsJson).getAsJsonObject();
        return applier.apply(new Change(7, type, args));
    }

    private static void assertApplied(ChangeResult result) {
        assertTrue(String.valueOf(result), result.isApplied());
        assertEquals(7, result.getId());
    }

    private static void assertFailed(ChangeResult result, String messagePart) {
        assertFalse(String.valueOf(result), result.isApplied());
        assertEquals("failed", result.getStatus());
        assertTrue(result.getMessage(), String.valueOf(result.getMessage()).contains(messagePart));
    }

    @Test
    public void subscribeAndUnsubscribe() {
        assertApplied(apply("subscribe", "{\"url\": \" https://c.example/feed \"}"));
        assertTrue(library.subscriptions.contains("https://c.example/feed"));
        ChangeResult again = apply("subscribe", "{\"url\": \"https://c.example/feed\"}");
        assertApplied(again);
        assertEquals("already subscribed", again.getMessage());

        assertApplied(apply("unsubscribe", "{\"url\": \"https://c.example/feed\"}"));
        assertFailed(apply("unsubscribe", "{\"url\": \"https://c.example/feed\"}"), "not subscribed");
    }

    @Test
    public void subscribeChecksTheUrl() {
        assertFailed(apply("subscribe", "{}"), "missing \"url\"");
        assertFailed(apply("subscribe", "{\"url\": \"file:///sdcard/x\"}"), "http(s)");
        library.subscribeFailure = "could not download the feed";
        assertFailed(apply("subscribe", "{\"url\": \"https://d.example/feed\"}"), "could not download");
    }

    @Test
    public void queueAddNextLastAndAlreadyQueued() {
        assertApplied(apply("queue_add", "{\"episode\": {\"guid\": \"g1\"}, \"position\": \"last\"}"));
        assertEquals(Arrays.asList(1L, 3L), library.queue);
        assertTrue(library.log.isEmpty());

        assertApplied(apply("queue_add", "{\"episode\": {\"url\": \"https://b.example/4.mp3\"}, \"position\": \"next\"}"));
        assertEquals(Arrays.asList(4L, 1L, 3L), library.queue);

        assertApplied(apply("queue_add", "{\"episode\": {\"guid\": \"dup\", \"feed_url\": \"https://a.example/feed\"}}"));
        assertEquals("guid shared by two feeds resolves within feed_url, default is last",
                Arrays.asList(4L, 1L, 3L, 2L), library.queue);

        assertFailed(apply("queue_add", "{\"episode\": {\"guid\": \"g3\"}, \"position\": \"top\"}"), "position");
    }

    @Test
    public void unknownEpisodeFailsWithWhatWasLookedFor() {
        ChangeResult result = apply("queue_add",
                "{\"episode\": {\"guid\": \"bogus\", \"title\": \"Nope\", \"url\": null, \"feed_url\": \"https://a.example/feed\"}}");
        assertFailed(result, "no episode matches \"Nope\" guid bogus (feed https://a.example/feed)");
        assertFailed(apply("favorite", "{\"episode\": {\"title\": \"x\"}, \"favorite\": true}"),
                "needs a guid or a url");
        assertFailed(apply("favorite", "{\"favorite\": true}"), "missing \"episode\"");
    }

    @Test
    public void queueRemoveAndMove() {
        assertApplied(apply("queue_move", "{\"episode\": {\"guid\": \"g3\"}, \"index\": 0}"));
        assertEquals(Arrays.asList(3L, 1L), library.queue);

        ChangeResult clamped = apply("queue_move", "{\"episode\": {\"guid\": \"g3\"}, \"index\": 99}");
        assertApplied(clamped);
        assertEquals(Arrays.asList(1L, 3L), library.queue);
        assertTrue(clamped.getMessage(), clamped.getMessage().contains("moved to 1"));

        assertFailed(apply("queue_move", "{\"episode\": {\"guid\": \"dup\", \"feed_url\": \"https://b.example/feed\"}, \"index\": 0}"),
                "not in the queue");
        assertFailed(apply("queue_move", "{\"episode\": {\"guid\": \"g3\"}}"), "missing \"index\"");

        assertApplied(apply("queue_remove", "{\"episode\": {\"guid\": \"g1\"}}"));
        assertEquals(Arrays.asList(3L), library.queue);
        ChangeResult notQueued = apply("queue_remove", "{\"episode\": {\"guid\": \"g1\"}}");
        assertApplied(notQueued);
        assertEquals("was not in the queue", notQueued.getMessage());
    }

    @Test
    public void markPlayedAndFavorite() {
        assertApplied(apply("mark_played", "{\"episode\": {\"guid\": \"g1\"}, \"played\": true}"));
        assertApplied(apply("mark_played", "{\"episode\": {\"guid\": \"g3\"}, \"played\": false}"));
        assertEquals(Boolean.TRUE, library.played.get(1L));
        assertEquals(Boolean.FALSE, library.played.get(3L));
        assertFailed(apply("mark_played", "{\"episode\": {\"guid\": \"g1\"}, \"played\": \"yes\"}"),
                "missing \"played\"");

        assertApplied(apply("favorite", "{\"episode\": {\"guid\": \"g1\"}, \"favorite\": true}"));
        assertTrue(library.favorites.contains(1L));
        ChangeResult again = apply("favorite", "{\"episode\": {\"guid\": \"g1\"}, \"favorite\": true}");
        assertApplied(again);
        assertEquals("was already a favorite", again.getMessage());
        assertApplied(apply("favorite", "{\"episode\": {\"guid\": \"g1\"}, \"favorite\": false}"));
        assertFalse(library.favorites.contains(1L));
    }

    @Test
    public void addBookmark() {
        assertApplied(apply("add_bookmark",
                "{\"episode\": {\"guid\": \"g1\"}, \"position_ms\": 61000, \"note\": \"  the good part \"}"));
        assertApplied(apply("add_bookmark", "{\"episode\": {\"guid\": \"g1\"}, \"position_ms\": 5000, \"note\": \"\"}"));
        assertEquals(Arrays.asList("bookmark 1 61000 the good part", "bookmark 1 5000 null"), library.log);
        assertFailed(apply("add_bookmark", "{\"episode\": {\"guid\": \"g1\"}, \"position_ms\": -1}"), "negative");
        assertFailed(apply("add_bookmark", "{\"episode\": {\"guid\": \"g1\"}, \"position_ms\": 4000000}"),
                "past the end");
        assertFailed(apply("add_bookmark", "{\"episode\": {\"guid\": \"g1\"}}"), "missing \"position_ms\"");
    }

    @Test
    public void unknownTypeFails() {
        ChangeResult result = apply("delete_everything", "{}");
        assertFailed(result, "unsupported change type");
        assertEquals("unsupported change type", result.getMessage());
    }

    @Test
    public void crashInTheLibraryBecomesAFailure() {
        Library broken = new FakeLibrary() {
            @Override
            public void setFavorite(long episodeId, boolean favorite) {
                throw new IllegalStateException("database closed");
            }
        };
        ChangeResult result = new ChangeApplier(broken).apply(new Change(9, "favorite",
                JsonParser.parseString("{\"episode\": {\"guid\": \"g1\"}, \"favorite\": true}").getAsJsonObject()));
        assertFalse(result.isApplied());
        assertTrue(result.getMessage(), result.getMessage().contains("database closed"));
    }

    @Test
    public void longMessagesAreCut() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            text.append("long ");
        }
        ChangeResult result = ChangeResult.failed(1, text.toString());
        assertEquals(ChangeResult.MAX_MESSAGE, String.valueOf(result.getMessage()).length());
        assertNull(ChangeResult.applied(1).getMessage());
    }
}
