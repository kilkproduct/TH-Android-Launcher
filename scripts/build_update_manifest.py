#!/usr/bin/env python3
"""Build (and verify) `update-manifest.json` from the *live* release.

The release job used to assemble the manifest from

    gh release view "$TAG" --json assets

whose asset objects are gh's own shape - `{"name", "size", "url", "apiUrl"}` -
and it read `asset["browser_download_url"]`. That key only exists in the REST
API's release JSON, so the step died with

    KeyError: 'browser_download_url'

after the APKs had already been published: v1.3.0 went live with three APKs and
no manifest, which is exactly the state the in-app updater cannot use.

So the manifest is built from `repos/{repo}/releases/tags/{tag}` - the same
document the app reads - and every field the updater trusts comes from the live
asset rather than from a local file:

* `url`  <- the asset's `browser_download_url`,
* `sha256` <- the asset's `digest` (`sha256:<hex>`), or the SHA-256 of the
  asset's own bytes when GitHub reports no digest,
* `sizeBytes` <- the asset's `size`.

Hashing what is actually published means the manifest cannot describe a build
other than the one users download, even when the release was published by an
earlier run. Missing keys and an unusable asset are reported as one readable
line naming the asset, never as a traceback.

Usage:

    python3 scripts/build_update_manifest.py --release-json release.json \\
        --repo OWNER/REPO --tag v1.3.0 --version-name 1.3.0 --version-code 10300 \\
        --notes-file release-notes.md --dist dist --out-dir dist

    python3 scripts/build_update_manifest.py --verify --release-json live.json \\
        --manifest dist/update-manifest.json
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path

# ABI keys the app selects on, in the order the manifest and SHA256SUMS list them.
ABI_ENV_VARS = (
    ("arm64-v8a", "ARM64_ASSET_NAME"),
    ("armeabi-v7a", "ARM7_ASSET_NAME"),
    ("universal", "UNIVERSAL_ASSET_NAME"),
)

# Hosts the app will download from; kept in step with
# AppUpdateConfig.TRUSTED_DOWNLOAD_HOSTS by test_build_update_manifest.py.
TRUSTED_HOSTS = (
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
)


class ManifestError(Exception):
    """A manifest that cannot be built or does not describe the live release."""


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def is_sha256_hex(value: str) -> bool:
    return len(value) == 64 and all(c in "0123456789abcdefABCDEF" for c in value)


def url_host(url: str) -> str:
    if not url.startswith("https://"):
        return ""
    return url[len("https://"):].split("/", 1)[0].split(":", 1)[0].lower()


def asset_digest(asset: dict) -> str:
    """The SHA-256 GitHub reports for an asset, if it reports a usable one."""
    digest = str(asset.get("digest") or "").strip().lower()
    if digest.startswith("sha256:") and is_sha256_hex(digest[len("sha256:"):]):
        return digest[len("sha256:"):]
    return ""


def download_asset(asset: dict, repo: str, gh: str) -> bytes:
    """Fetch an asset's bytes through `gh api`, which carries the token."""
    asset_id = asset.get("id")
    if not asset_id:
        raise ManifestError(
            f"asset {asset.get('name')!r} has no id, so its bytes cannot be hashed"
        )
    result = subprocess.run(
        [
            gh,
            "api",
            f"repos/{repo}/releases/assets/{asset_id}",
            "-H",
            "Accept: application/octet-stream",
        ],
        capture_output=True,
        check=False,
    )
    if result.returncode != 0:
        raise ManifestError(
            f"could not download asset {asset.get('name')!r} to hash it: "
            f"{result.stderr.decode('utf-8', 'replace').strip()}"
        )
    return result.stdout


def live_assets(release_json: dict) -> dict[str, dict]:
    assets = release_json.get("assets")
    if not isinstance(assets, list):
        raise ManifestError(
            "the release JSON has no 'assets' list; pass the output of "
            "`gh api repos/{owner}/{repo}/releases/tags/{tag}`, not `gh release view`"
        )
    return {str(a.get("name", "")): a for a in assets if isinstance(a, dict)}


