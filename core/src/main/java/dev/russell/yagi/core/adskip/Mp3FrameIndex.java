package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What the encoder left in every frame of an MP3 file: header bits, the padding bit, how the frame
 * uses the bit reservoir, and what fills the bytes no sound needed. Nothing is decoded; only the
 * header and the side information (at most 38 bytes) of each frame are looked at, plus the unused
 * bytes between the sound data of two frames, where LAME signs its version.
 *
 * <p>The file is read once, front to back. An index keeps 12 bytes per frame, about 1.7 MB per hour
 * of audio, so a very long episode is fine on a phone. {@link SpliceAdDetector} reads the index.
 */
final class Mp3FrameIndex {

    /** What fills the bytes between the sound data of two frames. */
    static final int FILL_NONE = 0;
    static final int FILL_ZERO = 1;
    /** Alternating bits, which is LAME's filler once its name no longer fits. */
    static final int FILL_ALTERNATING = 2;
    static final int FILL_OTHER = 3;
    static final int FILL_LAME = 4;

    /** Bits of {@link #tag}: the frame holds no sound but a Xing/Info/VBRI table, or names Lavc. */
    static final int TAG_INFO = 1;
    static final int TAG_LAVC = 2;

    private static final int[] BITRATES_1 = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int[] BITRATES_2 = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    private static final int[] SAMPLE_RATES = {44100, 48000, 32000};
    private static final int MAX_FRAME = 2881;
    private static final int RESERVOIR = 511;
    private static final int HISTORY = 1 << 15;
    private static final int MAX_VERSIONS = 15;
    private static final int PROGRESS_FRAMES = 1024;

    private int size;
    private long[] packed = new long[1 << 15];
    private int[] extra = new int[1 << 15];
    /** Frames before which bytes had to be skipped to find the next header. */
    private final List<Integer> junkBefore = new ArrayList<>();
    private final List<String> lameVersions = new ArrayList<>();

    private int bitPosition;
    private byte[] frame = new byte[MAX_FRAME + 4];

    private Mp3FrameIndex() {
    }

    int size() {
        return size;
    }

    int padding(int i) {
        return (int) (packed[i] & 1);
    }

    /** Copyright, original, emphasis and private bits of the header: 0 to 31. */
    int flags(int i) {
        return (int) (packed[i] >> 1) & 31;
    }

    /** 0 stereo, 1 joint stereo, 2 two channels, 3 mono. */
    int channelMode(int i) {
        return (int) (packed[i] >> 6) & 3;
    }

    boolean midSide(int i) {
        return ((packed[i] >> 9) & 1) != 0;
    }

    /** Bitrate, sample rate and MPEG version in one number, the same for frames of one format. */
    int format(int i) {
        return (int) (packed[i] >> 10) & 0xff;
    }

    /** main_data_begin: how many bytes back in the stream this frame's sound data starts. */
    int reservoir(int i) {
        return (int) (packed[i] >> 18) & 511;
    }

    /** Bytes between the end of the previous frame's sound data and the start of this one's. */
    int gap(int i) {
        return ((int) (packed[i] >> 27) & 0xfff) - 1024;
    }

    /** What the gap before this frame is filled with, one of the FILL constants. */
    int fill(int i) {
        return (int) (packed[i] >> 39) & 7;
    }

    int tag(int i) {
        return (int) (packed[i] >> 42) & 3;
    }

    /** Bits of sound data in this frame; 0 is digital silence. */
    int soundBits(int i) {
        return (int) (packed[i] >> 44) & 0xffff;
    }

    /** The LAME version in the gap before this frame ("3.100"), or an empty string. */
    @NonNull
    String lameVersion(int i) {
        int v = (int) (packed[i] >>> 60) & 15;
        return v == 0 ? "" : lameVersions.get(v - 1);
    }

    /** Largest big_values of the frame's granules: how far up the spectrum loud lines reach. */
    int bigValues(int i) {
        return extra[i] & 511;
    }

    int globalGain(int i) {
        return (extra[i] >> 9) & 255;
    }

    boolean shortBlocks(int i) {
        return ((extra[i] >> 17) & 1) != 0;
    }

