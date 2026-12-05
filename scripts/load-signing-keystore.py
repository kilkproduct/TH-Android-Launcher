#!/usr/bin/env python3
"""Decode and validate an Android signing keystore from GitHub Actions secrets.

Handles common copy/paste issues (whitespace, CR/LF, BOM, missing base64 padding,
trailing spaces in passwords/aliases, single-key alias auto-detection, and PKCS12
storepass==keypass fallback) without ever printing secret values to logs.
"""

from __future__ import annotations

import argparse
import base64
import os
import re
import subprocess
import sys
from pathlib import Path

KEYSTORE_MAGIC_PREFIXES = (
    b"\xfe\xed\xfe\xed",  # JKS
    b"\xce\xce\xce\xce",  # JCEKS
    b"\x30\x82",          # PKCS12 (DER SEQUENCE, 2-byte length)
    b"\x30\x80",          # PKCS12 (BER indefinite-length SEQUENCE)
    b"\x30\x83",          # PKCS12 (DER SEQUENCE, 3-byte length)
    b"\x30\x84",          # PKCS12 (DER SEQUENCE, 4-byte length)
)


class KeystoreError(Exception):
    def __init__(self, title: str, message: str) -> None:
        super().__init__(message)
        self.title = title
        self.message = message


def emit_error(title: str, message: str) -> None:
    print(f"::error title={title}::{message}", file=sys.stderr)


def emit_warning(title: str, message: str) -> None:
    print(f"::warning title={title}::{message}", file=sys.stderr)


def emit_mask(secret: str) -> None:
    if secret:
        print(f"::add-mask::{secret}", flush=True)


def write_kv(path_str: str | None, pairs: dict[str, str]) -> None:
    if not path_str:
        return
    with open(path_str, "a", encoding="utf-8") as fh:
        for key, value in pairs.items():
            if "\n" in value or "\r" in value:
                raise ValueError(f"Refusing to write multiline value for {key}")
            fh.write(f"{key}={value}\n")


def decode_keystore_b64(raw: str, secret_name: str) -> bytes:
    cleaned = raw.lstrip("\ufeff").strip()
    if len(cleaned) >= 2 and cleaned[0] == cleaned[-1] and cleaned[0] in ("'", '"'):
        cleaned = cleaned[1:-1]
    cleaned = re.sub(r"[\s\u00a0\u200b\ufeff]+", "", cleaned)
    cleaned = cleaned.replace("-", "+").replace("_", "/")
    if not cleaned:
        raise KeystoreError("Signing keystore empty", f"{secret_name} is empty after trimming whitespace.")

    invalid_chars = re.findall(r"[^A-Za-z0-9+/=]", cleaned)
    if invalid_chars:
        raise KeystoreError(
            "Invalid signing keystore base64",
            f"{secret_name} contains {len(invalid_chars)} non-base64 character(s) "
            f"(cleaned length {len(cleaned)}). Re-encode the .jks file with "
            f"'base64 -w 0 <keystore.jks>' and paste the entire text.",
        )

    # Fix missing '=' padding if the user missed trailing '=' characters.
    rem = len(cleaned) % 4
    if rem == 1:
        raise KeystoreError(
            "Truncated signing keystore base64",
            f"{secret_name} has invalid base64 length ({len(cleaned)}, mod 4 == 1). "
            f"The copied text appears truncated; copy the entire base64 string again.",
        )
    if rem in (2, 3):
        cleaned += "=" * (4 - rem)

    try:
        data = base64.b64decode(cleaned, validate=True)
    except Exception as exc:
        raise KeystoreError(
            "Invalid signing keystore base64",
            f"{secret_name} could not be decoded as base64 (cleaned length {len(cleaned)}): {exc}",
        ) from exc

    if len(data) < 64 or not data.startswith(KEYSTORE_MAGIC_PREFIXES):
        raise KeystoreError(
            "Invalid signing keystore file",
            f"Decoded {secret_name} ({len(data)} bytes) is not a valid JKS or PKCS12 keystore. "
            f"Make sure you base64-encoded the .jks/.keystore file itself (not a text/certificate file).",
        )

    return data


def unique_candidates(values: list[str]) -> list[str]:
    out: list[str] = []
    for val in values:
        if val and val not in out:
            out.append(val)
    return out


