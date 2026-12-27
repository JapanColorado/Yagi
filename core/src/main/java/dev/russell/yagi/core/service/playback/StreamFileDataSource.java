package dev.russell.yagi.core.service.playback;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.upstream.BaseDataSource;
import com.google.android.exoplayer2.upstream.DataSource;
import com.google.android.exoplayer2.upstream.DataSourceException;
import com.google.android.exoplayer2.upstream.DataSpec;

import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * The player's view of a {@link StreamFile}: what the file has, or is about to have, comes from
 * the file, and places further ahead (after a seek, or when an episode is resumed) directly from
 * the network until the file has caught up.
 */
final class StreamFileDataSource extends BaseDataSource {

    private final StreamFile file;
    private final DataSource.Factory upstream;
    @Nullable
    private DataSource direct;
    @Nullable
    private RandomAccessFile reader;
    @Nullable
    private Uri uri;
    /** What the player asked for, to ask the network the same when the file is not used. */
    @Nullable
    private DataSpec spec;
    private long position;
    /** Bytes the player still wants, or {@link C#LENGTH_UNSET}. */
    private long remaining;
    private boolean opened;

    StreamFileDataSource(@NonNull StreamFile file, @NonNull DataSource.Factory upstream) {
        super(/* isNetwork= */ true);
        this.file = file;
        this.upstream = upstream;
    }

    @Override
    public long open(@NonNull DataSpec dataSpec) throws IOException {
        transferInitializing(dataSpec);
        spec = dataSpec;
        position = dataSpec.position;
        remaining = dataSpec.length;
        file.setPlayerAt(position);
        long total = file.awaitLength();
        if (total == C.LENGTH_UNSET) {
            long length = openDirect();
            if (remaining == C.LENGTH_UNSET) {
                remaining = length;
            }
        } else {
            if (position > total) {
                throw new DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE);
            }
            if (remaining == C.LENGTH_UNSET || remaining > total - position) {
                remaining = total - position;
            }
            if (!file.isNear(position)) {
                openDirect();
            }
        }
        uri = file.uri();
        opened = true;
        transferStarted(dataSpec);
        return remaining;
    }

    /** Asks the server for the rest of the episode from {@link #position} on. */
    private long openDirect() throws IOException {
        DataSource source = upstream.createDataSource();
        direct = source;
        DataSpec.Builder request = spec != null && file.isPassThrough() ? spec.buildUpon()
                : new DataSpec.Builder();
        long length = source.open(request.setUri(file.uri()).setPosition(position)
                .setLength(C.LENGTH_UNSET).build());
        if (length != C.LENGTH_UNSET) {
            file.checkLength(position + length);
        }
        return length;
    }

    @Override
    public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        if (remaining == 0) {
            return C.RESULT_END_OF_INPUT;
        }
        int wanted = remaining == C.LENGTH_UNSET ? length : (int) Math.min(length, remaining);
        if (direct != null && !file.isPassThrough() && !file.isDifferent() && file.hasPassed(position)) {
            closeDirect();
        }
        int read = 0;
        if (direct == null) {
            if (reader == null) {
                reader = file.open();
            }
            read = file.read(reader, position, buffer, offset, wanted, true);
            if (read == 0) {
                openDirect();
            }
        }
        if (direct != null) {
            file.setPlayerAt(position);
            read = direct.read(buffer, offset, wanted);
        }
        if (read < 0) {
            return C.RESULT_END_OF_INPUT;
        }
        position += read;
        if (remaining != C.LENGTH_UNSET) {
            remaining -= read;
        }
        bytesTransferred(read);
        return read;
    }

    @Nullable
    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public void close() throws IOException {
        uri = null;
        try {
            closeDirect();
        } finally {
            RandomAccessFile open = reader;
            reader = null;
            if (opened) {
                opened = false;
                transferEnded();
            }
            if (open != null) {
                open.close();
            }
        }
    }

    private void closeDirect() throws IOException {
        DataSource source = direct;
        direct = null;
        if (source != null) {
            source.close();
        }
    }
}
