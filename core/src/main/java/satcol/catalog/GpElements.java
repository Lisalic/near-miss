package satcol.catalog;

import satcol.util.UtcTime;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The input of SGP4: degrees, revolutions per day, UTC. */
public record GpElements(
        int noradId,
        String name,
        String objectId,
        LocalDateTime epoch,
        double meanMotion,
        double eccentricity,
        double inclination,
        double raan,
        double argPerigee,
        double meanAnomaly,
        double bstar,
        double meanMotionDot,
        double meanMotionDdot,
        int ephemerisType,
        char classification,
        int elementSetNo,
        int revAtEpoch) {

    private static final double MU_KM3_S2 = 398600.4418;
    private static final double EARTH_RADIUS_KM = 6378.135;
    private static final double DEEP_SPACE_PERIOD_MIN = 225;

    public static List<GpElements> newestPerObject(Collection<GpElements> all) {
        Map<Integer, GpElements> newest = new LinkedHashMap<>();
        for (GpElements e : all)
            newest.merge(e.noradId, e, (a, b) -> b.epoch.isAfter(a.epoch) ? b : a);
        return new ArrayList<>(newest.values());
    }

    public Instant epochInstant() {
        return epoch.toInstant(ZoneOffset.UTC);
    }

    public String displayName() {
        return name == null ? "" : name.trim();
    }

    public double semiMajorAxisKm() {
        double radPerSec = meanMotion * 2 * Math.PI / UtcTime.DAY_SEC;
        return Math.cbrt(MU_KM3_S2 / (radPerSec * radPerSec));
    }

    public double perigeeAltitudeKm() {
        return semiMajorAxisKm() * (1 - eccentricity) - EARTH_RADIUS_KM;
    }

    public double apogeeAltitudeKm() {
        return semiMajorAxisKm() * (1 + eccentricity) - EARTH_RADIUS_KM;
    }

    public boolean isDeepSpace() {
        return 1440 / meanMotion >= DEEP_SPACE_PERIOD_MIN;
    }
}
