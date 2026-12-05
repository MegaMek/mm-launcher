# Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
# SPDX-License-Identifier: GPL-3.0-or-later

import contextlib
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import launcher_flathub as flathub


CONTENT = b"jar bytes"
URL = "https://repo.maven.apache.org/maven2/a/b/1/b-1.jar"


def entry(**changes):
    value = {
        "type": "file",
        "url": URL,
        "sha512": hashlib.sha512(CONTENT).hexdigest(),
        "dest": "offline-repository/a/b/1",
        "dest-filename": "b-1.jar",
    }
    value.update(changes)
    return value


class FlathubSourcesTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.sources = self.root / "sources.json"
        self.fetched = []

    def write(self, *listed):
        self.sources.write_text(json.dumps(list(listed)), encoding="utf-8")

    def fetcher(self, content=CONTENT):
        def fetch(url, target):
            self.fetched.append(url)
            Path(target).write_bytes(content)
        return fetch

    def test_downloads_into_the_listed_destination_and_skips_verified_files(self):
        self.write(entry())
        self.assertEqual(1, flathub.download(self.sources, self.root, self.fetcher()))
        self.assertEqual(CONTENT, (self.root / "offline-repository/a/b/1/b-1.jar").read_bytes())
        flathub.download(self.sources, self.root, self.fetcher())
        self.assertEqual([URL], self.fetched)

    def test_rejects_a_mismatched_download_without_leaving_files(self):
        self.write(entry())
        with self.assertRaisesRegex(flathub.SourcesError, "SHA-512 mismatch"):
            flathub.download(self.sources, self.root, self.fetcher(b"tampered"))
        self.assertEqual([], list((self.root / "offline-repository/a/b/1").iterdir()))

    def test_rejects_unsafe_entries(self):
        for unsafe in (
            entry(type="archive"),
            entry(url="http://repo.maven.apache.org/maven2/a/b/1/b-1.jar"),
            entry(url="https://example.com/b-1.jar"),
            entry(sha512="00"),
            entry(dest="offline-repository/../escape"),
            entry(dest="/offline-repository/a"),
            entry(dest="elsewhere/a"),
            entry(**{"dest-filename": "../b-1.jar"}),
        ):
            with self.subTest(unsafe=unsafe):
                self.write(unsafe)
                with self.assertRaises(flathub.SourcesError):
                    flathub.download(self.sources, self.root, self.fetcher())
        self.assertEqual([], self.fetched)

    def test_rejects_duplicate_destinations(self):
        self.write(entry(), entry())
        with self.assertRaisesRegex(flathub.SourcesError, "listed twice"):
            flathub.download(self.sources, self.root, self.fetcher())

    def test_the_committed_sources_are_valid(self):
        committed = Path(__file__).resolve().parent.parent / "flathub" / "gradle-sources.json"
        self.assertTrue(list(flathub.entries(committed)))


EXPECTED_MISSES = """\
Failed to download https://plugins.gradle.org/m2/x/y/1/y-1.module after 1 attempt(s): HTTP 404
Failed to download https://plugins.gradle.org/m2/xmlpull/xmlpull/${version.xmlpull}/xmlpull-${version.xmlpull}.pom after 3 attempt(s): Illegal character in path at index 47: https://plugins.gradle.org/m2/xmlpull/xmlpull/${version.xmlpull}/xmlpull-${version.xmlpull}.pom
BUILD SUCCESSFUL in 20s
"""
RATE_LIMITED = EXPECTED_MISSES + (
    "Failed to download https://repo.maven.apache.org/maven2/a/b/1/b-1.pom "
    "after 3 attempt(s): HTTP 429\n")


