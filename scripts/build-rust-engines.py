#!/usr/bin/env python3
"""
Build the launcher's independent Rust engines for Android.

The engines live in one Cargo workspace (android/app/src/main/rust/tha-engines) and
produce three shared libraries:

    libtha075.so   Touhou 07.5 — Immaterial and Missing Power
    libtha19.so    Touhou 19   — Unfinished Dream of All Living Ghost
    libtha20.so    Touhou 20   — Fossilized Wonders

Each library exports `SDL_main`, which the app's bundled SDL2 Java glue
(org.libsdl.app.sdl2.SDLActivity) calls after `System.loadLibrary`. This script
cross-compiles the workspace with the Android NDK's clang as the linker and copies
the results into --out-dir/<abi>/ where Gradle's jniLibs source set picks them up.

Why a script instead of letting Gradle drive Cargo directly:

* the workspace has no dependencies outside the Rust standard library, so the only
  cross-compilation input is a linker — bionic, from the NDK — and the Android target
  libraries from the toolchain;
* arm64 builds here use 16 KiB ELF page alignment, which the launcher's other native
  libraries already require on newer Android releases;
* a missing Android std or a missing NDK clang is reported with the exact path and the
  exact `rustup target add` line, instead of a linker error from deep inside Cargo.

Example:

    python3 scripts/build-rust-engines.py \
        --target-dir build/rust-engines-target \
        --out-dir build/rust-engines-jniLibs \
        --ndk "$ANDROID_NDK_HOME" --min-sdk 26 --abi arm64-v8a

No game data is read or written: the engines draw from primitives and synthesise
their audio, so a build only consumes this repository.
"""

from __future__ import annotations

import argparse
import os
import platform
import shutil
import subprocess
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_WORKSPACE = REPO_ROOT / "android" / "app" / "src" / "main" / "rust" / "tha-engines"

# package name -> shared library name
ENGINES = {
    "tha-th075": "tha075",
    "tha-th19": "tha19",
    "tha-th20": "tha20",
}

ABIS = {
    "arm64-v8a": {
        "cargo_target": "aarch64-linux-android",
        "clang_prefix": "aarch64-linux-android",
        # 16 KiB page alignment for the 64-bit build.
        "rustflags": "-C link-arg=-Wl,-z,max-page-size=16384",
    },
    "armeabi-v7a": {
        "cargo_target": "armv7-linux-androideabi",
        "clang_prefix": "armv7a-linux-androideabi",
        "rustflags": "",
    },
}


def host_ndk_tag() -> str:
    system = platform.system()
    if system == "Linux":
        return "linux-x86_64"
    if system == "Darwin":
        machine = platform.machine()
        return "darwin-x86_64" if machine in ("x86_64", "amd64") else "darwin-arm64"
    if system == "Windows":
        return "windows-x86_64"
    raise SystemExit(f"error: unsupported host platform {system}")


def ndk_tools(ndk: Path, clang_prefix: str, min_sdk: int) -> tuple[Path, Path, Path]:
    ext = ".cmd" if platform.system() == "Windows" else ""
    bin_dir = ndk / "toolchains" / "llvm" / "prebuilt" / host_ndk_tag() / "bin"
    clang = bin_dir / f"{clang_prefix}{min_sdk}-clang{ext}"
    ar = bin_dir / f"llvm-ar{ext}"
    strip = bin_dir / f"llvm-strip{ext}"
    if not clang.is_file():
        raise SystemExit(
            f"error: NDK clang not found at {clang}\n"
            "Pass --ndk pointing at the NDK root (the directory containing toolchains/)."
        )
    return clang, ar, strip


