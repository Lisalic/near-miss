#!/usr/bin/env python3
"""Build Near Miss if its sources changed, then start it.

Environment: JAVA_HOME (a Java 21 JDK), SATCOL_OFFLINE=1 (no downloads),
SATCOL_DESKTOP_BUILD and SATCOL_MAVEN_REPO (other folders).
"""

from __future__ import annotations

import argparse
import hashlib
import os
import platform
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SYSTEM = platform.system()
JAVA = "java.exe" if SYSTEM == "Windows" else "java"
MAIN_CLASS = "satcol.desktop.DesktopLauncher"
JVM_OPTIONS = ["-Xmx1g", "-XX:ActiveProcessorCount=3"]
if SYSTEM == "Linux":
    # Otherwise JavaFX refuses a graphics driver without a GPU, and the Earth is missing.
    JVM_OPTIONS.append("-Dprism.forceGPU=true")
HOMEBREW_JDK = "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
COPY_DEPENDENCIES = (
    "org.apache.maven.plugins:maven-dependency-plugin:3.7.0:copy-dependencies"
)

# The built jars, with the hash of the sources they were built from.
DIST = ROOT / "desktop/dist"
DIST_LIB = DIST / "lib"
STAMP = DIST / "source-hash.txt"

# Java can't use paths that contain its path separator, so everything that it
# loads is kept outside the checkout.
CACHE = (
    (Path.home() / ".cache" if SYSTEM == "Linux" else Path(tempfile.gettempdir()))
    / "near-miss"
    / hashlib.sha256(os.fsencode(ROOT)).hexdigest()[:16]
)
BUILD = Path(os.environ.get("SATCOL_DESKTOP_BUILD", CACHE / "build")).resolve()
MAVEN_REPO = Path(
    os.environ.get("SATCOL_MAVEN_REPO", Path.home() / ".m2/repository")
).resolve()


class SetupError(Exception):
    """Something on this computer is missing or can't be used."""


def find_jdk() -> Path:
    candidates = [os.environ.get("JAVA_HOME")]
    if not candidates[0] and SYSTEM == "Darwin":
        candidates = [HOMEBREW_JDK, system_jdk()]
    if not any(candidates):
        javac = shutil.which("javac")
        candidates = [Path(javac).resolve().parents[1]] if javac else []
    for home in filter(None, candidates):
        if (Path(home) / "bin" / JAVA).is_file():
            return Path(home).resolve()
    raise SetupError("Set JAVA_HOME to an installed Java 21 JDK.")


def system_jdk() -> str:
    """The JDK that macOS knows about; empty if there is none."""
    result = subprocess.run(
        ["/usr/libexec/java_home", "-v", "21"], capture_output=True, text=True
    )
    return result.stdout.strip() if result.returncode == 0 else ""


def maven(jdk: Path, *arguments: str) -> None:
    executable = shutil.which("mvn")
    if executable is None:
        raise SetupError("Install Maven and add it to PATH.")
    command = [
        executable,
        "-q",
        f"-Dmaven.repo.local={MAVEN_REPO}",
        f"-Dsatcol.buildRoot={BUILD}",
        "-pl",
        "desktop",
        *arguments,
    ]
    if os.environ.get("SATCOL_OFFLINE") == "1":
        command.append("-o")
    options = {
        "JAVA_HOME": str(jdk),
        "MAVEN_OPTS": "-Xmx768m -XX:ActiveProcessorCount=1",
    }
    subprocess.run(command, cwd=ROOT, env=os.environ | options, check=True)


def source_hash(jdk: Path) -> str:
    """Changes with everything that the build depends on."""
    sources = [ROOT / "pom.xml", ROOT / "core/pom.xml", ROOT / "desktop/pom.xml"]
    sources.append(Path(__file__))
    for folder in ("core/src/main", "desktop/src/main"):
        sources += sorted(p for p in (ROOT / folder).rglob("*") if p.is_file())
    digest = hashlib.sha256(f"{SYSTEM}/{platform.machine()}/{jdk}".encode())
    for source in sources:
        digest.update(source.read_bytes())
    return digest.hexdigest()


