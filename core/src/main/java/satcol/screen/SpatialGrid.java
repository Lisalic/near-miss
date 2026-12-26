package satcol.screen;

import java.util.Arrays;

/** An open-addressing hash table of grid cells in plain arrays, refilled for every step. */
final class SpatialGrid {
    private static final long EMPTY = Long.MIN_VALUE;
    private static final int NONE = -1;
    private static final int BITS = 21;
    private static final long OFFSET = 1L << (BITS - 1);
    private static final long MASK = (1L << BITS) - 1;

    private final double cellKm;
    private final double cellsPerKm;
    private final long[] cells;
    private final int[] firstIn;
    private final int[] nextAfter;
    private final int slotMask;

    SpatialGrid(int capacity, double cellKm) {
        this.cellKm = cellKm;
        cellsPerKm = 1 / cellKm;
        int slots = Integer.highestOneBit(Math.max(16, capacity * 2) - 1) << 1;
        cells = new long[slots];
        firstIn = new int[slots];
        nextAfter = new int[capacity];
        slotMask = slots - 1;
        clear();
    }

    void clear() {
        Arrays.fill(cells, EMPTY);
    }

    double cellKm() {
        return cellKm;
    }

    long index(double km) {
        return (long) Math.floor(km * cellsPerKm);
    }

    static long cell(long x, long y, long z) {
        return (x + OFFSET & MASK) << 2 * BITS | (y + OFFSET & MASK) << BITS | z + OFFSET & MASK;
    }

    void insert(int object, long cell) {
        int slot = slotOf(cell);
        nextAfter[object] = cells[slot] == EMPTY ? NONE : firstIn[slot];
        cells[slot] = cell;
        firstIn[slot] = object;
    }

    /** An object in the cell; below zero if it is empty. */
    int first(long cell) {
        int slot = slotOf(cell);
        return cells[slot] == EMPTY ? NONE : firstIn[slot];
    }

    /** Another object in the same cell; below zero if there is none. */
    int next(int object) {
        return nextAfter[object];
    }

    /** The slot that holds a cell, or the free one where it would go. */
    private int slotOf(long cell) {
        int slot = (int) (cell * 0x9E3779B97F4A7C15L >>> 40) & slotMask;
        while (cells[slot] != cell && cells[slot] != EMPTY) slot = slot + 1 & slotMask;
        return slot;
    }
}
