# TH06 port notes

**Implementation state:** the real engine is integrated and builds for
`arm64-v8a`. **Device acceptance has not happened** — no launch, gameplay, or
audio verification on a physical device is recorded. Treat build success as
build success, not as a playable game.

## What runs

The app now builds the actual Scarlet Devil Devil engine:
[`GensokyoClub/th06`](https://github.com/GensokyoClub/th06) branch `portable`,
pinned at `1c8ad17d8169ad955c56ee4fb52f86b6f0152e08`, in
`android/app/src/main/cpp/th06-upstream`. That is the decompilation's own
cross-platform fork, so gameplay comes from the game's ECL scripts and ANM
sprites read out of the user's imported PBG3 archives — not from anything
written for this app.

| Piece | Location | Status |
|---|---|---|
| Engine (ECL, ANM, gameplay, render) | `th06-upstream` submodule | Upstream, unmodified |
| Android storage layer | `th06_android_storage.cpp` | Written here; 9 host checks pass |
| `Embeds.hpp` shader header | generated at configure time | Matches premake's output |
| SDL2/SDL2_image/SDL2_ttf/FreeType | pinned submodules | Built from source |
| SDL2 Java glue under `org.libsdl.app.sdl2` | `java/org/libsdl/app/sdl2/` | Repackaged (see below) |
| Import / PBG3 validation | `Th06ImportRules.kt`, `pbg3_validator.cpp` | Unchanged |

## Why the earlier "engine" was replaced

A previous revision shipped `th06/sim.cpp` and `renderer.cpp` and called it a
TH06 engine. It drew the game from `SDL_RenderFillRect` rectangles and a
triangle ship, invented its own danmaku and stages, and used the archives only
for an FNV fingerprint and an entry-name label. A user who imported real data
saw circles. That code is deleted; this engine replaces it.

## 64-bit viability, as measured rather than assumed

- All 43 engine translation units compile as C++20 for x86_64, and the whole
  engine links with `-Wl,--no-undefined`, which is the constraint Android
  enforces and glibc hosts do not.
- The engine's on-disk and runtime structures are already pointer-size
  independent; the earlier concern about 4-byte pointers applied to
  `CNTianQi233/th06-sdl2`, not to this fork. The only `long` in the file layer
  is `FileAbstraction::GetSize`'s `ftell` result, and `long` is 64-bit under
  LP64 on arm64 as well.
- CI builds the arm64 APK and the APK check confirms `libth06main.so` is
  packaged.

## Android plumbing the fork does not ship

1. **Storage.** Android has no writable working directory, so
   `th06_android_storage.cpp` implements the four `FileSystem` entry points:
   reads resolve under the imported data root, writes under the private save
   root, and absolute paths or subdirectory escapes are refused. The fork's
   `FileSystem.cpp` is excluded to avoid duplicate symbols.
2. **Shaders.** premake embeds `ff.vert`/`ff.frag`; Android has no premake, so
   `th06_gen_embeds.cmake` generates the same `static char` arrays. The element
   type matters: `unsigned char` fails to compile in the GLES backend.
3. **SDL2 package collision.** SDL2's JNI hard-codes `org/libsdl/app/*`, which
   SDL3's glue already occupies for TH07. The build compiles SDL2 from a
   configure-time copy whose `SDL_android.c` names `org/libsdl/app/sdl2/*`,
   matching the relocated Java files. The pinned submodule stays pristine.
4. **FreeType collision.** Both SDL_ttf stacks vendor FreeType, and CMake target
   names are global, so the second `add_subdirectory()` collided on `freetype`.
   The build-tree copy of SDL2_ttf reuses the FreeType TH07 already builds.
5. **Library name.** TH07's target is literally named `main`. TH06's engine is
   `th06main`, so both can exist; `Th06GameActivity` lists it last so
   `SDLActivity.getMainSharedObject()` resolves the engine, whose entry point is
   exported as `SDL_main`.
6. **FixedFunctionGL.** Compiled even though a GLES2 context cannot run its
   GL 1.x path, because `GameWindow.cpp` takes its address for the backend
   table and omitting it leaves an undefined symbol. WebGL (GLES2) is first in
   the backend list, so it is never selected on Android.

## Licence consequence

This engine is **GPL-3.0**, and it is linked into the shipped APK. Publishing a
binary built from this tree obliges the distributor to convey the complete
corresponding source under GPL-3.0. See `licenses/THIRD_PARTY_NOTICES.md`.

## Runtime file requirements

`src/i18n.tpl` selects language-specific archive names, and
`Supervisor.cpp`, `GameManager.cpp`, `MainMenu.cpp` and `Ending.cpp` load six
roles. The importer validates all six at the selected root and requires PBG3
structure plus the `ver0102.dat` entry (`GAME_VERSION` is `0x102`):

| Role | Japanese | English |
|---|---|---|
| CM | `紅魔郷CM.dat` | `KOUMAKYO_CM.dat` |
| ED | `紅魔郷ED.DAT` | `KOUMAKYO_ED.dat` |
| IN | `紅魔郷IN.dat` | `KOUMAKYO_IN.dat` |
| MD | `紅魔郷MD.dat` | `KOUMAKYO_MD.dat` |
| ST | `紅魔郷ST.dat` | `KOUMAKYO_ST.dat` |
| TL | `紅魔郷TL.dat` | `KOUMAKYO_TL.dat` |

## Still open

- **Nothing is verified on a device.** Launch, touch input, audio, pause/resume
  and a full route all remain unproven.
- Touch mapping onto the engine's button model is not calibrated; the engine has
  no Android input code.
- Audio uses the fork's default MIDI path with an Android stub; music playback is
  unverified and may be silent.
- 16 KiB page alignment is applied to the engine link; the APK check asserts it.
