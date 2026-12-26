package satcol.screen;

public record Conjunction(
        int noradA,
        int noradB,
        double tcaSec,
        double missKm,
        double speedKmS,
        double elementAgeDaysA,
        double elementAgeDaysB,
        double[] stateA,
        double[] stateB) {
    public ObjectPair pair() {
        return ObjectPair.of(noradA, noradB);
    }
}
