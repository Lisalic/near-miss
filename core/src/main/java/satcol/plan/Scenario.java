package satcol.plan;

import org.orekit.time.AbsoluteDate;

import satcol.catalog.GpElements;
import satcol.propagate.Burn;
import satcol.propagate.BurnedOrbits;
import satcol.propagate.Sgp4;
import satcol.screen.Conjunction;
import satcol.screen.ObjectPair;
import satcol.screen.Screener;
import satcol.screen.ScreeningConfig;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.stream.Collectors;

/** What burns would do to a finished assessment. Only the objects that move are screened again. */
public final class Scenario {
    /** All approaches closer than this are known. */
    public static final double KNOWN_KM = 5;

    /** Orbits whose height ranges are at least this far apart can't come close. */
    private static final double HEIGHT_MARGIN_KM = 100;

    private static final double HEIGHT_BAND_KM = 10;

    public record Change(int before, int after, int resolved, int created) {}

    private record Checked(Set<Burn> burns, List<Approach> approaches) {}

    private final List<GpElements> catalog;
    private final Map<Integer, GpElements> byId = new HashMap<>();
    private final AbsoluteDate start;
    private final double durationSec;
    private final Checked original;
    private final Maneuverability maneuverability;
    private final Set<ObjectPair> slowPairs;

    /** The last burns that were checked: often the next ones differ in a few objects only. */
    private volatile Checked latest;

    /** @param active empty if it isn't known which objects are active */
    public Scenario(
            List<GpElements> catalog,
            Set<Integer> active,
            AbsoluteDate start,
            double durationSec,
            List<Approach> approaches) {
        this.catalog = List.copyOf(catalog);
        this.start = start;
        this.durationSec = durationSec;
        for (GpElements e : catalog) byId.put(e.noradId(), e);
        original = new Checked(Set.of(), List.copyOf(approaches));
        latest = original;
        maneuverability = new Maneuverability(catalog, active, approaches);
        slowPairs =
                approaches.stream()
                        .filter(Approach::isSlow)
                        .map(Approach::pair)
                        .collect(Collectors.toSet());
    }

    public List<Approach> approaches() {
        return original.approaches;
    }

    double durationSec() {
        return durationSec;
    }

    public String name(int noradId) {
        GpElements e = byId.get(noradId);
        return e == null || e.name() == null ? "" : e.name().trim();
    }

    public String cannotMove(int noradId) {
        return maneuverability.cannotMove(noradId);
    }

    public boolean canMove(int noradId) {
        return cannotMove(noradId) == null;
    }

    /** Pairs that fly slowly beside each other, such as docked ships, don't count. */
    public boolean isTooClose(Approach a, double limitKm) {
        return a.missKm() < limitKm && !(a.isSlow() && slowPairs.contains(a.pair()));
    }

    public int count(List<Approach> approaches, double limitKm) {
        return tooClose(approaches, limitKm).size();
    }

    private List<Approach> tooClose(List<Approach> approaches, double limitKm) {
        return approaches.stream().filter(a -> isTooClose(a, limitKm)).toList();
    }

    public Change change(List<Approach> before, List<Approach> after, double limitKm) {
        List<Approach> was = tooClose(before, limitKm), now = tooClose(after, limitKm);
        Map<ObjectPair, List<Approach>> unmatched =
                was.stream()
                        .collect(
                                Collectors.groupingBy(
                                        Approach::pair,
                                        Collectors.toCollection(ArrayList::new)));
        int same = 0;
        for (Approach a : now) {
            List<Approach> candidates = unmatched.getOrDefault(a.pair(), List.of());
            Approach match = Approach.nearest(candidates, a.tcaSec());
            if (match == null) continue;
            same++;
            candidates.remove(match);
        }
        return new Change(was.size(), now.size(), was.size() - same, now.size() - same);
    }

    /** All close approaches with these burns. The last two arguments may be null. */
    public List<Approach> approachesWith(
            List<Burn> burns, BooleanSupplier cancelled, DoubleConsumer progress) {
        Set<Burn> wanted = Set.copyOf(burns);
        Checked from = latest;
        if (movedDifferently(from.burns, wanted).size()
                >= movedDifferently(original.burns, wanted).size()) from = original;
        List<Approach> now =
                rescreen(
                        from.approaches,
                        burns,
                        movedDifferently(from.burns, wanted),
                        cancelled,
                        progress);
        remember(burns, now);
        return now;
    }

