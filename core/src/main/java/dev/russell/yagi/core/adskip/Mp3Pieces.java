package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Cuts an MP3 file into the pieces it was put together from, by the marks a cut leaves behind.
 *
 * <p>The sharpest mark is the padding bit. At 44.1 kHz a frame of constant bitrate is a fractional
 * number of bytes long, so the encoder adds a byte to some frames, by an accumulator that goes
 * through at most 49 states in a fixed order. One encoder run follows that order from its first
 * frame to its last, for hours; where two runs were joined the order breaks (48 times out of 49).
 * The accumulator also says two things about a piece:
 * <ul>
 * <li>an encoder always starts in the same state, so a piece that starts in it is a recording of
 * its own ("fresh"), while one that does not was cut out of something longer;</li>
 * <li>when a server cuts an episode open to insert ads, the second half goes on exactly where the
 * first one stopped, however many minutes of ads lie between.</li>
 * </ul>
 *
 * <p>Where the padding says nothing (48 kHz, encoders that never pad, variable bitrate) the pieces
 * come from lone frames with an empty bit reservoir, sound data that overlaps the frame before it,
 * a table of contents in the middle of the file, and lasting changes of the header's flags.
 */
final class Mp3Pieces {

    /** Shorter runs are the irregular first frames of an encoder, not pieces. */
    private static final int CRUMB = 15;
    private static final int NEAR = 40;
    /** One seam in 25 looks like a slip by chance; three in one file are the encoder's doing. */
    private static final int FEWEST_SLIPS = 3;

    /** One uninterrupted encoder run, or part of one. */
    static final class Piece {
        int first;
        int end;
        double startMs;
        double endMs;
        /** Which mark the start was placed by. */
        String mark = "";
        /** The start lies between these frames; the same as {@link #first} for sharp marks. */
        int earliest;
        int latest;
        /** Steps and states of the padding accumulator; step 0 when it says nothing here. */
        int step;
        int states = 1;
        /** Accumulator state before the first and after the last frame, or -1. */
        int in = -1;
        int out = -1;
        /** Whether an encoder started here; null when that cannot be told. */
        Boolean fresh;
        boolean startsEmpty;

        // The encoder's habits in this piece.
        int format;
        int flags;
        int mode;
        String lame = "";
        double lameFill;
        double zeroFill;
        double otherFill;
        double empty;
        double silent;
        double midSide;
        double sharedFactors;
        double shortBlocks;
        double preEmphasis;
        double coarse;
        double count1;
        int bigValues;
        int gain;
        int reservoir;
        /** Identifies the recording: two pieces of the same bytes have the same number. */
        long print;

        /** Why {@link SpliceAdDetector} takes this piece for the show; empty when it does not. */
        String show = "";
        /** Whether it goes on where an earlier piece stopped. */
        boolean joined;

        void show(String reason) {
            show = show.isEmpty() ? reason : show + ", " + reason;
        }

        boolean isShow() {
            return !show.isEmpty();
        }

        double lengthMs() {
            return endMs - startMs;
        }
    }

    private static final class Run {
        final int from;
        final int to;
        /** Accumulator offsets that explain every padding bit of the run, one bit each. */
        final long offsets;
        final int states;
        final int step;

        Run(int from, int to, long offsets, int states, int step) {
            this.from = from;
            this.to = to;
            this.offsets = offsets;
            this.states = states;
            this.step = step;
        }

        int state(int offset, int frame) {
            return (int) Math.floorMod(offset - (long) frame * step, (long) states);
        }
    }

    private static final class Cut {
        final int frame;
        final String mark;
        /** The true place lies in this range of frames; only wider than one frame for weak marks. */
        final int earliest;
        final int latest;

        Cut(int frame, String mark) {
            this(frame, mark, frame, frame);
        }

        Cut(int frame, String mark, int earliest, int latest) {
            this.frame = frame;
            this.mark = mark;
            this.earliest = earliest;
            this.latest = latest;
        }
    }