    /** Whether the frame shares scale factors between its granules (scfsi). */
    boolean sharedScaleFactors(int i) {
        return ((extra[i] >> 18) & 1) != 0;
    }

    boolean preEmphasis(int i) {
        return ((extra[i] >> 19) & 1) != 0;
    }

    boolean coarseScaleFactors(int i) {
        return ((extra[i] >> 20) & 1) != 0;
    }

    /** Granules (0 to 4) that use the second table for the small values. */
    int count1Table(int i) {
        return (extra[i] >> 21) & 7;
    }

    int bitrate(int i) {
        int f = format(i);
        return (f >> 6 == 3 ? BITRATES_1 : BITRATES_2)[f & 15] * 1000;
    }

    int sampleRate(int i) {
        int f = format(i);
        int version = f >> 6;
        return SAMPLE_RATES[(f >> 4) & 3] / (version == 3 ? 1 : version == 2 ? 2 : 4);
    }

    int samples(int i) {
        return format(i) >> 6 == 3 ? 1152 : 576;
    }

    /** Bytes of a frame times the sample rate, without padding. */
    long byteRate(int i) {
        return (format(i) >> 6 == 3 ? 144L : 72L) * bitrate(i);
    }

    @NonNull
    List<Integer> junkBefore() {
        return junkBefore;
    }

    /** Start of every frame in milliseconds, plus the end of the last one. */
    @NonNull
    double[] times() {
        double[] t = new double[size + 1];
        for (int i = 0; i < size; i++) {
            t[i + 1] = t[i] + samples(i) * 1000.0 / sampleRate(i);
        }
        return t;
    }

    /**
     * Reads a whole MP3 file. The stream is not closed.
     *
     * @return the index; empty when the stream holds no MP3 frames (an M4A file, for example)
     */
    @NonNull
    static Mp3FrameIndex read(@NonNull InputStream in, @NonNull Cancellation cancellation) throws IOException {
        return read(in, cancellation, null);
    }

    /** As {@link #read(InputStream, Cancellation)}, with a look at the index while it grows. */
    @NonNull
    static Mp3FrameIndex read(@NonNull InputStream in, @NonNull Cancellation cancellation,
                              @Nullable Progress progress) throws IOException {
        Mp3FrameIndex index = new Mp3FrameIndex();
        index.scan(new Input(in), cancellation, progress);
        return index;
    }

    /** Told about a file that is still being read. */
    interface Progress {
        /**
         * Called every {@link #PROGRESS_FRAMES} frames (at least 25 s of sound), on the reading
         * thread. The index describes what was read so far, and grows on after the call.
         */
        void onFrames(@NonNull Mp3FrameIndex index);
    }

