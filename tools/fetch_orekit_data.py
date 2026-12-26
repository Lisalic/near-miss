#!/usr/bin/env python3
"""Download the public Orekit reference data needed by live assessments."""

from pathlib import Path
from shutil import copyfileobj
from tempfile import TemporaryDirectory
from urllib.request import urlopen
from zipfile import ZipFile

DATA_DIR = Path(__file__).resolve().parents[1] / "data"
ARCHIVE_URL = (
    "https://gitlab.orekit.org/orekit/orekit-data/-/archive/main/orekit-data-main.zip"
)


def main():
    destination = DATA_DIR / "orekit-data"
    if destination.is_dir():
        print(f"Using existing Orekit data at {destination}")
        return

    DATA_DIR.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix="orekit-", dir=DATA_DIR) as work:
        directory = Path(work)
        archive = directory / "orekit.zip"
        print("Downloading Orekit reference data...", flush=True)
        with urlopen(ARCHIVE_URL, timeout=60) as response, archive.open("wb") as output:
            copyfileobj(response, output)
        with ZipFile(archive) as data:
            data.extractall(directory)
        extracted = directory / "orekit-data-main"
        try:
            extracted.rename(destination)
        except OSError:
            if not destination.is_dir():
                raise

    print(f"Orekit data ready at {destination}")


if __name__ == "__main__":
    main()