    private final Mp3FrameIndex index;
    private final int size;
    private final Map<Long, long[][]> tables = new HashMap<>();
    private List<Run> runs = new ArrayList<>();

    private Mp3Pieces(Mp3FrameIndex index) {
        this.index = index;
        this.size = index.size();
    }

    @NonNull
    static List<Piece> cut(@NonNull Mp3FrameIndex index) {
        return index.size() == 0 ? new ArrayList<>() : new Mp3Pieces(index).cut();
    }

    /** The padding runs as they come, for the log: [first, end, offsets, states, step]. */
    @NonNull
    static String describeRuns(@NonNull Mp3FrameIndex index, int most) {
        Mp3Pieces pieces = new Mp3Pieces(index);
        pieces.findRuns();
        StringBuilder text = new StringBuilder("[");
        for (Run run : pieces.runs.subList(0, Math.min(most, pieces.runs.size()))) {
            text.append(text.length() == 1 ? "[" : ",[").append(run.from).append(',').append(run.to).append(",\"")
                    .append(Long.toHexString(run.offsets)).append("\",").append(run.states).append(',')
                    .append(run.step).append(']');
        }
        return text.append(']').toString();
    }

    /** Every seam considered, for the log: [frame, mark, earliest, latest]. */
    @NonNull
    static String describeCuts(@NonNull Mp3FrameIndex index) {
        Mp3Pieces pieces = new Mp3Pieces(index);
        pieces.findRuns();
        StringBuilder text = new StringBuilder("[");
        for (Cut cut : pieces.findCuts()) {
            text.append(text.length() == 1 ? "[" : ",[").append(cut.frame).append(",\"").append(cut.mark)
                    .append("\",").append(cut.earliest).append(',').append(cut.latest).append(']');
        }
        return text.append(']').toString();
    }

    /** The pieces before those of an encoder that slips are joined. */
    @NonNull
    static List<Piece> cutWithSlips(@NonNull Mp3FrameIndex index) {
        return index.size() == 0 ? new ArrayList<>() : new Mp3Pieces(index).cutApart(index.times());
    }

    private List<Piece> cut() {
        double[] times = index.times();
        return joinSlips(cutApart(times), times);
    }

    private List<Cut> findCuts() {
        List<Cut> cuts = new ArrayList<>();
        cuts.add(new Cut(0, "file"));
        for (int i = 1; i < runs.size(); i++) {
            cuts.add(place(runs.get(i - 1), runs.get(i)));
        }
        addOtherCuts(cuts);
        Collections.sort(cuts, new Comparator<Cut>() {
            @Override
            public int compare(Cut a, Cut b) {
                return Integer.compare(a.frame, b.frame);
            }
        });
        return cuts;
    }

    private List<Piece> cutApart(double[] times) {
        findRuns();
        List<Cut> cuts = findCuts();
        List<Cut> kept = new ArrayList<>();
        for (int i = 0; i < cuts.size(); i++) {
            Cut cut = cuts.get(i);
            int end = i + 1 < cuts.size() ? cuts.get(i + 1).frame : size;
            if (end - cut.frame >= CRUMB) {
                // A crumb belongs to what follows it: the piece starts at the first crumb.
                int start = i;
                while (start > 0 && cuts.get(start - 1).frame > lastFrame(kept)
                        && cuts.get(start).frame - cuts.get(start - 1).frame < CRUMB) {
                    start--;
                }
                kept.add(cuts.get(start));
            }
        }
        if (kept.isEmpty()) {
            kept.add(new Cut(0, "file"));
        }
        List<Piece> pieces = new ArrayList<>();
        for (int i = 0; i < kept.size(); i++) {
            pieces.add(describe(kept.get(i), i + 1 < kept.size() ? kept.get(i + 1).frame : size, times));
        }
        return pieces;
    }

