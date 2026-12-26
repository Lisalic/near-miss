# Reference data for Orekit

| File | What it is | Source |
| --- | --- | --- |
| `finals2000A.all.gz` | Earth orientation, measured and predicted (Bulletin A) | IERS Rapid Service, U.S. Naval Observatory: https://maia.usno.navy.mil/ser7/finals2000A.all |
| `tai-utc.dat` | Leap seconds | U.S. Naval Observatory: https://maia.usno.navy.mil/ser7/tai-utc.dat |
| `itrf-versions.conf` | Which reference frame each kind of Earth orientation file uses | orekit-data, CS GROUP, Apache License 2.0: https://gitlab.orekit.org/orekit/orekit-data |

All three were taken from the orekit-data archive of December 2, 2026. The Earth orientation predictions
run for about a year. After that the app still works, with Earth's rotation off by less than a second.
To renew them, download `finals2000A.all`, compress it with gzip and replace the file here.
