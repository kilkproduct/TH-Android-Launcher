# #23 — Touhou 20: choppy/stuttering audio (incl. gameplay) on Mali-G615 MC2

**Root cause report.** Two coupled problems: an aggressive default render
density that the GPU cannot sustain, and an audio pump whose queue behaviour
under that load shows up as choppiness.

## Symptom

On Mali-G615 MC2, TH20 stutters — audio chops during gameplay (and outside
it). The reporter's install had never touched the GPU settings.

## Root cause

### A. 2× render density forced on untouched installs

Two defaults stacked:

1. GPU mode defaults to **performance** when unset;
2. the density expression `(gpuMode() == 0) ? 2 : 1` treated that default as
   "use 2×" — so a player who never opened settings got **2× render density**
   on a mid-range Mali GPU. (With any explicitly chosen mode the expression
   behaved as intended; only the untouched-install path was wrong.)

### B. Audio pump behaviour under the resulting load

Pump sizing evidence (kept from the investigation, no tunable changed):
Host buffers {1024, 2048, 3072} at 44.1 kHz are ≈ 23.2 / 46.4 / 69.7 ms
periods; a steady 60 fps with the 2× load sits at ≈1602 queued frames in the
observed configuration.
When the render loop stutters, the audio queue drains unevenly — the chop the
reporter hears is downstream of the GPU-bound frame pacing, not an independent
audio-driver fault.

Per standing instruction, **no buffer size or tunable was changed** — there
is no measurement justifying a specific new value.

## Fix

- **Density gate:** `Th20GameActivity` now sends
  `prefs.contains(GPU_MODE) ? gpuMode() : 1` — untouched installs get density
  1; an explicit performance choice still gets 2×. The engine-side
  `render_density_for_gpu_mode` default changed to 1 to match.
- **Observability:** density is logged when applied, and `SdlImports` gained
  underrun diagnostics so a future report can distinguish queue underruns from
  render stalls with evidence instead of guesswork.

## Tests

- Covered by `scripts/test_jni_native_contracts.py` (17/17) and the host
  CTest suite (19/19); `th20_android_main.cpp` / `th20_engine.cmake` changes
  diff-reviewed.

## Verification status

Host tests pass locally. No local Android build, device run, or CI run was
possible in this environment; the audio-chop improvement on the reporter's
device is **not** verified here and should be confirmed on hardware with the
density logs.
