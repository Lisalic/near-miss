#!/usr/bin/env python3
"""Pack Near Miss with its own Java into one download for this system.

The result is in desktop/dist: a .dmg on macOS, a .zip on Windows, a .tar.gz on Linux.
"""

import argparse
import platform
import plistlib
import re
import shutil
import subprocess
import sys
from pathlib import Path

import desktop

NAME = "Near Miss"
ICONS = desktop.ROOT / "tools/icons"
WINDOW_ICON = desktop.ROOT / "desktop/src/main/resources/near-miss.png"
JLINK_OPTIONS = (
    "--strip-native-commands --strip-debug --no-man-pages --no-header-files "
    "--compress=zip-6"
)


def project_version() -> str:
    """The first <version> in pom.xml."""
    return desktop.ROOT.joinpath("pom.xml").read_text().split("<version>")[1].split("<")[0]


def numbers(version: str) -> str:
    """1.2.3 from a version or a release tag such as v1.2.3-beta."""
    found = re.fullmatch(r"v?(\d+(?:\.\d+){0,2})(?:[-+].*)?", version)
    if not found:
        raise desktop.SetupError(f"{version!r} is not a version such as 1.2.3.")
    return found[1]


def set_mac_version(app: Path, version: str) -> None:
    """Writes the version that jpackage refuses on macOS: one that starts with 0."""
    file = app / "Contents/Info.plist"
    info = plistlib.loads(file.read_bytes())
    info["CFBundleShortVersionString"] = info["CFBundleVersion"] = version
    file.write_bytes(plistlib.dumps(info))
    # The change breaks the signature, and Apple silicon only runs signed apps.
    subprocess.run(["codesign", "--force", "--deep", "--sign", "-", str(app)], check=True)


def build_app(jdk: Path, jars: Path, work: Path, version: str) -> Path:
    mac_zero = desktop.SYSTEM == "Darwin" and version.split(".")[0] == "0"
    icon = {
        "Darwin": ICONS / "near-miss.icns",
        "Windows": ICONS / "near-miss.ico",
    }.get(desktop.SYSTEM, WINDOW_ICON)
    modules = ["$APPDIR/" + jar.name for jar in desktop.javafx_modules(jars)]
    separator = ";" if desktop.SYSTEM == "Windows" else ":"
    options = [
        *desktop.JVM_OPTIONS,
        "--module-path=" + separator.join(modules),
        "--add-modules=javafx.controls",
    ]
    command = [
        jdk / "bin" / ("jpackage.exe" if desktop.SYSTEM == "Windows" else "jpackage"),
        *("--type", "app-image"),
        *("--name", NAME),
        *("--app-version", "1.0" if mac_zero else version),
        *("--description", "Close approaches between satellites and debris"),
        *("--input", jars),
        *("--main-jar", "satcol-desktop.jar"),
        *("--main-class", desktop.MAIN_CLASS),
        *("--icon", icon),
        *("--jlink-options", JLINK_OPTIONS),
        *("--dest", work),
    ]
    for option in options:
        command += ["--java-options", option]
    subprocess.run([str(part) for part in command], check=True)
    app = work / (NAME + ".app" if desktop.SYSTEM == "Darwin" else NAME)
    if mac_zero:
        set_mac_version(app, version)
    return app


def executable(app: Path) -> Path:
    return {
        "Darwin": app / "Contents/MacOS" / NAME,
        "Windows": app / (NAME + ".exe"),
    }.get(desktop.SYSTEM, app / "bin" / NAME)


def pack(app: Path, work: Path) -> Path:
    """One file to download, named after the system it is for."""
    if desktop.SYSTEM == "Darwin":
        chip = "Apple-Silicon" if platform.machine() == "arm64" else "Intel"
        contents = work / "disk"
        contents.mkdir()
        app.rename(contents / app.name)
        (contents / "Applications").symlink_to("/Applications")
        file = work / f"Near-Miss-macOS-{chip}.dmg"
        subprocess.run(
            ["hdiutil", "create", "-quiet", "-volname", NAME, "-srcfolder"]
            + [str(contents), "-format", "UDZO", str(file)],
            check=True,
        )
        return file
    shutil.copy2(desktop.ROOT / "LICENSE", app / "LICENSE.txt")
    kind = "zip" if desktop.SYSTEM == "Windows" else "gztar"
    base = work / f"Near-Miss-{desktop.SYSTEM}"
    return Path(shutil.make_archive(str(base), kind, app.parent, app.name))


def main() -> None:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--version", help="version or release tag; otherwise the one in pom.xml")
    version = numbers(parser.parse_args().version or project_version())
    jdk = desktop.find_jdk()
    jars = desktop.prepare(jdk)
    work = desktop.CACHE / "package"
    shutil.rmtree(work, ignore_errors=True)
    work.mkdir(parents=True)
    app = build_app(jdk, jars, work, version)
    subprocess.run([str(executable(app)), "--check-runtime"], check=True)
    file = pack(app, work)
    print("Ready:", shutil.copy2(file, desktop.DIST))


if __name__ == "__main__":
    try:
        main()
    except desktop.SetupError as error:
        sys.exit(str(error))
