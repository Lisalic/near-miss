package satcol.risk;

import java.util.Locale;

/** Rough sizes, guessed from the kind of object that a catalog name suggests. */
public final class HardBodyRadius {
    private static final int ISS = 25544;

    private HardBodyRadius() {}

    /** @param name may be null */
    public static double km(int noradId, String name) {
        if (noradId == ISS) return .055;
        String n = name == null ? "" : name.toUpperCase(Locale.ROOT);
        if (n.startsWith("CSS ") || n.startsWith("TIANHE")) return .025;
        if (n.contains(" DEB") || n.endsWith("DEB") || n.contains("DEBRIS")) return .0005;
        if (n.contains("R/B") || n.contains("ROCKET")) return .003;
        if (n.startsWith("STARLINK")) return .006;
        return .002;
    }
}
