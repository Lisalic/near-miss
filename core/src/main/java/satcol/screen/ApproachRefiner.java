package satcol.screen;

import org.orekit.time.AbsoluteDate;

import satcol.catalog.GpElements;
import satcol.propagate.BurnedOrbits;
import satcol.propagate.Sgp4;
import satcol.util.Cancellation;
import satcol.util.StateVectors;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** The exact second pass: finds the closest approach near each minimum with SGP4 itself. */
final class ApproachRefiner {
    /** A slow pair's distance is so flat that the minimum can be far from the sampled one. */
    private static final double SLOW_KMS = .5, SLOW_REACH_SEC = 3600;

    private final List<GpElements> catalog;
    private final AbsoluteDate start;
    private final BurnedOrbits orbits;
    private final ScreeningConfig config;
    private final Cancellation cancellation;

    ApproachRefiner(
            List<GpElements> catalog,
            AbsoluteDate start,
            BurnedOrbits orbits,
            ScreeningConfig config,
            Cancellation cancellation) {
        this.catalog = catalog;
        this.start = start;
        this.orbits = orbits;
        this.config = config;
        this.cancellation = cancellation;
    }

    /** Takes sorted {@link SampleKey}s. Two minima can lead to the same approach. */
    List<Conjunction> refine(long[] minima) {
        int[] pairStarts =
                IntStream.range(0, minima.length)
                        .filter(
                                k ->
                                        k == 0
                                                || SampleKey.pair(minima[k])
                                                        != SampleKey.pair(minima[k - 1]))
                        .toArray();
        return IntStream.range(0, pairStarts.length)
                .parallel()
                .boxed()
                .flatMap(
                        p -> {
                            int end =
                                    p + 1 < pairStarts.length ? pairStarts[p + 1] : minima.length;
                            return refinePair(Arrays.copyOfRange(minima, pairStarts[p], end));
                        })
                .toList();
    }

    private Stream<Conjunction> refinePair(long[] minima) {
        GpElements first = catalog.get(SampleKey.first(minima[0])),
                second = catalog.get(SampleKey.second(minima[0]));
        boolean swap = first.noradId() > second.noradId();
        GpElements a = swap ? second : first, b = swap ? first : second;
        Sgp4 orbitA = orbits.orbit(a, start), orbitB = orbits.orbit(b, start);
        return Arrays.stream(minima)
                .mapToObj(key -> nearest(orbitA, orbitB, SampleKey.step(key) * config.stepSec()))
                .filter(Objects::nonNull)
                .filter(c -> c.missKm() < config.thresholdKm())
                .map(
                        c ->
                                new Conjunction(
                                        a.noradId(),
                                        b.noradId(),
                                        c.sec(),
                                        c.missKm(),
                                        c.speedKmS(),
                                        orbitA.elementAgeDays(c.sec()),
                                        orbitB.elementAgeDays(c.sec()),
                                        c.stateA(),
                                        c.stateB()));
    }

    /** Null if there is no minimum near that time after all. */
    private ClosestApproach nearest(Sgp4 a, Sgp4 b, double sec) {
        cancellation.check();
        try {
            double lo = Math.max(0, sec - config.stepSec()),
                    hi = Math.min(config.durationSec(), sec + config.stepSec());
            boolean slow = StateVectors.relativeSpeed(a.stateAt(sec), b.stateAt(sec)) < SLOW_KMS;
            double min = slow ? Math.max(0, sec - SLOW_REACH_SEC) : lo,
                    max = slow ? Math.min(config.durationSec(), sec + SLOW_REACH_SEC) : hi;
            // With a step of over an hour the wider interval would be the narrower one.
            return ClosestApproach.find(
                    a, b, lo, hi, Math.min(lo, min), Math.max(hi, max), cancellation);
        } catch (CancellationException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
