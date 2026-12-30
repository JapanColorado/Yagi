package dev.russell.yagi.core.util;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * A shuffled order that is worked out from the episode ids and a seed instead of being stored: the
 * same seed always gives the same order, an episode that joins or leaves the list moves none of
 * the others, and the list's own order is untouched, so switching the shuffle off brings it back.
 */
public final class ShuffleOrder {

    private ShuffleOrder() {
    }

    /** Which of two episodes comes first in the order {@code seed} gives. */
    public static int compare(long firstId, long secondId, long seed) {
        int result = Long.compare(mix(firstId ^ seed), mix(secondId ^ seed));
        return result != 0 ? result : Long.compare(firstId, secondId);
    }

    /** The ids in the order {@code seed} gives. */
    @NonNull
    public static LongList order(@NonNull LongList ids, long seed) {
        List<Long> sorted = new ArrayList<>(ids.size());
        for (long id : ids.toArray()) {
            sorted.add(id);
        }
        Collections.sort(sorted, (a, b) -> compare(a, b, seed));
        LongList out = new LongList(sorted.size());
        for (long id : sorted) {
            out.add(id);
        }
        return out;
    }

    /**
     * A new seed (never 0) whose order starts with {@code firstId}, when the list has that
     * episode: shuffling while an episode plays keeps it at the top, with everything else after it.
     */
    public static long newSeed(@NonNull LongList ids, long firstId, @NonNull Random random) {
        long[] all = ids.toArray();
        boolean anchored = ids.contains(firstId);
        long seed;
        // one seed in all.length has it first, so this many misses in a row do not happen; the
        // limit only makes sure that the loop ends
        long triesLeft = 50L * all.length;
        do {
            seed = random.nextLong();
        } while (seed == 0 || (anchored && triesLeft-- > 0 && !isFirst(firstId, all, seed)));
        return seed;
    }

    private static boolean isFirst(long firstId, @NonNull long[] ids, long seed) {
        for (long id : ids) {
            if (id != firstId && compare(id, firstId, seed) < 0) {
                return false;
            }
        }
        return true;
    }

    /** SplitMix64 finaliser: spreads consecutive ids over the whole long range. */
    private static long mix(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
