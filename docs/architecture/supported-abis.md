# Supported Android ABI set

The current collection build selects one ABI: `arm64-v8a`. This is not an ABI-split release; Gradle produces one ordinary APK containing the available native library for that ABI. We do not claim `x86_64` support because the present integrated TH07 stack has verified CI build evidence only for ARM64.

| ABI | Current evidence | Status |
|---|---|---|
| `arm64-v8a` | Prior GitHub Actions run [46178632606](https://github.com/kilkproduct/TouhouAndroidNative/actions/runs/46178632606) built the TH07 Android debug APK and passed static ABI/data/alignment checks at commit `1c317e0e77c9dc9712cb99095238005117400c3f`. | Prior commit evidence only; current edits need fresh CI. No device gameplay evidence. |
| `x86_64` | No current dependency-complete build evidence. | Not included. |
| `armeabi-v7a` | The potential legacy TH06 SDL2 port advertises 32-bit Android only and is not integrated. | Not included. |

ABI addition requires successful build of every native dependency, static APK verification, and runtime loading on an appropriate device/emulator. Do not use upstream support claims to infer collection support. Releases must remain one unsplit APK, not ABI-split APKs or AAB-only.
