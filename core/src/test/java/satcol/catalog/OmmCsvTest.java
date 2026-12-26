package satcol.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.List;

class OmmCsvTest {
    static final String CSV =
            """
            OBJECT_NAME,OBJECT_ID,EPOCH,MEAN_MOTION,ECCENTRICITY,INCLINATION,RA_OF_ASC_NODE,ARG_OF_PERICENTER,MEAN_ANOMALY,EPHEMERIS_TYPE,CLASSIFICATION_TYPE,NORAD_CAT_ID,ELEMENT_SET_NO,REV_AT_EPOCH,BSTAR,MEAN_MOTION_DOT,MEAN_MOTION_DDOT
            ISS (ZARYA),1998-067A,2026-12-10T21:00:47.123456,15.50103472,.0006703,51.6416,247.4627,130.5360,325.0288,0,U,25544,999,48888,.21924E-3,.00012345,0
            "OBJECT, WITH ""COMMA\""",2026-201C,2026-12-11T01:02:03.5,14.2,.001,97.5,10,20,30,0,U,101700,5,12,-1.5E-5,-.00000123,1.2E-11
            """;

    @Test
    void parsesCelestrakCsvIncludingQuotesAndSixDigitIds() throws Exception {
        List<GpElements> l = OmmCsv.parse(new StringReader(CSV));
        assertEquals(2, l.size());
        GpElements iss = l.get(0);
        assertEquals(25544, iss.noradId());
        assertEquals("1998-067A", iss.objectId());
        assertEquals(15.50103472, iss.meanMotion(), 0);
        assertEquals(2.1924e-4, iss.bstar(), 1e-12);
        assertEquals(123456000, iss.epoch().getNano());
        assertEquals(415, iss.perigeeAltitudeKm(), 10);

        GpElements o = l.get(1);
        assertEquals(101700, o.noradId());
        assertEquals("OBJECT, WITH \"COMMA\"", o.name());
        assertEquals(-1.5e-5, o.bstar(), 0);
    }

    @Test
    void onlyTheNewestEpochOfAnObjectIsKept() throws Exception {
        List<GpElements> l = OmmCsv.parse(new StringReader(CSV));
        GpElements a = l.get(0);
        GpElements older =
                new GpElements(
                        a.noradId(),
                        "OLD",
                        a.objectId(),
                        a.epoch().minusDays(1),
                        a.meanMotion(),
                        a.eccentricity(),
                        a.inclination(),
                        a.raan(),
                        a.argPerigee(),
                        a.meanAnomaly(),
                        a.bstar(),
                        a.meanMotionDot(),
                        a.meanMotionDdot(),
                        0,
                        'U',
                        1,
                        1);
        List<GpElements> d = GpElements.newestPerObject(List.of(older, a, l.get(1)));
        assertEquals(2, d.size());
        assertEquals("ISS (ZARYA)", d.get(0).name());
    }
}
