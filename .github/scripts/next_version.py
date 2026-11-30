#!/usr/bin/env python3
"""Compute the next Android versionName, versionCode, and git tag from GitHub Releases."""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request

SEMVER_RE = re.compile(r"^v?(\d+)\.(\d+)\.(\d+)$")


def fetch_releases(repo: str, token: str | None) -> list[dict]:
    url = f"https://api.github.com/repos/{repo}/releases?per_page=100"
    req = urllib.request.Request(url)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"GitHub API error {exc.code} fetching releases: {body}") from exc


def parse_semver(value: str) -> tuple[int, int, int] | None:
    match = SEMVER_RE.match(value.strip())
    if not match:
        return None
    return int(match.group(1)), int(match.group(2)), int(match.group(3))


def compute_next_version(
    releases: list[dict],
    bump: str,
    custom_version: str = "",
) -> dict[str, str]:
    parsed_releases: list[tuple[tuple[int, int, int], str]] = []
    existing_tags: set[str] = set()

    for rel in releases:
        if rel.get("draft"):
            continue
        tag = str(rel.get("tag_name") or "").strip()
        if not tag:
            continue
        existing_tags.add(tag)
        semver = parse_semver(tag)
        if semver is not None:
            parsed_releases.append((semver, tag))

    parsed_releases.sort(key=lambda item: item[0], reverse=True)
    latest_semver, previous_tag = parsed_releases[0] if parsed_releases else (None, "")

    if bump == "custom":
        cleaned = custom_version.strip()
        if not cleaned:
            raise ValueError("custom_version must be provided when bump is 'custom'.")
        semver = parse_semver(cleaned)
        if semver is None:
            raise ValueError(
                f"Invalid custom_version '{custom_version}'. Expected semantic version like 1.2.3 or v1.2.3."
            )
        major, minor, patch = semver
    elif latest_semver is None:
        if bump == "patch":
            major, minor, patch = 1, 0, 0
        elif bump == "minor":
            major, minor, patch = 1, 1, 0
        elif bump == "major":
            major, minor, patch = 2, 0, 0
        else:
            raise ValueError(f"Unsupported bump type: {bump}")
    else:
        major, minor, patch = latest_semver
        if bump == "patch":
            patch += 1
        elif bump == "minor":
            minor += 1
            patch = 0
        elif bump == "major":
            major += 1
            minor = 0
            patch = 0
        else:
            raise ValueError(f"Unsupported bump type: {bump}")

    if minor >= 100 or patch >= 100:
        raise ValueError(
            f"Version {major}.{minor}.{patch} exceeds 0..99 range required for versionCode encoding; "
            "use a minor or major bump."
        )

    version_name = f"{major}.{minor}.{patch}"
    tag_name = f"v{version_name}"
    if tag_name in existing_tags or version_name in existing_tags:
        raise ValueError(f"Release tag '{tag_name}' already exists in GitHub Releases.")

    version_code = major * 10000 + minor * 100 + patch
    return {
        "version_name": version_name,
        "tag_name": tag_name,
        "version_code": str(version_code),
        "previous_tag": previous_tag,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bump", required=True, choices=["patch", "minor", "major", "custom"])
    parser.add_argument("--custom-version", default="")
    parser.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", ""))
    parser.add_argument("--releases-json", default="", help="Optional path to JSON releases file for testing.")
    parser.add_argument("--github-output", default=os.environ.get("GITHUB_OUTPUT", ""))
    args = parser.parse_args()

    if args.releases_json:
        with open(args.releases_json, "r", encoding="utf-8") as fh:
            releases = json.load(fh)
    else:
        if not args.repo:
            raise RuntimeError("--repo or GITHUB_REPOSITORY is required.")
        token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
        releases = fetch_releases(args.repo, token)

    result = compute_next_version(releases, args.bump, args.custom_version)

    if args.github_output:
        with open(args.github_output, "a", encoding="utf-8") as out:
            for key, value in result.items():
                out.write(f"{key}={value}\n")

    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"Error: {exc}", file=sys.stderr)
        raise SystemExit(1)
