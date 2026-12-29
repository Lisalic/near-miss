package satcol.desktop;

import static org.junit.jupiter.api.Assertions.*;

import javafx.geometry.Rectangle2D;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import satcol.assessment.Assessment;
import satcol.assessment.AssessmentCsv;
import satcol.assessment.ConjunctionEvent;
import satcol.assessment.ConjunctionEvent.Body;
import satcol.assessment.ConjunctionEvent.RiskAssumptions;
import satcol.assessment.PlanStore;
import satcol.assessment.PlannedChanges;
import satcol.catalog.feed.CatalogService;
import satcol.plan.GreedyOptimizer;
import satcol.plan.Maneuverability;
import satcol.plan.Scenario;
import satcol.risk.CovarianceModel;
import satcol.risk.TwoBody;
import satcol.screen.Conjunction;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

class WorkspaceModelTest {
    @TempDir Path temp;

    private static ConjunctionEvent event(String id, double missKm, double radiusKm) {
        double r = 6900, v = Math.sqrt(TwoBody.MU / r);
        return ConjunctionEvent.assess(
                id,
                new Body("OBJECT A", 1, new double[] {r, 0, 0, 0, v, 0}, 0),
                new Body("OBJECT B", 2, new double[] {r + missKm, 0, 0, 0, 0, v}, 0),
                Instant.parse("2026-01-01T00:00:00Z"),
                new RiskAssumptions(radiusKm, CovarianceModel.SOCRATES),
                "test geometry");
    }

    @Test
    void eventNumbersAgreeWithTheirStates() {
        var e = event("a", .142, .01);
        assertEquals(.142, e.missKm(), 1e-9);
        assertEquals(
                e.missKm(),
                Math.sqrt(Arrays.stream(e.rtnKm()).map(v -> v * v).sum()),
                1e-9);
        assertTrue(e.pc() > 0 && e.pc() < 1);
        assertEquals(ConjunctionEvent.Tier.of(e.pc()), e.tier());
    }

    @Test
    void thresholdsAreExactAndUnknownIsNeverNominal() {
        assertEquals(ConjunctionEvent.Tier.UNKNOWN, ConjunctionEvent.Tier.of(null));
        assertEquals(ConjunctionEvent.Tier.NOMINAL, ConjunctionEvent.Tier.of(Math.nextDown(1e-5)));
        assertEquals(ConjunctionEvent.Tier.WATCH, ConjunctionEvent.Tier.of(1e-5));
        assertEquals(ConjunctionEvent.Tier.CRITICAL, ConjunctionEvent.Tier.of(1e-4));
        assertThrows(IllegalArgumentException.class, () -> ConjunctionEvent.Tier.of(Double.NaN));
    }

    @Test
    void probabilitiesUseSuperscriptPowersOfTen() {
        assertEquals("UNKNOWN", NearMiss.pc(null));
        assertEquals("<10⁻¹²", NearMiss.pc(0.0));
        assertEquals("2.71×10⁻⁵", NearMiss.pc(2.706e-5));
        assertEquals("1.00×10⁻⁴", NearMiss.pc(9.999e-5));
        assertEquals("3.20×10⁻¹⁰", NearMiss.pc(3.2e-10));
        assertEquals("1.00", NearMiss.pc(1.0));
    }

