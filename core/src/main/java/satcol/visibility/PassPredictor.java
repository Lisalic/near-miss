package satcol.visibility;

import org.hipparchus.analysis.solvers.BrentSolver;
import org.hipparchus.geometry.euclidean.threed.Vector3D;
import org.orekit.bodies.AnalyticalSolarPositionProvider;
import org.orekit.bodies.GeodeticPoint;
import org.orekit.bodies.OneAxisEllipsoid;
import org.orekit.frames.Frame;
import org.orekit.frames.FramesFactory;
import org.orekit.frames.TopocentricFrame;
import org.orekit.propagation.analytical.tle.TLEPropagator;
import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;
import org.orekit.utils.Constants;
import org.orekit.utils.ExtendedPositionProvider;
import org.orekit.utils.IERSConventions;

import satcol.OrekitSetup;
import satcol.catalog.GpElements;
import satcol.propagate.Sgp4;
import satcol.util.GoldenSection;
import satcol.util.UtcTime;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Finds when a satellite passes over an observer, and when it can be seen by eye. */
public final class PassPredictor {
    private static final double SEARCH_STEP_SEC = 20, VISIBILITY_STEP_SEC = 1;

    /** A pass that lasts longer than this after the window is cut off. */
    private static final double MAX_OVERTIME_SEC = UtcTime.DAY_SEC;

    private static final List<String> COMPASS =
            List.of(
                    "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W",
                    "WNW", "NW", "NNW");

    /** Where the satellite and the Sun stand at one moment. */
    public record Look(
            Instant time,
            double azimuthDeg,
            double elevationDeg,
            double rangeKm,
            boolean sunlit,
            double sunElevationDeg) {
        public String compass() {
            return PassPredictor.compass(azimuthDeg);
        }
    }

    /** The visible looks are null if the pass can't be seen; an unknown magnitude is NaN. */
    public record Pass(
            int noradId,
            String name,
            Look rise,
            Look culmination,
            Look set,
            Look visibleStart,
            Look visibleEnd,
            Look visibleMax,
            double magnitude) {
        public boolean visible() {
            return visibleStart != null;
        }
    }

    private record Interval(AbsoluteDate start, AbsoluteDate end) {
        AbsoluteDate nearestTo(AbsoluteDate date) {
            if (date.compareTo(start) < 0) return start;
            return date.compareTo(end) > 0 ? end : date;
        }
    }

    private final TopocentricFrame observer;
    private final Frame earthFrame;
    private final ExtendedPositionProvider sun;
    private final double minElevation, sunMaxElevation;

    /** For passes above 10° while the Sun is more than 6° below the horizon. */
    public PassPredictor(double latDeg, double lonDeg, double altM) {
        this(latDeg, lonDeg, altM, 10, -6);
    }

    public PassPredictor(
            double latDeg,
            double lonDeg,
            double altM,
            double minElevationDeg,
            double sunMaxElevationDeg) {
        require(Math.abs(latDeg) <= 90, "latDeg must be in [-90, 90]");
        require(Math.abs(lonDeg) <= 180, "lonDeg must be in [-180, 180]");
        require(
                altM >= -500 && altM <= 100_000, "altM must be finite and in [-500, 100000]");
        require(
                minElevationDeg >= 0 && minElevationDeg < 90, "minElevationDeg must be in [0, 90)");
        require(
                Math.abs(sunMaxElevationDeg) <= 90, "sunMaxElevationDeg must be in [-90, 90]");
        OrekitSetup.init();
        earthFrame = FramesFactory.getITRF(IERSConventions.IERS_2010, true);
        var earth =
                new OneAxisEllipsoid(
                        Constants.WGS84_EARTH_EQUATORIAL_RADIUS,
                        Constants.WGS84_EARTH_FLATTENING,
                        earthFrame);
        observer =
                new TopocentricFrame(
                        earth,
                        new GeodeticPoint(Math.toRadians(latDeg), Math.toRadians(lonDeg), altM),
                        "observer");
        sun = new AnalyticalSolarPositionProvider();
        minElevation = Math.toRadians(minElevationDeg);
        sunMaxElevation = Math.toRadians(sunMaxElevationDeg);
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }

    /** All passes that begin in the window, whether they can be seen or not. */
    public List<Pass> passes(GpElements elements, AbsoluteDate start, double durationSec) {
        require(elements != null && start != null, "elements and start must be non-null");
        require(
                Double.isFinite(durationSec) && durationSec > 0,
                "durationSec must be finite and > 0");
        return new Satellite(elements).passes(start, durationSec);
    }

    static String compass(double azimuthDeg) {
        double turns = (azimuthDeg % 360 + 360) % 360 / 22.5;
        return COMPASS.get((int) Math.floor(turns + .5) % COMPASS.size());
    }

    /** Whether a satellite is outside the Earth's shadow, taken as a cylinder. */
    static boolean sunlit(Vector3D satellite, Vector3D sun) {
        Vector3D toSun = sun.subtract(satellite).normalize();
        double behindEarth = -satellite.dotProduct(toSun);
        if (behindEarth <= 0) return true;
        double distanceToAxis =
                satellite.add(toSun.scalarMultiply(behindEarth)).getNorm();
        return distanceToAxis > Constants.WGS84_EARTH_EQUATORIAL_RADIUS;
    }

    /** The magnitude at 1000 km range, half lit; NaN if unknown. */
    private static double standardMagnitude(int noradId) {
        return switch (noradId) {
            case 25544 -> -1.8; // ISS
            case 48274 -> -.3; // Tiangong
            case 20580 -> 2.2; // Hubble
            default -> Double.NaN;
        };
    }

