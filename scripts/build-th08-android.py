#!/usr/bin/env python3
"""
Build libth08.so for Android (arm64-v8a or armeabi-v7a) from the pristine pinned
th08-upstream submodule without modifying any files inside the submodule.

Stages a clean copy of the upstream Rust workspace into --stage-dir, applies
anchor-verified patches for org.touhou.android private storage paths and JNI
class names, compiles with Cargo + Android NDK clang using explicit 16 KiB ELF
page-size alignment, and strips debug info into --out-dir/<abi>/libth08.so.

Pass --abi armeabi-v7a to build the 32-bit ARM variant (ARMv7 Android, rustc
target armv7-linux-androideabi). The default, arm64-v8a, preserves the original
build behaviour.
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
    #    remove th08-rs's launch.cfg handoff script, disable th08-rs's reference touch
    #    overlay and unfocused port menu, and auto-load games/th08/msgothic.ttc
    #    identically to TH06 and TH07.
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
    s.touch.mode = crate::platform::touch::TouchMode::Off;
    s.pause_unfocused = false;
    if let Some(ref dir) = imported {
        let font = dir.join("msgothic.ttc");
        if font.is_file() {
            s.font = Some(font.to_string_lossy().into_owned());
        }
    }
    let game = imported;"""

    replace_exact(lib_rs, old_lib_block, new_lib_block, "android_main private storage layout")

    old_launch_once = """// The Compose launcher's settings for this start only (developer rows): `key = value` lines in
// `<internal>/launch.cfg`, applied over port.cfg and env, then deleted.
#[cfg(target_os = "android")]
fn launch_once(s: &mut settings::Settings) {
    let Some(path) = s.dirs.config.as_ref().map(|d| d.join("launch.cfg")) else {
        return;
    };
    let Ok(text) = std::fs::read_to_string(&path) else {
        return;
    };
    let _ = std::fs::remove_file(&path);
    for l in text
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
    {
        if let Some((k, v)) = l.split_once('=')
            && let Err(e) = s.set_from(settings::Origin::Cli, k.trim(), v.trim())
        {
            log::error!("launch.cfg: {l:?}: {e}");
        }
    }
}"""
    replace_exact(lib_rs, old_launch_once, "", "remove th08-rs launch_once script")

    # 2. Remove th08-rs's Android BackBridge JNI script (TH06/TH07 have no custom BackBridge).
    back_rs = stage / "src" / "platform" / "back.rs"
    old_back_rs = back_rs.read_text(encoding="utf-8")
    new_back_rs = """//! Android BackBridge removed: org.touhou.android uses only standard Activity lifecycle.

#[cfg(target_os = "android")]
pub fn bind(_window: &std::sync::Arc<winit::window::Window>) {}

pub fn callback_active() -> bool {
    false
}

pub fn take() -> u32 {
    0
}
"""
    if "org.th08.port.BackBridge" in old_back_rs or old_back_rs != new_back_rs:
        back_rs.write_text(new_back_rs, encoding="utf-8")

    # 3. Remove th08-rs's Android GestureExclusion JNI script (existed only for th08-rs touch UI).
    gestures_rs = stage / "src" / "platform" / "gestures.rs"
    old_gestures_rs = gestures_rs.read_text(encoding="utf-8")
    new_gestures_rs = """//! Android GestureExclusion removed: org.touhou.android uses the shared TouchBoardView.

pub fn set_exclusion(_: &[[i32; 4]]) {}
"""
    if "org.th08.port.GestureExclusion" in old_gestures_rs or old_gestures_rs != new_gestures_rs:
        gestures_rs.write_text(new_gestures_rs, encoding="utf-8")

    # 4. Replace th08-rs's GameImport JNI script with ONLY our shared TouchBoardView JNI bridge.
    gameimport_rs = stage / "src" / "gameimport.rs"
    old_gameimport = """#[unsafe(no_mangle)]
pub extern "system" fn Java_org_th08_port_GameImport_call<'c>(
    mut env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
    req: jni::objects::JString<'c>,
) -> jni::objects::JString<'c> {
    env.with_env(|env| -> jni::errors::Result<jni::objects::JString<'c>> {
        let r = req.try_to_string(env)?;
        jni::objects::JString::from_str(env, th08_repack::import::bridge::handle(&r))
    })
    .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}"""

    new_gameimport = """#[unsafe(no_mangle)]
pub extern "system" fn Java_org_touhou_android_Th08BoardNative_setKey<'c>(
    _env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
    key_code: jni::sys::jint,
    down: jni::sys::jint,
) {
    th08_core::input::board_set_key(key_code, down != 0);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_touhou_android_Th08BoardNative_setStick<'c>(
    _env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
    x: jni::sys::jfloat,
    y: jni::sys::jfloat,
) {
    th08_core::input::board_set_stick(x, y);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_touhou_android_Th08BoardNative_clearInput<'c>(
    _env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
) {
    th08_core::input::board_clear();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_touhou_android_Th08BoardNative_isPauseMenu<'c>(
    _env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
) -> jni::sys::jint {
    i32::from(th08_core::input::board_is_pause_menu())
}"""
    replace_exact(gameimport_rs, old_gameimport, new_gameimport, "Th08BoardNative JNI bindings")

    # 4b. Rebind th08-thcrap's Packs JNI bridge into org.touhou.android.Th08PatchNative
    # so the launcher can install English patches from https://srv.thpatch.net/ directly
    # into <saves/th08>/packs/lang_en using the engine's built-in thcrap pack builder.
    translations_rs = stage / "src" / "translations.rs"
    replace_exact(
        translations_rs,
        "pub extern \"system\" fn Java_org_th08_port_Packs_call<'c>(",
        "pub extern \"system\" fn Java_org_touhou_android_Th08PatchNative_call<'c>(",
        "Th08PatchNative JNI binding",
    )

    # 5. Add atomic shared-TouchBoard key/stick/pulse bridge in th08-core::input.
    input_rs = stage / "crates" / "th08-core" / "src" / "input.rs"
    old_input_tail = """        i.tick();
        assert_eq!((i.held, i.prev), (0, SHOT | BOMB));
    }
}"""
    new_input_tail = """        i.tick();
        assert_eq!((i.held, i.prev), (0, SHOT | BOMB));
    }
}

mod android_board {
    use super::{BOMB, DOWN, FOCUS, LEFT, PAUSE, RIGHT, SHOT, UP};
    use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU64, Ordering};

    // Android KeyEvent keycodes emitted by the shared TouchBoardView overlay.
    const KEYCODE_DPAD_UP: i32 = 19;
    const KEYCODE_DPAD_DOWN: i32 = 20;
    const KEYCODE_DPAD_LEFT: i32 = 21;
    const KEYCODE_DPAD_RIGHT: i32 = 22;
    const KEYCODE_X: i32 = 52;
    const KEYCODE_Z: i32 = 54;
    const KEYCODE_SHIFT_LEFT: i32 = 59;
    const KEYCODE_ESCAPE: i32 = 111;

    static KEYS: AtomicU16 = AtomicU16::new(0);
    static PULSE: AtomicU16 = AtomicU16::new(0);
    static STICK: AtomicU64 = AtomicU64::new(0);
    static PAUSE_MENU: AtomicBool = AtomicBool::new(false);

    const fn map_key(key_code: i32) -> u16 {
        match key_code {
            KEYCODE_DPAD_UP => UP,
            KEYCODE_DPAD_DOWN => DOWN,
            KEYCODE_DPAD_LEFT => LEFT,
            KEYCODE_DPAD_RIGHT => RIGHT,
            KEYCODE_Z => SHOT,
            KEYCODE_X => BOMB,
            KEYCODE_SHIFT_LEFT => FOCUS,
            KEYCODE_ESCAPE => PAUSE,
            _ => 0,
        }
    }

    pub fn set_key(key_code: i32, down: bool) {
        let bit = map_key(key_code);
        if bit == 0 {
            return;
        }
        if down {
            KEYS.fetch_or(bit, Ordering::AcqRel);
        } else {
            KEYS.fetch_and(!bit, Ordering::AcqRel);
        }
    }

    pub fn pulse(bit: u16) {
        if bit != 0 {
            PULSE.fetch_or(bit, Ordering::AcqRel);
        }
    }

    pub fn poll() -> u16 {
        KEYS.load(Ordering::Acquire) | PULSE.swap(0, Ordering::AcqRel)
    }

    pub fn set_stick(x: f32, y: f32) {
        if !x.is_finite() || !y.is_finite() {
            STICK.store(0, Ordering::Release);
            return;
        }
        let mag_sq = x * x + y * y;
        if mag_sq <= 1e-6 {
            STICK.store(0, Ordering::Release);
            return;
        }
        let (cx, cy) = if mag_sq > 1.0 {
            let inv = 1.0 / mag_sq.sqrt();
            (x * inv, y * inv)
        } else {
            (x, y)
        };
        let packed = (u64::from(cx.to_bits()) << 32) | u64::from(cy.to_bits());
        STICK.store(packed, Ordering::Release);
    }

    pub fn stick() -> Option<(f32, f32)> {
        let packed = STICK.load(Ordering::Acquire);
        if packed == 0 {
            return None;
        }
        let x = f32::from_bits((packed >> 32) as u32);
        let y = f32::from_bits(packed as u32);
        if !x.is_finite() || !y.is_finite() || (x == 0.0 && y == 0.0) {
            return None;
        }
        Some((x, y))
    }

    pub fn set_pause_menu(active: bool) {
        PAUSE_MENU.store(active, Ordering::Release);
    }

    pub fn is_pause_menu() -> bool {
        PAUSE_MENU.load(Ordering::Acquire)
    }

    pub fn clear() {
        KEYS.store(0, Ordering::Release);
        PULSE.store(0, Ordering::Release);
        STICK.store(0, Ordering::Release);
        PAUSE_MENU.store(false, Ordering::Release);
    }
}

pub fn board_set_key(key_code: i32, down: bool) {
    android_board::set_key(key_code, down);
}

pub fn board_pulse(bit: u16) {
    android_board::pulse(bit);
}

pub fn board_poll() -> u16 {
    android_board::poll()
}

pub fn board_set_stick(x: f32, y: f32) {
    android_board::set_stick(x, y);
}

pub fn board_stick() -> Option<(f32, f32)> {
    android_board::stick()
}

pub fn board_set_pause_menu(active: bool) {
    android_board::set_pause_menu(active);
}

pub fn board_is_pause_menu() -> bool {
    android_board::is_pause_menu()
}

pub fn board_clear() {
    android_board::clear();
}

#[cfg(test)]
mod board_tests {
    use super::*;

    #[test]
    fn board_input_roundtrip() {
        board_clear();
        assert_eq!(board_poll(), 0);
        assert_eq!(board_stick(), None);
        assert!(!board_is_pause_menu());

        board_set_key(54, true); // KEYCODE_Z -> SHOT
        board_set_key(59, true); // KEYCODE_SHIFT_LEFT -> FOCUS
        board_set_key(47, true); // KEYCODE_S -> ignored
        assert_eq!(board_poll(), SHOT | FOCUS);

        board_set_key(54, false);
        assert_eq!(board_poll(), FOCUS);

        board_pulse(PAUSE);
        assert_eq!(board_poll(), FOCUS | PAUSE);
        assert_eq!(board_poll(), FOCUS);

        board_set_stick(3.0, 4.0);
        let (sx, sy) = board_stick().expect("clamped stick");
        assert!((sx - 0.6).abs() < 1e-5);
        assert!((sy - 0.8).abs() < 1e-5);

        board_set_stick(f32::NAN, 0.5);
        assert_eq!(board_stick(), None);

        board_set_pause_menu(true);
        assert!(board_is_pause_menu());

        board_clear();
        assert_eq!(board_poll(), 0);
        assert_eq!(board_stick(), None);
        assert!(!board_is_pause_menu());
    }
}"""
    replace_exact(input_rs, old_input_tail, new_input_tail, "th08-core android_board input bridge")

    # 5b. Publish TH08 pause / game-over menu state each frame for TouchBoardView.
    game_rs = stage / "crates" / "th08-core" / "src" / "game.rs"
    old_game_calc = """        crate::effect::register_pending(self);
        self.w.frame += 1;
        f"""
    new_game_calc = """        crate::effect::register_pending(self);
        crate::input::board_set_pause_menu(self.w.game.paused != 0 || self.w.game.game_over != 0);
        self.w.frame += 1;
        f"""
    replace_exact(game_rs, old_game_calc, new_game_calc, "th08-core pause menu state publisher")

    # 6. Apply continuous analog stick vector from TouchBoardView during live non-replay play
    #    (identical smooth movement feel to TH06 and TH07).
    player_rs = stage / "crates" / "th08-core" / "src" / "player.rs"
    old_player_move = """        let (mut vx, mut vy) = match self.direction {
            1 => (0.0, -ortho),
            2 => (0.0, ortho),
            3 => (-ortho, 0.0),
            4 => (ortho, 0.0),
            5 => (-diag, -diag),
            6 => (diag, -diag),
            7 => (-diag, diag),
            8 => (diag, diag),
            _ => (0.0, 0.0),
        };"""
    new_player_move = """        let analog = if (*sys.flags & crate::gamemgr::F_REPLAY) == 0 {
            crate::input::board_stick()
        } else {
            None
        };
        const ANDROID_SPEED_BOOST: f32 = 1.15;
        let (mut vx, mut vy) = if let Some((sx, sy)) = analog {
            (sx * ortho * ANDROID_SPEED_BOOST, sy * ortho * ANDROID_SPEED_BOOST)
        } else {
            match self.direction {
                1 => (0.0, -ortho),
                2 => (0.0, ortho),
                3 => (-ortho, 0.0),
                4 => (ortho, 0.0),
                5 => (-diag, -diag),
                6 => (diag, -diag),
                7 => (-diag, diag),
                8 => (diag, diag),
                _ => (0.0, 0.0),
            }
        };"""
    replace_exact(player_rs, old_player_move, new_player_move, "player analog stick movement")

    # 7. Merge shared TouchBoard input into InputMux::poll and clear on focus loss.
    platform_rs = stage / "src" / "platform.rs"
    old_mux = """impl InputMux {
    // Focus loss stands in for a failing device read on every source (see `Keyboard::failed`).
    pub fn set_focus(&mut self, focused: bool) {
        self.keyboard.set_focus(focused);
        self.touch.set_focus(focused);
    }

    // One Input_Poll (touch pulses advance per poll). Vanilla th08 is single-player: player 1's word
    // stays 0.
    pub fn poll(&mut self) -> Words {
        let mut w = [0; MAX_PLAYERS];
        w[0] = self.keyboard.word() | self.touch.poll();
        w
    }
}"""
    new_mux = """impl InputMux {
    // Focus loss stands in for a failing device read on every source (see `Keyboard::failed`).
    pub fn set_focus(&mut self, focused: bool) {
        self.keyboard.set_focus(focused);
        self.touch.set_focus(focused);
        if !focused {
            th08_core::input::board_clear();
        }
    }

    // One Input_Poll (touch pulses advance per poll). Vanilla th08 is single-player: player 1's word
    // stays 0.
    pub fn poll(&mut self) -> Words {
        let mut w = [0; MAX_PLAYERS];
        w[0] = self.keyboard.word() | self.touch.poll() | th08_core::input::board_poll();
        w
    }
}"""
    replace_exact(platform_rs, old_mux, new_mux, "InputMux shared TouchBoard merge")

    # 8. Remove all th08-rs UI overlays (TouchOverlay, TransportOverlay) and PortMenu on Android
    #    so only TH08's own game menus and our pre-existing shared TouchBoardView exist.
    app_rs = stage / "src" / "app.rs"
    old_overlays = """                // Touch overlay: drawn by the renderer after the blit.
                if r.settings.touch.active() {
                    gfx(&mut r.ctx).overlay =
                        Some(Box::new(crate::platform::overlay::TouchOverlay::new(
                            crate::i18n::resolve(r.settings.language),
                        )));
                }
                gfx(&mut r.ctx).hud =
                    Some(Box::new(crate::platform::overlay::TransportOverlay::new(
                        crate::i18n::resolve(r.settings.language),
                    )));"""
    new_overlays = """                // th08-rs overlays (TouchOverlay, TransportOverlay) disabled on Android.
                #[cfg(not(target_os = "android"))]
                {
                    if r.settings.touch.active() {
                        gfx(&mut r.ctx).overlay =
                            Some(Box::new(crate::platform::overlay::TouchOverlay::new(
                                crate::i18n::resolve(r.settings.language),
                            )));
                    }
                    gfx(&mut r.ctx).hud =
                        Some(Box::new(crate::platform::overlay::TransportOverlay::new(
                            crate::i18n::resolve(r.settings.language),
                        )));
                }"""
    replace_exact(app_rs, old_overlays, new_overlays, "disable th08-rs overlays on Android")

    old_port_menu = """    fn open_port_menu(&mut self) {
        let Shell::Running(mut r) = std::mem::replace(&mut self.shell, Shell::Loading) else {
            return;
        };"""
    new_port_menu = """    fn open_port_menu(&mut self) {
        #[cfg(target_os = "android")]
        {
            if let Shell::Running(r) = &self.shell
                && in_stage(r)
            {
                th08_core::input::board_pulse(th08_core::input::PAUSE);
            }
            return;
        }
        #[allow(unreachable_code)]
        let Shell::Running(mut r) = std::mem::replace(&mut self.shell, Shell::Loading) else {
            return;
        };"""
    replace_exact(app_rs, old_port_menu, new_port_menu, "disable th08-rs PortMenu on Android")

    old_reattach = """        if let Shell::Running(r) = &mut self.shell {
            r.held_dirty = true;
            if in_stage(r) {
                self.open_port_menu();
            } else {
                r.pacer.resume(Instant::now());
            }
        }"""
    new_reattach = """        if let Shell::Running(r) = &mut self.shell {
            r.held_dirty = true;
            if in_stage(r) {
                #[cfg(target_os = "android")]
                {
                    th08_core::input::board_pulse(th08_core::input::PAUSE);
                    r.pacer.resume(Instant::now());
                }
                #[cfg(not(target_os = "android"))]
                self.open_port_menu();
            } else {
                r.pacer.resume(Instant::now());
            }
        }"""
    replace_exact(app_rs, old_reattach, new_reattach, "Android reattach native pause")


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