    @Test
    void planRoundTripUnqueueAndCorruptionAreExplicit() throws Exception {
        Path file = temp.resolve("plans.properties");
        PlanStore s = new PlanStore(file);
        var plan =
                new PlanStore.Plan(
                        "plan-1", .85, 3, Instant.parse("2026-12-16T00:00:00Z"), 1e-8, 3.7, false);
        s.put(plan);
        assertEquals(plan, new PlanStore(file).plans().get(plan.id()));
        assertTrue(Files.readString(file).contains("|3.7\n"), "same format as before");
        var second = new PlanStore.Plan("plan-1", .5, 2, plan.saved(), null, 1, true);
        s.put(second);
        assertEquals(Map.of("plan-1", second), new PlanStore(file).plans());
        var slower = new PlanStore.Plan("plan-1", -.012, 2, plan.saved(), null, 1, false);
        s.put(slower);
        assertEquals(Map.of("plan-1", slower), new PlanStore(file).plans());
        var found = new PlanStore.Plan("plan-2", .003, 14.2, plan.saved(), null, .5, true, true);
        s.replaceOptimized(List.of(found));
        assertEquals(
                Map.of("plan-1", slower, "plan-2", found), new PlanStore(file).plans());
        s.replaceOptimized(List.of());
        assertEquals(Map.of("plan-1", slower), new PlanStore(file).plans());
        s.remove(plan.id());
        assertTrue(new PlanStore(file).plans().isEmpty());
        Files.writeString(file, "schema=1\nbroken=invalid");
        String before = Files.readString(file);
        assertThrows(IOException.class, () -> new PlanStore(file));
        assertEquals(before, Files.readString(file));
        Files.write(file, new byte[] {(byte) 0xff, 0, 1});
        var notText = assertThrows(IOException.class, () -> new PlanStore(file));
        assertTrue(notText.getMessage().contains(file.toString()));
    }

    @Test
    void plansSavedByEarlierVersionsStillLoad() throws Exception {
        Path file = temp.resolve("plans.properties");
        Files.writeString(
                file,
                "#Orbital Ops local review plans; NOT commands\nschema=1\na-1=0.85|3.0|2026-12-16T00\\:00\\:00Z|1.0E-8|3.7\n");
        String before = Files.readString(file);
        var plan = new PlanStore(file).plans().get("a-1");
        assertFalse(plan.second());
        assertEquals(before, Files.readString(file));
        assertEquals(.85, plan.dv());
        assertEquals(1e-8, plan.projectedPc());
    }

    @Test
    void openingTheAppAgainIsNoticedOnce() throws Exception {
        assertFalse(DesktopLauncher.takeRequest(temp));
        DesktopLauncher.request(temp);
        DesktopLauncher.request(temp);
        assertTrue(DesktopLauncher.takeRequest(temp));
        assertFalse(DesktopLauncher.takeRequest(temp));
    }

    @Test
    void otherProgramsReachOnlyTheRowsAroundTheVisibleOnes() {
        for (int count : new int[] {1, 2, 5, 9, 50_000})
            for (int first = 0; first < Math.min(count, 12); first++) {
                int last = Math.min(count - 1, first + 7);
                for (int step : new int[] {1, -1}) {
                    // The way Windows lists all rows: from one end, then always the next one.
                    int row = ApproachList.Rows.reachable(step > 0 ? 0 : count - 1, first, last, count);
                    var seen = new java.util.HashSet<Integer>();
                    while (row >= 0) {
                        assertTrue(seen.add(row), "row " + row + " twice");
                        row = ApproachList.Rows.reachable(row + step, first, last, count);
                    }
                    assertTrue(seen.size() <= 14, seen.size() + " rows");
                    for (int i = first; i <= last; i++) assertTrue(seen.contains(i));
                }
            }
        assertEquals(-1, ApproachList.Rows.reachable(30_000, 10, 17, 50_000));
        assertEquals(-1, ApproachList.Rows.reachable(0, 0, 0, 0));
    }

    @Test
    void failuresSayWhyAndWhenToTryAgain() {
        Instant later = Instant.parse("2999-01-02T03:04:00Z");
        assertEquals(
                "CelesTrak refused the download (HTTP 403). This usually means the same data was downloaded recently. Try again after 2 Jan 2999, 03:04 UTC.",
                NearMiss.failureText(
                        "No orbital catalog is available yet: waiting until x before contacting CelesTrak GP (CelesTrak returned HTTP 403; not retrying)",
                        later));
        assertEquals(
                "CelesTrak could not be reached. Check your internet connection. You can try again now.",
                NearMiss.failureText(
                        "CelesTrak could not be reached (ConnectException)", Instant.EPOCH));
        assertEquals("disk full.", NearMiss.failureText("disk full", null));
    }

