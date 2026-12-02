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
| Android storage layer | `th06_android_storage.cpp` | Written here; 36 host checks pass |
| `Embeds.hpp` shader header | generated at configure time | Matches premake's output |
| SDL2/SDL2_image/SDL2_ttf/FreeType | pinned submodules | Built from source |
| SDL2 Java glue under `org.libsdl.app.sdl2` | `java/org/libsdl/app/sdl2/` | Repackaged (see below) |
| Import / PBG3 validation | `Th06ImportRules.kt`, `pbg3_validator.cpp` | Unchanged |
| Display mapping | `th06_android_viewport.*` | Written here; host-tested |
| On-screen controls | `TouchBoard.kt`, `TouchBoardView.kt` | Written here; host-tested |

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

   The adapter is not enough on its own. Two places in the engine open a file
   with its bare name and never reach `FileSystem`, and on Android the process
   working directory is `/`, so both failed at startup:

   - `TextHelper::CreateTextBuffer` calls `TTF_OpenFont("msgothic.ttc", 10)`.
     When that fails the engine calls `Fatal()` and returns from `main()`, so the
     activity closed with no game and no message — the reported "Play just
     exits".
   - `SoundPlayer::LoadWav` calls `SDL_RWFromFile("bgm/th06_*.wav")`.

   Both are fixed by a configure-time patch that rewrites *copies* of
   `TextHelper.cpp` and `SoundPlayer.cpp` (the pinned submodule stays pristine)
   to resolve the path through `FileSystem::ResolveDataPath`. Configuration fails
   if either anchor moves.

2. **Failure visibility.** Every unrecoverable startup failure ends in
   `GameErrorContext::Fatal`, which upstream only writes to `log.txt` — a file
   nothing on Android shows — before `main()` returns. A third configure-time
   patch records the first fatal line so `Th06GameActivity` can hand it to the
   launcher, which displays it. A missing required file is recorded separately
   and by name.

3. **Shaders.** premake embeds `ff.vert`/`ff.frag`; Android has no premake, so
   `th06_gen_embeds.cmake` generates the same `static char` arrays. The element
   type matters: `unsigned char` fails to compile in the GLES backend.
4. **SDL2 package collision.** SDL2's JNI hard-codes `org/libsdl/app/*`, which
   SDL3's glue already occupies for TH07. The build compiles SDL2 from a
   configure-time copy whose `SDL_android.c` names `org/libsdl/app/sdl2/*`,
   matching the relocated Java files. The pinned submodule stays pristine.
5. **FreeType collision.** Both SDL_ttf stacks vendor FreeType, and CMake target
   names are global, so the second `add_subdirectory()` collided on `freetype`.
   The build-tree copy of SDL2_ttf reuses the FreeType TH07 already builds.
6. **Library name.** TH07's target is literally named `main`. TH06's engine is
   `th06main`, so both can exist; `Th06GameActivity` lists it last so
   `SDLActivity.getMainSharedObject()` resolves the engine, whose entry point is
   exported as `SDL_main`.
7. **FixedFunctionGL.** Compiled even though a GLES2 context cannot run its
   GL 1.x path, because `GameWindow.cpp` takes its address for the backend
   table and omitting it leaves an undefined symbol. WebGL (GLES2) is first in
   the backend list, so it is never selected on Android.

## Why the game appeared in the corner of the screen

A device report showed a correctly drawn, correctly paced 640x480 image in the
bottom-left corner of a 2412x1080 phone. Two facts in the pinned sources combine
to do that, and neither is a bug on its own:

- `GameWindow.hpp` hard-codes `GAME_WINDOW_WIDTH/HEIGHT` as 640x480 and only uses
  the "real" size for the letterbox arithmetic, defaulting it to the same value.
  The scale macros are therefore 1, and `ZunViewport::Set()` calls
  `glViewport(0, 0, 640, 480)` for the full-screen viewport on every frame.
- SDL2's Android video driver ignores the size passed to `SDL_CreateWindow` and
  sizes the window to the real surface (`SDL_androidwindow.c`: `window->w =
  Android_SurfaceWidth`), so the framebuffer is the whole screen.

The engine already contains the letterbox maths (`VIEWPORT_WIDTH`, `VIEWPORT_OFF_X`
and the scale macros), but with a 640x480 "real" size it is the identity, so the
game is drawn into the corner of a much larger framebuffer.

`th06_android_viewport.hpp` maps the engine's fixed 640x480 rectangle onto the
largest centred 4:3 area of the drawable and leaves the rest black. It is pure
arithmetic and host-tested (`th06_android_viewport_test`), including that the
result never escapes the drawable at any size, that engine-space bands tile the
mapped area without seams, and that a native 640x480 drawable is an exact
identity.

Only one engine function needed patching: every viewport in the engine reaches GL
through `g_GfxBackend->SetViewport`, so the configure-time patch rewrites
`WebGL::SetViewport` (and the `GetViewport`/`ReadPixels`/`SwapBuffers`/`Clear`
calls beside it). `WIDTH_RESOLUTION_SCALE` is deliberately *not* changed:
`AnmManager::TakeScreenshot` allocates its readback buffer from it, so raising the
scale would overrun that buffer. Every patch fails configuration if its anchor
moves, and the patched file is compiled by the Android build itself, so a patch
that stopped compiling against the pinned sources would fail CI rather than reach
a device.