# Per-ABI toolchain configuration. The NDK clang wrapper name, Cargo target
# triple, environment variable names, and the jniLibs output directory all
# differ between ABIs; everything else (staging, patching, profiles) is shared.
ABI_CONFIG = {
    "arm64-v8a": {
        "triple": "aarch64-linux-android",
        # clang wrapper prefix inside <ndk>/toolchains/llvm/prebuilt/<host>/bin,
        # e.g. aarch64-linux-android26-clang.
        "clang_prefix": "aarch64-linux-android",
        # Component of CARGO_TARGET_<NAME>_{LINKER,RUSTFLAGS} / CC_<name>.
        "env_upper": "AARCH64_LINUX_ANDROID",
        "env_lower": "aarch64_linux_android",
    },
    "armeabi-v7a": {
        "triple": "armv7-linux-androideabi",
        "clang_prefix": "armv7a-linux-androideabi",
        "env_upper": "ARMV7_LINUX_ANDROIDEABI",
        "env_lower": "armv7_linux_androideabi",
    },
}


def build_for_abi(
    abi: str,
    stage: Path,
    target_dir: Path,
    out_dir: Path,
    ndk_dir: Path,
    min_sdk: int,
    profile: str,
) -> None:
    config = ABI_CONFIG[abi]
    triple = config["triple"]
    env_upper = config["env_upper"]
    env_lower = config["env_lower"]
    bin_dir = ndk_dir / "toolchains" / "llvm" / "prebuilt" / host_ndk_tag() / "bin"
    ext = ".cmd" if platform.system().lower() == "windows" else ""
    clang = bin_dir / f"{config['clang_prefix']}{min_sdk}-clang{ext}"
    clangxx = bin_dir / f"{config['clang_prefix']}{min_sdk}-clang++{ext}"
    ar = bin_dir / ("llvm-ar.exe" if ext else "llvm-ar")
    strip = bin_dir / ("llvm-strip.exe" if ext else "llvm-strip")

    if not clang.is_file():
        raise SystemExit(f"error: NDK clang not found at {clang}")

    env = os.environ.copy()
    env["ANDROID_NDK_HOME"] = str(ndk_dir)
    env["ANDROID_NDK_ROOT"] = str(ndk_dir)
    env[f"CC_{env_lower}"] = str(clang)
    env[f"CXX_{env_lower}"] = str(clangxx)
    env[f"AR_{env_lower}"] = str(ar)
    env[f"CARGO_TARGET_{env_upper}_LINKER"] = str(clang)
    env["CARGO_TARGET_DIR"] = str(target_dir)

    # Guarantee 16 KiB ELF PT_LOAD alignment for Android 15+ devices and scripts/check-apk.sh.
    rustflags_name = f"CARGO_TARGET_{env_upper}_RUSTFLAGS"
    existing_flags = env.get(rustflags_name, "").strip()
    page_flag = "-C link-arg=-Wl,-z,max-page-size=16384"
    if page_flag not in existing_flags:
        env[rustflags_name] = (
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

    abi_out = out_dir / abi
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
    parser.add_argument("--out-dir", type=Path, help="Output jniLibs directory (<abi>/libth08.so)")
    parser.add_argument("--ndk", type=Path, help="Android NDK directory")
    parser.add_argument("--min-sdk", type=int, default=26, help="Android minSdk API level (default: 26)")
    parser.add_argument("--profile", default="release", help="Cargo build profile (default: release)")
    parser.add_argument("--abi", choices=sorted(ABI_CONFIG), default="arm64-v8a",
                        help="Target ABI (default: arm64-v8a, the historical behaviour)")
    parser.add_argument("--stage-only", action="store_true", help="Only stage and patch; do not run cargo")
    args = parser.parse_args()

    sync_tree(args.src.resolve(), args.stage_dir.resolve())
    patch_staged_workspace(args.stage_dir.resolve())
    print(f"[th08] staged and patched cleanly at {args.stage_dir}")

    if args.stage_only:
        return

    if not args.target_dir or not args.out_dir or not args.ndk:
        raise SystemExit("error: --target-dir, --out-dir, and --ndk are required unless --stage-only is set")

    build_for_abi(
        abi=args.abi,
        stage=args.stage_dir.resolve(),
        target_dir=args.target_dir.resolve(),
        out_dir=args.out_dir.resolve(),
        ndk_dir=args.ndk.resolve(),
        min_sdk=args.min_sdk,
        profile=args.profile,
    )


if __name__ == "__main__":
    main()