    @Test
    void dataTimeIsTheProvidersNotTheDownloadOrCheckTime() {
        assertEquals("No orbit data yet", NearMiss.dataTimeText(null));
        var c = catalog(Instant.parse("2026-12-16T10:14:12Z"));
        assertEquals("Orbit data · 16 Dec 2026, 10:14 UTC", NearMiss.dataTimeText(c));
        String tip = NearMiss.dataTimeTip(c);
        assertTrue(tip.contains("general perturbations (GP) data from CelesTrak."));
        assertTrue(tip.contains("can be older than the snapshot"));
        assertTrue(tip.contains("Downloaded 16 Dec 2026, 12:12 UTC"));
        assertEquals("Orbit data · time not given", NearMiss.dataTimeText(catalog(null)));
    }

    private static Assessment.CatalogSummary catalog(Instant published) {
        var source =
                new CatalogService.Source(
                        "celestrak-gp",
                        "CelesTrak GP",
                        "v",
                        published,
                        null,
                        Instant.parse("2026-12-16T12:12:00Z"),
                        Instant.parse("2026-12-16T13:00:00Z"),
                        null,
                        1,
                        1,
                        "UPDATED",
                        "",
                        null);
        return new Assessment.CatalogSummary("c", 1, List.of(source), 0, 0, Map.of(), 1);
    }

    @Test
    void failedSaveDoesNotClaimAnInMemoryQueue() throws Exception {
        Path blocker = temp.resolve("not-a-directory");
        Files.writeString(blocker, "keep");
        PlanStore s = new PlanStore(blocker.resolve("plans"));
        assertThrows(
                IOException.class,
                () -> s.put(new PlanStore.Plan("a", .5, 2, Instant.now(), null, 2, false)));
        assertTrue(s.plans().isEmpty());
    }

    @Test
    void savedPlansAreBoundToGeometryAndRiskAssumptionsNotJustDisplayId() {
        var e = event("a", .142, .01);
        assertNotEquals(e.planKey(), event("a", .142, .02).planKey());
        assertEquals(e.planKey(), event("a", .142, .01).planKey());
    }

    @Test
    void exportIncludesNotesAndSerializesEscapedFieldsAndSavedPlans() {
        var first = event("encounter,\"quoted\"", .142, .01);
        var second = event("second", .086, .01);
        var plan = new PlanStore.Plan(first.planKey(), .85, 3, Instant.EPOCH, null, 2, false);
        var lines =
                AssessmentCsv.format(
                                List.of("Test catalog", "Assumed covariance"),
                                List.of(first, second),
                                Map.of(plan.id(), plan),
                                PlannedChanges.NONE)
                        .lines()
                        .toList();

        assertEquals(5, lines.size());
        assertEquals("# Test catalog", lines.get(0));
        assertEquals("# Assumed covariance", lines.get(1));
        assertTrue(lines.get(2).startsWith("source,event,"));
        assertTrue(lines.get(3).contains("\"encounter,\"\"quoted\"\"\""));
        assertTrue(lines.get(3).matches(".*,\"0.85\",\"3.0\",\"[-0-9.E]+\",\"2000.0\",\"1\""));
        assertTrue(lines.get(4).contains(second.id()));
        assertTrue(lines.get(4).endsWith(",\"\",\"\",\"\",\"\",\"\""));
        var other = new PlanStore.Plan(first.planKey(), .85, 3, Instant.EPOCH, null, 2, true);
        String csv = 
                AssessmentCsv.format(
                        List.of(), List.of(first), Map.of(other.id(), other), PlannedChanges.NONE);
        assertTrue(csv.endsWith(",\"2000.0\",\"2\"\n"));
    }

