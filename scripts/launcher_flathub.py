# Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
# SPDX-License-Identifier: GPL-3.0-or-later
"""Fills offline-repository/ from flathub/gradle-sources.json, as flatpak-builder does on Flathub.

CI uses this to prove that stageFlathub builds offline from exactly the listed artifacts.
With --regenerate it instead rewrites flathub/gradle-sources.json, retrying when a Maven
repository could not be reached so that a rate-limited run never writes a partial list.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
import tempfile
import time
import urllib.request

REPOSITORY = "offline-repository"
ALLOWED_HOSTS = ("https://repo.maven.apache.org/", "https://plugins.gradle.org/")
GENERATE = ["-I", "flathub/sources.init.gradle.kts", "flatpakGradleGenerator", "--rerun",
            "--no-configuration-cache", "--console=plain"]
# The generator logs every miss and carries on, writing whatever it did fetch.
FAILED_DOWNLOAD = re.compile(r"Failed to download (\S+) after \d+ attempt\(s\): (.*)")
# Two POM URLs the generator builds from a parent POM's properties without resolving them.
# They are not real artifacts: the real xmlpull POM is listed under its resolved version, and
# the offline build proves nothing from junit is needed.
UNRESOLVED_PROPERTY_URLS = frozenset({
    "https://plugins.gradle.org/m2/junit/junit/${version.junit}/junit-${version.junit}.pom",
    "https://plugins.gradle.org/m2/xmlpull/xmlpull/${version.xmlpull}/"
    "xmlpull-${version.xmlpull}.pom",
})
RETRYABLE_HTTP = re.compile(r"HTTP (408|429|5\d\d)")
REGENERATE_ATTEMPTS = 3
REGENERATE_WAIT_SECONDS = 30


class SourcesError(Exception):
    pass


class UnreachableError(SourcesError):
    """Maven repositories kept refusing downloads, so a regenerated list would be incomplete."""


def entries(sources_file):
    try:
        listed = json.loads(Path(sources_file).read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise SourcesError(f"cannot read {sources_file}: {error}") from error
    if not isinstance(listed, list) or not listed:
        raise SourcesError(f"{sources_file} must be a non-empty JSON list")
    seen = set()
    for entry in listed:
        if not isinstance(entry, dict) or entry.get("type") != "file":
            raise SourcesError(f"unsupported source entry: {entry!r}")
        url, digest = entry.get("url"), entry.get("sha512")
        dest, name = entry.get("dest"), entry.get("dest-filename")
        if not isinstance(url, str) or not url.startswith(ALLOWED_HOSTS):
            raise SourcesError(f"unexpected source URL: {url!r}")
        if not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{128}", digest):
            raise SourcesError(f"{url} has no SHA-512")
        if not isinstance(dest, str) or not isinstance(name, str):
            raise SourcesError(f"{url} has no destination")
        parts = PurePosixPath(dest).parts
        if (parts[:1] != (REPOSITORY,) or PurePosixPath(dest).is_absolute()
                or any(part in ("", ".", "..") for part in parts)
                or not re.fullmatch(r"[A-Za-z0-9._-]+", name)):
            raise SourcesError(f"{url} has an unsafe destination: {dest}/{name}")
        target = PurePosixPath(dest, name)
        if target in seen:
            raise SourcesError(f"{target} is listed twice")
        seen.add(target)
        yield url, digest, target


def sha512(path):
    digest = hashlib.sha512()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def fetch(url, target):
    with urllib.request.urlopen(url, timeout=60) as response, open(target, "wb") as output:
        while block := response.read(1024 * 1024):
            output.write(block)


def download(sources_file, root, fetcher=fetch):
    root = Path(root)
    count = 0
    for url, digest, relative in entries(sources_file):
        target = root.joinpath(*relative.parts)
        count += 1
        if target.is_file() and sha512(target) == digest:
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as temporary:
            partial = Path(temporary.name)
        try:
            fetcher(url, partial)
            actual = sha512(partial)
            if actual != digest:
                raise SourcesError(f"SHA-512 mismatch for {url}: {actual}")
            partial.replace(target)
        finally:
            partial.unlink(missing_ok=True)
    return count


def failed_downloads(output):
    """Splits the generator's misses into those a retry could fix and those it cannot.

    Every run misses Gradle module metadata, which most artifacts do not publish, and the two
    unresolved-property POMs; those are ignored. Rate limits, server errors and network errors
    are retryable. Any other miss, such as a 404 for a JAR or POM, leaves a needed entry out.
    """
    retryable, permanent = [], []
    for url, reason in FAILED_DOWNLOAD.findall(output):
        reason = reason.strip()
        if url.endswith(".module") and reason == "HTTP 404":
            continue
        if url in UNRESOLVED_PROPERTY_URLS and reason.startswith("Illegal character in path"):
            continue
        if RETRYABLE_HTTP.fullmatch(reason) or not (
                reason.startswith("HTTP ") or reason.startswith("Illegal character")):
            retryable.append((url, reason))
        else:
            permanent.append((url, reason))
    return retryable, permanent


def listing(missed):
    return "\n".join(f"  {url}: {reason}" for url, reason in missed)


def run_generator(root="."):
    wrapper = Path(root, "gradlew.bat" if os.name == "nt" else "gradlew").resolve()
    process = subprocess.Popen([str(wrapper), *GENERATE], cwd=root, stdout=subprocess.PIPE,
                               stderr=subprocess.STDOUT, text=True, encoding="utf-8",
                               errors="replace")
    lines = []
    for line in process.stdout:
        print(line, end="", flush=True)
        lines.append(line)
    return process.wait(), "".join(lines)


def regenerate(runner=run_generator, sleep=time.sleep, attempts=REGENERATE_ATTEMPTS,
               wait=REGENERATE_WAIT_SECONDS, sources=None):
    """Runs the generator until no download fails for a reason a retry could fix.

    On any failure, puts back the list that was there before, so a partial list never
    replaces it. Raises UnreachableError if the repositories stay unreachable, and
    SourcesError if the generator fails or a needed download cannot succeed.
    """
    previous = Path(sources).read_bytes() if sources and Path(sources).is_file() else None
    try:
        return _regenerate(runner, sleep, attempts, wait)
    except SourcesError:
        if previous is not None:
            Path(sources).write_bytes(previous)
        raise


def _regenerate(runner, sleep, attempts, wait):
    for attempt in range(1, attempts + 1):
        status, output = runner()
        if status != 0:
            raise SourcesError(f"the generator failed with exit code {status}")
        retryable, permanent = failed_downloads(output)
        if permanent:
            raise SourcesError("these downloads failed, so the list would miss needed entries; "
                               f"check the dependency versions:\n{listing(permanent)}")
        if not retryable:
            return attempt
        if attempt < attempts:
            print(f"{len(retryable)} downloads failed (for example {retryable[0][0]}: "
                  f"{retryable[0][1]}); retrying in {wait * attempt} s",
                  file=sys.stderr, flush=True)
            sleep(wait * attempt)
    raise UnreachableError(
        f"Maven repositories stayed unreachable after {attempts} attempts, so the list was left "
        f"as it was. Rerun later. Failed downloads:\n{listing(retryable)}")


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sources", default="flathub/gradle-sources.json")
    parser.add_argument("--root", default=".", help="folder that receives offline-repository/")
    parser.add_argument("--regenerate", action="store_true",
                        help="rewrite flathub/gradle-sources.json instead of downloading it; "
                             "exits 2 if Maven repositories stay unreachable")
    options = parser.parse_args(arguments)
    try:
        if options.regenerate:
            attempts = regenerate(lambda: run_generator(options.root),
                                  sources=Path(options.root, "flathub", "gradle-sources.json"))
            print(f"flathub/gradle-sources.json regenerated in {attempts} attempt(s)")
            return 0
        count = download(options.sources, options.root)
    except UnreachableError as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    except SourcesError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    print(f"{count} artifacts in {Path(options.root, REPOSITORY)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