Two consequences of the patched file being a *copy* in the build tree, both of
which cost a failed CI run to learn:

- The copy sits in a directory of its own, holding no headers. Its includes --
  `WebGL.hpp` and the rest -- must reach the originals in `src/graphics`, which is
  on the include path. Copying those headers beside it would give each of them a
  second path, and `#pragma once` identifies a file by path: the copy of
  `GfxInterface.hpp` reached through `WebGL.hpp` and the original reached through
  `GameWindow.hpp` would both be included and `DepthFunc` would be defined twice.
- A quoted include of a header that lives only in this app, such as
  `th06_android_viewport_api.hpp`, cannot rely on the include path: it is not added
  for that file. The header is linked in next to the copy instead.

The GL side is `th06_android_viewport.cpp`. The scissor it sets for the 4:3 area
applies to the engine's own `glClear` as well, so that clear is confined to the
letterboxed rectangle; the bars are therefore repainted on every frame in
`SwapBuffers`, as two narrow scissored strips. Painting them once and relying on
them to persist leaves the bars showing whatever the first frame put there.

## Why the game sat on the title screen and played the demo

`main.cpp`'s event loop handles `SDL_QUIT` and nothing else (`SDL_Keyboard` is
*outside* the loop, so this is not event-driven input either). The engine's only
input path is `Controller::GetInput`, which polls `SDL_GetKeyboardState()` and,
if one is open, a game controller. There is no touch or mouse handling anywhere in
the engine; the `SDL_MOUSEBUTTONDOWN` code in `src/Config/` belongs to a desktop
configuration utility this app does not build.

On a phone nothing therefore ever set a button: the title screen's attract demo
played forever and Play could not start a game.

`TouchBoard.kt` and `TouchBoardView.kt` add an on-screen d-pad, A/B/FOCUS/PAUSE
and deliver them through SDL's own Java glue (`SDLActivity.onNativeKeyDown/Up`),
which is what `SDL_GetKeyboardState` reads. Keyboard rather than a synthetic
controller for one reason: the engine's keyboard mapping is a bitmask, so Return
can mean `TH_BUTTON_ENTER` (title screen) *and* Z can mean `TH_BUTTON_SHOOT`,
while a controller button can only be one action. SDL2 applies an injected key to
the keyboard state whether or not the window has focus, which is what the engine
polls. The control geometry is host-tested (no overlap on any supported aspect
ratio, the centre of the screen left clear, two fingers holding two controls).

## Licence consequence

This engine is **GPL-3.0**, and it is linked into the shipped APK. Publishing a
binary built from this tree obliges the distributor to convey the complete
corresponding source under GPL-3.0. See `licenses/THIRD_PARTY_NOTICES.md`.

## Runtime file requirements

One folder is selected and everything needed is copied out of it. Six archives
are required; music is taken when present and never blocks Play. `Supervisor.cpp`,
`GameManager.cpp`, `MainMenu.cpp` and `Ending.cpp` load the six roles, and the
importer accepts any file whose name ends in the role suffix, so the Japanese,
English and `th06e_`-style re-releases all work:

| Role | Japanese | English |
|---|---|---|
| CM | `紅魔郷CM.dat` | `KOUMAKYO_CM.dat` |
| ED | `紅魔郷ED.DAT` | `KOUMAKYO_ED.dat` |
| IN | `紅魔郷IN.dat` | `KOUMAKYO_IN.dat` |
| MD | `紅魔郷MD.dat` | `KOUMAKYO_MD.dat` |
| ST | `紅魔郷ST.dat` | `KOUMAKYO_ST.dat` |
| TL | `紅魔郷TL.dat` | `KOUMAKYO_TL.dat` |

The music archive `thbgm.dat` is optional (`IsRequiredResource` ignores
`thbgm*`). `msgothic.ttc` is a different case: the engine really cannot draw
without it, but Windows keeps it in `C:\Windows\Fonts` rather than beside the
game, so requiring it would refuse most real folders. It is copied when it is in
the folder and the import says so when it is not; the launch-failure screen
covers the rest.

## Still open

- **Nothing is verified on a device.** The font, fatal-message, viewport and input
  fixes were validated by replaying the configure-time patches, compiling the
  patched sources, and running the host tests, not by launching the game on a
  phone. Launch, the mapped display, touch input, audio, pause/resume and a full
  route all remain unproven until someone plays it.
- The touch layout is a first calibration. It is tested for overlap and reach on
  every supported aspect ratio, but whether the buttons are comfortable under a
  thumb, and how they should be resized or repositioned, needs a device session.
- The on-screen board is always visible. A hide option, and an opacity setting,
  are not implemented.
- Audio uses the fork's default MIDI path with an Android stub; music playback is
  unverified and may be silent.
- 16 KiB page alignment is applied to the engine link; the APK check asserts it.
