package dev.russell.yagi.core.service.playback;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;

import dev.russell.yagi.model.feed.AdSegment;

/**
 * The stretches of the playing episode that must not be skipped automatically again: ads that were
 * just skipped, skips the listener undid, and segments the listener seeked into on purpose.
 *
 * <p>Kept as time ranges rather than segment ids, because ids do not survive an analysis that
 * finishes while the episode plays (it replaces the rows), and because several segments of
 * different sources (chapter, transcript, audio, manual) often cover the same break: undoing the
 * skip of one must not let the next one throw playback forward again.
 */
final class SuppressedRanges {

    private final List<long[]> ranges = new ArrayList<>();

    void add(long startMs, long endMs) {
        ranges.add(new long[]{Math.min(startMs, endMs), Math.max(startMs, endMs)});
    }

    void add(@NonNull AdSegment segment) {
        add(segment.getStartMs(), segment.getEndMs());
    }

    /** True when {@code segment} overlaps a suppressed range. */
    boolean covers(@NonNull AdSegment segment) {
        for (long[] range : ranges) {
            if (segment.getStartMs() < range[1] && range[0] < segment.getEndMs()) {
                return true;
            }
        }
        return false;
    }

    /** True when {@code positionMs} lies in a suppressed range. */
    boolean contains(long positionMs) {
        for (long[] range : ranges) {
            if (positionMs >= range[0] && positionMs < range[1]) {
                return true;
            }
        }
        return false;
    }

    boolean isEmpty() {
        return ranges.isEmpty();
    }

    void clear() {
        ranges.clear();
    }
}
