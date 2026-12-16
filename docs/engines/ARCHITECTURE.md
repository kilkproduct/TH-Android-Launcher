# The launcher's independent Rust engines

The launcher shows Touhou 06–20. Most titles are played through their original engine
or through a C/C++ port; three titles — **TH07.5 (Immaterial and Missing Power)**,
**TH19 (Unfinished Dream of All Living Ghost)** and **TH20 (Fossilized Wonders)** — are
played by engines written for this repository in Rust.

Those engines are not emulators and not ports. They implement the title's rules from the
documented mechanics, and they run on the **player's own copy of the game**: the archives,
soundtracks and font the launcher's importer copies into app storage are read at runtime by
`tha-data` (see `GAME_DATA_FORMATS.md`). No game data is bundled — the APK ships none and
the repository contains none, which is both the licensing answer and the only honest one.

What the data layer does and does not reach today:

* **read and used**: the v75 and `THA1` containers, per-entry transforms, LZSS, PNG images,
  RIFF WAVs with `smpl` loops, and the music (`thbgm.dat`+`thbgm.fmt` for TH19/TH20, the
  `th075bgm.dat` WAV archive for TH07.5) which is now the engines' own music source;
* **required**: an engine refuses to start without the game archive, names the missing
  files, and exits with code 3 instead of substituting generated content. The soundtrack is
  reported but optional: without it the engine runs silently and says so;
* **not yet**: `.anm` animations, `.ecl`/`.msg`/`.std` scripts and spell-card tables. Those
  remain the engines' own data, tuned to the documented rules and labelled as such in each
  title's document. They are not stubbed with a fake parser.

## What exists

| crate | library | title | tests |
|---|---|---|---|
| `tha-core` | — (rlib) | shared engine support: input, canvas, audio (mixer + imported music), save, config | 109 |
| `tha-platform` | — (rlib) | SDL2 host: window, texture, audio device, 60 Hz loop, the imported soundtrack | 16 |
| `tha-data` | — (rlib) | the player's game files: containers, LZSS, PNG, WAV, music, manifests, diagnostic reports, `.sht` shot tables | 106 |
| `tha-th075` | `libtha075.so` | TH07.5 — 2D fighting game | 103 |
| `tha-th19` | `libtha19.so` | TH19 — versus danmaku, with beast-spirit taming and launcher-to-launcher multiplayer | 150 |
| `tha-th20` | `libtha20.so` | TH20 — six-stage danmaku run with the game's own bomb, stone and shot-table rules, spell cards, and the player's own sprites | 124 |

All of it lives in `android/app/src/main/rust/tha-engines`, is **std-only** (no crates
from crates.io, so an offline build works), and is licensed GPL-3.0-or-later like the
rest of the repository.

## Layers

```
┌──────────────────────────────────────────────────────────────┐
│ launcher (Kotlin, Compose)                                   │
│   MainActivity → RustEngineActivity (one per title)          │
└───────────────┬──────────────────────────────────────────────┘
                │ System.loadLibrary("tha19")   getMainFunction() = "SDL_main"
┌───────────────▼──────────────────────────────────────────────┐
│ org.libsdl.app.sdl2 (Java glue bundled with the app)         │
│   nativeRunMain(library, function, arguments)                │
└───────────────┬──────────────────────────────────────────────┘
                │ JNI, on the SDL thread
┌───────────────▼──────────────────────────────────────────────┐
│ engine cdylib: #[no_mangle] extern "C" fn SDL_main           │
│   android.rs → host::run(Engine, HostConfig)                 │
├──────────────────────────────────────────────────────────────┤
│ tha-platform: dlopen/dlsym SDL2, window, texture, audio      │
│   fixed 60 Hz loop, lifecycle events, pause mapping          │
├──────────────────────────────────────────────────────────────┤
│ tha-core: InputState/KeyMap, Canvas, Mixer, Config, saves    │
├──────────────────────────────────────────────────────────────┤
│ game crate: simulation, renderer, HUD, menus                 │
└──────────────────────────────────────────────────────────────┘
```

### Why SDL2 is loaded at runtime

The engines do not link against SDL2 at build time. `tha-platform` resolves the symbols
it needs with `dlopen`/`dlsym`, which means:

* the Android build only needs Cargo and the NDK's linker, not the SDL2 headers or
  static libraries, so the engines build in the same pass as everything else;
* a build where SDL2 is missing produces a readable error in the log instead of a
  dynamic-link failure that Android reports as "library not found";
* the same crate also builds for the host, so the simulation can be tested without a
  device.

### Threading and lifecycle

Each engine runs on the thread SDL creates for `SDL_main`. Nothing in the game loop
blocks: input is polled, one simulation step runs, one frame is drawn, audio is queued.
`on_pause`/`on_resume` map to SDL's background events and to the Activity's lifecycle,
and every engine freezes its simulation while paused — a run is never advanced by time
spent in the background.

`RustEngineActivity` runs in its own `:rust` process, so a crash in an engine cannot
take the launcher's library screen with it, and two titles never share SDL's global
state.

### Testability

The whole simulation is a library. `cargo test` runs the engines against synthetic
input with no window, no audio device and no device at all; the host loop, SDL calls and
the JNI boundary are the only parts that need hardware. That is why the test counts
above are possible on a machine with no Android SDK.

## Adding an engine

1. Add a crate to the workspace with `[lib] name = "tha<id>"`, `crate-type = ["cdylib",
   "rlib"]`, depending on `tha-core` and `tha-platform`.
2. Implement `tha_core::game::Game` (`step`, `render`, `audio`, `canvas_size`,
   `key_maps`, plus the optional lifecycle hooks).
3. Copy the shape of an existing `android.rs` for the entry point: it parses `--root`,
   `--seed`, resolves the files directory, sets up logging, and calls `host::run`.
4. Add the engine to `scripts/build-rust-engines.py`'s `ENGINES` table (crate name →
   library name); the Gradle tasks drive that script, so nothing else changes.
5. Add the title to `RustEngineActivity`'s enum and branch to it from `MainActivity`.
6. Write the rules documentation next to the other engines in this directory, and say
   in it which numbers are documented and which are this repository's tuning.

## Verification status

Verified in this repository, on the host:

* `cargo test` for all five crates (608 tests across the workspace at the time of
  writing, plus two `#[ignore]`d profiling harnesses that print the cost of a frame
  rather than asserting a timing);
* `cargo build --release` for each engine, producing a `.so` that exports `SDL_main`
  (`nm -D` is the check);
* `cargo check --target aarch64-linux-android` for the whole workspace, using the
  Android standard library from the Rust 1.88.0 distribution.

**Not verified here:** nothing in this directory has been run on a device or an
emulator. There is no Android SDK, NDK, JDK or Gradle in the environment this was
written in, so the Gradle wiring (`buildRustEngines*` → `merge*JniLibFolders`), the
Kotlin `RustEngineActivity`, and the packaged APK are unverified end to end. Treat them
as reviewed-but-untested until someone builds the APK and plays a round.
