package satcol.propagate;

import org.hipparchus.geometry.euclidean.threed.Vector3D;
import org.orekit.frames.FramesFactory;
import org.orekit.orbits.CartesianOrbit;
import org.orekit.propagation.SpacecraftState;
import org.orekit.propagation.analytical.tle.TLE;
import org.orekit.propagation.analytical.tle.TLEConstants;
import org.orekit.propagation.analytical.tle.generation.FixedPointTleGenerationAlgorithm;
import org.orekit.time.AbsoluteDate;
import org.orekit.utils.PVCoordinates;

import satcol.catalog.GpElements;
import satcol.util.StateVectors;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** SGP4 orbits after burns: the original path plus the difference of two fits, to cancel drift. */
public final class BurnedOrbits {
    public static final BurnedOrbits NONE = new BurnedOrbits(Map.of());

    record FittedBurn(double atSec, TLE burned, TLE unburned) {}

    private final Map<Integer, List<FittedBurn>> burnsOf;

    private BurnedOrbits(Map<Integer, List<FittedBurn>> burnsOf) {
        this.burnsOf = burnsOf;
    }

    public static BurnedOrbits of(
            Map<Integer, GpElements> catalog, AbsoluteDate start, List<Burn> burns) {
        Map<Integer, List<FittedBurn>> fitted = new HashMap<>();
        for (Burn b : burns.stream().sorted(Comparator.comparingDouble(Burn::atSec)).toList()) {
            GpElements e = catalog.get(b.noradId());
            if (e == null)
                throw new IllegalArgumentException("Object " + b.noradId() + " isn't in the data");
            List<FittedBurn> earlier = fitted.computeIfAbsent(b.noradId(), k -> new ArrayList<>());
            earlier.add(fit(e, start, List.copyOf(earlier), b));
        }
        return new BurnedOrbits(fitted);
    }

    public Sgp4 orbit(GpElements e, AbsoluteDate start) {
        return new Sgp4(e, start, burnsOf.getOrDefault(e.noradId(), List.of()));
    }

    public Set<Integer> objects() {
        return burnsOf.keySet();
    }

    private static FittedBurn fit(
            GpElements e, AbsoluteDate start, List<FittedBurn> earlier, Burn b) {
        double[] state = new Sgp4(e, start, earlier).stateAt(b.atSec());
        Vector3D position = StateVectors.position(state).scalarMultiply(1000),
                velocity = StateVectors.velocity(state).scalarMultiply(1000),
                burned = velocity.add(velocity.normalize().scalarMultiply(b.dvMps()));
        TLE original = Sgp4.toTle(e);
        AbsoluteDate at = start.shiftedBy(b.atSec());
        try {
            return new FittedBurn(
                    b.atSec(),
                    elements(position, burned, at, original),
                    elements(position, velocity, at, original));
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException(
                    "The new orbit of " + e.name() + " can't be calculated", ex);
        }
    }

    private static TLE elements(Vector3D position, Vector3D velocity, AbsoluteDate at, TLE like) {
        var orbit =
                new CartesianOrbit(
                        new PVCoordinates(position, velocity),
                        FramesFactory.getTEME(),
                        at,
                        TLEConstants.MU);
        return new FixedPointTleGenerationAlgorithm().generate(new SpacecraftState(orbit), like);
    }
}
