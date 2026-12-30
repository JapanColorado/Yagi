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
        final Set<Long> hidden = new HashSet<>();
        final java.util.Map<Long, Integer> ratings = new java.util.HashMap<>();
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

        /** Playlist id to name and episodes; 1 is {@link #queue}, which was once named "Morning". */
        final Map<Long, String> playlistNames = new LinkedHashMap<>();
        final Map<Long, List<Long>> playlistEntries = new LinkedHashMap<>();
        long activeId = 1;
        long nextPlaylistId = 2;

        {
            playlistNames.put(1L, "Queue");
            playlistEntries.put(1L, queue);
        }

        @NonNull
        @Override
        public List<PlaylistInfo> playlists() {
            List<PlaylistInfo> out = new ArrayList<>();
            for (Map.Entry<Long, String> e : playlistNames.entrySet()) {
                boolean isQueue = e.getKey() == 1;
                out.add(new PlaylistInfo(e.getKey(), e.getValue(), isQueue ? "Morning" : null,
                        !isQueue && e.getKey() == activeId));
            }
            return out;
        }

        @NonNull
        @Override
        public List<Long> queue(long playlistId) {
            return new ArrayList<>(playlistEntries.get(playlistId));
        }

        @Override
        public void enqueue(long playlistId, long episodeId, boolean next) {
            List<Long> list = playlistEntries.get(playlistId);
            list.add(next ? 0 : list.size(), episodeId);
            log.add((next ? "next " : "last ") + episodeId + (playlistId == 1 ? "" : " in " + playlistId));
        }

        @Override
        public void dequeue(long playlistId, long episodeId) {
            playlistEntries.get(playlistId).remove(episodeId);
            log.add("dequeue " + episodeId);
        }

        @Override
        public void moveInQueue(long playlistId, long episodeId, int index) {
            List<Long> list = playlistEntries.get(playlistId);
            list.remove(episodeId);
            list.add(index, episodeId);
            log.add("move " + episodeId + " " + index);
        }

        @Override
        public long createPlaylist(@NonNull String name) {
            long id = nextPlaylistId++;
            playlistNames.put(id, name);
            playlistEntries.put(id, new ArrayList<>());
            log.add("create " + name);
            return id;
        }

        @Override
        public void renamePlaylist(long playlistId, @NonNull String name) {
            playlistNames.put(playlistId, name);
            log.add("rename " + playlistId + " " + name);
        }

        @Override
        public void deletePlaylist(long playlistId) {
            playlistNames.remove(playlistId);
            playlistEntries.remove(playlistId);
            if (activeId == playlistId) {
                activeId = 1;
            }
            log.add("delete " + playlistId);
        }

        @Override
        public void activatePlaylist(long playlistId) {
            activeId = playlistId;
            log.add("activate " + playlistId);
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
        public boolean isHidden(long episodeId) {
            return hidden.contains(episodeId);
        }

        @Override
        public void setHidden(long episodeId, boolean hide) {
            if (hide) {
                hidden.add(episodeId);
            } else {
                hidden.remove(episodeId);
            }
            log.add("hidden " + episodeId + " " + hide);
        }

        @Override
        public int getRating(long episodeId) {
            Integer rating = ratings.get(episodeId);
            return rating != null ? rating : 0;
        }

        @Override
        public void setRating(long episodeId, int rating) {
            ratings.put(episodeId, rating);
            log.add("rated " + episodeId + " " + rating);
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
    public void hide() {
        assertApplied(apply("hide", "{\"episode\": {\"guid\": \"g1\"}, \"hidden\": true}"));
        assertTrue(library.hidden.contains(1L));
        ChangeResult again = apply("hide", "{\"episode\": {\"guid\": \"g1\"}, \"hidden\": true}");
        assertApplied(again);
        assertEquals("was already hidden", again.getMessage());
        assertEquals(1, library.log.stream().filter(l -> l.startsWith("hidden ")).count());

        assertApplied(apply("hide", "{\"episode\": {\"guid\": \"g1\"}, \"hidden\": false}"));
        assertFalse(library.hidden.contains(1L));
        ChangeResult shown = apply("hide", "{\"episode\": {\"guid\": \"g1\"}, \"hidden\": false}");
        assertApplied(shown);
        assertEquals("was not hidden", shown.getMessage());

        assertFailed(apply("hide", "{\"episode\": {\"guid\": \"g1\"}}"), "missing \"hidden\"");
        assertFailed(apply("hide", "{\"episode\": {\"guid\": \"nope\"}, \"hidden\": true}"),
                "no episode");
    }

    @Test
    public void rate() {
        assertApplied(apply("rate", "{\"episode\": {\"guid\": \"g1\"}, \"rating\": \"down\"}"));
        assertEquals(-1, library.getRating(1L));
        ChangeResult again = apply("rate", "{\"episode\": {\"guid\": \"g1\"}, \"rating\": \"down\"}");
        assertApplied(again);
        assertEquals("was already rated down", again.getMessage());
        assertEquals(1, library.log.stream().filter(l -> l.startsWith("rated ")).count());

        assertApplied(apply("rate", "{\"episode\": {\"guid\": \"g1\"}, \"rating\": \"up\"}"));
        assertEquals(1, library.getRating(1L));
        assertApplied(apply("rate", "{\"episode\": {\"guid\": \"g1\"}, \"rating\": \"none\"}"));
        assertEquals(0, library.getRating(1L));
        ChangeResult none = apply("rate", "{\"episode\": {\"guid\": \"g1\"}, \"rating\": \"none\"}");
        assertApplied(none);
        assertEquals("was not rated", none.getMessage());

        assertFailed(apply("rate", "{\"episode\": {\"guid\": \"g1\"}}"), "missing \"rating\"");
        assertFailed(apply("rate", "{\"episode\": {\"guid\": \"g1\"}, \"rating\": \"meh\"}"),
                "rating must be");
        assertFailed(apply("rate", "{\"episode\": {\"guid\": \"nope\"}, \"rating\": \"up\"}"),
                "no episode");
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
    public void playlistsCreateRenameActivateDelete() {
        assertApplied(apply("playlist_create", "{\"name\": \"  Commute \"}"));
        assertEquals("Commute", library.playlistNames.get(2L));
        assertEquals(1, library.activeId);
        assertFailed(apply("playlist_create", "{\"name\": \"commute\"}"), "already is a playlist");
        assertFailed(apply("playlist_create", "{\"name\": \" \"}"), "missing \"name\"");

        ChangeResult made = apply("playlist_create", "{\"name\": \"Bedtime\", \"activate\": true}");
        assertApplied(made);
        assertEquals(3, library.activeId);

        assertApplied(apply("playlist_rename", "{\"playlist\": \"COMMUTE\", \"name\": \"Drive\"}"));
        assertEquals("Drive", library.playlistNames.get(2L));
        assertFailed(apply("playlist_rename", "{\"playlist\": \"Drive\", \"name\": \"bedtime\"}"),
                "already is a playlist");
        assertFailed(apply("playlist_rename", "{\"playlist\": \"Nope\", \"name\": \"x\"}"),
                "no playlist is named \"Nope\"");

        assertApplied(apply("playlist_activate", "{\"playlist\": \"drive\"}"));
        assertEquals(2, library.activeId);
        assertEquals("was already the current playlist",
                apply("playlist_activate", "{\"playlist\": \"Drive\"}").getMessage());

        ChangeResult deleted = apply("playlist_delete", "{\"playlist\": \"Drive\"}");
        assertApplied(deleted);
        assertTrue(deleted.getMessage(), deleted.getMessage().contains("does not go on after the queue any more"));
        assertApplied(apply("playlist_delete", "{\"playlist\": \"Bedtime\"}"));
        assertFailed(apply("playlist_delete", "{\"playlist\": \"Queue\"}"), "queue cannot be deleted");
        assertFailed(apply("playlist_rename", "{\"playlist\": \"Queue\", \"name\": \"x\"}"),
                "queue cannot be renamed");
        assertFailed(apply("playlist_create", "{\"name\": \"queue\"}"), "already is a playlist");
    }

    /** Changes made before the update name the queue the way it was called then. */
    @Test
    public void theQueueStillAnswersToTheNamesItHadAsAPlaylist() {
        for (String name : Arrays.asList("Default", "playlist", "Morning", "Queue")) {
            library.queue.clear();
            assertApplied(apply("queue_add", "{\"episode\": {\"guid\": \"g1\"}, \"playlist\": \"" + name + "\"}"));
            assertEquals(name, Arrays.asList(1L), library.queue);
        }
        // a playlist that really has such a name comes first
        assertApplied(apply("playlist_create", "{\"name\": \"Default\"}"));
        assertApplied(apply("queue_add", "{\"episode\": {\"guid\": \"g3\"}, \"playlist\": \"default\"}"));
        assertEquals(Arrays.asList(3L), library.playlistEntries.get(2L));
        assertEquals(Arrays.asList(1L), library.queue);
    }

    @Test
    public void queueChangesTargetANamedPlaylist() {
        assertApplied(apply("playlist_create", "{\"name\": \"Later\"}"));
        assertApplied(apply("queue_add", "{\"episode\": {\"guid\": \"g1\"}, \"playlist\": \"later\"}"));
        assertApplied(apply("queue_add", "{\"episode\": {\"guid\": \"g3\"}, \"playlist\": \"Later\", \"position\": \"next\"}"));
        assertEquals(Arrays.asList(3L, 1L), library.playlistEntries.get(2L));
        assertEquals(Arrays.asList(1L, 3L), library.queue); // the queue is untouched
        assertApplied(apply("queue_move", "{\"episode\": {\"guid\": \"g1\"}, \"playlist\": \"Later\", \"index\": 0}"));
        assertEquals(Arrays.asList(1L, 3L), library.playlistEntries.get(2L));
        assertApplied(apply("queue_remove", "{\"episode\": {\"guid\": \"g1\"}, \"playlist\": \"Later\"}"));
        assertEquals(Arrays.asList(3L), library.playlistEntries.get(2L));
        assertFailed(apply("queue_add", "{\"episode\": {\"guid\": \"g1\"}, \"playlist\": \"Gone\"}"),
                "no playlist is named");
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
