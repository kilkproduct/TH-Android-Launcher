# ADR-0001: Keep the Android host arm64-only; do not mask TH06's 32-bit assumptions

- **Status:** Accepted for Phase 1 foundation; engine integration blocked pending a genuine ARM64 port.
- **Date:** 2026-11-28.

## Context

The Android host and SAF importer need a supported 64-bit Android target. The primary candidate is `CNTianQi233/th06-sdl2` at `01642ba2690a6ab559e29268f5e1c1ed322e9e82`. Its CMake forces `-m32` on GCC/Clang and documents 4-byte pointer/layout dependence. Some fixed-width on-disk/network structures are already explicitly asserted, while other runtime objects and offset/pointer paths require tracing. The candidate Android build also points to missing SDL source directories and is not reproducible from that checkout alone.

## Decision

Keep the application ABI filter `arm64-v8a` only. Implement only Android-owned import/validation foundation until the TH06 source's schemas and runtime pointer assumptions have been audited and corrected. Never remove assertions just to get a build, truncate pointers, reinterpret untrusted file offsets as pointers, or add a 32-bit ABI as a bypass. Do not ship a fake game, title-only stub, or advertise the importable data as playable. Dependency versions for the complete SDL/game target remain unselected until a reproducible, license-audited integration is prepared.

## Consequences

- The present APK (if CI succeeds) is infrastructure only and must keep Play disabled.
- The import validator is a preflight check and not an engine.
- Later work must provide a field-by-field layout inventory, checked fixed-width serialization, ARM64 builds/tests, and source-compatible layout assertions before selecting SDL2/SDL_image/SDL_mixer versions.
- A successful app build or shell launch cannot satisfy the playable acceptance gate.