    @Test
    void exportHasTheResultsWithTheWholePlan() {
        var first = event("first", .142, .01);
        var now = event("first", 3, .01);
        var plan = new PlanStore.Plan(first.planKey(), .85, 3, Instant.EPOCH, null, 2, false, true);
        var changes =
                new PlannedChanges(
                        Set.of(first), List.of(now), Map.of(first, now), Map.of(now, first));
        String csv =
                AssessmentCsv.format(List.of(), List.of(first), Map.of(plan.id(), plan), changes);
        assertTrue(
                csv.endsWith(
                        "\"" + now.pc() + "\",\"" + now.missKm() * 1000 + "\",\"1\"\n"),
                csv);
        var gone = new PlannedChanges(Set.of(first), List.of(), Map.of(), Map.of());
        csv = AssessmentCsv.format(List.of(), List.of(first), Map.of(plan.id(), plan), gone);
        assertTrue(csv.endsWith("\"NO LONGER CLOSE\",\"NO LONGER CLOSE\",\"1\"\n"), csv);
    }

    @Test
    void theOptimizerNeverReplacesAPlanMadeByHand() throws Exception {
        PlanStore s = new PlanStore(temp.resolve("plans.properties"));
        var mine = new PlanStore.Plan("a", .117, 3, Instant.EPOCH, 1e-8, .877, false);
        s.put(mine);
        s.replaceOptimized(
                List.of(new PlanStore.Plan("a", .05, 14, Instant.EPOCH, null, .516, false, true)));
        assertEquals(Map.of("a", mine), s.plans());
    }

    @Test
    void filesThatCannotBeUsedAreExplainedInWords() {
        var denied = new java.nio.file.AccessDeniedException("/data/plans.properties123.part");
        assertEquals("you are not allowed to change files in " + Path.of("/data") + ".", FileProblem.writing(denied));
        assertEquals("you are not allowed to read /data/plans.properties123.part.", FileProblem.reading(denied));
        assertEquals("Disk is full", FileProblem.writing(new IOException("Disk is full")));
    }

    @Test
    void edgesMoveOnlyTheirOwnSideAndStopAtTheSmallestSize() {
        var from = new Rectangle2D(100, 50, 1400, 900);
        assertEquals(
                new Rectangle2D(100, 50, 1430, 880),
                WindowEdges.resized(from, 1, 1, 30, -20, 1000, 600));
        assertEquals(
                new Rectangle2D(130, 30, 1370, 920),
                WindowEdges.resized(from, -1, -1, 30, -20, 1000, 600));
        assertEquals(
                new Rectangle2D(500, 50, 1000, 900),
                WindowEdges.resized(from, -1, 0, 900, 70, 1000, 600));
    }

    @Test
    void helpGivesTheOddsOnlyWhenThereIsAProbability() {
        assertEquals("9.95×10⁻⁵ is about 1 in 10,000.", NearMiss.oddsText(9.95e-5));
        assertEquals("3.81×10⁻⁴ is about 1 in 2,600.", NearMiss.oddsText(3.81e-4));
        assertEquals("2.50×10⁻⁸ is about 1 in 40 million.", NearMiss.oddsText(2.5e-8));
        assertEquals("1.00×10⁻¹² is about 1 in 1 trillion.", NearMiss.oddsText(1e-12));
        assertEquals("4.00×10⁻¹ is about 1 in 2.5.", NearMiss.oddsText(.4));
        assertEquals("", NearMiss.oddsText(null));
        assertEquals("", NearMiss.oddsText(9e-13));
        assertTrue(NearMiss.probabilityHelp(event("a", .142, .01)).contains("radius of 33 ft"));
    }

    @Test
    void debrisAndRocketBodiesAreRecognisedByTheirCatalogNames() {
        for (String name : List.of("FENGYUN 1C DEB", "TITAN 34D TRANSTAGE DEB", "SL-16 DEB (TANK)"))
            assertEquals("Debris can't maneuver", Maneuverability.cannotMove(name), name);
        assertEquals("Rocket bodies can't maneuver", Maneuverability.cannotMove("SL-16 R/B"));
        for (String name : List.of("REMOVEDEBRIS", "DEBUT (ORIZURU)", "COSMOS 2251"))
            assertNull(Maneuverability.cannotMove(name), name);
    }

