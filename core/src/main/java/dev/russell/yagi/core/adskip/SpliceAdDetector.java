package dev.russell.yagi.core.adskip;

import androidx.annotation.NonNull;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import dev.russell.yagi.model.feed.AdSegment;

/**
 * Finds the ads a hosting platform stitched into a downloaded MP3 file, from the file's bytes
 * alone: no decoding, no transcript, about a tenth of a second per hour of audio.
 *
 * <p>Dynamic ad insertion puts an episode together from MP3 files that were encoded separately,
 * without encoding the result again. {@link Mp3Pieces} takes it apart along the seams; this class
 * decides which pieces are the show. The show is the longest piece and every other long one, plus
 * whatever goes on exactly where a piece of the show stopped. What is left between them was put
 * there by the server. That is nearly always an ad or the platform's jingle around one, but it can
 * be a short part of the show that the publisher uploaded by itself; {@link Stretch#confidence} is
 * lower where that is likely.
 *
 * <p>Ads that are part of the recording (read by the host, or mixed in before the upload) leave no
 * seam and are not found here. A file that was encoded again after the ads went in has none
 * either; {@link Result#seamless} tells such files apart from ones this class knows nothing about.
 */
public final class SpliceAdDetector {

    /** Every inserted ad seen was shorter than this; separately encoded parts of a show rarely are. */
    static final double LONGEST_AD_MS = 200_000;
    /** Nearly all single spots are at most a minute long. */
    private static final double LONGEST_SPOT_MS = 65_000;
    /**
     * Seams that make this much of a file look inserted mean something else, and saying nothing is
     * better than skipping the show. Does not count breaks after which the show provably goes on.
     */
    private static final double MOST_INSERTED = 0.4;
    private static final double SHORT_MS = 8_000;
    private static final double CHUNK_MS = 100_000;
    /**
     * How much of the file after the start of a break has to be known before the break is believed
     * while the file is still arriving. With five minutes the show's own parts are sometimes taken
     * for ads, with ten never (docs/AD_SKIP_TUNING.md).
     */
    static final long SETTLED_MS = 600_000;

    /** One piece the server inserted: a single ad, sting or promo. */
    public static final class Spot {
        public final long startMs;
        public final long endMs;
        /** The same recording appears more than once in the episode. */
        public final boolean repeated;

