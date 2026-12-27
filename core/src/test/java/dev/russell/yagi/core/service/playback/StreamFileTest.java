package dev.russell.yagi.core.service.playback;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.net.Uri;

import androidx.annotation.NonNull;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.BaseDataSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;

import org.awaitility.Awaitility;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

@RunWith(RobolectricTestRunner.class)
public class StreamFileTest {

    private static final Uri URL = Uri.parse("https://host.example/episode.mp3");
    private static final Uri REDIRECTED = Uri.parse("https://cdn.example/episode.mp3?token=1");
    /** Half an hour at 128 kbit/s. */
    private static final int LENGTH = 30 * 60 * 16_000;

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private final Server server = new Server();
    private volatile boolean metered;
    private StreamFile file;

    @Before
    public void setUp() throws IOException {
        file = new StreamFile(folder.getRoot(), server, URL, () -> metered);
    }

    @After
    public void tearDown() {
        file.close();
    }

    /** A host that redirects, and answers every request with the rest of {@link #content}. */
    private static final class Server implements DataSource.Factory {
        volatile byte[] content = random(1, LENGTH);
        volatile boolean tellsLength = true;
        /** Position at which the next connection breaks, or -1. */
        volatile int breakAt = -1;
        volatile int refusals;
        /** Nothing past this is sent before it is raised. */
        volatile int available = Integer.MAX_VALUE;
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());

