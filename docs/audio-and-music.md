# Music and sound-effects source findings

**Evidence type:** source inspection only. No game data was imported and no Android playback has been tested. Do not interpret these notes as Gate C or D acceptance.

## TH06

The inspected `CNTianQi233/th06-sdl2` snapshot (`01642ba2690a6ab559e29268f5e1c1ed322e9e82`) has a `SoundPlayer` that loads many SFX from `data/wav/*.wav` using `Mix_LoadWAV_RW` (see `src/SoundPlayer.cpp`). Its BGM path reads `bgm/th06_01.wav` to choose WAV mode, derives matching `.pos` loop metadata, then streams music; when WAV data is not found it falls back to a MIDI configuration path. The same source has MIDI-output code, but existence of that code does not prove a working Android synthesizer/device route. Current TH06 importer validates the title's required PBG3 archive set; it does not test or provision optional BGM/SFX playback. A full candidate acceptance test must use a legal user install, confirm actual audio paths and loop metadata for its supported version, and verify BGM/SFX output, focus loss/resume, mute/settings, and any MIDI fallback on target hardware.

### Additional TH06 portable-branch lead

The separately inspected `GensokyoClub/th06` `portable` branch (`1c8ad17d8169ad955c56ee4fb52f86b6f0152e08`) uses an SDL2 playback device and a native `SoundPlayer` with asynchronous BGM handling, loop boundaries and `.pos` metadata; its SFX sources are WAV files. MIDI is compiled through platform-specific ALSA, WinMM or CoreAudio implementations, while the generic fallback build explicitly has no MIDI support. The branch README targets C++20/SDL2 with GLES2 and describes desktop platforms; no Android host/build was found. The repository is GPL-3.0, which must be evaluated before combining it with this app. This is a more portable source lead than the legacy Windows-only default branch, but it remains an unselected candidate and has no Android playback evidence.

## TH07

The pinned `some100/th07` source (`7f16bd47c81abb3d10865022dcb722cd3e2cfb08`) uses `miniaudio` in `src/SoundPlayer.cpp`, initializes a stereo 44.1 kHz floating-point playback device, and reads title-specific BGM entries and format/loop information from `thbgm.dat`. SFX file paths are WAV names under `data/wav/` (source table near the top of `SoundPlayer.cpp`). `src/MidiOutput.hpp` explicitly says MIDI output is basically unimplemented/stubbed, so MIDI is not an acceptable assumed fallback.

## TH08

The pinned `kauri-off/th08-rs` engine (`7eb235211e71de8d48906908195bfd66ca75068d`, `crates/th08-audio`) uses `cpal` 0.18.2 with the `realtime` feature on Android (AAudio LowLatency) and a dedicated streaming mixer:

- **BGM:** Reads loop offsets and track tables from `thbgm.fmt` inside `th08.dat` (or `th08.pak`), and streams stereo 44.1 kHz PCM blocks from user-imported `thbgm.dat` (`ZWAV` v1, format `0x800`) or Ogg Vorbis blocks from repacked `thbgm.pak` via `lewton`. Music is optional; when absent, the engine starts cleanly without BGM while keeping SFX active.
- **SFX:** Decodes `se_*.wav` sound effects directly from `th08.dat` / `th08.pak` via `hound`.
- **MIDI fallback:** Optional `rustysynth` SoundFont playback when configured.
- **Lifecycle & focus:** `Th08GameActivity` requests Android `AudioManager` focus (`AUDIOFOCUS_GAIN` with `USAGE_GAME`) on resume and abandons it on pause/destroy; inside `libth08.so`, `WindowEvent::Focused(false)` and Android `Suspended` immediately hold/pause audio and resume cleanly on foreground return. Physical-device listening verification with retail TH08 data remains pending.

## Audio systems in cross-title candidates (source/README inspection only)

These are candidate-engine designs, not evidence that they work in this Android app. Preserve title-specific audio/data semantics rather than choosing a shared mixer prematurely:

