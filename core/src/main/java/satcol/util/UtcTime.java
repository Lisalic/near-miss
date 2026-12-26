package satcol.util;

import org.orekit.time.AbsoluteDate;
import org.orekit.time.TimeScalesFactory;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** Java times as Orekit dates and as seconds since the start of a window. */
public final class UtcTime {
    public static final double DAY_SEC = 86400;

    private UtcTime() {}

    public static AbsoluteDate orekit(LocalDateTime utc) {
        return new AbsoluteDate(
                utc.getYear(),
                utc.getMonthValue(),
                utc.getDayOfMonth(),
                utc.getHour(),
                utc.getMinute(),
                utc.getSecond() + utc.getNano() * 1e-9,
                TimeScalesFactory.getUTC());
    }

    public static AbsoluteDate orekit(Instant time) {
        return orekit(LocalDateTime.ofInstant(time, ZoneOffset.UTC));
    }

    public static double secondsBetween(Instant from, Instant to) {
        return Duration.between(from, to).toNanos() / 1e9;
    }

    public static Instant plusSeconds(Instant from, double seconds) {
        return from.plusNanos(Math.round(seconds * 1e9));
    }

    public static LocalDateTime plusSeconds(LocalDateTime from, double seconds) {
        return from.plusNanos(Math.round(seconds * 1e9));
    }
}