    private final class Satellite {
        private final GpElements elements;
        private final TLEPropagator orbit;

        Satellite(GpElements elements) {
            this.elements = elements;
            orbit = TLEPropagator.selectExtrapolator(Sgp4.toTle(elements));
        }

        List<Pass> passes(AbsoluteDate start, double durationSec) {
            List<Pass> passes = new ArrayList<>();
            double sec = 0;
            boolean up = isUp(start);
            while (sec < durationSec) {
                double before = sec;
                boolean wasUp = up;
                sec = Math.min(durationSec, sec + SEARCH_STEP_SEC);
                up = isUp(start.shiftedBy(sec));
                if (wasUp || !up) continue;
                AbsoluteDate rise = crossing(start.shiftedBy(before), sec - before);
                while (isUp(start.shiftedBy(sec)) && sec < durationSec + MAX_OVERTIME_SEC)
                    sec += SEARCH_STEP_SEC;
                up = isUp(start.shiftedBy(sec));
                AbsoluteDate set =
                        up
                                ? start.shiftedBy(sec)
                                : crossing(
                                        start.shiftedBy(sec - SEARCH_STEP_SEC), SEARCH_STEP_SEC);
                passes.add(pass(rise, set));
            }
            return passes;
        }

        private Pass pass(AbsoluteDate rise, AbsoluteDate set) {
            AbsoluteDate culmination =
                    rise.shiftedBy(
                            GoldenSection.maximize(
                                    sec -> elevation(rise.shiftedBy(sec)),
                                    0,
                                    set.durationFrom(rise),
                                    .05));
            Interval visible = visibleInterval(rise, set);
            AbsoluteDate highest = visible == null ? null : visible.nearestTo(culmination);
            return new Pass(
                    elements.noradId(),
                    elements.name(),
                    look(rise),
                    look(culmination),
                    look(set),
                    visible == null ? null : look(visible.start),
                    visible == null ? null : look(visible.end),
                    visible == null ? null : look(highest),
                    visible == null ? Double.NaN : magnitude(highest));
        }

        /** The last part of a pass in which the satellite can be seen; null if there is none. */
        private Interval visibleInterval(AbsoluteDate rise, AbsoluteDate set) {
            double duration = set.durationFrom(rise);
            AbsoluteDate start = isVisible(rise) ? rise : null, end = null, before = rise;
            boolean wasVisible = start != null;
            for (double sec = 0; sec < duration; ) {
                sec = Math.min(sec + VISIBILITY_STEP_SEC, duration);
                AbsoluteDate now = rise.shiftedBy(sec);
                boolean isVisible = isVisible(now);
                if (isVisible && !wasVisible) {
                    start = visibilityChange(before, now);
                    end = null;
                } else if (!isVisible && wasVisible) end = visibilityChange(before, now);
                wasVisible = isVisible;
                before = now;
            }
            if (start == null) return null;
            return new Interval(start, end == null ? set : end);
        }

        private AbsoluteDate visibilityChange(AbsoluteDate from, AbsoluteDate to) {
            boolean atStart = isVisible(from);
            double lo = 0, hi = to.durationFrom(from);
            while (hi - lo > .1) {
                double middle = (lo + hi) / 2;
                if (isVisible(from.shiftedBy(middle)) == atStart) lo = middle;
                else hi = middle;
            }
            return from.shiftedBy((lo + hi) / 2);
        }

        private AbsoluteDate crossing(AbsoluteDate from, double widthSec) {
            return from.shiftedBy(
                    new BrentSolver(1e-3)
                            .solve(
                                    100,
                                    sec -> elevation(from.shiftedBy(sec)) - minElevation,
                                    0,
                                    widthSec));
        }

        private double magnitude(AbsoluteDate date) {
            double standard = standardMagnitude(elements.noradId());
            if (Double.isNaN(standard)) return Double.NaN;
            Vector3D satellite = position(date);
            Vector3D toObserver = observer.getCartesianPoint().subtract(satellite);
            Vector3D toSun = sunPosition(date).subtract(satellite);
            double phase = Vector3D.angle(toObserver, toSun);
            double lit = ((Math.PI - phase) * Math.cos(phase) + Math.sin(phase)) / Math.PI;
            double halfLit = 1 / Math.PI, rangeKm = toObserver.getNorm() / 1000;
            return standard
                    + 5 * Math.log10(rangeKm / 1000)
                    - 2.5 * Math.log10(lit / halfLit);
        }

        private Look look(AbsoluteDate date) {
            Vector3D satellite = position(date), sunPosition = sunPosition(date);
            return new Look(
                    date.toInstant(TimeScalesFactory.getTimeScales()),
                    Math.toDegrees(observer.getAzimuth(satellite, earthFrame, date)),
                    Math.toDegrees(elevation(date)),
                    observer.getRange(satellite, earthFrame, date) / 1000,
                    sunlit(satellite, sunPosition),
                    Math.toDegrees(observer.getElevation(sunPosition, earthFrame, date)));
        }

        private boolean isVisible(AbsoluteDate date) {
            Vector3D sunPosition = sunPosition(date);
            return isUp(date)
                    && observer.getElevation(sunPosition, earthFrame, date) <= sunMaxElevation
                    && sunlit(position(date), sunPosition);
        }

        private boolean isUp(AbsoluteDate date) {
            return elevation(date) >= minElevation;
        }

        private double elevation(AbsoluteDate date) {
            return observer.getElevation(position(date), earthFrame, date);
        }

        private Vector3D position(AbsoluteDate date) {
            return orbit.getPosition(date, earthFrame);
        }
    }

    private Vector3D sunPosition(AbsoluteDate date) {
        return sun.getPosition(date, earthFrame);
    }
}