    /**
     * Some encoders calculate the padding with rounded numbers, so that their accumulator slips by
     * one state every so many seconds. That looks like a file made of many short cuts, but every
     * cut is off by exactly one, which no seam between recordings would be time after time.
     */
    private List<Piece> joinSlips(List<Piece> pieces, double[] times) {
        int slips = 0;
        for (int i = 1; i < pieces.size(); i++) {
            slips += slip(pieces.get(i - 1), pieces.get(i)) == 1 ? 1 : 0;
        }
        if (slips < FEWEST_SLIPS) {
            return pieces;
        }
        List<Piece> joined = new ArrayList<>();
        int from = 0;
        while (from < pieces.size()) {
            int to = from + 1;
            while (to < pieces.size() && slip(pieces.get(to - 1), pieces.get(to)) <= 1) {
                to++;
            }
            Piece first = pieces.get(from);
            if (to - from > 1) {
                Piece last = pieces.get(to - 1);
                Piece whole = describe(new Cut(first.first, first.mark, first.earliest, first.latest), last.end, times);
                whole.in = first.in;
                whole.fresh = first.fresh;
                whole.out = last.out;
                joined.add(whole);
            } else {
                joined.add(first);
            }
            from = to;
        }
        return joined;
    }

    /** How many states the accumulator jumps between two pieces, or a large number if they differ. */
    private static int slip(Piece p, Piece q) {
        if (p.step == 0 || p.out < 0 || q.in < 0 || p.states != q.states || p.step != q.step
                || p.flags != q.flags || p.format != q.format || Boolean.TRUE.equals(q.fresh)) {
            return Integer.MAX_VALUE;
        }
        int jump = Math.floorMod(q.in - p.out, p.states);
        return Math.min(jump, p.states - jump);
    }

    private static int lastFrame(List<Cut> kept) {
        return kept.isEmpty() ? -1 : kept.get(kept.size() - 1).frame;
    }

    // ------------------------------------------------------------------ the padding accumulator

    private void findRuns() {
        int changes = 0;
        for (int i = 1; i < size; i++) {
            changes += index.format(i) != index.format(i - 1) ? 1 : 0;
        }
        if (changes > 20 + size / 200) {
            runs.add(new Run(0, size, 0, 1, 0));    // variable bitrate: padding is not used
            return;
        }
        int short_ = 0;
        int k = 0;
        while (k < size) {
            int from = k;
            int format = index.format(k);
            int rate = index.sampleRate(k);
            int fraction = (int) (index.byteRate(k) % rate);
            int divisor = gcd(rate, fraction);
            int states = rate / divisor;
            int step = fraction / divisor;
            if (step == 0 || states > 63) {
                while (k < size && index.format(k) == format) {
                    k++;
                }
                runs.add(new Run(from, k, 0, 1, 0));
                continue;
            }
            long[][] table = table(states, step);
            long offsets = -1L >>> (64 - states);
            boolean constant = true;
            int first = index.padding(k);
            while (k < size && index.format(k) == format) {
                int padding = index.padding(k);
                long left = offsets & table[k % states][padding];
                constant &= padding == first;
                if (left == 0 && !constant) {
                    break;
                }
                offsets = left;
                k++;
            }
            runs.add(new Run(from, k, offsets, states, offsets == 0 ? 0 : step));
            short_ += k - from < 100 ? 1 : 0;
        }
        if (short_ > 20 + size / 1000) {
            // This encoder pads by some other rule.
            runs = new ArrayList<>();
            runs.add(new Run(0, size, 0, 1, 0));
        }
    }

    /** For each frame number modulo the cycle and padding bit: the offsets that produce it. */
    private long[][] table(int states, int step) {
        long key = (long) states << 32 | step;
        long[][] table = tables.get(key);
        if (table == null) {
            table = new long[states][2];
            for (int j = 0; j < states; j++) {
                for (int offset = 0; offset < states; offset++) {
                    boolean padded = Math.floorMod(offset - (long) j * step, (long) states) < step;
                    table[j][padded ? 1 : 0] |= 1L << offset;
                }
            }
            tables.put(key, table);
        }
        return table;
    }

