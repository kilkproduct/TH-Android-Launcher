#!/usr/bin/env python3
"""
Build libth08.so for Android (arm64-v8a) from the pristine pinned th08-upstream
submodule without modifying any files inside the submodule.

Stages a clean copy of the upstream Rust workspace into --stage-dir, applies
anchor-verified patches for org.touhou.android private storage paths and JNI
class names, compiles with Cargo + Android NDK clang using explicit 16 KiB ELF
page-size alignment, and strips debug info into --out-dir/arm64-v8a/libth08.so.
"""

from __future__ import annotations

import argparse
import os
import platform
import shutil
import subprocess
import sys
from pathlib import Path


EXCLUDED_TOP_LEVEL = {".git", "android", "target", ".github"}


def sync_tree(src: Path, dst: Path) -> None:
    """Copy src into dst while preserving unchanged files so Cargo stays incremental."""
    if not (src / "Cargo.toml").is_file():
        raise SystemExit(
            f"error: TH08 upstream source missing at {src} (Cargo.toml not found). "
            "Initialize submodule android/app/src/main/rust/th08-upstream first."
        )

    dst.mkdir(parents=True, exist_ok=True)
    seen_rel: set[Path] = set()

    for root, dirs, files in os.walk(src):
        rel_root = Path(root).relative_to(src)
        if rel_root == Path("."):
            dirs[:] = [d for d in dirs if d not in EXCLUDED_TOP_LEVEL]
        else:
            dirs[:] = [d for d in dirs if d != ".git"]

        target_root = dst / rel_root
        target_root.mkdir(parents=True, exist_ok=True)
        for d in dirs:
            seen_rel.add(rel_root / d)

        for name in files:
            rel_file = rel_root / name
            seen_rel.add(rel_file)
            src_file = Path(root) / name
            dst_file = dst / rel_file
            if dst_file.exists():
                s_stat = src_file.stat()
                d_stat = dst_file.stat()
                if s_stat.st_size == d_stat.st_size and int(s_stat.st_mtime) == int(d_stat.st_mtime):
                    continue
            shutil.copy2(src_file, dst_file)

    # Remove stale files that no longer exist upstream (never touch Cargo.lock if copied)
    for root, dirs, files in os.walk(dst, topdown=False):
        rel_root = Path(root).relative_to(dst)
        for name in files:
            rel_file = rel_root / name
            if rel_file not in seen_rel:
                (dst / rel_file).unlink()
        for name in dirs:
            rel_dir = rel_root / name
            if rel_dir not in seen_rel:
                shutil.rmtree(dst / rel_dir, ignore_errors=True)


def replace_exact(path: Path, old: str, new: str, label: str) -> None:
    """Replace an exact single-occurrence anchor in path, or fail fast."""
    text = path.read_text(encoding="utf-8")
    if new in text and old not in text:
        return  # Already patched in an incremental staging directory
    count = text.count(old)
    if count != 1:
        raise SystemExit(
            f"error: anchor mismatch for {label} in {path} (expected 1 occurrence, found {count})"
        )
    updated = text.replace(old, new, 1)
    if updated != text:
        path.write_text(updated, encoding="utf-8")


