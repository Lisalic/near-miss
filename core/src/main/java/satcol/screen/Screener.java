package satcol.screen;

import org.orekit.time.AbsoluteDate;

import satcol.catalog.GpElements;
import satcol.propagate.BurnedOrbits;
import satcol.propagate.Sgp4;
import satcol.util.Cancellation;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.stream.IntStream;

/** Finds all close approaches, block by block. The block length doesn't change the results. */
public final class Screener {
    /** @param failed how many objects were left out */
    public record Stats(
            int objects,
            int failed,
            long steps,
            long candidates,
            long refinements,
            double propagateSec,
            double filterSec,
            double refineSec) {}

    /** @param events closest first */
    public record Result(List<Conjunction> events, List<Integer> failedNorad, Stats stats) {}

    public record KeyedEvent(long key, Conjunction event) {}

    /** What one block changed: approaches to add or replace, and keys to remove. */
    public record Update(
            int block,
            int blocks,
            double checkedSec,
            List<KeyedEvent> upserts,
            List<Long> removed,
            List<Integer> newlyFailedNorad,
            Stats stats) {}

    private final List<GpElements> catalog;
    private final ScreeningConfig config;
    private final Cancellation cancellation;
    private final ApproachRefiner refiner;
    private final EventLedger ledger = new EventLedger();
    private final Sgp4[] orbits;
    private final boolean[] failed, reported;

    /** Indices of the only objects whose approaches are wanted; null for all. */
    private final int[] only;

    private long steps, candidates, refinements;
    private double propagateSec, filterSec, refineSec;

    private Screener(
            List<GpElements> catalog,
            AbsoluteDate start,
            ScreeningConfig config,
            BurnedOrbits burned,
            Set<Integer> only,
            BooleanSupplier cancelled) {
        if (catalog.size() >= SampleKey.LIMIT)
            throw new IllegalArgumentException("too many objects");
        Set<Integer> ids = new HashSet<>();
        for (GpElements e : catalog)
            if (!ids.add(e.noradId()))
                throw new IllegalArgumentException("duplicate NORAD ID in catalog: " + e.noradId());
        this.catalog = catalog;
        this.config = config;
        this.only =
                only == null
                        ? null
                        : IntStream.range(0, catalog.size())
                                .filter(i -> only.contains(catalog.get(i).noradId()))
                                .toArray();
        cancellation = new Cancellation(cancelled);
        refiner = new ApproachRefiner(catalog, start, burned, config, cancellation);
        failed = new boolean[catalog.size()];
        reported = new boolean[catalog.size()];
        orbits = new Sgp4[catalog.size()];
        IntStream.range(0, orbits.length).parallel().forEach(i -> prepare(i, burned, start));
    }

    public static Result screen(
            List<GpElements> catalog, AbsoluteDate start, ScreeningConfig config) {
        return stream(catalog, start, config, null, update -> {});
    }

    /** Finds just the approaches of some objects. The last two arguments may be null. */
    public static Result screenObjects(
            Set<Integer> noradIds,
            List<GpElements> catalog,
            AbsoluteDate start,
            ScreeningConfig config,
            BurnedOrbits burned,
            BooleanSupplier cancelled,
            DoubleConsumer progress) {
        return new Screener(catalog, start, config, burned, noradIds, cancelled)
                .run(
                        update -> {
                            if (progress != null)
                                progress.accept((update.block() + 1.0) / update.blocks());
                        });
    }

    /** Publishes the results after every block, on this thread. {@code cancelled} may be null. */
    public static Result stream(
            List<GpElements> catalog,
            AbsoluteDate start,
            ScreeningConfig config,
            BooleanSupplier cancelled,
            Consumer<Update> sink) {
        return stream(catalog, start, config, BurnedOrbits.NONE, cancelled, sink);
    }

    public static Result stream(
            List<GpElements> catalog,
            AbsoluteDate start,
            ScreeningConfig config,
            BurnedOrbits burned,
            BooleanSupplier cancelled,
            Consumer<Update> sink) {
        return new Screener(catalog, start, config, burned, null, cancelled).run(sink);
    }