    private static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }

    /**
     * The frame where {@code b} takes over from {@code a}. The padding only narrows it down to
     * about half a second; inside that, take the frame that looks most like a start.
     */
    private Cut place(Run a, Run b) {
        int last = b.from;
        int first = last;
        if (b.step != 0 && a.step == b.step && a.states == b.states) {
            long offsets = b.offsets;
            long[][] table = table(b.states, b.step);
            while (first - 1 > a.from) {
                long left = offsets & table[(first - 1) % b.states][index.padding(first - 1)];
                if (left == 0) {
                    break;
                }
                offsets = left;
                first--;
            }
        } else if (a.states == b.states || b.states == 1) {
            first = Math.max(a.from + 1, last - 60);
        }
        first = Math.max(1, first);

        boolean alwaysEmpty = emptyShare(last, last + 60) > 0.8;
        if (b.step != 0) {
            for (int j = first; j <= last; j++) {
                if (index.reservoir(j) == 0 && isStart(b, j)
                        && (alwaysEmpty || emptyShare(j + 1, j + 5) < 0.5 || silentUntil(j) > last)) {
                    boolean header = j > 1 && index.reservoir(j - 1) == 0
                            && (index.tag(j - 1) != 0 || index.flags(j - 1) != index.flags(j)
                            && index.flags(j - 1) != index.flags(j - 2));
                    return new Cut(header ? j - 1 : j, "start");
                }
            }
        }
        for (int j = first; j <= last; j++) {
            if (index.flags(j) != index.flags(j - 1)) {
                return new Cut(j, "flags");
            }
        }
        for (int j = first; j <= last; j++) {
            if (index.gap(j) < 0) {
                return new Cut(j, "overlap");
            }
        }
        if (!alwaysEmpty) {
            for (int j = last; j >= first; j--) {
                if (index.reservoir(j) != 0 && index.reservoir(j - 1) == 0 && emptyShare(j - 8, j) > 0.8) {
                    return new Cut(j, "refill");
                }
            }
        }
        for (int j = last; j >= first; j--) {
            if (index.reservoir(j) == 0 && index.reservoir(j - 1) != 0) {
                return new Cut(j, "empty", first, last);
            }
        }
        int best = -1;
        int bestScore = 0;
        for (int j = first; j <= last; j++) {
            int score = index.gap(j) <= 0 ? 0 : index.gap(j)
                    + (index.fill(j) == Mp3FrameIndex.FILL_LAME ? 0 : 4096);
            if (score > bestScore) {
                bestScore = score;
                best = j;
            }
        }
        return best >= 0 ? new Cut(best, "gap", first, last) : new Cut((first + last) / 2, "padding", first, last);
    }

    /** Whether an encoder run that explains {@code run} could have started with this frame. */
    private boolean isStart(Run run, int frame) {
        for (int offset = 0; offset < run.states; offset++) {
            if ((run.offsets >> offset & 1) != 0 && run.state(offset, frame) == run.step) {
                return true;
            }
        }
        return false;
    }

    /**
     * The first frame with sound from {@code frame} on. At high bitrates silent frames never use
     * the reservoir, whichever run they belong to, so an empty one only marks a start when the
     * silence goes on past the point where the new run is certain.
     */
    private int silentUntil(int frame) {
        while (frame < size && index.soundBits(frame) == 0) {
            frame++;
        }
        return frame;
    }

    private double emptyShare(int from, int to) {
        int empty = 0;
        from = Math.max(0, from);
        to = Math.min(size, to);
        for (int i = from; i < to; i++) {
            empty += index.reservoir(i) == 0 ? 1 : 0;
        }
        return to <= from ? 0 : (double) empty / (to - from);
    }

    // ------------------------------------------------------------------------------ other marks

    private void addOtherCuts(List<Cut> cuts) {
        // An encoder that drains its reservoir in digital silence starts afresh at every pause.
        int silentEmpty = 0;
        int scattered = 0;
        int[] emptyBefore = new int[size + 1];
        for (int i = 0; i < size; i++) {
            boolean empty = index.reservoir(i) == 0;
            emptyBefore[i + 1] = emptyBefore[i] + (empty ? 1 : 0);
            silentEmpty += empty && nearSilence(i, 1) ? 1 : 0;
        }
        boolean pausesLookLikeStarts = silentEmpty > 30;
        for (int i = 0; i < size; i++) {
            scattered += index.reservoir(i) == 0 && !nearSilence(i, 1) && around(emptyBefore, i) < 150 ? 1 : 0;
        }
        // Encoders that often leave the reservoir empty, or that never fill it, mark nothing by it.
        boolean emptyIsCommon = scattered > 10 + size / 400;
        List<Cut> found = new ArrayList<>();
        for (Run run : runs) {
            // A start that happens to fit the accumulator (1 in 49) shows only by its empty
            // reservoir, which means something only from an encoder that never empties it otherwise.
            int lone = 0;
            for (int k = run.from; k < run.to; k++) {
                lone += index.reservoir(k) == 0 && around(emptyBefore, k) < 150 ? 1 : 0;
            }
            boolean startsShow = run.offsets != 0 && (run.offsets & (run.offsets - 1)) == 0 && lone <= 4;
            for (int k = Math.max(1, run.from); k < run.to; k++) {
                if (index.flags(k) != index.flags(k - 1) && flagsLast(k)) {
                    found.add(new Cut(k, "flags"));
                }
                if (k < 20) {
                    continue;
                }
                if (index.reservoir(k) == 0
                        && around(emptyBefore, k) <= 6) {
                    if (run.step != 0 ? startsShow && isStart(run, k) && !nearSilence(k, 3)
                            : !emptyIsCommon && !(pausesLookLikeStarts && nearSilence(k, 40))) {
                        found.add(new Cut(k, run.step != 0 ? "start" : "empty"));
                    }
                }
                if (run.step == 0 && index.gap(k) < 0) {
                    found.add(new Cut(k, "overlap"));
                }
                if ((index.tag(k) & Mp3FrameIndex.TAG_INFO) != 0) {
                    found.add(new Cut(k, "header"));
                }
            }
        }
        for (int k : index.junkBefore()) {
            found.add(new Cut(k, "junk"));
        }
        for (Cut cut : found) {
            boolean known = false;
            for (Cut other : cuts) {
                known |= Math.abs(other.frame - cut.frame) <= NEAR;
            }
            if (!known) {
                cuts.add(cut);
            }
        }
    }

    /** Empty frames among the 200 around this one. */
    private int around(int[] emptyBefore, int frame) {
        return emptyBefore[Math.min(size, frame + 101)] - emptyBefore[Math.max(0, frame - 100)];
    }

    private boolean nearSilence(int frame, int reach) {
        for (int i = Math.max(0, frame - reach); i < Math.min(size, frame + reach); i++) {
            if (index.soundBits(i) == 0) {
                return true;
            }
        }
        return false;
    }

    private boolean flagsLast(int k) {
        int before = 0;
        for (int i = Math.max(0, k - NEAR); i < k; i++) {
            before += index.flags(i) == index.flags(k - 1) ? 1 : 0;
        }
        for (int i = k; i < Math.min(size, k + NEAR); i++) {
            if (index.flags(i) != index.flags(k)) {
                return false;
            }
        }
        return before > 0.9 * Math.min(k, NEAR);
    }

    // ----------------------------------------------------------------------------- description

    private Piece describe(Cut cut, int end, double[] times) {
        Piece p = new Piece();
        p.first = cut.frame;
        p.end = end;
        p.mark = cut.mark;
        p.earliest = cut.earliest;
        p.latest = cut.latest;
        p.startMs = times[cut.frame];
        p.endMs = times[end];
        Run main = runs.get(0);
        int overlap = -1;
        for (Run run : runs) {
            int common = Math.min(run.to, end) - Math.max(run.from, cut.frame);
            if (common > overlap) {
                overlap = common;
                main = run;
            }
        }
        p.states = main.states;
        p.step = main.step;
        for (int i = p.first; i < Math.min(end, p.first + 3); i++) {
            p.startsEmpty |= index.reservoir(i) == 0;
        }
        if (main.step != 0 && (main.offsets & (main.offsets - 1)) == 0) {
            int offset = Long.numberOfTrailingZeros(main.offsets);
            p.in = main.state(offset, p.first);
            p.out = main.state(offset, end);
            // The frame an encoder's header table or name sits in may come first.
            p.fresh = p.startsEmpty && (p.in == p.step
                    || p.in == main.state(2 * p.step, 0) || p.in == 0);
        }
        if (p.mark.equals("start")) {
            p.fresh = true;
        }

        int n = end - p.first;
        int[] flags = new int[32];
        int[] formats = new int[256];
        int[] modes = new int[4];
        int[] big = new int[512];
        int[] gains = new int[256];
        int[] reservoirs = new int[512];
        Map<String, Integer> versions = new HashMap<>();
        for (int i = p.first; i < end; i++) {
            flags[index.flags(i)]++;
            formats[index.format(i)]++;
            modes[index.channelMode(i)]++;
            big[index.bigValues(i)]++;
            gains[index.globalGain(i)]++;
            reservoirs[index.reservoir(i)]++;
            int fill = index.fill(i);
            p.lameFill += fill == Mp3FrameIndex.FILL_LAME ? 1 : 0;
            p.zeroFill += fill == Mp3FrameIndex.FILL_ZERO ? 1 : 0;
            p.otherFill += fill == Mp3FrameIndex.FILL_OTHER ? 1 : 0;
            String version = index.lameVersion(i);
            if (!version.isEmpty()) {
                Integer count = versions.get(version);
                versions.put(version, count == null ? 1 : count + 1);
            }
            p.empty += index.reservoir(i) == 0 ? 1 : 0;
            p.silent += index.soundBits(i) == 0 ? 1 : 0;
            p.midSide += index.midSide(i) ? 1 : 0;
            p.sharedFactors += index.sharedScaleFactors(i) ? 1 : 0;
            p.shortBlocks += index.shortBlocks(i) ? 1 : 0;
            p.preEmphasis += index.preEmphasis(i) ? 1 : 0;
            p.coarse += index.coarseScaleFactors(i) ? 1 : 0;
            p.count1 += index.count1Table(i);
            if (i >= p.first + 20 && i < p.first + 120) {
                p.print = p.print * 1000003 + index.soundBits(i);
            }
        }
        p.lameFill /= n;
        p.zeroFill /= n;
        p.otherFill /= n;
        p.empty /= n;
        p.silent /= n;
        p.midSide /= n;
        p.sharedFactors /= n;
        p.shortBlocks /= n;
        p.preEmphasis /= n;
        p.coarse /= n;
        p.count1 /= n;
        p.flags = percentile(flags, n, -1);
        p.format = percentile(formats, n, -1);
        p.mode = percentile(modes, n, -1);
        p.bigValues = percentile(big, n, 0.98);
        p.gain = percentile(gains, n, 0.5);
        p.reservoir = percentile(reservoirs, n, 0.5);
        int most = 0;
        for (Map.Entry<String, Integer> version : versions.entrySet()) {
            if (version.getValue() > most) {
                most = version.getValue();
                p.lame = version.getKey();
            }
        }
        if (n < 120) {
            p.print = 0;
        }
        return p;
    }

    /** The value below which this share of the counts lies; a negative share asks for the mode. */
    private static int percentile(int[] counts, int total, double share) {
        int best = 0;
        double seen = 0;
        for (int i = 0; i < counts.length; i++) {
            if (share < 0) {
                best = counts[i] > counts[best] ? i : best;
            } else {
                seen += counts[i];
                if (seen >= share * total) {
                    return i;
                }
            }
        }
        return best;
    }
}