class RegenerateSourcesTest(unittest.TestCase):
    def setUp(self):
        self.slept = []

    def regenerate(self, *outputs):
        runs = iter(outputs)
        return flathub.regenerate(lambda: next(runs), self.slept.append, attempts=3, wait=30)

    def test_misses_every_run_has_are_not_failures(self):
        self.assertEqual(([], []), flathub.failed_downloads(EXPECTED_MISSES))
        self.assertEqual(1, self.regenerate((0, EXPECTED_MISSES)))
        self.assertEqual([], self.slept)

    def test_rate_limits_server_errors_and_network_errors_are_retryable(self):
        output = RATE_LIMITED + (
            "Failed to download https://repo.maven.apache.org/maven2/c/d/1/d-1.jar "
            "after 3 attempt(s): HTTP 503\n"
            "Failed to download https://plugins.gradle.org/m2/e/f/1/f-1.pom "
            "after 3 attempt(s): Connect timed out\n")
        self.assertEqual(([
            ("https://repo.maven.apache.org/maven2/a/b/1/b-1.pom", "HTTP 429"),
            ("https://repo.maven.apache.org/maven2/c/d/1/d-1.jar", "HTTP 503"),
            ("https://plugins.gradle.org/m2/e/f/1/f-1.pom", "Connect timed out"),
        ], []), flathub.failed_downloads(output))

    def test_only_module_metadata_and_the_known_unresolved_poms_may_be_missing(self):
        output = (
            "Failed to download https://repo.maven.apache.org/maven2/a/b/1/b-1.jar "
            "after 1 attempt(s): HTTP 404\n"
            "Failed to download https://repo.maven.apache.org/maven2/a/b/1/b-1.pom "
            "after 1 attempt(s): HTTP 404\n"
            "Failed to download https://plugins.gradle.org/m2/a/b/${version.b}/b-${version.b}.pom "
            "after 3 attempt(s): Illegal character in path at index 30: x\n"
            "Failed to download https://repo.maven.apache.org/maven2/a/b/1/b-1.module "
            "after 1 attempt(s): HTTP 403\n")
        retryable, permanent = flathub.failed_downloads(output)
        self.assertEqual([], retryable)
        self.assertEqual(["b-1.jar", "b-1.pom", "b-${version.b}.pom", "b-1.module"],
                         [url.rsplit("/", 1)[1] for url, _ in permanent])

    def test_a_needed_download_that_cannot_succeed_fails_at_once_and_keeps_the_list(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        sources = Path(temporary.name) / "gradle-sources.json"
        sources.write_text("committed", encoding="utf-8")

        def missing_jar():
            sources.write_text("partial", encoding="utf-8")
            return 0, RATE_LIMITED + (
                "Failed to download https://repo.maven.apache.org/maven2/a/b/2/b-2.jar "
                "after 1 attempt(s): HTTP 404\n")

        with self.assertRaisesRegex(flathub.SourcesError, r"miss needed entries[\s\S]*b-2\.jar"):
            flathub.regenerate(missing_jar, self.slept.append, attempts=3, wait=30,
                               sources=sources)
        self.assertEqual([], self.slept)
        self.assertEqual("committed", sources.read_text(encoding="utf-8"))

    def test_retries_with_growing_waits_until_every_download_succeeds(self):
        self.assertEqual(3, self.regenerate((0, RATE_LIMITED), (0, RATE_LIMITED),
                                            (0, EXPECTED_MISSES)))
        self.assertEqual([30, 60], self.slept)

    def test_fails_naming_the_unreachable_artifacts_and_keeps_the_previous_list(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        sources = Path(temporary.name) / "gradle-sources.json"
        sources.write_text("committed", encoding="utf-8")

        def partial():
            sources.write_text("partial", encoding="utf-8")
            return 0, RATE_LIMITED

        with self.assertRaisesRegex(flathub.UnreachableError,
                                    r"unreachable after 3 attempts[\s\S]*b-1\.pom: HTTP 429"):
            flathub.regenerate(partial, self.slept.append, attempts=3, wait=30, sources=sources)
        self.assertEqual([30, 60], self.slept)
        self.assertEqual("committed", sources.read_text(encoding="utf-8"))

    def test_unreachable_repositories_exit_2_and_other_failures_exit_1(self):
        for error, code in ((flathub.UnreachableError("rate limited"), 2),
                            (flathub.SourcesError("generator failed"), 1)):
            with self.subTest(code=code), \
                    mock.patch.object(flathub, "regenerate", side_effect=error), \
                    contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(code, flathub.main(["--regenerate"]))

    def test_a_failing_generator_is_not_retried(self):
        with self.assertRaisesRegex(flathub.SourcesError, "exit code 1"):
            self.regenerate((1, RATE_LIMITED))
        self.assertEqual([], self.slept)


if __name__ == "__main__":
    unittest.main()