    /** All close approaches of the objects that burn, in full. */
    public List<Conjunction> conjunctionsWith(
            List<Burn> burns, BooleanSupplier cancelled, DoubleConsumer progress) {
        BurnedOrbits burned = burnedOrbits(burns);
        Set<Integer> moved = burned.objects();
        Map<Integer, Sgp4> orbits = new HashMap<>();
        return approachesWith(burns, cancelled, progress).stream()
                .filter(a -> moved.contains(a.noradA()) || moved.contains(a.noradB()))
                .map(
                        a ->
                                conjunction(
                                        a,
                                        orbits.computeIfAbsent(a.noradA(), i -> orbit(i, burned)),
                                        orbits.computeIfAbsent(a.noradB(), i -> orbit(i, burned))))
                .toList();
    }

    private static Conjunction conjunction(Approach approach, Sgp4 a, Sgp4 b) {
        double tca = approach.tcaSec();
        return new Conjunction(
                approach.noradA(),
                approach.noradB(),
                tca,
                approach.missKm(),
                approach.speedKmS(),
                a.elementAgeDays(tca),
                b.elementAgeDays(tca),
                a.stateAt(tca),
                b.stateAt(tca));
    }

    /** Null if the two objects no longer come close around that time. */
    public Conjunction conjunctionWith(int noradA, int noradB, double tcaSec, List<Burn> burns) {
        var pair = List.of(byId.get(noradA), byId.get(noradB));
        return screen(pair, burnedOrbits(burns), Set.of(noradA), null, null).stream()
                .filter(c -> Math.abs(c.tcaSec() - tcaSec) < Approach.SAME_SEC)
                .min(Comparator.comparingDouble(c -> Math.abs(c.tcaSec() - tcaSec)))
                .orElse(null);
    }

    /** Replaces the {@code known} approaches of the {@code moved} objects by screening them again. */
    List<Approach> rescreen(
            List<Approach> known,
            List<Burn> burns,
            Set<Integer> moved,
            BooleanSupplier cancelled,
            DoubleConsumer progress) {
        List<Approach> all = new ArrayList<>(known);
        all.removeIf(a -> moved.contains(a.noradA()) || moved.contains(a.noradB()));
        if (!moved.isEmpty())
            screen(atHeightsOf(moved), burnedOrbits(burns), moved, cancelled, progress)
                    .forEach(c -> all.add(Approach.of(c)));
        return all;
    }

    /** Saves the result for burns that the next check may start from. */
    void remember(List<Burn> burns, List<Approach> approaches) {
        latest = new Checked(Set.copyOf(burns), List.copyOf(approaches));
    }

    BurnedOrbits burnedOrbits(List<Burn> burns) {
        return BurnedOrbits.of(byId, start, burns);
    }

    Sgp4 orbit(int noradId, BurnedOrbits burned) {
        return burned.orbit(byId.get(noradId), start);
    }

    private List<Conjunction> screen(
            List<GpElements> objects,
            BurnedOrbits burned,
            Set<Integer> moved,
            BooleanSupplier cancelled,
            DoubleConsumer progress) {
        // For a few objects, minute steps without the grid are the fastest.
        var config = new ScreeningConfig(durationSec, KNOWN_KM, 60, 60, 1800, 2, false);
        return Screener.screenObjects(moved, objects, start, config, burned, cancelled, progress)
                .events();
    }

    private static Set<Integer> movedDifferently(Set<Burn> a, Set<Burn> b) {
        Set<Integer> ids = new HashSet<>();
        for (Burn burn : a) if (!b.contains(burn)) ids.add(burn.noradId());
        for (Burn burn : b) if (!a.contains(burn)) ids.add(burn.noradId());
        return ids;
    }

    /** The objects that share a height with any of these. */
    private List<GpElements> atHeightsOf(Set<Integer> noradIds) {
        BitSet bands = new BitSet();
        for (int id : noradIds) {
            GpElements e = byId.get(id);
            bands.set(
                    band(e.perigeeAltitudeKm() - HEIGHT_MARGIN_KM),
                    band(e.apogeeAltitudeKm() + HEIGHT_MARGIN_KM) + 1);
        }
        return catalog.stream()
                .filter(
                        e -> {
                            int next = bands.nextSetBit(band(e.perigeeAltitudeKm()));
                            return next >= 0 && next <= band(e.apogeeAltitudeKm());
                        })
                .toList();
    }

    private static int band(double altitudeKm) {
        return (int) Math.max(0, altitudeKm / HEIGHT_BAND_KM);
    }
}
