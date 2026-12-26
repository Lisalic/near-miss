package satcol.plan;

import satcol.propagate.Burn;
import satcol.propagate.BurnedOrbits;
import satcol.propagate.Sgp4;
import satcol.risk.ManeuverPreview;
import satcol.screen.ClosestApproach;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Naive and greedy: fixes the closest approach with the smallest change that works, and repeats. */
public final class GreedyOptimizer {
    /** Every satellite burns this long after the start; the earlier the burn, the smaller. */
    public static final double BURN_AT_SEC = 1800;

    private static final int MAX_ROUNDS = 5;

    /** After a burn, it takes about this long until it makes a difference. */
    private static final double EFFECT_SEC = 7200;

    /** Aim slightly over the limit so that rounding can't bring an approach back under it. */
    private static final double SPARE_KM = .001;

    /** Speed changes to try, in m/s: 0.1 cm/s apart at first, then in larger steps. */
    private static final double[] SIZES_MPS =
            IntStream.iterate(1, mm -> mm <= 2500, mm -> mm + stepAfter(mm))
                    .mapToDouble(mm -> mm / 1000.0)
                    .toArray();

    private static int stepAfter(int mmPerSec) {
        if (mmPerSec < 10) return 1;
        if (mmPerSec < 20) return 2;
        if (mmPerSec < 50) return 5;
        return mmPerSec < 200 ? 10 : 100;
    }

    /** Gets a sentence about what the optimizer is doing, and how much of that is done (0–1). */
    public interface Progress {
        void at(String doing, double done);
    }

    /** @param missKm below {@link Scenario#KNOWN_KM} */
    public record Limits(double missKm, double maxMps) {
        public Limits {
            if (!(missKm > 0 && missKm < Scenario.KNOWN_KM))
                throw new IllegalArgumentException("The distance must be between 0 and 5 km");
            if (!(maxMps > 0 && maxMps <= ManeuverPreview.MAX_DV_MPS))
                throw new IllegalArgumentException(
                        "The speed change must be between 0 and 250 cm/s");
        }
    }

    /** @param reason the approach this change is listed under, as it was before any burn */
    public record Move(Burn burn, Approach reason) {}

    /** What was changed, and the approaches still under the limit, by reason. */
    public record Result(
            List<Move> moves,
            List<Approach> approaches,
            Scenario.Change change,
            int immovable,
            int tooSoon,
            int unsolved,
            double totalMps) {}

    private final Scenario scenario;
    private final Limits limits;
    private final BooleanSupplier cancelled;
    private final Progress progress;

    /** Changes made before. They stay as they are, and so do the satellites that make them. */
    private final List<Burn> plannedBurns;

    private final BurnedOrbits plannedOrbits;

    private final Map<Integer, Choice> choices = new LinkedHashMap<>();

    /** Orbits with all burns so far, made when first needed. */
    private final Map<Integer, Sgp4> orbits = new HashMap<>();

    /** The original approaches of each object that no change is listed under yet. */
    private final Map<Integer, List<Approach>> freeReasons = new HashMap<>();

    /** Known approaches in the current orbits; an entry is replaced when an object moves. */
    private Approach[] approaches;

    private Map<Integer, List<Integer>> indicesOf;

    private record Choice(int noradId, double mps, Approach reason) {
        Choice plus(double change) {
            return new Choice(noradId, Math.round((mps + change) * 1000) / 1000.0, reason);
        }

        List<Burn> burns() {
            return Math.abs(mps) < 1e-9
                    ? List.of()
                    : List.of(new Burn(noradId, BURN_AT_SEC, mps));
        }
    }

    private GreedyOptimizer(
            Scenario scenario,
            List<Move> planned,
            Limits limits,
            BooleanSupplier cancelled,
            Progress progress) {
        this.scenario = scenario;
        this.limits = limits;
        this.cancelled = cancelled;
        this.progress = progress;
        plannedBurns = planned.stream().map(Move::burn).toList();
        plannedOrbits = scenario.burnedOrbits(plannedBurns);
        Set<Approach> taken = planned.stream().map(Move::reason).collect(Collectors.toSet());
        for (Approach a : scenario.approaches())
            if (a.tcaSec() > BURN_AT_SEC && !taken.contains(a))
                for (int id : List.of(a.noradA(), a.noradB()))
                    freeReasons.computeIfAbsent(id, k -> new ArrayList<>()).add(a);
    }

    /** @param planned changes to keep; their satellites aren't given another one */
    public static Result run(
            Scenario scenario,
            List<Move> planned,
            Limits limits,
            BooleanSupplier cancelled,
            Progress progress) {
        return new GreedyOptimizer(scenario, planned, limits, cancelled, progress).run();
    }

    private Result run() {
        List<Approach> now =
                scenario.approachesWith(
                        plannedBurns,
                        cancelled,
                        done -> progress.at("Checking the current plan", done));
        Result best = result(now);
        for (int round = 1; round <= MAX_ROUNDS; round++) {
            String name = "Round " + round + ": ";
            Set<Integer> moved = separateAll(now, name + "moving satellites");
            if (moved.isEmpty()) break;
            now =
                    scenario.rescreen(
                            now,
                            burnsWith(moves()),
                            moved,
                            cancelled,
                            done ->
                                    progress.at(
                                            name + "checking the new orbits against every object",
                                            done));
            Result result = result(now);
            // A later round can create more problems than it solves.
            if (result.change.after() < best.change.after()) best = result;
        }
        scenario.remember(burnsWith(best.moves), best.approaches);
        return best;
    }

