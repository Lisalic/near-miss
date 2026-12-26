package satcol.screen;

/** Two catalog indices and a step in one number. Sorted keys are grouped by pair, then in time. */
final class SampleKey {
    private static final int BITS = 20;

    /** Indices and steps must be below this. */
    static final int LIMIT = 1 << BITS;

    private static final int MASK = LIMIT - 1;

    private SampleKey() {}

    static long of(int i, int j, long step) {
        return (long) i << 2 * BITS | (long) j << BITS | step;
    }

    static long pair(long key) {
        return key >>> BITS;
    }

    static int first(long key) {
        return (int) (key >>> 2 * BITS);
    }

    static int second(long key) {
        return (int) (key >>> BITS) & MASK;
    }

    static int step(long key) {
        return (int) key & MASK;
    }
}
