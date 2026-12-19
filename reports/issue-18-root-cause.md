# #18 — Broken resolution when launching Touhou 19 in Mali-G615 MC2

**Root cause report.** Two independent defects combined into the reported
"wrong resolution / wrong render size" symptom.

## Symptom

On the reporter's device (Mali-G615 MC2) TH19 renders at the wrong size —
zoomed/cropped content instead of a correctly letterboxed picture.

## Root cause

### A. A phantom native call that never existed (no-op since v1.3.0)

`Th19GameActivity` called `nativeSetRenderResolution(...)`, but the symbol was
never exported by the native library: `git log -S nativeSetRenderResolution`
shows no native-side definition at any point in history. The call failed with an
`UnsatisfiedLinkError` that was swallowed, so the "set render resolution"
pathway has been a silent no-op since v1.3.0. Any preset/selection made through
it did nothing.

### B. The real rendering bug: viewport-cache desync in `commit()`

The TH19 renderer keeps a file-static `drawState` cache of the current GL
viewport. `commit()` (the letterbox/blit path) calls `glViewport(...)` directly
without updating that cache. The next `issue()` call compares the requested
viewport against the stale cached value, sees "already set", and skips
`glViewport` — so the 1280×960 FBO is drawn with whatever viewport was last
recorded (window-sized). The result is exactly the reported zoom/crop on
every device; the Mali mention just reflects who hit it first.

## Fix

- `commit()` now performs its blit through a staged viewport: the drawState
  viewport/capture values are updated together with the real `glViewport`, so
  the cache can never disagree with GL state (th19 engine files).
- Preset/render-size configuration is passed via `setenv` instead of the
  phantom call.
- The phantom `nativeSetRenderResolution` call was removed from
  `Th19GameActivity.java`, and the remaining native failures are logged with
  `Log.e` instead of being swallowed.

## Tests

- `native/th19_render_config_test.cpp` — extracted-math tests for the clamp /
  viewport configuration logic (registered in host CTest; `ctest` 19/19).
- `scripts/test_jni_native_contracts.py` — 17/17 JNI/native contract checks.

## Verification status

Host CTest and Python contract tests pass locally. No local Android build,
device run, or CI run was possible in this environment; the GL path was
verified by code review plus the extracted-math tests only.
