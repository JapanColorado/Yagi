package dev.russell.yagi.core.service.playback;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSpec;
import com.google.android.exoplayer2.upstream.HttpDataSource;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * A streamed episode, kept in a temporary file while it plays, so that the player and the search
 * for inserted ads ({@link StreamAdFinder}) read the very same bytes: a host may put other ads,
 * of another length, into every download it answers.
 *
 * <p>One thread fetches the episode front to back. On an unmetered connection it takes all of it
 * at once; on a metered one it stays {@link #LOW_SECONDS} to {@link #HIGH_SECONDS} ahead of the
 * player, and fetches nothing while the player is far ahead of what the file has. The player reads
 * through {@link StreamFileDataSource}, which goes to the network itself for places the file has
 * not reached.
 *
 * <p>The file is only used when the server says how long the episode is; otherwise
 * ({@link #isPassThrough()}) playback works as it does without this class.
 */
final class StreamFile implements Closeable {

    private static final String TAG = "StreamFile";
    private static final String DIRECTORY = "stream";

    /**
     * The search needs ten minutes of audio after the start of a break
     * ({@code SpliceAdDetector.SETTLED_MS}). The player reads up to two minutes ahead of what is
     * heard, so eleven minutes ahead of the player leaves some to spare.
     */
    private static final int LOW_SECONDS = 11 * 60;
    private static final int HIGH_SECONDS = 16 * 60;
    /**
     * On a metered connection the file only catches up with a player that is no further ahead than
     * this: the part in between is fetched for the search alone.
     */
    private static final int CATCH_UP_SECONDS = 10 * 60;
    /** 128 kbit/s, until the search has measured the real rate. */
    private static final int USUAL_BYTES_PER_SECOND = 16_000;

    /** The player waits for the file when it is no further ahead of it than this. */
    static final int NEAR_BYTES = 512 * 1024;
    /** A player that reads from the network returns to the file once this much is waiting there. */
    static final int RETURN_BYTES = 256 * 1024;

    private static final long MAX_BYTES = 1L << 30;
    private static final long SPARE_BYTES = 200L << 20;
    private static final long METERED_CHECK_MS = 5000;
    private static final long MAX_RETRY_DELAY_MS = 60_000;

    private static final Set<String> IN_USE = ConcurrentHashMap.newKeySet();

    private final File file;
    private final DataSource.Factory upstream;
    private final Uri original;
    private final BooleanSupplier metered;
    private final Thread loader = new Thread(this::load, "stream-file");

    // Guarded by this.
    private long written;
    private long total = C.LENGTH_UNSET;
    private long playerAt;
    /** How much of the file the search has read. */
    private long searched;
    @Nullable
    private Uri resolved;
    @Nullable
    private IOException error;
    private long retryAtMs;
    private int failures;
    private boolean loading;
    private boolean closed;
    private boolean passThrough;
    private boolean different;
    private boolean frugal;
    private int bytesPerSecond = USUAL_BYTES_PER_SECOND;
    private boolean lastMetered = true;
    private long meteredCheckedMs = now() - METERED_CHECK_MS;

    /**
     * @param cacheDir the app's cache directory
     * @param upstream makes the sources that talk to the server
     * @param metered  whether the connection in use now costs the listener data
     */
    StreamFile(@NonNull File cacheDir, @NonNull DataSource.Factory upstream, @NonNull Uri uri,
               @NonNull BooleanSupplier metered) throws IOException {
        File directory = new File(cacheDir, DIRECTORY);
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create " + directory);
        }
        deleteLeftovers(directory);
        file = File.createTempFile("episode", ".part", directory);
        IN_USE.add(file.getName());
        this.upstream = upstream;
        this.original = uri;
        this.metered = metered;
    }

    /** Files of a process that was killed while streaming. */
    private static void deleteLeftovers(File directory) {
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        for (File old : files) {
            if (!IN_USE.contains(old.getName()) && !old.delete()) {
                Log.w(TAG, "Could not delete " + old);
            }
        }
    }

    void start() {
        loader.setPriority(Thread.NORM_PRIORITY - 1);
        loader.start();
    }

    // -------------------------------------------------------------------------- for the player

    /**
     * Waits until the server has answered.
     *
     * @return the episode's length in bytes; {@link C#LENGTH_UNSET} when the file is not used
     */
    synchronized long awaitLength() throws IOException {
        retryNow();
        while (total == C.LENGTH_UNSET && !passThrough) {
            throwIfClosed();
            if (error != null) {
                throw error;
            }
            pause(0);
        }
        return passThrough ? C.LENGTH_UNSET : total;
    }

    /** Whether the player should read {@code position} from here rather than from the network. */
    synchronized boolean isNear(long position) {
        return !passThrough && (position < written || !different && position <= written + NEAR_BYTES);
    }

    /** Whether a player that reads from the network at {@code position} can come back. */
    synchronized boolean hasPassed(long position) {
        return written >= Math.min(position + RETURN_BYTES, total);
    }

    /** Tells where the player reads now. */
    synchronized void setPlayerAt(long position) {
        playerAt = position;
        notifyAll();
    }

    /** Where to ask for a place the file has not reached. */
    @NonNull
    synchronized Uri uri() {
        return resolved != null && !different ? resolved : original;
    }

    /** To be told the length of every other answer, which shows when it is another file. */
    synchronized void checkLength(long length) {
        if (total != C.LENGTH_UNSET && length != total && !different) {
            Log.i(TAG, "The server now sends another version of the episode: " + length
                    + " bytes instead of " + total);
            different = true;
            notifyAll();
        }
    }

    /**
     * Reads from the file, waiting for the bytes when they are not there yet.
     *
     * @return the number of bytes read, at least 1; -1 at the end of the episode; 0 when the rest
     *         has to come from the network, because the file does not grow any more
     */
    int read(@NonNull RandomAccessFile reader, long position, byte[] buffer, int offset, int length,
             boolean forPlayer) throws IOException {
        int available;
        synchronized (this) {
            if (forPlayer) {
                playerAt = position;
                notifyAll();
            }
            while (position >= written) {
                throwIfClosed();
                if (position >= total && total != C.LENGTH_UNSET) {
                    return -1;
                }
                if (passThrough || different) {
                    return 0;
                }
                if (forPlayer && error != null) {
                    throw error;
                }
                pause(0);
            }
            throwIfClosed();
            available = (int) Math.min(length, written - position);
        }
        reader.seek(position);
        int read = reader.read(buffer, offset, available);
        if (read <= 0) {
            throw new EOFException("The temporary file is shorter than it should be");
        }
        return read;
    }

    @NonNull
    RandomAccessFile open() throws FileNotFoundException {
        return new RandomAccessFile(file, "r");
    }

    // ------------------------------------------------------------------ for the search for ads

    /** The episode from its start; reading waits for the bytes to arrive. */
    @NonNull
    InputStream newInputStream() throws IOException {
        final RandomAccessFile reader = open();
        return new InputStream() {
            private long position;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
            }

            @Override
            public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
                if (length == 0) {
                    return 0;
                }
                int read = StreamFile.this.read(reader, position, buffer, offset, length, false);
                if (read == 0) {
                    throw new IOException("The episode is not kept in the file");
                }
                position += Math.max(read, 0);
                setSearched(position);
                return read;
            }

            @Override
            public void close() throws IOException {
                reader.close();
            }
        };
    }

    /** What the search measured: the part of the file it has read is {@code ms} of audio. */
    synchronized void setSearchedMs(long ms) {
        if (ms > 0 && searched > 0) {
            bytesPerSecond = (int) Math.max(1000, Math.min(1_000_000, searched * 1000 / ms));
        }
    }

    private synchronized void setSearched(long bytes) {
        searched = bytes;
    }

    /** Nothing can be found in this file: no reason to fetch it all. */
    synchronized void setFrugal() {
        frugal = true;
    }

    synchronized long written() {
        return written;
    }

    synchronized boolean isDifferent() {
        return different;
    }

    synchronized boolean isPassThrough() {
        return passThrough;
    }

    synchronized boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            notifyAll();
        }
        loader.interrupt();
        IN_USE.remove(file.getName());
        if (!file.delete()) {
            Log.w(TAG, "Could not delete " + file);
        }
    }

    // --------------------------------------------------------------------------------- loading

    private void load() {
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            byte[] buffer = new byte[64 * 1024];
            while (awaitWork()) {
                DataSource source = upstream.createDataSource();
                try {
                    long from = written();
                    long length = source.open(new DataSpec.Builder().setUri(uri())
                            .setPosition(from).build());
                    if (opened(from, length, source.getUri())) {
                        copy(source, out, buffer);
                    }
                } catch (IOException e) {
                    failed(e);
                } finally {
                    closeQuietly(source);
                }
            }
        } catch (IOException e) {
            // The temporary file itself cannot be written: play from the network.
            Log.w(TAG, "Cannot keep the stream: " + e);
            synchronized (this) {
                passThrough = written == 0;
                different = true;
                notifyAll();
            }
        }
    }

    private void copy(DataSource source, RandomAccessFile out, byte[] buffer) throws IOException {
        while (wantsMore()) {
            int read = source.read(buffer, 0, buffer.length);
            if (read == C.RESULT_END_OF_INPUT) {
                throw new EOFException("The server closed the connection early");
            }
            write(out, buffer, read);
        }
    }

    private void write(RandomAccessFile out, byte[] buffer, int count) {
        try {
            out.write(buffer, 0, count);
        } catch (IOException e) {
            // Out of space, most likely. What is there stays usable.
            Log.w(TAG, "Cannot keep more of the stream: " + e);
            synchronized (this) {
                different = true;
                notifyAll();
            }
            return;
        }
        synchronized (this) {
            written += count;
            failures = 0;
            notifyAll();
        }
    }

    /** Waits until there is something to fetch; false when the file is not needed any more. */
    private synchronized boolean awaitWork() {
        loading = false;
        try {
            while (!closed && !passThrough && !different) {
                if (!wantsMore()) {
                    if (written == total) {
                        return false;
                    }
                    pause(METERED_CHECK_MS);
                    continue;
                }
                long left = error == null ? 0 : retryAtMs - now();
                if (left <= 0) {
                    error = null;
                    loading = true;
                    return true;
                }
                pause(left);
            }
        } catch (InterruptedIOException e) {
            Log.d(TAG, "Stopped");
        }
        return false;
    }

    private synchronized boolean wantsMore() {
        if (closed || passThrough || different || total != C.LENGTH_UNSET && written >= total) {
            return false;
        }
        if (total == C.LENGTH_UNSET || !frugal && !isMetered()) {
            return true;
        }
        if (playerAt - written > (long) CATCH_UP_SECONDS * bytesPerSecond) {
            return false;
        }
        return written - playerAt < (long) (loading ? HIGH_SECONDS : LOW_SECONDS) * bytesPerSecond;
    }

    private boolean isMetered() {
        if (now() - meteredCheckedMs >= METERED_CHECK_MS) {
            meteredCheckedMs = now();
            lastMetered = metered.getAsBoolean();
        }
        return lastMetered;
    }

    private synchronized boolean opened(long from, long length, @Nullable Uri answered) {
        if (total == C.LENGTH_UNSET) {
            if (length == C.LENGTH_UNSET || length > MAX_BYTES
                    || file.getUsableSpace() < length + SPARE_BYTES) {
                Log.i(TAG, "Not keeping the stream, its length is " + length);
                passThrough = true;
            } else {
                total = length;
            }
        } else {
            checkLength(length == C.LENGTH_UNSET ? length : from + length);
        }
        if (!passThrough && !different) {
            resolved = answered;
        }
        notifyAll();
        return !passThrough && !different;
    }

    private synchronized void failed(IOException e) {
        if (closed || total != C.LENGTH_UNSET && written >= total) {
            return;
        }
        failures++;
        if (resolved != null && e instanceof HttpDataSource.InvalidResponseCodeException) {
            // The address a host redirects to is often only good for some hours.
            resolved = null;
            return;
        }
        Log.d(TAG, "Loading failed at " + written + ": " + e);
        error = e;
        retryAtMs = now() + Math.min(MAX_RETRY_DELAY_MS, 1000L << Math.min(failures, 10));
        notifyAll();
    }

    /** The player asks again after an error it was given: do not keep it waiting. */
    private void retryNow() {
        error = null;
        notifyAll();
    }

    private void throwIfClosed() throws IOException {
        if (closed) {
            throw new IOException("The stream was closed");
        }
    }

    /** Waits for a change, at most {@code ms} (0 = as long as it takes). */
    private void pause(long ms) throws InterruptedIOException {
        try {
            wait(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    private static void closeQuietly(DataSource source) {
        try {
            source.close();
        } catch (IOException e) {
            Log.d(TAG, "Closing the connection failed: " + e);
        }
    }
}