        Spot(long startMs, long endMs, boolean repeated) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.repeated = repeated;
        }
    }

    /** Inserted pieces that follow each other without any show between them. */
    public static final class Stretch {
        public final long startMs;
        public final long endMs;
        /** 0 to 1: how sure it is that this is an ad break and not part of the show. */
        public final float confidence;
        /** Which marks spoke for it, for the log. */
        @NonNull
        public final String evidence;
        @NonNull
        public final List<Spot> spots;
        /** The show goes on after it exactly where it stopped before it. */
        final boolean proven;

        Stretch(long startMs, long endMs, float confidence, String evidence, List<Spot> spots, boolean proven) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.confidence = confidence;
            this.evidence = evidence;
            this.spots = Collections.unmodifiableList(spots);
            this.proven = proven;
        }

        @NonNull
        @Override
        public String toString() {
            return startMs + "-" + endMs + " " + confidence + " " + evidence + " x" + spots.size();
        }
    }

    /** What the bytes of one file say. */
    public static final class Result {
        @NonNull
        public final List<Stretch> stretches;
        /** False when the file holds no MP3 audio (M4A, for example), so nothing can be said. */
        public final boolean mp3;
        /**
         * The whole file is one encoder run, proved by its padding: whatever ads it has are part of
         * the recording.
         */
        public final boolean seamless;
        public final long durationMs;
        final List<Mp3Pieces.Piece> pieces;

        Result(List<Stretch> stretches, List<Mp3Pieces.Piece> pieces, long durationMs) {
            this.stretches = Collections.unmodifiableList(stretches);
            this.pieces = pieces;
            this.mp3 = !pieces.isEmpty();
            this.seamless = pieces.size() == 1 && pieces.get(0).step != 0;
            this.durationMs = durationMs;
        }

        /** The stretches as segments to store, one for each break. */
        @NonNull
        public List<AdSegment> toSegments(long feedItemId) {
            return SpliceAdDetector.toSegments(stretches, feedItemId);
        }
    }

    @NonNull
    public static List<AdSegment> toSegments(@NonNull List<Stretch> stretches, long feedItemId) {
        List<AdSegment> segments = new ArrayList<>();
        for (Stretch stretch : stretches) {
            segments.add(new AdSegment(feedItemId, stretch.startMs, stretch.endMs,
                    AdSegment.Source.SPLICED, stretch.confidence));
        }
        return segments;
    }

    private SpliceAdDetector() {
    }

    /** Reads the file once, front to back. */
    @NonNull
    public static Result detect(@NonNull File file, @NonNull Cancellation cancellation) throws IOException {
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), 1 << 16)) {
            return detect(in, cancellation);
        }
    }

    /** Reads the stream to its end; the caller closes it. */
    @NonNull
    public static Result detect(@NonNull InputStream in, @NonNull Cancellation cancellation) throws IOException {
        return detect(Mp3FrameIndex.read(in, cancellation));
    }

    /** Told what is known of a file that is still arriving. */
    public interface Listener {
        /**
         * Called on the reading thread, about every half minute of audio and at the end.
         *
         * @param stretches all breaks believed so far; they replace those of the call before
         * @param loadedMs  how much of the episode was read
         * @param mp3       false when the stream turned out to be something else than MP3 audio
         * @param complete  whether this is the whole episode, and the last call
         */
        void onProgress(@NonNull List<Stretch> stretches, long loadedMs, boolean mp3, boolean complete);
    }

    /**
     * {@link #detect(InputStream, Cancellation)} for a file that is still arriving: reports a break
     * as soon as {@link #SETTLED_MS} of the file after its start are there.
     */
    public static void detectWhileLoading(@NonNull InputStream in, @NonNull Cancellation cancellation,
                                          @NonNull Listener listener) throws IOException {
        Mp3FrameIndex all = Mp3FrameIndex.read(in, cancellation, index -> {
            Result result = detect(index);
            List<Stretch> settled = new ArrayList<>();
            for (Stretch stretch : result.stretches) {
                if (stretch.startMs + SETTLED_MS <= result.durationMs) {
                    settled.add(stretch);
                }
            }
            listener.onProgress(settled, result.durationMs, true, false);
        });
        Result result = detect(all);
        listener.onProgress(result.stretches, result.durationMs, result.mp3, true);
    }

    @NonNull
    static Result detect(@NonNull Mp3FrameIndex index) {
        List<Mp3Pieces.Piece> pieces = Mp3Pieces.cut(index);
        double[] times = index.times();
        findShow(pieces, times);
        double duration = times[index.size()];
        List<Stretch> stretches = group(pieces);
        double inserted = 0;
        for (Stretch stretch : stretches) {
            inserted += stretch.proven ? 0 : stretch.endMs - stretch.startMs;
        }
        if (inserted > MOST_INSERTED * duration) {
            stretches = new ArrayList<>();
        }
        return new Result(stretches, pieces, Math.round(duration));
    }

    // ------------------------------------------------------------------------- what is the show

    private static void findShow(List<Mp3Pieces.Piece> pieces, double[] times) {
        int count = pieces.size();
        if (count == 0) {
            return;
        }
        Mp3Pieces.Piece longest = pieces.get(0);
        for (Mp3Pieces.Piece p : pieces) {
            longest = p.lengthMs() > longest.lengthMs() ? p : longest;
        }
        longest.show("longest");
        for (Mp3Pieces.Piece p : pieces) {
            if (p != longest && p.lengthMs() > LONGEST_AD_MS) {
                p.show("long");
            }
        }
        findChunks(pieces);
        findOpening(pieces, longest);

        // What goes on where a piece of the show stopped is the show, however short it is.
        for (int i = 0; i < count; i++) {
            Mp3Pieces.Piece q = pieces.get(i);
            if (Boolean.TRUE.equals(q.fresh) || q.in < 0) {
                continue;
            }
            int before = i - 1;
            while (before >= 0 && !pieces.get(before).isShow()) {
                before--;
            }
            if (before >= 0) {
                int start = goesOn(pieces.get(before), q);
                if (start >= 0 && (q.isShow() || q.lengthMs() > SHORT_MS)) {
                    q.show("goes on");
                    q.joined = true;
                    move(pieces.get(i - 1), q, start, times);
                    continue;
                }
            }
            if (!q.isShow()) {
                continue;
            }
            // It was cut out of something that began earlier, but not in a piece known to be the
            // show: a short opening, or a short part between two breaks.
            int best = -1;
            int bestScore = -1;
            for (int j = before + 1; j < i; j++) {
                Mp3Pieces.Piece p = pieces.get(j);
                if (p.lengthMs() > SHORT_MS && goesOn(p, q) >= 0) {
                    int score = likeness(p, q);
                    if (score > bestScore) {
                        bestScore = score;
                        best = j;
                    }
                }
            }
            if (best >= 0) {
                pieces.get(best).show("is continued");
                q.joined = true;
                move(pieces.get(i - 1), q, goesOn(pieces.get(best), q), times);
            }
        }
        findSeparateOpening(pieces, longest);
    }

    /**
     * Some platforms encode a long upload in equal chunks and join them, so a show can be a row of
     * separately encoded pieces of the same length.
     */
    private static void findChunks(List<Mp3Pieces.Piece> pieces) {
        int from = 0;
        while (from < pieces.size()) {
            double length = pieces.get(from).lengthMs();
            int to = from + 1;
            while (to < pieces.size() && length > CHUNK_MS && pieces.get(to).lengthMs() > 0.85 * length
                    && pieces.get(to).lengthMs() < 1.18 * length) {
                to++;
            }
            if (to - from >= 3) {
                for (int i = from; i < to; i++) {
                    pieces.get(i).show("chunk");
                }
            }
            from = to;
        }
    }

    /**
     * An encoder that never pads leaves no accumulator to tell whether the first piece goes on
     * after the break. Then a first piece in the show's own style that is longer than any single
     * spot is its opening.
     */
    private static void findOpening(List<Mp3Pieces.Piece> pieces, Mp3Pieces.Piece longest) {
        Mp3Pieces.Piece first = pieces.get(0);
        if (!first.isShow() && longest.step == 0 && first.step == 0 && first.lengthMs() > LONGEST_SPOT_MS
                && first.flags == longest.flags && first.mode == longest.mode && first.format == longest.format) {
            first.show("opening");
        }
    }

    /**
     * Some publishers upload the teaser before the first break as a file of its own. It gives
     * itself away when it was made by the show's version of LAME and none of the ads were.
     */
    private static void findSeparateOpening(List<Mp3Pieces.Piece> pieces, Mp3Pieces.Piece longest) {
        Mp3Pieces.Piece first = pieces.get(0);
        if (first.isShow() || first.lame.isEmpty() || !first.lame.equals(longest.lame)
                || first.flags != longest.flags || first.mode != longest.mode) {
            return;
        }
        int others = 0;
        for (Mp3Pieces.Piece p : pieces) {
            if (p != first && !p.isShow() && p.lengthMs() > SHORT_MS) {
                if (p.lame.equals(longest.lame)) {
                    return;
                }
                others++;
            }
        }
        if (others >= 3) {
            first.show("opening");
        }
    }

    /**
     * The frame from which {@code q} carries on the encoder run that {@code p} was cut from, or -1
     * if it does not. Servers lose or repeat a frame at the cut, never more.
     */
    private static int goesOn(Mp3Pieces.Piece p, Mp3Pieces.Piece q) {
        if (p.out < 0 || q.in < 0 || p.states != q.states || p.step != q.step || p.flags != q.flags
                || p.format != q.format || p.mode != q.mode || Math.abs(p.empty - q.empty) > 0.5) {
            return -1;
        }
        for (int skipped = -1; skipped <= 1; skipped++) {
            if (Math.floorMod(p.out - skipped * p.step, p.states) == q.in) {
                return q.first;
            }
        }
        for (int away = 1; away <= q.latest - q.earliest; away++) {
            for (int j = q.first - away; j <= q.first + away; j += 2 * away) {
                if (j >= q.earliest && j <= q.latest
                        && Math.floorMod(q.in - (j - q.first) * q.step, q.states) == p.out) {
                    return j;
                }
            }
        }
        return -1;
    }

    private static void move(Mp3Pieces.Piece before, Mp3Pieces.Piece q, int frame, double[] times) {
        if (frame <= before.first || frame >= q.end || frame == q.first) {
            return;
        }
        q.in = Math.floorMod(q.in - (frame - q.first) * q.step, q.states);
        q.first = frame;
        q.startMs = times[frame];
        before.end = frame;
        before.endMs = times[frame];
    }

    /** How much two pieces look like the work of the same encoder on the same recording. */
    private static int likeness(Mp3Pieces.Piece a, Mp3Pieces.Piece b) {
        return (a.lame.equals(b.lame) ? 1 : 0)
                + (Math.abs(a.lameFill - b.lameFill) < 0.1 ? 2 : 0)
                + (Math.abs(a.empty - b.empty) < 0.1 ? 2 : 0)
                + (Math.abs(a.midSide - b.midSide) < 0.05 ? 1 : 0)
                + (Math.abs(a.bigValues - b.bigValues) < 8 ? 1 : 0);
    }

    // -------------------------------------------------------------------------- what is not

    private static List<Stretch> group(List<Mp3Pieces.Piece> pieces) {
        Map<Long, Integer> prints = new HashMap<>();
        for (Mp3Pieces.Piece p : pieces) {
            if (p.print != 0) {
                Integer seen = prints.get(p.print);
                prints.put(p.print, seen == null ? 1 : seen + 1);
            }
        }
        List<Stretch> stretches = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            if (pieces.get(i).isShow()) {
                i++;
                continue;
            }
            int to = i;
            while (to < pieces.size() && !pieces.get(to).isShow()) {
                to++;
            }
            Stretch stretch = describe(pieces, i, to, prints);
            if (stretch != null) {
                stretches.add(stretch);
            }
            i = to;
        }
        return stretches;
    }

    private static Stretch describe(List<Mp3Pieces.Piece> pieces, int from, int to, Map<Long, Integer> prints) {
        Mp3Pieces.Piece before = from > 0 ? pieces.get(from - 1) : null;
        Mp3Pieces.Piece after = to < pieces.size() ? pieces.get(to) : null;
        Mp3Pieces.Piece show = before != null ? before : after;
        List<Spot> spots = new ArrayList<>();
        boolean fresh = true;
        boolean repeated = false;
        boolean otherFlags = false;
        double sound = 0;
        for (int i = from; i < to; i++) {
            Mp3Pieces.Piece p = pieces.get(i);
            Integer seen = prints.get(p.print);
            boolean again = seen != null && seen > 1;
            repeated |= again;
            fresh &= Boolean.TRUE.equals(p.fresh) || p.lengthMs() < 1_000;
            otherFlags |= show != null && p.flags != show.flags && p.lengthMs() > SHORT_MS;
            sound += p.lengthMs() * (1 - p.silent);
            spots.add(new Spot(Math.round(p.startMs), Math.round(p.endMs), again));
        }
        double start = pieces.get(from).startMs;
        double end = pieces.get(to - 1).endMs;
        if (sound < 1_500) {
            return null;    // silence the server padded the file with
        }
        StringBuilder evidence = new StringBuilder();
        float confidence;
        if (after != null && after.joined) {
            evidence.append("show goes on after it");
            confidence = 0.97f;
        } else if (fresh) {
            evidence.append("encoded separately");
            confidence = 0.9f;
        } else {
            evidence.append("seam only");
            confidence = 0.7f;
            if (show != null && spots.size() == 1 && show.lameFill > 0.1
                    && Math.abs(show.lameFill - pieces.get(from).lameFill) < 0.1) {
                evidence.append(", filled like the show");
                confidence = 0.4f;
            }
        }
        if (otherFlags) {
            evidence.append(", other header flags");
            confidence = Math.max(confidence, 0.95f);
        }
        if (repeated) {
            evidence.append(", repeated");
            confidence = Math.max(confidence, 0.95f);
        }
        if (from == 0 && !otherFlags && !spots.get(0).repeated) {
            // Nothing tells an ad from a teaser that was uploaded separately.
            evidence.append(", may open the show");
            confidence = Math.min(confidence, 0.8f);
        }
        if (end - start < SHORT_MS) {
            evidence.append(", short");
            confidence = Math.min(confidence, 0.5f);
        }
        return new Stretch(Math.round(start), Math.round(end), confidence, evidence.toString(), spots,
                after != null && after.joined);
    }
}