        @NonNull
        @Override
        public DataSource createDataSource() {
            return new BaseDataSource(true) {
                private int at;
                private byte[] body;

                @Override
                public long open(@NonNull DataSpec spec) throws IOException {
                    if (refusals > 0) {
                        refusals--;
                        throw new IOException("refused");
                    }
                    requests.add(spec.uri.getHost() + "@" + spec.position);
                    body = content;
                    at = (int) spec.position;
                    return tellsLength ? body.length - at : C.LENGTH_UNSET;
                }

                @Override
                public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
                    while (at >= available) {
                        try {
                            Thread.sleep(2);
                        } catch (InterruptedException e) {
                            throw new IOException(e);
                        }
                    }
                    if (at >= body.length) {
                        return C.RESULT_END_OF_INPUT;
                    }
                    int end = Math.min(body.length, available);
                    if (breakAt >= 0 && at <= breakAt) {
                        if (at == breakAt) {
                            breakAt = -1;
                            throw new IOException("connection reset");
                        }
                        end = Math.min(end, breakAt);
                    }
                    int read = Math.min(Math.min(length, 8192), end - at);
                    System.arraycopy(body, at, buffer, offset, read);
                    at += read;
                    return read;
                }

                @Override
                public Uri getUri() {
                    return REDIRECTED;
                }

                @Override
                public void close() {
                }
            };
        }
    }

    private static byte[] random(long seed, int length) {
        byte[] bytes = new byte[length];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private static byte[] read(DataSource source, long position, int count) throws IOException {
        source.open(new DataSpec.Builder().setUri(URL).setPosition(position).build());
        try {
            return readOn(source, count);
        } finally {
            source.close();
        }
    }

    private static byte[] readOn(DataSource source, int count) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[10_000];
        while (out.size() < count) {
            int read = source.read(buffer, 0, Math.min(buffer.length, count - out.size()));
            if (read == C.RESULT_END_OF_INPUT) {
                break;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static byte[] part(byte[] content, int from, int count) {
        return Arrays.copyOfRange(content, from, Math.min(content.length, from + count));
    }

    private void awaitWritten(long bytes) {
        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> file.written() >= bytes);
    }

    @Test
    public void thePlayerAndTheSearchGetTheSameBytesFromOneRequest() throws IOException {
        file.start();
        byte[] played = read(new StreamFileDataSource(file, server), 0, Integer.MAX_VALUE);
        assertArrayEquals(server.content, played);
        ByteArrayOutputStream searched = new ByteArrayOutputStream();
        byte[] buffer = new byte[50_000];
        try (InputStream in = file.newInputStream()) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                searched.write(buffer, 0, read);
            }
        }
        assertArrayEquals(server.content, searched.toByteArray());
        assertEquals(Collections.singletonList("host.example@0"), server.requests);
    }

    @Test
    public void aPlaceFarAheadComesFromTheSameAddressUntilTheFileHasIt() throws IOException {
        server.available = 1_000_000;
        file.start();
        awaitWritten(1_000_000);
        int far = 20_000_000;
        DataSource player = new StreamFileDataSource(file, server);
        server.available = Integer.MAX_VALUE;
        // The loader waits for data below 'available' of its own connection, so it may go on now.
        player.open(new DataSpec.Builder().setUri(URL).setPosition(far).build());
        assertArrayEquals(part(server.content, far, 100_000), readOn(player, 100_000));
        awaitWritten(LENGTH);
        assertArrayEquals(part(server.content, far + 100_000, LENGTH), readOn(player, Integer.MAX_VALUE));
        player.close();
        for (String request : server.requests.subList(1, server.requests.size())) {
            assertEquals("cdn.example@" + far, request);
        }
    }

    @Test
    public void goesOnWhereTheConnectionBroke() throws IOException {
        server.breakAt = 3_000_000;
        file.start();
        awaitWritten(3_000_000);
        DataSource player = new StreamFileDataSource(file, server);
        byte[] first = null;
        try {
            first = read(player, 0, LENGTH);
        } catch (IOException e) {
            // The player is told, and asks again.
            assertEquals("connection reset", e.getMessage());
        }
        byte[] played = first != null ? first : read(player, 0, LENGTH);
        assertArrayEquals(server.content, played);
        assertEquals(Arrays.asList("host.example@0", "cdn.example@3000000"), server.requests);
    }

    @Test
    public void reportsAServerThatDoesNotAnswerAndTriesAgainWhenAsked() throws IOException {
        server.refusals = 1;
        DataSource player = new StreamFileDataSource(file, server);
        file.start();
        try {
            // Either the first refusal is seen here, or it was over before the player asked.
            read(player, 0, 1000);
        } catch (IOException e) {
            assertEquals("refused", e.getMessage());
        }
        assertArrayEquals(part(server.content, 0, 1000), read(player, 0, 1000));
    }

    @Test
    public void staysAFewMinutesAheadOnAMeteredConnection() throws Exception {
        metered = true;
        file.start();
        int sixteenMinutes = 16 * 60 * 16_000;
        awaitWritten(sixteenMinutes);
        Thread.sleep(300);
        assertTrue("" + file.written(), file.written() <= sixteenMinutes + 64 * 1024);
        long before = file.written();
        // Four minutes on there are still twelve left: nothing to do yet.
        DataSource player = new StreamFileDataSource(file, server);
        assertEquals(4 * 60 * 16_000, read(player, 0, 4 * 60 * 16_000).length);
        Thread.sleep(200);
        assertEquals(before, file.written());
        // At six minutes it fetches the next part.
        assertEquals(6 * 60 * 16_000, read(player, 0, 6 * 60 * 16_000).length);
        awaitWritten(21 * 60 * 16_000);
    }

    @Test
    public void doesNotFetchWhatTheListenerJumpedOverOnAMeteredConnection() throws Exception {
        metered = true;
        server.available = 100_000;
        file.start();
        awaitWritten(100_000);
        DataSource player = new StreamFileDataSource(file, server);
        file.setPlayerAt(25_000_000);
        server.available = Integer.MAX_VALUE;
        assertArrayEquals(part(server.content, 25_000_000, 200_000), read(player, 25_000_000, 200_000));
        Thread.sleep(300);
        assertTrue("" + file.written(), file.written() < 1_000_000);
    }

    @Test
    public void catchesUpWithAnEpisodeResumedAFewMinutesInOnAMeteredConnection() throws Exception {
        metered = true;
        int fiveMinutes = 5 * 60 * 16_000;
        file.setPlayerAt(fiveMinutes);
        file.start();
        awaitWritten(fiveMinutes + 11 * 60 * 16_000);
    }

    @Test
    public void noticesAnotherVersionOfTheEpisode() throws IOException {
        server.breakAt = 2_000_000;
        server.available = 2_000_000;
        file.start();
        awaitWritten(2_000_000);
        server.content = random(2, LENGTH + 700_000);
        server.available = Integer.MAX_VALUE;
        Awaitility.await().atMost(10, TimeUnit.SECONDS).until(() -> {
            file.awaitLength();
            return file.isDifferent();
        });
        // What is there still plays, and the rest comes from the network.
        DataSource player = new StreamFileDataSource(file, server);
        player.open(new DataSpec.Builder().setUri(URL).setPosition(1_999_000).build());
        assertEquals(500_000, readOn(player, 500_000).length);
        player.close();
        try (InputStream in = file.newInputStream()) {
            byte[] buffer = new byte[64 * 1024];
            while (in.read(buffer) >= 0) {
                assertTrue(file.isDifferent());
            }
            fail("the search has to stop");
        } catch (IOException e) {
            assertTrue(file.isDifferent());
        }
    }

    @Test
    public void playsFromTheNetworkWhenTheLengthIsUnknown() throws IOException {
        server.tellsLength = false;
        file.start();
        assertArrayEquals(server.content,
                read(new StreamFileDataSource(file, server), 0, Integer.MAX_VALUE));
        assertTrue(file.isPassThrough());
        assertEquals(0, file.written());
    }

    @Test
    public void closingStopsEverythingAndDeletesTheFile() throws Exception {
        server.available = 100_000;
        file.start();
        awaitWritten(100_000);
        File directory = new File(folder.getRoot(), "stream");
        assertEquals(1, directory.list().length);
        Thread waiting = new Thread(() -> {
            try (InputStream in = file.newInputStream()) {
                byte[] buffer = new byte[64 * 1024];
                while (in.read(buffer) >= 0) {
                    assertFalse(file.isPassThrough());
                }
            } catch (IOException e) {
                assertTrue(file.isClosed());
            }
        });
        waiting.start();
        file.close();
        waiting.join(5000);
        assertFalse(waiting.isAlive());
        assertEquals(0, directory.list().length);
    }

    @Test
    public void aNewStreamDeletesWhatAKilledProcessLeft() throws IOException {
        File leftover = new File(new File(folder.getRoot(), "stream"), "episode9.part");
        assertTrue(leftover.createNewFile());
        StreamFile other = new StreamFile(folder.getRoot(), server, URL, () -> metered);
        assertFalse(leftover.exists());
        assertEquals("the file in use stays", 2, new File(folder.getRoot(), "stream").list().length);
        other.close();
    }
}