def run_keytool(args: list[str], extra_env: dict[str, str]) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    env.update(extra_env)
    return subprocess.run(
        ["keytool", *args],
        env=env,
        capture_output=True,
        text=True,
        check=False,
    )


def parse_private_key_aliases(keytool_output: str) -> list[str]:
    aliases: list[str] = []
    for line in keytool_output.splitlines():
        if "PrivateKeyEntry" in line:
            alias = line.split(",", 1)[0].strip()
            if alias:
                aliases.append(alias)
    return aliases


def verify_keystore(
    keystore_path: Path,
    raw_storepass: str,
    raw_alias: str,
    raw_keypass: str,
    label: str,
) -> tuple[str, str, str]:
    storepass_candidates = unique_candidates([
        raw_storepass,
        raw_storepass.rstrip("\r\n"),
        raw_storepass.strip(),
        raw_keypass,
        raw_keypass.strip(),
    ])
    if not storepass_candidates:
        raise KeystoreError(
            "Missing keystore password",
            f"Keystore password for {label} is empty.",
        )

    working_storepass: str | None = None
    list_output = ""
    last_err = ""
    for cand in storepass_candidates:
        proc = run_keytool(
            ["-list", "-keystore", str(keystore_path), "-storepass:env", "KT_STOREPASS"],
            {"KT_STOREPASS": cand},
        )
        if proc.returncode == 0:
            working_storepass = cand
            list_output = proc.stdout
            break
        last_err = (proc.stderr or proc.stdout).strip().splitlines()[-1] if (proc.stderr or proc.stdout).strip() else ""

    if working_storepass is None:
        raise KeystoreError(
            "Keystore password rejected",
            f"Could not open {label} keystore with ANDROID_KEYSTORE_PASSWORD. "
            f"Make sure ANDROID_KEYSTORE_PASSWORD matches the exact password used when creating the .jks file "
            f"(if your password had special characters like $ or ! in Termux, recreate the keystore with single quotes around the password). "
            f"Last keytool detail: {last_err[:160]}",
        )

    aliases = parse_private_key_aliases(list_output)
    if not aliases:
        raise KeystoreError(
            "No signing key in keystore",
            f"{label} keystore opened successfully but contains no PrivateKeyEntry.",
        )

    trimmed_alias = raw_alias.strip()
    matched_alias = next((a for a in aliases if a.lower() == trimmed_alias.lower()), None) if trimmed_alias else None
    if matched_alias is None:
        if len(aliases) == 1:
            matched_alias = aliases[0]
            print("Notice: keystore contains a single PrivateKeyEntry; using it automatically.")
        else:
            raise KeystoreError(
                "Signing key alias not found",
                f"ANDROID_KEY_ALIAS did not match any of the {len(aliases)} PrivateKeyEntry aliases in {label} keystore.",
            )

    keypass_candidates = unique_candidates([
        raw_keypass,
        raw_keypass.rstrip("\r\n"),
        raw_keypass.strip(),
        working_storepass,
    ])
    working_keypass: str | None = None
    probe_p12 = keystore_path.parent / ".probe-unlock.p12"
    for cand in keypass_candidates:
        probe_p12.unlink(missing_ok=True)
        proc = run_keytool(
            [
                "-importkeystore",
                "-srckeystore", str(keystore_path),
                "-srcstorepass:env", "KT_STOREPASS",
                "-srcalias", matched_alias,
                "-srckeypass:env", "KT_KEYPASS",
                "-destkeystore", str(probe_p12),
                "-deststoretype", "PKCS12",
                "-deststorepass:env", "KT_DESTPASS",
                "-destkeypass:env", "KT_DESTPASS",
                "-noprompt",
            ],
            {
                "KT_STOREPASS": working_storepass,
                "KT_KEYPASS": cand,
                "KT_DESTPASS": "probe-ephemeral-pass",
            },
        )
        probe_p12.unlink(missing_ok=True)
        if proc.returncode == 0:
            working_keypass = cand
            break

    if working_keypass is None:
        raise KeystoreError(
            "Signing key password rejected",
            f"Opened {label} keystore and found the key entry, but ANDROID_KEY_PASSWORD could not unlock the private key.",
        )

    return working_storepass, matched_alias, working_keypass