    private static Conjunction found(int a, int b, double tca, double missKm) {
        double r = 6900, v = Math.sqrt(TwoBody.MU / r);
        double[] x = {r, 0, 0, 0, v, 0}, y = {r + missKm, 0, 0, 0, 0, v};
        return new Conjunction(a, b, tca, missKm, v * Math.sqrt(2), 1, 2, x, y);
    }

    @Test
    void changedApproachesReplaceTheOriginalOnes() {
        Instant start = Instant.parse("2025-12-31T23:00:00Z");
        // Both at 3600 s, objects 1 and 2.
        var kept = event("kept", .3, .01);
        var r = PlannedChanges.of(start, List.of(kept), List.of(found(1, 2, 3601, 2), found(1, 3, 90, 1)), id -> id == 3 ? "" : "SAT " + id);
        assertTrue(r.replaced().contains(kept));
        var now = r.now().get(kept);
        assertEquals("kept", now.id());
        assertEquals("OBJECT A", now.primary());
        assertEquals(2, now.missKm(), 1e-9);
        assertEquals(start.plusSeconds(3601), now.tca());
        assertSame(kept, r.before().get(now));
        assertEquals(2, r.events().size());
        var created = r.events().get(1);
        assertNull(r.before().get(created));
        assertEquals("changed-1-3-90", created.id());
        assertEquals("SAT 1", created.primary());
        assertEquals("OBJECT 3", created.secondary());

        // Too far apart in time to be the same approach, so the old one is gone.
        var gone = PlannedChanges.of(start, List.of(kept), List.of(found(1, 2, 9000, 2)), id -> "");
        assertNull(gone.now().get(kept));
        // Of two candidates, the nearer one in time is the same approach.
        var two = PlannedChanges.of(start, List.of(kept), List.of(found(1, 2, 3400, 4), found(1, 2, 3610, 3)), id -> "");
        assertEquals(3, two.now().get(kept).missKm(), 1e-9);
        assertEquals(1, two.before().size());
    }

    @AfterEach
    void usUnits() {
        Units.CHOSEN.set(Units.US);
    }

    @Test
    void usUnitsAreTheDefaultAndTheChoiceIsKept(@TempDir Path dir)
            throws Exception {
        assertEquals(Units.US, Units.now());
        Path file = dir.resolve("data/settings.properties");
        assertEquals(Units.US, Units.read(file));
        Units.METRIC.write(file);
        assertEquals(Units.METRIC, Units.read(file));
        Units.US.write(file);
        assertEquals(Units.US, Units.read(file));
        Files.writeString(file, "units=furlongs");
        assertEquals(Units.US, Units.read(file));
    }

    @Test
    void valuesAreShownInTheChosenUnits() {
        assertEquals("1,037 ft", Units.distance(.316));
        assertEquals("5,280 ft", Units.distance(1.6093));
        assertEquals("3.07 mi", Units.distance(4.94));
        assertEquals("-621.1 ft", Units.signed(-.1893));
        assertEquals("33,040 mph", Units.passing(14.77));
        assertEquals("+3.15 in/s", Units.speedChange(.08));
        assertEquals("5.11 ft/s", Units.totalChange(1.557));
        assertEquals("33 ft", Units.length(.01));
        assertEquals("Approaches under 1,600 ft", NearMiss.countLabel(Units.US.limitKm));
        Units.CHOSEN.set(Units.METRIC);
        assertEquals("316 m", Units.distance(.316));
        assertEquals("4.94 km", Units.distance(4.94));
        assertEquals("-189.3 m", Units.signed(-.1893));
        assertEquals("14.77 km/s", Units.passing(14.77));
        assertEquals("+1.2 cm/s", Units.speedChange(.012));
        assertEquals("-0.5 cm/s", Units.speedChange(-.005));
        assertEquals("1.56 m/s", Units.totalChange(1.557));
        assertEquals("Approaches under 0.5 km", NearMiss.countLabel(Units.METRIC.limitKm));
    }

