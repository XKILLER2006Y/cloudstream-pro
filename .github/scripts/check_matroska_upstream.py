#!/usr/bin/env python3
"""Verify the pinned Media3 MatroskaExtractor.java upstream identity."""

import hashlib
import json
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
VERSIONS_TOML = REPO_ROOT / "gradle" / "libs.versions.toml"
BASELINE_PATH = REPO_ROOT / "gradle" / "matroska-upstream-baseline.json"

EXPECTED_REPO = "androidx/media"
EXPECTED_PATH = (
    "libraries/extractor/src/main/java/androidx/media3/extractor/mkv/"
    "MatroskaExtractor.java"
)
SHA256_PATTERN = re.compile(r"^[0-9a-f]{64}$")
MEDIA3_VERSION_PATTERN = re.compile(
    r'^\s*media3\s*=\s*"([^"]+)"', re.MULTILINE
)
REPORT_GUIDANCE = (
    "Re-port UpdatedMatroskaExtractor.kt and refresh "
    "gradle/matroska-upstream-baseline.json per the re-port procedure in "
    "docs/matroska-extractor-audit.md."
)


def fail(message):
    print(f"ERROR: {message}", file=sys.stderr)
    return 1


def read_catalog_version():
    try:
        text = VERSIONS_TOML.read_text(encoding="utf-8")
    except OSError as exc:
        raise ValueError(f"cannot read {VERSIONS_TOML}: {exc}") from exc

    matches = MEDIA3_VERSION_PATTERN.findall(text)
    if len(matches) != 1:
        raise ValueError(
            f"expected exactly one media3 version in {VERSIONS_TOML}, "
            f"found {len(matches)}"
        )
    return matches[0]


def read_baseline():
    try:
        baseline = json.loads(BASELINE_PATH.read_text(encoding="utf-8"))
    except OSError as exc:
        raise ValueError(f"cannot read {BASELINE_PATH}: {exc}") from exc
    except json.JSONDecodeError as exc:
        raise ValueError(f"invalid JSON in {BASELINE_PATH}: {exc}") from exc

    if not isinstance(baseline, dict):
        raise ValueError(f"{BASELINE_PATH} must contain a JSON object")
    return baseline


def validate_baseline(baseline, catalog_version):
    if baseline.get("media3Version") != catalog_version:
        raise ValueError(
            f"baseline media3Version {baseline.get('media3Version')!r} does not "
            f"match catalog media3 version {catalog_version!r}"
        )
    if baseline.get("upstreamTag") != catalog_version:
        raise ValueError(
            f"baseline upstreamTag {baseline.get('upstreamTag')!r} does not "
            f"match catalog media3 version {catalog_version!r}"
        )
    if baseline.get("upstreamRepo") != EXPECTED_REPO:
        raise ValueError(
            f"baseline upstreamRepo {baseline.get('upstreamRepo')!r} must be "
            f"{EXPECTED_REPO!r}"
        )
    if baseline.get("upstreamPath") != EXPECTED_PATH:
        raise ValueError(
            f"baseline upstreamPath {baseline.get('upstreamPath')!r} must be "
            f"{EXPECTED_PATH!r}"
        )

    upstream_sha256 = baseline.get("upstreamSha256")
    if not isinstance(upstream_sha256, str) or not SHA256_PATTERN.fullmatch(
        upstream_sha256
    ):
        raise ValueError(
            "baseline upstreamSha256 must be 64 lowercase hexadecimal characters"
        )

    upstream_bytes = baseline.get("upstreamBytes")
    if type(upstream_bytes) is not int or upstream_bytes <= 0:
        raise ValueError("baseline upstreamBytes must be a positive integer")

    return upstream_sha256, upstream_bytes


def fetch_upstream(url):
    last_error = None
    for attempt in range(1, 4):
        try:
            with urllib.request.urlopen(url, timeout=10) as response:
                return response.read()
        except (urllib.error.URLError, TimeoutError) as exc:
            last_error = exc
            if attempt < 3:
                time.sleep(1)
    raise RuntimeError(f"failed to fetch {url} after 3 attempts: {last_error}")


def main():
    try:
        catalog_version = read_catalog_version()
        baseline = read_baseline()
        expected_sha256, expected_bytes = validate_baseline(
            baseline, catalog_version
        )
    except ValueError as exc:
        return fail(f"{exc}. {REPORT_GUIDANCE}")

    upstream_repo = baseline["upstreamRepo"]
    upstream_tag = baseline["upstreamTag"]
    upstream_path = baseline["upstreamPath"]
    url = (
        f"https://raw.githubusercontent.com/{upstream_repo}/"
        f"{upstream_tag}/{upstream_path}"
    )

    try:
        data = fetch_upstream(url)
    except RuntimeError as exc:
        return fail(str(exc))

    actual_sha256 = hashlib.sha256(data).hexdigest()
    actual_bytes = len(data)
    if actual_sha256 != expected_sha256 or actual_bytes != expected_bytes:
        return fail(
            "Matroska extractor upstream baseline mismatch for "
            f"{upstream_repo}@{upstream_tag} ({url}).\n"
            f"  Pinned tag: {upstream_tag}\n"
            f"  Expected SHA-256: {expected_sha256}\n"
            f"  Actual SHA-256:   {actual_sha256}\n"
            f"  Expected bytes:   {expected_bytes}\n"
            f"  Actual bytes:     {actual_bytes}\n"
            f"{REPORT_GUIDANCE}"
        )

    print(
        "Matroska baseline OK: "
        f"{upstream_repo}@{upstream_tag} {actual_sha256} ({actual_bytes} bytes)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
