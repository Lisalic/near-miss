# Near Miss

Near Miss is a desktop app that finds close approaches between satellites and orbital debris. It downloads public orbital data, screens the next 24 or 72 hours, and shows each encounter on a 3D globe.

From there you can plan ways to avoid them. Pick a satellite, speed it up or slow it down slightly, and see how far apart the two objects would then pass and whether the new orbit brings it close to anything else. Or let the optimizer do this for the whole catalog.

![The app window: a globe with two crossing orbits, HIBARI and STARLINK-33872, beside a list of close approaches sorted by probability](docs/near-miss.png)

**Contents:** [Download](#download) · [Run from source](#run-from-source) · [Features](#features) · [Implementation details](#implementation-details) · [Catalog coverage](#catalog-coverage) · [Validation](#validation) · [Limits](#limits) · [Development](#development)

## Download

Get the file for your system from the [latest release](https://github.com/Lisalic/near-miss/releases). Java is included, and no account or API key is needed.

| System | File | How to open it |
| --- | --- | --- |
| macOS, Apple silicon | `Near-Miss-macOS-Apple-Silicon.dmg` | Open it and drag Near Miss to Applications |
| macOS, Intel | `Near-Miss-macOS-Intel.dmg` | Open it and drag Near Miss to Applications |
| Windows | `Near-Miss-Windows.zip` | Extract everything, then open `Near Miss.exe` |
| Linux (x64) | `Near-Miss-Linux.tar.gz` | Extract it, then run `bin/Near Miss` |

The app isn't signed, so your system warns you the first time:

- **macOS:** try to open it once, then go to **System Settings > Privacy & Security** and choose **Open Anyway**.
- **Windows:** choose **More info**, then **Run anyway**.

Then press **Run assessment**.

## Run from source

You need a **Java 21 JDK**, **Maven** and **Python 3**. From the project folder:

```sh
python3 tools/desktop.py    # Windows: py -3 tools/desktop.py
```

The first run downloads the libraries for your platform. If Maven picks another Java version, set `JAVA_HOME` to the Java 21 JDK. Linux needs GTK 3 and libXtst (`libgtk-3-0` and `libxtst6` on Ubuntu).

## Where your files are

Downloaded orbit data, results and plans stay on your computer:

| System | Folder |
| --- | --- |
| macOS | `~/Library/Application Support/Near Miss` |
| Windows | `%LOCALAPPDATA%\Near Miss` |
| Linux | `~/.local/share/near-miss` |

## Features

### Inspect close approaches

Search, sort and filter the list, then open an approach to see its miss distance, relative speed, collision probability and the age of the data behind it. **Focus encounter** moves the camera to the crossing point, and the timeline plays the hours around it.

![Close-up of the point where the orbits of SKYSAT-C5 and STARLINK-4261 cross above the Earth](docs/focus-encounter.png)

Approaches are grouped by their modeled probability. Those below Watch appear only under **All**:

| Level | Meaning |
| --- | --- |
| Critical | 1 in 10,000 or higher |
| Watch | From 1 in 100,000 up to 1 in 10,000 |
| Unknown | No usable probability, for example when the objects move too slowly past each other for the model |

**Export assessment** saves the results as CSV (UTF-8 with a byte order mark, so that Excel shows every symbol), always in metric. For planned changes, the new probability and distance are those of the whole plan; `NO LONGER CLOSE` means that the objects no longer come near each other. The window uses US units; you can switch to metric in the settings.

### Simulate a speed change

Choose which object moves, how much it speeds up or slows down, and when. **Simulate** checks the new orbit against every other object, so you can see whether solving one approach creates another. **Add to plan** keeps the change and updates all lists.

![A simulated maneuver: KINEIS-1E speeds up by 1.57 inches per second and its miss distance grows from 486 to 2,808 feet](docs/simulate-maneuver.png)

### Optimize the whole catalog

**Optimize orbits** plans speed changes for many satellites at once. You set the distance to keep and the largest change allowed. The **Changes** tab then lists every changed approach with its distance before and after.

<p align="center">
  <img src="docs/optimize-orbits.png" height="520" alt="Simulated optimizer result: approaches under 1,600 feet fall from 323 to 15 with 281 changes">
  &nbsp;
  <img src="docs/planned-changes.png" height="520" alt="The Changes tab, listing approaches with their distance before and after">
</p>

## Implementation details

**Screening:** Orbits come from [CelesTrak](https://celestrak.org) and are propagated with SGP4, using [Orekit](https://www.orekit.org). The app rules out pairs that cannot meet, then finds the time and distance of closest approach for the rest.

**Probability:** Collision probability uses Foster's two-dimensional method with an assumed position uncertainty that grows with the age of the data, and a combined object radius of 10 m.

**Optimizer:** It uses a simple greedy method:

1. Takes the closest approach under the distance you set.
2. Tries speed changes for both objects, smallest first, until one clears the approach without bringing another known approach under the distance.
3. Moves on to the next closest approach.
4. Checks every moved satellite against all objects, and repeats for any new close approaches, up to five rounds.

The optimizer never revisits an earlier choice, so the total speed change is small but not the smallest possible. Each satellite gets one burn, 30 minutes into the assessed period. Debris, rocket bodies, docked objects, and satellites that aren't on CelesTrak's active list never move.

## Catalog coverage

CelesTrak publishes no complete catalog group, so the app combines its public groups. When measured on December 16, 2026, they covered 20,805 of the 34,509 on-orbit objects that have elements (60%):

| Type | Covered |
| --- | ---: |
| Payloads | 87% |
| Rocket bodies | 20% |
| Debris | 24% |

The app also checks [Above Us](https://aboveus.space), a public copy of the Space-Track catalog, and uses its records only when they are at most 3 days old.

## Validation

On December 26, 2026, a 7-day run was compared with [SOCRATES](https://celestrak.org/SOCRATES/), CelesTrak's own close-approach list. Only satellites whose orbital elements were the same age in both were used (6,028 satellites, 14,811 listed approaches):

| Check | Result |
| --- | ---: |
| Listed approaches also found | 14,805 of 14,811 (99.96%) |
| Median difference in miss distance | 0.43 m (1.4 ft) |
| Miss distance within 10 m (33 ft) | 99.3% |
| Median difference in time | 0.3 ms |

The tests also check SGP4 against published reference states, collision probability against a NASA CARA reference case, and visible ISS passes against Heavens-Above.

## Limits

- **Not for operations:** This is a research tool. Its results are not clearance for a real maneuver.
- **Probabilities are estimates:** Public data includes neither position uncertainty nor object size, so both are assumed.
- **The optimizer looks at distance only:** An approach can stay Critical after its distance grows.
- **Not every satellite can move:** CelesTrak's active list includes some without thrusters, and the optimizer may still move them.

## Development

```sh
mvn verify                 # all tests
python3 tools/package.py   # the download for your system, in desktop/dist
```

## License

The code is under the [MIT License](LICENSE). The bundled Inter and JetBrains Mono fonts use the SIL Open Font License. The Earth imagery is public-domain Natural Earth data, and the city lights are from NASA's Black Marble 2016. Earth orientation data and leap seconds come from the U.S. Naval Observatory.