    @Test
    void theSpeedSliderHasRoundStepsInBothUnits() {
        assertEquals(8 * .0254, SpeedScale.speedAt(1), 1e-12);
        assertEquals(.05 * .0254, SpeedScale.round(.0011), 1e-12);
        assertEquals("+0.05 in/s", Units.speedChange(SpeedScale.step()));
        assertEquals(1600, SpeedScale.parse("1,600"));
        assertEquals(1.5, SpeedScale.parse("1,5"));
        for (Units u : Units.values()) {
            assertTrue(u.limitMax * u.limitUnit < Scenario.KNOWN_KM);
            assertTrue(u.speedMax * u.speedUnit <= 2.5 && u.speedMin * u.speedUnit >= .001);
        }
    }

    @Test
    void theSpeedSliderIsSymmetricAndFinestNearTheMiddle() {
        Units.CHOSEN.set(Units.METRIC);
        assertEquals(0, SpeedScale.speedAt(0));
        assertEquals(.2, SpeedScale.speedAt(1));
        assertEquals(-.2, SpeedScale.speedAt(-1));
        assertEquals(.002, SpeedScale.speedAt(.1));
        for (double v : new double[] {-.2, -.013, 0, .001, .05, .2})
            assertEquals(v, SpeedScale.speedAt(SpeedScale.positionOf(v)), 1e-12);
        assertEquals(1, SpeedScale.positionOf(.85), "larger changes stay at the end");
    }

    @Test
    void typedNumbersAreReadOrRefused() {
        assertEquals(-1.5, SpeedScale.parse(" −1,5 "));
        assertEquals(2, SpeedScale.parse("+2"));
        for (String bad : List.of("", "abc", "NaN", "1e999")) assertNull(SpeedScale.parse(bad));
    }

    @Test
    void theOptimizerSaysWhyApproachesAreLeft() {
        var c = new Scenario.Change(30, 6, 25, 1);
        var r = new GreedyOptimizer.Result(List.of(), List.of(), c, 3, 2, 1, 0);
        assertEquals(
                "Left: 3 where neither object can maneuver, 2 too soon for a burn to help enough, 1 where no change up to the limit worked. 1 of these is new.",
                OptimizePane.leftText(r, c));
        var none = new Scenario.Change(5, 0, 5, 0);
        assertEquals(
                "",
                OptimizePane.leftText(
                        new GreedyOptimizer.Result(List.of(), List.of(), none, 0, 0, 0, 0), none));
    }

    @Test
    void theStatusLineNamesTheWindowInPlainWords() {
        var day = Duration.ofHours(24);
        var a =
                new Assessment(
                        "run",
                        Instant.parse("2026-12-16T12:14:47Z"),
                        day,
                        null,
                        Assessment.Status.COMPLETE,
                        Instant.parse("2026-12-16T12:15:00Z"));
        assertEquals("24 hours from 16 Dec, 12:14 UTC", NearMiss.windowText(a));
        assertEquals(
                "Covers close approaches from 16 Dec 2026, 12:14 to 17 Dec 2026, 12:14 UTC.",
                NearMiss.windowTip(a));
        assertEquals(
                "Checked 6 of 24 hours, 11,200 found so far",
                NearMiss.checkedText(6.9 * 3600, day, 11200));
        assertEquals(
                "Cancelled after 6 of 24 hours, 11,200 found",
                NearMiss.cancelledText(6 * 3600, day, 11200));
    }

    private static ConjunctionEvent crossing(String first, String second, boolean swapped) {
        double r = 6900, v = Math.sqrt(TwoBody.MU / r);
        double[] a = {r, 0, 0, 0, v, 0}, b = {r + .1, .05, .08, 0, .3 * v, .96 * v};
        return ConjunctionEvent.assess(
                "pair",
                new Body(first, 1, swapped ? b : a, swapped ? 2 : .5),
                new Body(second, 2, swapped ? a : b, swapped ? .5 : 2),
                Instant.parse("2026-01-01T00:00:00Z"),
                RiskAssumptions.DEFAULT,
                "test geometry");
    }