    /** Goes once through the approaches under the limit, closest first; returns what it moved. */
    private Set<Integer> separateAll(List<Approach> known, String doing) {
        approaches = known.toArray(new Approach[0]);
        indicesOf = new HashMap<>();
        for (int i = 0; i < approaches.length; i++)
            for (int id : List.of(approaches[i].noradA(), approaches[i].noradB()))
                indicesOf.computeIfAbsent(id, k -> new ArrayList<>()).add(i);
        List<Integer> targets =
                IntStream.range(0, approaches.length)
                        .filter(i -> scenario.isTooClose(approaches[i], limits.missKm))
                        .filter(i -> approaches[i].tcaSec() > BURN_AT_SEC)
                        .boxed()
                        .sorted(Comparator.comparingDouble(i -> approaches[i].missKm()))
                        .toList();
        Set<Integer> moved = new HashSet<>();
        for (int n = 0; n < targets.size(); n++) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            progress.at(doing, (double) n / targets.size());
            int target = targets.get(n);
            // An earlier change may have solved this one too.
            if (approaches[target].missKm() < limits.missKm) separate(target).ifPresent(moved::add);
        }
        return moved;
    }

    /** Makes the smallest change that solves one approach; returns the satellite it moved. */
    private OptionalInt separate(int target) {
        List<Choice> movable = movable(approaches[target]);
        for (double size : SIZES_MPS)
            for (Choice now : movable)
                for (double change : new double[] {size, -size})
                    if (tryChoice(now.plus(change), target)) return OptionalInt.of(now.noradId);
        return OptionalInt.empty();
    }

    /** What the objects of an approach do now, without those that can't change it. */
    private List<Choice> movable(Approach approach) {
        return Stream.of(approach.noradA(), approach.noradB())
                .filter(scenario::canMove)
                .filter(id -> !plannedOrbits.objects().contains(id))
                .map(
                        id ->
                                choices.containsKey(id)
                                        ? choices.get(id)
                                        : new Choice(id, 0, freeReason(id, approach)))
                .filter(choice -> choice.reason != null)
                .toList();
    }

    /** The original approach to list a satellite's change under; null if none is free. */
    private Approach freeReason(int noradId, Approach target) {
        List<Approach> free = freeReasons.getOrDefault(noradId, List.of());
        List<Approach> ofPair = free.stream().filter(a -> a.pair().equals(target.pair())).toList();
        Approach same = Approach.nearest(ofPair, target.tcaSec());
        return same != null
                ? same
                : free.stream().min(Comparator.comparingDouble(Approach::missKm)).orElse(null);
    }

    /** Keeps a choice if it solves the target and makes no other approach too close. */
    private boolean tryChoice(Choice choice, int target) {
        if (Math.abs(choice.mps) > limits.maxMps + 1e-9) return false;
        int id = choice.noradId;
        Sgp4 orbit;
        try {
            orbit = scenario.orbit(id, scenario.burnedOrbits(choice.burns()));
        } catch (IllegalArgumentException ex) {
            return false;
        }
        double enoughKm = limits.missKm + SPARE_KM;
        Approach solved = follow(approaches[target], id, orbit);
        if (solved == null || solved.missKm() < enoughKm) return false;
        Map<Integer, Approach> after = new HashMap<>(Map.of(target, solved));
        for (int i : indicesOf.get(id)) {
            Approach before = approaches[i];
            if (i == target || before.tcaSec() <= BURN_AT_SEC) continue;
            Approach now = follow(before, id, orbit);
            // One that is under the limit already may stay there, but not get closer.
            if (now == null || now.missKm() < Math.min(enoughKm, before.missKm())) return false;
            after.put(i, now);
        }
        after.forEach((i, approach) -> approaches[i] = approach);
        choices.put(id, choice);
        orbits.put(id, orbit);
        for (int object : List.of(choice.reason.noradA(), choice.reason.noradB()))
            freeReasons.get(object).remove(choice.reason);
        return true;
    }

    /** An approach after one of its objects gets another orbit; null if it can't be followed. */
    private Approach follow(Approach approach, int noradId, Sgp4 orbit) {
        Sgp4 other =
                orbits.computeIfAbsent(
                        approach.other(noradId), id -> scenario.orbit(id, plannedOrbits));
        double tca = approach.tcaSec(), end = scenario.durationSec();
        var found =
                ClosestApproach.find(
                        orbit,
                        other,
                        Math.max(0, tca - 10),
                        Math.min(end, tca + 10),
                        Math.max(0, tca - Approach.SAME_SEC),
                        Math.min(end, tca + Approach.SAME_SEC));
        return found == null
                ? null
                : new Approach(
                        approach.noradA(),
                        approach.noradB(),
                        found.sec(),
                        found.missKm(),
                        found.speedKmS());
    }

    private List<Move> moves() {
        return choices.values().stream()
                .flatMap(c -> c.burns().stream().map(burn -> new Move(burn, c.reason)))
                .toList();
    }

    private List<Burn> burnsWith(List<Move> moves) {
        return Stream.concat(plannedBurns.stream(), moves.stream().map(Move::burn)).toList();
    }

    private Result result(List<Approach> now) {
        int immovable = 0, tooSoon = 0, unsolved = 0;
        for (Approach a : now) {
            if (!scenario.isTooClose(a, limits.missKm)) continue;
            if (!scenario.canMove(a.noradA()) && !scenario.canMove(a.noradB())) immovable++;
            else if (a.tcaSec() < BURN_AT_SEC + EFFECT_SEC) tooSoon++;
            else unsolved++;
        }
        List<Move> moves = moves();
        return new Result(
                moves,
                now,
                scenario.change(scenario.approaches(), now, limits.missKm),
                immovable,
                tooSoon,
                unsolved,
                moves.stream().mapToDouble(m -> Math.abs(m.burn().dvMps())).sum());
    }
}