| Candidate | Reported audio path | Portability/reuse priority |
|---|---|---|
| TH09 C++ reconstruction / Switch port | `src/AudioDevice.*` and `src/BgmStream.*`; miniaudio mixer, BGM streamed from user `thbgm.dat` with original PCM/loop points; game SFX are separate engine events. | Strong source-level porting lead because the port already has SDL/GLES and separates BGM stream from engine SFX; Android backend, focus, route, transitions, and device output still need implementation/verification. |
| TH12 Switch port | `src/Audio.*`, `src/BgmStream.*`, `core/game/SoundQueue.*`; miniaudio mixer and streamed `thbgm.dat` with original loop points; README reports music read-ahead. | Potentially adaptable; maintain its game event queue and BGM worker/lifecycle as one engine subsystem. No Android output evidence. |
| TH13 SDL3/Emscripten source | SDL audio device plus game `SoundEffects`; repository includes audio device/music tests and an immediate-SFX routing test. | Strongly inspectable C++ audio seam; tests establish only the tested source behavior/tool target, not Android audio routing or physical listening. Keep SDL3 callbacks and game semantics isolated. |
| TH15 Switch port | `src/AudioDevice.*` / `src/BgmStream.*`; miniaudio mixer, BGM streamed with original PCM/loop points; game SFX definitions in engine. | Adaptable source lead; no Android lifecycle/focus or device listening evidence. |
| TH16 Linux port | DirectSound compatibility implemented over SDL; source includes mixer tests. README explicitly limits audio checks to SDL dummy/disk drivers and says real-device listening is untested. | Desktop compatibility layer, not an Android backend; needs GLES/Android port and device verification. |
| TH17 Switch port | `src/BgmStream.*` and miniaudio config; README describes original-loop-point BGM and SFX. | Reusable only as a title-scoped subsystem after Android backend, data parsing, and lifecycle review. |
| TH19 Rust reconstruction | `th19/src/audio.rs` exists, but project README marks BGM/SFX playback incomplete. | Reject as an audio-ready engine; implementation is not established. |
| TH20 Switch port | README reports streaming BGM from user `thbgm.dat` with source loop points; native frontend adapts WebAudio/WASM runtime. | Audio-specific source and backend coupling need careful inspection; not an Android-ready audio stack. |

### Audio implementation priority

1. For an already integrated title, verify its existing subsystem first instead of replacing it: TH07's miniaudio BGM/loop implementation and separate WAV SFX path; TH06's mixer/WAV and optional MIDI path only if a TH06 engine is selected.
2. If evaluating a new title, trace that title's own SFX event queue, BGM formats/loop data, pause transitions, and teardown together. Prefer a maintainable per-title SDL/miniaudio implementation with user-data-only inputs; do not transplant a different game's track semantics or assume MIDI is a working fallback.
3. Only after Android build and device tests, verify title/menu/gameplay tracks, loop seams and stage transitions, representative SFX, volume groups, pause/resume, focus loss/regain, output route changes, missing/corrupt files, background/foreground, activity recreation, and complete engine shutdown/relaunch.

No candidate source or README claim above passes Android audio acceptance. Audio correctness must be independently evaluated alongside gameplay and license review.

## Device scenarios required

Use legally obtained user-owned data only. Record device model, Android version, exact game/data version, installed build hash, chosen track and SFX. At minimum test: title/menu BGM, in-game BGM and loop/seam behavior, representative SFX, master/music/effect levels, Bluetooth/wired/speaker route changes, interruption/phone call, audio focus loss and regain, pause/resume, activity exit/relaunch, missing/corrupt BGM entry behavior, and any MIDI mode separately. Capture expected-versus-observed behavior and logs; do not publish data files or copyrighted recordings.

**Current result:** no TH06 or TH07 music/SFX runtime scenario has been executed in this collection. TH06 has no integrated engine; TH07 device audio remains unverified.