    @Test
    void movingTheSecondObjectEqualsMovingTheFirstWithTheObjectsSwapped() {
        var e = crossing("A", "B", false);
        var second = e.preview(.5, 2, true);
        var first = crossing("B", "A", true).preview(.5, 2, false);
        assertEquals(first.pc(), second.pc(), first.pc() * 1e-9);
        assertEquals(first.missKm(), second.missKm(), 1e-12);
        assertEquals(first.tcaShiftSec(), second.tcaShiftSec(), 1e-12);
        assertArrayEquals(first.stateA(), second.stateB());
        assertArrayEquals(first.stateB(), second.stateA());
        assertEquals(-2 * TwoBody.periodSec(e.stateB()), second.burnOffsetSec(), 1e-6);
        assertNotEquals(e.preview(.5, 2, false).missKm(), second.missKm(), 1e-3);
        // The first object only keeps moving along its own orbit until the new closest approach.
        assertArrayEquals(
                TwoBody.propagate(e.stateA(), second.tcaShiftSec()),
                second.stateA(),
                1e-9);
        double[] d = second.rtnKm();
        assertEquals(
                second.missKm(), Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]), 1e-9);
    }

    @Test
    void noSpeedChangeLeavesTheCloseApproachAsItIs() {
        var e = event("a", .142, .01);
        for (boolean second : new boolean[] {false, true}) {
            var p = e.preview(0, 3, second);
            assertEquals(e.missKm(), p.missKm(), 1e-9);
            assertEquals(e.pc(), p.pc(), e.pc() * 1e-6);
            assertEquals(0, p.tcaShiftSec(), 1e-6);
            assertArrayEquals(e.stateA(), p.stateA(), 1e-6);
            assertArrayEquals(e.stateB(), p.stateB(), 1e-6);
        }
    }

    @Test
    void onlyDebrisCannotMove() {
        var e = crossing("COSMOS 2251 DEB", "STARLINK-1", false);
        assertFalse(e.canMove(false));
        assertTrue(e.canMove(true));
        var other = crossing("STARLINK-1", "FENGYUN 1C DEB", false);
        assertTrue(other.canMove(false));
        assertFalse(other.canMove(true));
    }

    @Test
    void theShiftOfTheClosestApproachIsInWords() {
        assertEquals("1.7 s later", NearMiss.shiftText(1.7));
        assertEquals("0.4 s earlier", NearMiss.shiftText(-.4));
        assertEquals("under 0.1 s earlier", NearMiss.shiftText(-.01));
    }

    @Test
    void aboveUsIsExplainedInOneLine() {
        assertEquals("Above Us: not used.", AboutData.aboveUs(catalog(null)));
        assertEquals(
                "Above Us: not used, its data was too old.",
                AboutData.aboveUs(aboveUs("SKIPPED", "stale: x", 0, 0)));
        assertEquals(
                "Above Us: not used, its data was too old.",
                AboutData.aboveUs(aboveUs("UNCHANGED", "", 0, 9)));
        assertEquals(
                "Above Us: not used, its data couldn't be downloaded.",
                AboutData.aboveUs(aboveUs("FAILED", "HTTP 500", 0, 0)));
        assertEquals(
                "Above Us: not used, it had no objects to add.",
                AboutData.aboveUs(aboveUs("UPDATED", "", 0, 0)));
        assertEquals(
                "Above Us: used for 1,200 objects missing from CelesTrak's data.",
                AboutData.aboveUs(aboveUs("UPDATED", "", 1200, 9)));
    }

    private static Assessment.CatalogSummary aboveUs(
            String status, String message, int added, int old) {
        var first = catalog(null).sources().getFirst();
        var s =
                new CatalogService.Source(
                        "aboveus-spacetrack", "Above Us", null, null, null, null, null, null, 0,
                        added, status, message, null);
        return new Assessment.CatalogSummary("c", 1, List.of(first, s), added, old, Map.of(), 1);
    }
}