    /** Catches most decayed objects before anything about them is published. */
    private void prepare(int i, BurnedOrbits burned, AbsoluteDate start) {
        cancellation.check();
        try {
            orbits[i] = burned.orbit(catalog.get(i), start);
            double end = config.durationSec();
            for (double sec : new double[] {0, end / 2, end})
                if (!Sgp4.isPhysical(orbits[i].stateAt(sec))) failed[i] = true;
        } catch (CancellationException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            failed[i] = true;
        }
    }

    private Result run(Consumer<Update> sink) {
        long lastStep = (long) Math.floor(config.durationSec() / config.stepSec());
        long stepsPerBlock =
                Math.max(1, (long) Math.floor(config.blockSec() / config.stepSec()));
        int blocks = (int) (lastStep / stepsPerBlock + 1);
        for (int block = 0; block < blocks; block++) {
            cancellation.check();
            long first = block * stepsPerBlock,
                    last = Math.min(lastStep, first + stepsPerBlock - 1);
            Ephemeris ephemeris = propagate(first, last, lastStep);
            List<Integer> newlyFailed = newlyFailed();
            List<Long> removed = ledger.withdraw(new HashSet<>(newlyFailed));
            long[] minima = filter(ephemeris, first, last, lastStep);
            List<KeyedEvent> upserts = refine(minima);
            steps = last + 1;
            sink.accept(
                    new Update(
                            block,
                            blocks,
                            last == lastStep ? config.durationSec() : last * config.stepSec(),
                            upserts,
                            List.copyOf(removed),
                            newlyFailed,
                            stats()));
        }
        return new Result(
                ledger.events().stream()
                        .sorted(Comparator.comparingDouble(Conjunction::missKm))
                        .toList(),
                noradIds(failed),
                stats());
    }

    private Ephemeris propagate(long first, long last, long lastStep) {
        long started = System.nanoTime();
        double sample = config.sampleSec(),
                from = Math.max(0, first - 1) * config.stepSec() - sample,
                to = Math.min(lastStep, last + 1) * config.stepSec() + sample;
        // Whole samples from the start of the window, so that every block interpolates alike.
        from = Math.floor(from / sample) * sample;
        Ephemeris ephemeris = new Ephemeris(orbits, failed, from, to, sample, cancellation);
        propagateSec += secondsSince(started);
        return ephemeris;
    }

    /** The block's minima. A step more on either side shows if those at its edges are minima. */
    private long[] filter(Ephemeris ephemeris, long first, long last, long lastStep) {
        long started = System.nanoTime();
        long[] found =
                CandidateFilter.find(
                        ephemeris,
                        failed,
                        only,
                        config,
                        Math.max(0, first - 1),
                        Math.min(lastStep, last + 1),
                        cancellation);
        candidates += Arrays.stream(found).filter(key -> isWithin(key, first, last)).count();
        long[] minima =
                Arrays.stream(MinimumFinder.find(found, ephemeris, config))
                        .filter(key -> isWithin(key, first, last))
                        .toArray();
        filterSec += secondsSince(started);
        return minima;
    }

    private static boolean isWithin(long key, long firstStep, long lastStep) {
        int step = SampleKey.step(key);
        return step >= firstStep && step <= lastStep;
    }

    private List<KeyedEvent> refine(long[] minima) {
        long started = System.nanoTime();
        refinements += minima.length;
        List<KeyedEvent> changed = ledger.add(refiner.refine(minima));
        refineSec += secondsSince(started);
        return changed;
    }

    private List<Integer> newlyFailed() {
        boolean[] fresh = new boolean[failed.length];
        for (int i = 0; i < failed.length; i++) {
            fresh[i] = failed[i] && !reported[i];
            reported[i] = failed[i];
        }
        return noradIds(fresh);
    }

    private List<Integer> noradIds(boolean[] which) {
        return IntStream.range(0, which.length)
                .filter(i -> which[i])
                .mapToObj(i -> catalog.get(i).noradId())
                .toList();
    }

    private Stats stats() {
        int failures = (int) IntStream.range(0, failed.length).filter(i -> failed[i]).count();
        return new Stats(
                catalog.size(),
                failures,
                steps,
                candidates,
                refinements,
                propagateSec,
                filterSec,
                refineSec);
    }

    private static double secondsSince(long nanoTime) {
        return (System.nanoTime() - nanoTime) / 1e9;
    }
}
