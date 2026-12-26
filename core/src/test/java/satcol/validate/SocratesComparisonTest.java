package satcol.validate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SocratesComparisonTest {
    @Test
    void onlyOperationalPairsFromOneFleetAreSetAside() {
        assertTrue(SocratesComparison.areOfOneFleet("STARLINK-32190 [+]", "STARLINK-37698 [+]"));
        assertFalse(SocratesComparison.areOfOneFleet("STARLINK-32190 [+]", "STARLINK-37698 [P]"));
        assertFalse(SocratesComparison.areOfOneFleet("STARLINK-32190 [+]", "ONEWEB-0506 [+]"));
        assertFalse(SocratesComparison.areOfOneFleet("STARLINK-32190 [+]", null));
        assertFalse(SocratesComparison.areOfOneFleet("2026-134E [+]", "2023-091C [+]"));
    }
}