def is_built(digest: str) -> bool:
    return (
        STAMP.is_file()
        and STAMP.read_text() == digest
        and (DIST_LIB / "satcol-desktop.jar").is_file()
    )


def build(jdk: Path) -> None:
    print(
        "Building Near Miss. The first build downloads public Maven libraries.",
        flush=True,
    )
    for old in (BUILD / "satcol-desktop").glob("satcol-desktop-*.jar"):
        old.unlink()
    maven(jdk, "-am", "install", "-DskipTests")
    libraries = BUILD / "satcol-desktop/runtime-libs"
    shutil.rmtree(libraries, ignore_errors=True)
    maven(
        jdk,
        COPY_DEPENDENCIES,
        "-DincludeScope=runtime",
        f"-DoutputDirectory={libraries}",
    )
    shutil.rmtree(DIST_LIB, ignore_errors=True)
    DIST_LIB.mkdir(parents=True)
    for jar in libraries.glob("*.jar"):
        shutil.copy2(jar, DIST_LIB)
    (app,) = (BUILD / "satcol-desktop").glob("satcol-desktop-*.jar")
    shutil.copy2(app, DIST_LIB / "satcol-desktop.jar")


def install(digest: str) -> Path:
    """Copies the jars to a folder of their own that Java can load them from."""
    folder = CACHE / digest[:16]
    folder.mkdir(parents=True, exist_ok=True)
    for jar in DIST_LIB.glob("*.jar"):
        copy = folder / jar.name
        if not copy.exists() or copy.read_bytes() != jar.read_bytes():
            shutil.copy2(jar, copy)
    return folder


def prepare(jdk: Path) -> Path:
    """The folder with the app's jars, built again if the sources changed."""
    if any(os.pathsep in str(path) for path in (BUILD, MAVEN_REPO, CACHE)):
        raise SetupError(f"Build and cache paths must not contain {os.pathsep!r}.")
    digest = source_hash(jdk)
    if not is_built(digest):
        build(jdk)
        STAMP.write_text(digest)
    return install(digest)


def javafx_modules(jars: Path) -> list[Path]:
    # Maven also fetches small placeholder jars without any module in them.
    return sorted(p for p in jars.glob("javafx-*.jar") if p.stat().st_size > 10_000)


def start(jdk: Path, jars: Path, *arguments: str) -> None:
    command = [
        str(jdk / "bin" / JAVA),
        *JVM_OPTIONS,
        f"-Djavafx.cachedir={CACHE / 'native-cache'}",
        "--module-path",
        os.pathsep.join(map(str, javafx_modules(jars))),
        "--add-modules",
        "javafx.controls",
        "-cp",
        str(jars / "*"),
        MAIN_CLASS,
        *arguments,
    ]
    subprocess.run(command, cwd=ROOT, check=True)


def main() -> None:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--test", action="store_true", help="run the tests first")
    parser.add_argument("--build-only", action="store_true", help="don't start the app")
    parser.add_argument(
        "--check-runtime",
        action="store_true",
        help="open the window for a moment to see that it starts",
    )
    options = parser.parse_args()
    if SYSTEM == "Darwin":  # Apps started from Finder don't get the shell's PATH.
        path = os.environ.get("PATH", "/usr/bin:/bin")
        os.environ["PATH"] = f"/opt/homebrew/bin:/usr/local/bin:{path}"

    jdk = find_jdk()
    if options.test:
        maven(jdk, "-am", "test")
    jars = prepare(jdk)
    if not options.build_only:
        start(jdk, jars, *(["--check-runtime"] if options.check_runtime else []))


if __name__ == "__main__":
    try:
        main()
    except SetupError as error:
        sys.exit(str(error))
    except (OSError, subprocess.CalledProcessError) as error:
        sys.exit(f"Could not start Near Miss: {error}\nSee the output above.")