def main() -> int:
    parser = argparse.ArgumentParser()
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--required", action="store_true", help="Fail if no signing keystore is configured")
    group.add_argument("--optional", action="store_true", help="Fall back to ephemeral debug key if no secrets are set")
    parser.add_argument("--output-dir", default="", help="Directory for decoded keystore")
    args = parser.parse_args()

    out_dir = Path(args.output_dir or os.path.join(os.environ.get("RUNNER_TEMP", "/tmp"), "signing"))
    out_dir.mkdir(parents=True, exist_ok=True)
    os.chmod(out_dir, 0o700)

    gh_output = os.environ.get("GITHUB_OUTPUT")
    gh_env = os.environ.get("GITHUB_ENV")

    rel_b64 = os.environ.get("ANDROID_KEYSTORE_BASE64", "")
    rel_storepass = os.environ.get("ANDROID_KEYSTORE_PASSWORD", "")
    rel_alias = os.environ.get("ANDROID_KEY_ALIAS", "")
    rel_keypass = os.environ.get("ANDROID_KEY_PASSWORD", "")
    dbg_b64 = os.environ.get("ANDROID_DEBUG_KEYSTORE_BASE64", "")
    dbg_storepass = os.environ.get("ANDROID_DEBUG_KEYSTORE_PASSWORD", "") or "android"
    dbg_alias = os.environ.get("ANDROID_DEBUG_KEY_ALIAS", "") or "touhou-debug"
    dbg_keypass = os.environ.get("ANDROID_DEBUG_KEY_PASSWORD", "") or dbg_storepass

    try:
        if rel_b64.strip():
            if not rel_storepass.strip() and not rel_keypass.strip():
                raise KeystoreError(
                    "Missing ANDROID_KEYSTORE_PASSWORD",
                    "ANDROID_KEYSTORE_BASE64 is set, so ANDROID_KEYSTORE_PASSWORD must also be set in repository Secrets.",
                )
            data = decode_keystore_b64(rel_b64, "ANDROID_KEYSTORE_BASE64")
            ks_path = out_dir / "th-android-launcher-release.jks"
            ks_path.write_bytes(data)
            os.chmod(ks_path, 0o600)
            storepass, alias, keypass = verify_keystore(ks_path, rel_storepass, rel_alias, rel_keypass, "release")
            emit_mask(storepass)
            emit_mask(keypass)
            write_kv(gh_env, {
                "VERIFIED_KEYSTORE_PASSWORD": storepass,
                "VERIFIED_KEY_PASSWORD": keypass,
            })
            write_kv(gh_output, {
                "mode": "release",
                "keystore_path": str(ks_path),
                "key_alias": alias,
            })
            print(f"Loaded and verified release signing keystore ({len(data)} bytes).")
            return 0

        if dbg_b64.strip():
            data = decode_keystore_b64(dbg_b64, "ANDROID_DEBUG_KEYSTORE_BASE64")
            ks_path = out_dir / "th-android-launcher-debug.jks"
            ks_path.write_bytes(data)
            os.chmod(ks_path, 0o600)
            storepass, alias, keypass = verify_keystore(ks_path, dbg_storepass, dbg_alias, dbg_keypass, "debug")
            emit_mask(storepass)
            emit_mask(keypass)
            write_kv(gh_env, {
                "VERIFIED_KEYSTORE_PASSWORD": storepass,
                "VERIFIED_KEY_PASSWORD": keypass,
            })
            write_kv(gh_output, {
                "mode": "debug",
                "keystore_path": str(ks_path),
                "key_alias": alias,
            })
            print(f"Loaded and verified persistent debug signing keystore ({len(data)} bytes).")
            return 0
    except KeystoreError as err:
        if args.required:
            emit_error(err.title, err.message)
            return 1
        emit_warning(err.title, f"{err.message} Falling back to ephemeral debug keystore for CI build.")
        write_kv(gh_output, {
            "mode": "ephemeral",
            "keystore_path": "",
            "key_alias": "",
        })
        return 0

    if args.required:
        emit_error(
            "Missing signing keystore secrets",
            "Configure ANDROID_KEYSTORE_BASE64 and ANDROID_KEYSTORE_PASSWORD (plus ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD) "
            "in GitHub Settings -> Secrets and variables -> Actions before running a release.",
        )
        return 1

    write_kv(gh_output, {
        "mode": "ephemeral",
        "keystore_path": "",
        "key_alias": "",
    })
    print("No persistent signing secrets set; falling back to ephemeral debug keystore.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