def build(
    release_json: dict,
    repo: str,
    tag: str,
    version_name: str,
    version_code: int,
    notes: str,
    dist: Path,
    gh: str,
    log=print,
) -> tuple[dict, str]:
    assets = live_assets(release_json)
    apks_live = {name: a for name, a in assets.items() if name.lower().endswith(".apk")}
    if not apks_live:
        raise ManifestError(
            f"the release {tag} has no published .apk asset; live assets: {sorted(assets)}"
        )

    apks: dict[str, dict] = {}
    sums_lines: list[str] = []
    for abi_key, env_var in ABI_ENV_VARS:
        name = (os.environ.get(env_var) or "").strip()
        if not name:
            raise ManifestError(f"{env_var} is not set, so the {abi_key} variant cannot be named")
        asset = apks_live.get(name)
        if asset is None:
            raise ManifestError(
                f"the release {tag} is missing '{name}'; live assets: {sorted(assets)}"
            )

        url = str(asset.get("browser_download_url") or "").strip()
        if not url:
            raise ManifestError(
                f"asset '{name}' has no browser_download_url; this looks like "
                "`gh release view` output - read the release with "
                "`gh api repos/{owner}/{repo}/releases/tags/{tag}` instead"
            )
        host = url_host(url)
        if host not in TRUSTED_HOSTS:
            raise ManifestError(
                f"asset '{name}' has download url {url!r}, which the updater would refuse "
                f"(trusted hosts: {', '.join(TRUSTED_HOSTS)})"
            )

        size = int(asset.get("size", -1))
        if size <= 0:
            raise ManifestError(f"asset '{name}' reports a size of {size} bytes")

        sha = asset_digest(asset)
        if not sha:
            log(f"No digest reported for {name}; hashing the published bytes")
            sha = hashlib.sha256(download_asset(asset, repo, gh)).hexdigest()

        # The published asset is the truth; a local rebuild that differs in size
        # is worth saying out loud, but it must not block a manifest that is
        # correct for what users will actually download.
        local = dist / name
        if local.is_file():
            local_size = local.stat().st_size
            if local_size != size:
                log(
                    f"warning: published {name} is {size} bytes but this build's file is "
                    f"{local_size} bytes; the manifest describes the published asset"
                )

        apks[abi_key] = {"name": name, "url": url, "sha256": sha, "sizeBytes": size}
        sums_lines.append(f"{sha}  {name}")

    apks = {abi: apks[abi] for abi, _ in ABI_ENV_VARS}
    return {
        "schemaVersion": 1,
        "versionName": version_name,
        "versionCode": version_code,
        "apks": apks,
        "releaseNotes": notes,
        "htmlUrl": f"https://github.com/{repo}/releases/tag/{tag}",
        "publishedAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    }, "\n".join(sums_lines) + "\n"


def verify(release_json: dict, manifest: dict, tag: str, log=print) -> None:
    """The uploaded manifest must describe the assets that are live right now."""
    assets = live_assets(release_json)
    if manifest.get("versionName") != tag[1:] and tag.startswith("v"):
        raise ManifestError(
            f"manifest versionName {manifest.get('versionName')!r} does not match tag {tag!r}"
        )
    apks = manifest.get("apks")
    if not isinstance(apks, dict) or not apks:
        raise ManifestError("the manifest has no 'apks' object")
    for abi_key, _ in ABI_ENV_VARS:
        entry = apks.get(abi_key)
        if not isinstance(entry, dict):
            raise ManifestError(f"the manifest has no '{abi_key}' variant")
        name = entry.get("name")
        asset = assets.get(name)
        if asset is None:
            raise ManifestError(f"the manifest names '{name}', which is not live on {tag}")
        expected_sha = asset_digest(asset) or ""
        if expected_sha and entry.get("sha256") != expected_sha:
            raise ManifestError(
                f"manifest sha256 for '{name}' is {entry.get('sha256')}, "
                f"but the live asset is {expected_sha}"
            )
        if int(entry.get("sizeBytes", -1)) != int(asset.get("size", -2)):
            raise ManifestError(
                f"manifest sizeBytes for '{name}' is {entry.get('sizeBytes')}, "
                f"but the live asset is {asset.get('size')}"
            )
        if entry.get("url") != asset.get("browser_download_url"):
            raise ManifestError(
                f"manifest url for '{name}' is {entry.get('url')!r}, "
                f"but the live asset is {asset.get('browser_download_url')!r}"
            )
        if not is_sha256_hex(str(entry.get("sha256", ""))):
            raise ManifestError(f"manifest sha256 for '{name}' is not 64 hex characters")
    log(f"Manifest verified against the live assets of {tag}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release-json", required=True, type=Path)
    parser.add_argument("--repo", default="")
    parser.add_argument("--tag", required=True)
    parser.add_argument("--version-name", default="")
    parser.add_argument("--version-code", type=int, default=0)
    parser.add_argument("--notes-file", type=Path)
    parser.add_argument("--dist", type=Path, default=Path("dist"))
    parser.add_argument("--out-dir", type=Path, default=Path("dist"))
    parser.add_argument("--manifest", type=Path, help="verify this manifest instead of building one")
    parser.add_argument("--verify", action="store_true")
    parser.add_argument("--gh", default="gh")
    args = parser.parse_args(argv)

    try:
        release_json = json.loads(args.release_json.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as failure:
        print(f"error: cannot read {args.release_json}: {failure}", file=sys.stderr)
        return 1

    try:
        if args.verify:
            if args.manifest is None:
                print("error: --verify needs --manifest", file=sys.stderr)
                return 1
            manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
            verify(release_json, manifest, args.tag)
            return 0

        if args.notes_file is None:
            print("error: --notes-file is required to build a manifest", file=sys.stderr)
            return 1
        notes = args.notes_file.read_text(encoding="utf-8").strip()
        manifest, sums = build(
            release_json=release_json,
            repo=args.repo,
            tag=args.tag,
            version_name=args.version_name or args.tag.lstrip("v"),
            version_code=args.version_code,
            notes=notes,
            dist=args.dist,
            gh=args.gh,
        )
    except ManifestError as failure:
        print(f"error: {failure}", file=sys.stderr)
        return 1
    except OSError as failure:
        print(f"error: {failure}", file=sys.stderr)
        return 1

    args.out_dir.mkdir(parents=True, exist_ok=True)
    (args.out_dir / "update-manifest.json").write_text(
        json.dumps(manifest, indent=2) + "\n", encoding="utf-8"
    )
    (args.out_dir / "SHA256SUMS.txt").write_text(sums, encoding="utf-8")
    print(f"Wrote {args.out_dir / 'update-manifest.json'}")
    for abi_key, entry in manifest["apks"].items():
        print(f"  {abi_key}: {entry['name']} {entry['sizeBytes']} bytes {entry['sha256']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
