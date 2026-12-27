package dev.russell.yagi.core.adskip;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Makes MP3 frames that carry no sound but the same bookkeeping a real encoder leaves: the padding
 * accumulator, a bit reservoir that fills and drains, and filler bytes with the encoder's name.
 */
final class SyntheticMp3 {

    private static final int[] BITRATES = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};

    int kbps = 128;
    int sampleRate = 44100;
    /** Copyright (8) and original (4) bits of the header. */
    int flags = 4;
    String encoder = "LAME3.100";
    /** An encoder with no use for the reservoir. */
    boolean alwaysEmpty;
    /** Frames of digital silence at the start and at the end. */
    int silentHead;
    int silentTail;
    /** Puts a "Lavc" frame before the first one, as ffmpeg does. */
    boolean lavcFrame;
    /** Frames after which the padding accumulator is off by one state, as in encoders that round. */
    int slipEvery;
    private final Random random;

    SyntheticMp3(long seed) {
        random = new Random(seed);
    }

    static int framesIn(double seconds, int sampleRate) {
        return (int) Math.round(seconds * sampleRate / 1152);
    }

    /** One encoder run of this many frames. */
    List<byte[]> encode(int count) {
        int total = count;
        long bytesTimesRate = 144L * kbps * 1000;
        int fraction = (int) (bytesTimesRate % sampleRate);
        int lag = fraction;
        int[] lengths = new int[total];
        boolean[] padded = new boolean[total];
        for (int i = 0; i < total; i++) {
            if (slipEvery > 0 && i % slipEvery == slipEvery - 1) {
                lag = Math.floorMod(lag - 900, sampleRate);     // 1/49 of 44100
            }
            if (fraction != 0) {
                lag -= fraction;
                if (lag < 0) {
                    lag += sampleRate;
                    padded[i] = true;
                }
            }
            lengths[i] = (int) (bytesTimesRate / sampleRate) + (padded[i] ? 1 : 0);
        }
        ByteArrayOutputStream stream = new ByteArrayOutputStream();
        int[] begins = new int[total];
        int[] sounds = new int[total];
        int reservoir = 0;
        for (int i = 0; i < total; i++) {
            int room = lengths[i] - 36;
            boolean silent = i < silentHead || i >= total - silentTail;
            boolean empty = alwaysEmpty || silent && kbps >= 160;
            if (empty && reservoir > 0) {
                fill(stream, reservoir);
                reservoir = 0;
            }
            begins[i] = reservoir;
            int wanted = silent ? 0 : (int) (room * (0.8 + 0.3 * random.nextDouble()));
            int sound = Math.max(0, Math.min(wanted, room + reservoir / 2));
            sounds[i] = sound;
            for (int k = 0; k < sound; k++) {
                stream.write(random.nextInt(255));
            }
            int left = room + reservoir - sound;
            int keep = alwaysEmpty || silent && kbps >= 160 ? 0 : Math.min(511, left);
            fill(stream, left - keep);
            reservoir = keep;
        }
        fill(stream, reservoir);
        byte[] main = stream.toByteArray();

        List<byte[]> frames = new ArrayList<>();
        if (lavcFrame) {
            byte[] tag = new byte[lengths[0]];
            header(tag, false, 0, 0);
            write(tag, 40, "Lavc61.3");
            frames.add(tag);
        }
        int at = 0;
        for (int i = 0; i < total; i++) {
            byte[] frame = new byte[lengths[i]];
            header(frame, padded[i], begins[i], sounds[i] * 8);
            System.arraycopy(main, at, frame, 36, frame.length - 36);
            at += frame.length - 36;
            frames.add(frame);
        }
        return frames;
    }

    private void header(byte[] frame, boolean padded, int begin, int soundBits) {
        frame[0] = (byte) 0xff;
        frame[1] = (byte) 0xfb;
        int bitrate = 1;
        while (BITRATES[bitrate] != kbps) {
            bitrate++;
        }
        frame[2] = (byte) (bitrate << 4 | (sampleRate == 44100 ? 0 : sampleRate == 48000 ? 1 : 2) << 2 | (padded ? 2 : 0));
        frame[3] = (byte) (0x40 | flags);
        int[] position = {32};
        put(frame, position, begin, 9);
        put(frame, position, 0, 11);
        for (int granule = 0; granule < 4; granule++) {
            int bits = Math.min(4095, soundBits);
            soundBits -= bits;
            put(frame, position, bits, 12);
            put(frame, position, bits > 0 ? 200 : 0, 9);
            put(frame, position, bits > 0 ? 160 : 0, 8);
            put(frame, position, 0, 30);
        }
    }

    private static void put(byte[] frame, int[] position, int value, int count) {
        for (int i = count - 1; i >= 0; i--, position[0]++) {
            if ((value >> i & 1) != 0) {
                frame[position[0] >> 3] |= (byte) (0x80 >> (position[0] & 7));
            }
        }
    }

    private void fill(ByteArrayOutputStream out, int count) {
        for (int i = 0; i < count; i++) {
            out.write(i < encoder.length() ? encoder.charAt(i) : 0x55);
        }
    }

    private static void write(byte[] frame, int at, String text) {
        for (int i = 0; i < text.length(); i++) {
            frame[at + i] = (byte) text.charAt(i);
        }
    }

    @SafeVarargs
    static byte[] join(List<byte[]>... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (List<byte[]> part : parts) {
            for (byte[] frame : part) {
                out.write(frame, 0, frame.length);
            }
        }
        return out.toByteArray();
    }
}
