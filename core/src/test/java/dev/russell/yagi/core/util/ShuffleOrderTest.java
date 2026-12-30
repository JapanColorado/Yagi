package dev.russell.yagi.core.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Random;

/** The order a shuffled list plays in, worked out from a seed. */
public class ShuffleOrderTest {

    private static LongList ids(int count) {
        LongList ids = new LongList();
        for (int i = 1; i <= count; i++) {
            ids.add(i);
        }
        return ids;
    }

    private static long[] sorted(LongList ids) {
        long[] sorted = ids.toArray();
        Arrays.sort(sorted);
        return sorted;
    }

    @Test
    public void theSameSeedGivesTheSameOrderAndLosesNothing() {
        LongList ids = ids(200);
        LongList shuffled = ShuffleOrder.order(ids, 42);
        assertEquals(Arrays.toString(shuffled.toArray()), Arrays.toString(ShuffleOrder.order(ids, 42).toArray()));
        assertNotEquals(Arrays.toString(ids.toArray()), Arrays.toString(shuffled.toArray()));
        assertNotEquals(Arrays.toString(shuffled.toArray()),
                Arrays.toString(ShuffleOrder.order(ids, 43).toArray()));
        assertEquals(Arrays.toString(ids.toArray()), Arrays.toString(sorted(shuffled)));
    }

    @Test
    public void anEpisodeThatLeavesMovesNoneOfTheOthers() {
        LongList before = ShuffleOrder.order(ids(50), 7);
        LongList without = ids(50);
        without.remove(20);
        before.remove(20);
        assertEquals(Arrays.toString(before.toArray()),
                Arrays.toString(ShuffleOrder.order(without, 7).toArray()));
    }

    @Test
    public void aNewSeedPutsTheEpisodeThatPlaysFirst() {
        Random random = new Random(1);
        for (long playing : new long[]{1, 90, 179}) {
            long seed = ShuffleOrder.newSeed(ids(179), playing, random);
            assertNotEquals(0, seed);
            assertEquals(playing, ShuffleOrder.order(ids(179), seed).get(0));
        }
        // nothing plays, or something that is not in the list
        assertNotEquals(0, ShuffleOrder.newSeed(ids(5), 0, random));
        assertNotEquals(0, ShuffleOrder.newSeed(new LongList(), 3, random));
    }
}