    private void scan(Input in, Cancellation cancellation, @Nullable Progress progress) throws IOException {
        if (in.need(10) && in.at(0) == 'I' && in.at(1) == 'D' && in.at(2) == '3') {
            in.skip(10 + ((in.at(6) & 127) << 21 | (in.at(7) & 127) << 14 | (in.at(8) & 127) << 7 | in.at(9) & 127));
        }
        // The sound data of the frames strung together, of which only the recent past matters.
        byte[] history = new byte[HISTORY];
        long bodyBytes = 0;
        long soundEnd = 0;
        boolean junk = false;
        long misses = 0;
        while (in.need(4)) {
            int length = frameLength(in.at(0), in.at(1), in.at(2));
            boolean valid = length > 0 && in.need(length);
            if (valid && (junk || size == 0) && in.need(length + 3)) {
                // After junk (and at the very start) only believe a header that leads to another one.
                valid = in.at(length) == 0xff && (in.at(length + 1) & 0xfe) == (in.at(1) & 0xfe)
                        && frameLength(in.at(length), in.at(length + 1), in.at(length + 2)) > 0;
            }
            if (!valid) {
                if (length > 0 && !in.need(length)) {
                    break;
                }
                in.skip(1);
                junk = true;
                if (size == 0 && ++misses > 1 << 20) {
                    return;     // a megabyte without a frame: not an MP3 file
                }
                continue;
            }
            if (junk && size > 0) {
                junkBefore.add(size);
            }
            junk = false;
            in.copy(frame, length);
            in.skip(length);

            int b1 = frame[1] & 255;
            int b2 = frame[2] & 255;
            int b3 = frame[3] & 255;
            int version = (b1 >> 3) & 3;
            boolean full = version == 3;
            int mode = b3 >> 6;
            int channels = mode == 3 ? 1 : 2;
            int side = (b1 & 1) == 1 ? 4 : 6;
            int body = side + (full ? channels == 1 ? 17 : 32 : channels == 1 ? 9 : 17);
            if (body > length) {
                continue;
            }
            bitPosition = side * 8;
            int begin = bits(full ? 9 : 8);
            bits(full ? channels == 1 ? 5 : 3 : channels == 1 ? 1 : 2);
            boolean shared = full && bits(4 * channels) != 0;
            int granules = (full ? 2 : 1) * channels;
            int sound = 0;
            int big = 0;
            int gain = 0;
            int count1 = 0;
            boolean shortBlocks = false;
            boolean preEmphasis = false;
            boolean coarse = false;
            for (int g = 0; g < granules; g++) {
                int bits = bits(12);
                sound += bits;
                big = Math.max(big, bits(9));
                int globalGain = bits(8);
                if (bits > 0) {
                    gain = Math.max(gain, globalGain);
                }
                bits(full ? 4 : 9);
                if (bits(1) == 1) {
                    shortBlocks |= bits(2) == 2;
                    bits(20);
                } else {
                    bits(22);
                }
                if (full) {
                    preEmphasis |= bits(1) == 1;
                }
                coarse |= bits(1) == 1;
                count1 += bits(1);
            }

            int tag = 0;
            if (begin == 0 && (contains(body, body + 4, "Xing") || contains(body, body + 4, "Info")
                    || contains(36, 40, "VBRI"))) {
                tag |= TAG_INFO;
            }
            if (begin == 0 && contains(body, length, "Lavc")) {
                tag |= TAG_LAVC;
            }

            long soundStart = bodyBytes - begin;
            int gap = size == 0 ? 0 : (int) Math.max(-1024, Math.min(3071, soundStart - soundEnd));
            int fill = FILL_NONE;
            int lame = 0;
            if (gap > 0) {
                fill = fill(history, soundEnd, soundStart);
                if (fill == FILL_LAME) {
                    lame = version(history, soundEnd, soundStart);
                }
            }
            for (int k = body; k < length; k++) {
                history[(int) (bodyBytes++ & (HISTORY - 1))] = frame[k];
            }
            soundEnd = soundStart + (sound + 7) / 8;

            if (size == packed.length) {
                packed = Arrays.copyOf(packed, size * 2);
                extra = Arrays.copyOf(extra, size * 2);
            }
            int format = version << 6 | ((b2 >> 2) & 3) << 4 | b2 >> 4;
            packed[size] = (b2 >> 1) & 1
                    | (long) (b3 & 15 | (b2 & 1) << 4) << 1
                    | (long) mode << 6
                    | (long) ((b3 >> 4) & 3) << 8
                    | (long) format << 10
                    | (long) begin << 18
                    | (long) (gap + 1024) << 27
                    | (long) fill << 39
                    | (long) tag << 42
                    | (long) sound << 44
                    | (long) lame << 60;
            extra[size] = big | gain << 9 | (shortBlocks ? 1 << 17 : 0) | (shared ? 1 << 18 : 0)
                    | (preEmphasis ? 1 << 19 : 0) | (coarse ? 1 << 20 : 0) | count1 << 21;
            size++;
            if ((size & 0xfff) == 0 && cancellation.isCancelled()) {
                throw new IOException("Cancelled");
            }
            if (progress != null && size % PROGRESS_FRAMES == 0) {
                progress.onFrames(this);
            }
        }
    }

    /** Length in bytes of the Layer III frame with these first three header bytes, 0 if it is none. */
    private static int frameLength(int b0, int b1, int b2) {
        if (b0 != 0xff || (b1 & 0xe0) != 0xe0 || ((b1 >> 1) & 3) != 1) {
            return 0;
        }
        int version = (b1 >> 3) & 3;
        int bitrate = b2 >> 4;
        int rate = (b2 >> 2) & 3;
        if (version == 1 || bitrate == 0 || bitrate == 15 || rate == 3) {
            return 0;
        }
        int sampleRate = SAMPLE_RATES[rate] / (version == 3 ? 1 : version == 2 ? 2 : 4);
        return (version == 3 ? 144 * BITRATES_1[bitrate] : 72 * BITRATES_2[bitrate]) * 1000 / sampleRate
                + ((b2 >> 1) & 1);
    }

