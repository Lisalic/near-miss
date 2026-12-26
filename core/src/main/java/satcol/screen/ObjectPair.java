package satcol.screen;

/** The NORAD numbers of two objects, the lower one first. */
public record ObjectPair(int lower, int higher) {
    public static ObjectPair of(int a, int b) {
        return new ObjectPair(Math.min(a, b), Math.max(a, b));
    }
}
