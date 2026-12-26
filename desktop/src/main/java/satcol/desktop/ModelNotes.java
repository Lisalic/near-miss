package satcol.desktop;

final class ModelNotes {
    private ModelNotes() {}

    static final String MODEL =
            "Positions and velocities come from SGP4/SDP4 (Orekit 13.1) propagation of GP mean elements, in TEME, at the "
                    + "true time of closest approach. Pc is Foster's two-dimensional integral with an assumed covariance: per object RTN σ = 100 / 300 / 100 m "
                    + "plus 100 / 1000 / 100 m per day from the element epoch, objects independent, combined hard-body radius 10 m. GP data has no covariance "
                    + "or object sizes, so Pc is a model-dependent ranking aid, not a verified probability. Below 0.5 km/s relative speed the short-encounter "
                    + "assumption may not hold and Pc is unknown. Tiers: Critical Pc ≥ 10⁻⁴; Watch 10⁻⁵ ≤ Pc < 10⁻⁴; Nominal below. Values under 10⁻¹² are "
                    + "shown as <10⁻¹², never as zero.";

    static final String VIEW =
            "Geocentric inertial (TEME) frame. The Earth is turned by Greenwich mean sidereal time at the displayed "
                    + "moment (the closest-approach time plus the timeline offset, or the current time when nothing is selected) and split into day and "
                    + "night by the computed Sun direction (low-precision solar coordinates, about 0.01°); the twilight band runs from 5° below to 3° "
                    + "above the horizon. Earth imagery is derived from public-domain Natural Earth II relief; city lights are from NASA's Black Marble 2016 (Suomi NPP VIIRS) and do not change with the date shown. Orbit paths and the timeline use "
                    + "two-body motion anchored to the closest-approach states. Dots and markers keep one size on the screen "
                    + "and are not to scale; a planned orbit replaces the original orbit of the object that moves.";

    static final String PLANS =
            "The numbers beside the sliders apply an instantaneous impulse along or against the velocity 1–6 orbital periods before closest approach under "
                    + "two-body motion, re-refine the approach within ±10 minutes and recompute Pc with the same assumptions; a burn can raise Pc for some "
                    + "geometries. They omit J2, drag, execution error and covariance evolution. Simulate and Optimize orbits use SGP4 instead: elements are fitted to the state at the "
                    + "burn with and without the impulse, the difference between the two is added to the original orbit, and every moved object is screened "
                    + "against the catalog again within 5 km. Pairs that already pass at under 0.5 km/s, such as docked objects, are not counted. "
                    + "Optimize orbits is greedy: closest approach first, smallest impulse that clears it without bringing another known approach under the limit, one impulse "
                    + "per satellite 30 minutes after the window starts, then a new screening, at most five rounds; the total is not the smallest possible. Objects on CelesTrak's active list are "
                    + "assumed able to maneuver, except debris, rocket bodies and docked objects; some of them have no thrusters. Close approaches of satellites with a planned change are "
                    + "replaced on screen by those of the new screening; the exported table keeps the assessment's own results next to each plan. Plans are local "
                    + "review records bound to the encounter geometry and assumptions. Nothing is transmitted; they are not spacecraft commands.";

    static final String VALIDATION =
            "NASA CARA circular-body Pc reference reproduced to 2.88 ppm. Grid screening identical to brute force; "
                    + "streamed screening identical to the batch screen in tests covering block boundaries, slow pairs and objects that fail mid-window. "
                    + "Of 14,811 epoch-matched SOCRATES encounters (2026-12-26), 14,805 were found; the median miss-distance difference is 0.43 m and 99.3% agree within 10 m. Operational use requires measured covariances, object sizes "
                    + "and owner/operator ephemerides.";

    static final String COVERAGE =
            "Coverage, measured 2026-12-16: CelesTrak publishes no whole-catalog group. Its public groups used here "
                    + "(active satellites; Cosmos 2251, Fengyun 1C and Iridium 33 debris; analyst objects; GEO protected zone plus; decaying objects; last "
                    + "30 days' launches) held 21,385 objects, covering 20,805 of the 34,509 on-orbit SATCAT objects that have elements: payloads 87%, "
                    + "rocket bodies 20%, debris 24%. The Above Us redistribution of Space-Track basic GP (33,018 records) is checked at most hourly as a "
                    + "supplement and used only for records no older than 3 days; on 2026-12-16 its latest snapshot had been retrieved from Space-Track on "
                    + "2026-12-01, so it contributed nothing. No account-free feed of the complete current catalog was available.\n"
                    + "Sources: CelesTrak (celestrak.org). Space-Track.org / USSPACECOM basic GP via Above Us (aboveus.space), redistributed under the "
                    + "USSPACECOM blanket approval with attribution.";

    static final String SHORTCUT_PREFIX =
            System.getProperty("os.name").startsWith("Mac") ? "⌘" : "Ctrl+";
    /** Key and action pairs. */
    static final String[][] SHORTCUTS = {
        {"↑ / ↓", "Select the previous or next close approach"},
        {"Enter", "Open the selected close approach"},
        {"Esc", "Go back or close a window"},
        {"Space", "Play or pause the timeline"},
        {SHORTCUT_PREFIX + "R", "Run an assessment, or cancel the current one"},
        {SHORTCUT_PREFIX + "F", "Search"},
        {"Drag", "Rotate the globe"},
        {"Scroll", "Zoom"}
    };
}
