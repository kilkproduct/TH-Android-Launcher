# Third-Party Licenses & Notices

This directory preserves upstream copyright and license notices for third-party
native libraries and upstream engine components integrated into
`TH-Android-Launcher` (overall project license: **GPL-3.0-only**, compatible with
all permissive/weak-copyleft notices listed below).

See also `licenses/THIRD_PARTY_NOTICES.md` and `licenses/dependencies.json` for
the complete inventory covering TH06, TH07, TH08, and TH09.

## TH09 Native Integration Components

| Component | Upstream / Source | License | GPL-3.0 Compatibility | Shipped in Android APK? | Notice File |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `th09-upstream` core C++ engine & shared SDL renderer | `https://github.com/Ritosa2333/th09` (`e1d44cf4a7eb13eecfacfed5120f112b058d8e7c`, `@SteinsGateON`) | MIT (declared in root `README.md`) | Compatible | Yes (`libth09.so`) | `th09-upstream-MIT.txt` |
| TH08-derived archive/resource codec reference | KSS (`th09_web/cpp/licenses/th08-reference-MIT.txt`) | MIT | Compatible | Yes (compiled inside `libth09.so`) | `th08-codec-reference-MIT.txt` |
| `miniaudio` (`portable/sdl/third_party/miniaudio.h`) | David Reid | MIT-0 / Public Domain (dual) | Compatible | Yes (compiled inside `libth09.so`) | `miniaudio-MIT-or-PD.txt` |
| `stb_image` (`portable/sdl/third_party/stb_image.h`) | Sean Barrett | MIT / Public Domain (dual) | Compatible | Yes (compiled inside `libth09.so`) | `stb_image-MIT-or-PD.txt` |
| `stb_vorbis` (`portable/sdl/third_party/stb_vorbis.h`) | Sean Barrett | MIT / Public Domain (dual) | Compatible | Yes (compiled inside `libth09.so`) | `stb_vorbis-MIT-or-PD.txt` |
| `SDL3` | Simple DirectMedia Layer (`libsdl-org/SDL`) | zlib | Compatible | Yes (`libSDL3.so`, shared with TH07) | `SDL3-zlib.txt` |
| `SDL3_ttf` | `libsdl-org/SDL_ttf` | zlib | Compatible | Yes (`libSDL3_ttf.so`, shared with TH07) | `SDL3_ttf-zlib.txt` |
| `FreeType` | FreeType Project | FreeType License (FTL) / GPL-2.0+ | Compatible | Yes (linked in `libSDL3_ttf.so`) | `FreeType-FTL.txt` |

## Upstream Subdirectories Explicitly Excluded From Android Builds

- `th09_web/launcher/` (browser launcher/packaging scripts; carries GPL-3.0 `LICENSE` — not built or bundled).
- `th09_web/sdl-runtime/` and `th09_web/scripts/` (browser JS/WebAssembly loader and Node.js `ws` relay server — not built or bundled).
- `th09_web/reference/` and Emscripten SDK metadata (`tools/`) — development/web-only; not built or bundled.