def patch_staged_workspace(stage: Path) -> None:
    """Apply minimal org.touhou.android integration patches to the staged tree."""
    # 1. Isolate TH08 private storage to filesDir/games/th08 and filesDir/saves/th08,
    #    with no external storage fallback and no APK-bundled game-data path.
    lib_rs = stage / "src" / "lib.rs"
    old_lib_block = """    let data = app.internal_data_path();
    crashlog::set_dir(data.as_deref());
    std::panic::set_hook(Box::new(|info| log::error!("panic: {info}")));
    crashlog::install_panic_hook();
    // A second GameActivity created before the first was destroyed (same process): winit allows one event loop per
    // process, so this one finishes and the first exits the process on its Destroy.
    static STARTED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if STARTED.swap(true, std::sync::atomic::Ordering::AcqRel) {
        log::warn!("lifecycle: second GameActivity in this process; it closes");
        return;
    }
    let imported = data.as_ref().map(|d| d.join("game"));
    let dirs = settings::PlatformDirs {
        config: data.clone(),
        save: data,
        soundfonts: Vec::new(),
    };
    let mut s = settings::Settings::game_environment(dirs);
    launch_once(&mut s);
    let legacy = app.external_data_path().map(|e| e.join("game"));
    let game = match imported.iter().find(|d| launcher::is_game_dir(d)) {
        Some(d) => Some(d.clone()),
        None => {
            if let Some(apk) = sources::ApkAssetSource::new(app.asset_manager()) {
                log::info!("game files bundled in the APK: {:?}", apk.names_list());
                app::run_android(app, Some(th08_core::assets::Source::new(apk)), s);
                end_game_process();
            }
            legacy.filter(|d| launcher::is_game_dir(d)).or(imported)
        }
    };"""

    new_lib_block = """    let data = app.internal_data_path();
    let saves = data.as_ref().map(|d| d.join("saves").join("th08"));
    if let Some(ref d) = saves {
        let _ = std::fs::create_dir_all(d);
    }
    crashlog::set_dir(saves.as_deref());
    std::panic::set_hook(Box::new(|info| log::error!("panic: {info}")));
    crashlog::install_panic_hook();
    // A second GameActivity created before the first was destroyed (same process): winit allows one event loop per
    // process, so this one finishes and the first exits the process on its Destroy.
    static STARTED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if STARTED.swap(true, std::sync::atomic::Ordering::AcqRel) {
        log::warn!("lifecycle: second GameActivity in this process; it closes");
        return;
    }
    let imported = data.as_ref().map(|d| d.join("games").join("th08"));
    let dirs = settings::PlatformDirs {
        config: saves.clone(),
        save: saves,
        soundfonts: Vec::new(),
    };
    let mut s = settings::Settings::game_environment(dirs);
    launch_once(&mut s);
    let game = imported;"""

    replace_exact(lib_rs, old_lib_block, new_lib_block, "android_main private storage layout")

    # 2. Bind OnBackInvokedCallback JNI bridge to org.touhou.android.Th08BackBridge
    back_rs = stage / "src" / "platform" / "back.rs"
    replace_exact(
        back_rs,
        'jni_str!("org.th08.port.BackBridge")',
        'jni_str!("org.touhou.android.Th08BackBridge")',
        "Th08BackBridge class binding",
    )

    # 3. Bind Android gesture exclusion helper to org.touhou.android.Th08GestureExclusion
    gestures_rs = stage / "src" / "platform" / "gestures.rs"
    replace_exact(
        gestures_rs,
        'jni_str!("org.th08.port.GestureExclusion")',
        'jni_str!("org.touhou.android.Th08GestureExclusion")',
        "Th08GestureExclusion class binding",
    )

    # 4. Namespace the optional JNI import entrypoint under org.touhou.android.Th08Native
    gameimport_rs = stage / "src" / "gameimport.rs"
    replace_exact(
        gameimport_rs,
        "pub extern \"system\" fn Java_org_th08_port_GameImport_call<'c>(",
        "pub extern \"system\" fn Java_org_touhou_android_Th08Native_importCall<'c>(",
        "Th08Native JNI importCall binding",
    )


def host_ndk_tag() -> str:
    sys_name = platform.system().lower()
    machine = platform.machine().lower()
    if sys_name == "linux":
        return "linux-x86_64"
    if sys_name == "darwin":
        return "darwin-x86_64"
    if sys_name == "windows":
        return "windows-x86_64"
    raise SystemExit(f"error: unsupported host platform for Android NDK: {sys_name}/{machine}")