    private int bits(int count) {
        int value = 0;
        for (int i = 0; i < count; i++, bitPosition++) {
            value = value << 1 | (frame[bitPosition >> 3] >> (7 - (bitPosition & 7))) & 1;
        }
        return value;
    }

    private boolean contains(int from, int to, String text) {
        for (int i = from; i + text.length() <= to; i++) {
            int k = 0;
            while (k < text.length() && frame[i + k] == text.charAt(k)) {
                k++;
            }
            if (k == text.length()) {
                return true;
            }
        }
        return false;
    }

    private static int fill(byte[] history, long from, long to) {
        from = Math.max(from, to - RESERVOIR * 4L);
        int zero = 0;
        int alternating = 0;
        int count = 0;
        for (long k = Math.max(0, from); k < to; k++, count++) {
            int b = history[(int) (k & (HISTORY - 1))] & 255;
            if (b == 'L' && k + 3 < to && history[(int) (k + 1 & (HISTORY - 1))] == 'A'
                    && history[(int) (k + 2 & (HISTORY - 1))] == 'M'
                    && history[(int) (k + 3 & (HISTORY - 1))] == 'E') {
                return FILL_LAME;
            }
            zero += b == 0 ? 1 : 0;
            alternating += b == 0x55 || b == 0xaa ? 1 : 0;
        }
        return zero == count ? FILL_ZERO : alternating >= count - 1 ? FILL_ALTERNATING : FILL_OTHER;
    }

    /** Index + 1 of the version that follows "LAME" in the gap; 0 when it is cut off. */
    private int version(byte[] history, long from, long to) {
        for (long k = Math.max(0, Math.max(from, to - RESERVOIR * 4L)); k + 9 <= to; k++) {
            if (history[(int) (k & (HISTORY - 1))] == 'L' && history[(int) (k + 1 & (HISTORY - 1))] == 'A'
                    && history[(int) (k + 2 & (HISTORY - 1))] == 'M'
                    && history[(int) (k + 3 & (HISTORY - 1))] == 'E') {
                StringBuilder text = new StringBuilder(5);
                for (int i = 4; i < 9; i++) {
                    char c = (char) (history[(int) (k + i & (HISTORY - 1))] & 255);
                    if (c < '.' || c > '9' || c == '/') {
                        break;
                    }
                    text.append(c);
                }
                if (text.length() < 3) {
                    return 0;
                }
                int known = lameVersions.indexOf(text.toString());
                if (known < 0 && lameVersions.size() < MAX_VERSIONS) {
                    lameVersions.add(text.toString());
                    known = lameVersions.size() - 1;
                }
                return known + 1;
            }
        }
        return 0;
    }

    /** A look-ahead window over the stream. */
    private static final class Input {
        private final InputStream in;
        private final byte[] buffer = new byte[1 << 16];
        private int start;
        private int end;
        private boolean finished;

        Input(InputStream in) {
            this.in = in;
        }

        /** Makes the next {@code count} bytes available, unless the stream ends before them. */
        boolean need(int count) throws IOException {
            while (end - start < count && !finished) {
                if (buffer.length - start < Math.max(count, MAX_FRAME + 8)) {
                    System.arraycopy(buffer, start, buffer, 0, end - start);
                    end -= start;
                    start = 0;
                }
                int read = in.read(buffer, end, buffer.length - end);
                if (read < 0) {
                    finished = true;
                } else {
                    end += read;
                }
            }
            return end - start >= count;
        }

        int at(int offset) {
            return buffer[start + offset] & 255;
        }

        void copy(byte[] target, int count) {
            System.arraycopy(buffer, start, target, 0, count);
        }

        void skip(long count) throws IOException {
            while (count > 0) {
                int here = (int) Math.min(count, end - start);
                start += here;
                count -= here;
                if (count > 0 && !need(1)) {
                    return;
                }
            }
        }
    }
}