def target_is_installed(rustc: str, cargo_target: str) -> bool:
    """True when the Rust toolchain ships std for this target."""
    result = subprocess.run(
        [rustc, "--print", "target-libdir", "--target", cargo_target],
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        return False
    libdir = Path(result.stdout.strip())
    return libdir.is_dir() and any(libdir.glob("libstd-*.rlib"))


def build_one(
    workspace: Path,
    package: str,
    abi: str,
    target_dir: Path,
    out_dir: Path,
    ndk: Path,
    min_sdk: int,
    profile: str,
    rustc: str,
    cargo: str,
    verbose: bool,
) -> Path:
    config = ABIS[abi]
    cargo_target = config["cargo_target"]
    clang, ar, strip = ndk_tools(ndk, config["clang_prefix"], min_sdk)

    if not target_is_installed(rustc, cargo_target):
        raise SystemExit(
            f"error: the Rust toolchain has no standard library for {cargo_target}.\n"
            f"Install it with:  rustup target add {cargo_target}"
        )

    env = dict(os.environ)
    env["ANDROID_NDK_HOME"] = str(ndk)
    env["ANDROID_NDK_ROOT"] = str(ndk)
    triple_upper = cargo_target.upper().replace("-", "_")
    env[f"CARGO_TARGET_{triple_upper}_LINKER"] = str(clang)
    env[f"CC_{cargo_target}"] = str(clang)
    env[f"AR_{cargo_target}"] = str(ar)
    if config["rustflags"]:
        env["RUSTFLAGS"] = (env.get("RUSTFLAGS", "") + " " + config["rustflags"]).strip()
    # Keep the build reproducible and offline: this workspace has no dependencies.
    env["CARGO_NET_OFFLINE"] = "true"

    command = [
        cargo,
        "build",
        "--manifest-path",
        str(workspace / "Cargo.toml"),
        "--target-dir",
        str(target_dir),
        "--target",
        cargo_target,
        "--package",
        package,
    ]
    if profile == "release":
        command.append("--release")
    if verbose:
        print("+", " ".join(command))
    result = subprocess.run(command, env=env)
    if result.returncode != 0:
        raise SystemExit(f"error: cargo build failed for {package} ({abi})")

    lib_name = f"lib{ENGINES[package]}.so"
    built = target_dir / cargo_target / profile / lib_name
    if not built.is_file():
        raise SystemExit(f"error: expected {built} to exist after a successful build")

    destination = out_dir / abi / lib_name
    destination.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(built, destination)
    if strip.is_file():
        subprocess.run([str(strip), "--strip-unneeded", str(destination)], check=False)
    size = destination.stat().st_size
    print(f"built {destination.relative_to(out_dir.parent)} ({size // 1024} KiB)")
    return destination


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--workspace", type=Path, default=DEFAULT_WORKSPACE,
                        help="Cargo workspace root (default: the engines directory)")
    parser.add_argument("--target-dir", type=Path, required=True, help="Cargo target directory")
    parser.add_argument("--out-dir", type=Path, required=True, help="Output root, one subdirectory per ABI")
    parser.add_argument("--ndk", type=Path, required=True, help="Android NDK root")
    parser.add_argument("--min-sdk", type=int, default=26, help="Minimum API level for the clang wrapper")
    parser.add_argument("--profile", choices=("release", "debug"), default="release")
    parser.add_argument("--abi", action="append", choices=sorted(ABIS), dest="abis",
                        help="ABI to build (repeatable; default: both)")
    parser.add_argument("--package", action="append", choices=sorted(ENGINES), dest="packages",
                        help="Engine crate to build (repeatable; default: all)")
    parser.add_argument("--cargo", default=os.environ.get("CARGO", "cargo"))
    parser.add_argument("--rustc", default=os.environ.get("RUSTC", "rustc"))
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()

    workspace = args.workspace.resolve()
    if not (workspace / "Cargo.toml").is_file():
        raise SystemExit(f"error: no Cargo.toml at {workspace}")

    abis = args.abis or sorted(ABIS)
    packages = args.packages or sorted(ENGINES)
    out_dir = args.out_dir.resolve()
    target_dir = args.target_dir.resolve()
    ndk = args.ndk.resolve()

    for abi in abis:
        for package in packages:
            build_one(
                workspace=workspace,
                package=package,
                abi=abi,
                target_dir=target_dir,
                out_dir=out_dir,
                ndk=ndk,
                min_sdk=args.min_sdk,
                profile=args.profile,
                rustc=args.rustc,
                cargo=args.cargo,
                verbose=args.verbose,
            )
    return 0


if __name__ == "__main__":
    sys.exit(main())