def build_arm64(
    stage: Path,
    target_dir: Path,
    out_dir: Path,
    ndk_dir: Path,
    min_sdk: int,
    profile: str,
) -> None:
    triple = "aarch64-linux-android"
    bin_dir = ndk_dir / "toolchains" / "llvm" / "prebuilt" / host_ndk_tag() / "bin"
    ext = ".cmd" if platform.system().lower() == "windows" else ""
    clang = bin_dir / f"{triple}{min_sdk}-clang{ext}"
    clangxx = bin_dir / f"{triple}{min_sdk}-clang++{ext}"
    ar = bin_dir / ("llvm-ar.exe" if ext else "llvm-ar")
    strip = bin_dir / ("llvm-strip.exe" if ext else "llvm-strip")

    if not clang.is_file():
        raise SystemExit(f"error: NDK clang not found at {clang}")

    env = os.environ.copy()
    env["ANDROID_NDK_HOME"] = str(ndk_dir)
    env["ANDROID_NDK_ROOT"] = str(ndk_dir)
    env["CC_aarch64_linux_android"] = str(clang)
    env["CXX_aarch64_linux_android"] = str(clangxx)
    env["AR_aarch64_linux_android"] = str(ar)
    env["CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"] = str(clang)
    env["CARGO_TARGET_DIR"] = str(target_dir)

    # Guarantee 16 KiB ELF PT_LOAD alignment for Android 15+ devices and scripts/check-apk.sh.
    existing_flags = env.get("CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS", "").strip()
    page_flag = "-C link-arg=-Wl,-z,max-page-size=16384"
    if page_flag not in existing_flags:
        env["CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS"] = (
            f"{existing_flags} {page_flag}".strip()
        )

    cmd = [
        "cargo",
        "build",
        "--locked",
        "--profile",
        profile,
        "--lib",
        "-p",
        "th08",
        "--target",
        triple,
    ]
    print(f"[th08] running: {' '.join(cmd)} (cwd={stage})")
    subprocess.run(cmd, cwd=stage, env=env, check=True)

    profile_dir = "debug" if profile == "dev" else profile
    built_so = target_dir / triple / profile_dir / "libth08.so"
    if not built_so.is_file():
        raise SystemExit(f"error: expected built library at {built_so}")

    abi_out = out_dir / "arm64-v8a"
    abi_out.mkdir(parents=True, exist_ok=True)
    dst_so = abi_out / "libth08.so"
    shutil.copy2(built_so, dst_so)
    if strip.is_file():
        subprocess.run([str(strip), "--strip-debug", str(dst_so)], check=True)
    print(f"[th08] staged {dst_so} ({dst_so.stat().st_size} bytes)")


def main() -> None:
    parser = argparse.ArgumentParser(description="Stage, patch, and build TH08 Android libth08.so")
    parser.add_argument("--src", type=Path, required=True, help="Pristine th08-upstream directory")
    parser.add_argument("--stage-dir", type=Path, required=True, help="Build-tree staging directory")
    parser.add_argument("--target-dir", type=Path, help="Cargo target directory")
    parser.add_argument("--out-dir", type=Path, help="Output jniLibs directory (arm64-v8a/libth08.so)")
    parser.add_argument("--ndk", type=Path, help="Android NDK directory")
    parser.add_argument("--min-sdk", type=int, default=26, help="Android minSdk API level (default: 26)")
    parser.add_argument("--profile", default="release", help="Cargo build profile (default: release)")
    parser.add_argument("--stage-only", action="store_true", help="Only stage and patch; do not run cargo")
    args = parser.parse_args()

    sync_tree(args.src.resolve(), args.stage_dir.resolve())
    patch_staged_workspace(args.stage_dir.resolve())
    print(f"[th08] staged and patched cleanly at {args.stage_dir}")

    if args.stage_only:
        return

    if not args.target_dir or not args.out_dir or not args.ndk:
        raise SystemExit("error: --target-dir, --out-dir, and --ndk are required unless --stage-only is set")

    build_arm64(
        stage=args.stage_dir.resolve(),
        target_dir=args.target_dir.resolve(),
        out_dir=args.out_dir.resolve(),
        ndk_dir=args.ndk.resolve(),
        min_sdk=args.min_sdk,
        profile=args.profile,
    )


if __name__ == "__main__":
    main()
