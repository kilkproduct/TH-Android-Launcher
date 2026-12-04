# Touhou 9 (TH09) Multiplayer Architecture & Status

*Touhou 9: Phantasmagoria of Flower View* is a head-to-head split-screen danmaku game with three distinct play modes.

## Mode Matrix

| Priority | Mode | Implementation | Verification Status |
| :--- | :--- | :--- | :--- |
| **1** | **Single-Player vs CPU** (Story Mode, Extra Mode, Match vs CPU, Practice) | Complete upstream C++17 `CpuPlayer`, `GameBattle`, `GameSession`, `TitleMenus` compiled directly into `libth09.so`. | Compiled & linked in ARM64 APK; physical-device playtest with user-owned `th09.dat` pending. |
| **2** | **Local 2-Player Versus** | Upstream paired 1P/2P input sampling (`TitleScreen::versus_character` & `GameMode::versus`) wired directly to SDL3 hardware keyboards and dual USB/Bluetooth gamepads (`SDL_GetJoysticks`). | Compiled & linked in ARM64 APK; physical-device two-controller/keyboard playtest with user-owned `th09.dat` pending. |
| **3** | **Online 2-Player Versus (WebSocket Relay Lockstep)** | Upstream deterministic lockstep queue (`NetworkInput.hpp`, `lead = 6` frames, 16-bit input bitmask + touch motion `(enabled, x, y)`, 120-frame FNV-1a state hash sync check) bridged via JNI to native Kotlin RFC 6455 WebSocket client (`Th09NetplayClient.kt`) speaking the exact JSON protocol of `Ritosa2333/th09`'s `th09_web/scripts/netplay-relay.mjs`. | Protocol encoder/decoder, RFC 6455 accept digest, room-code & URL normalization unit-tested in `Th09NetplayProtocolTest.kt`; JNI hooks exported & verified in `libth09.so`; **live two-device playtest against a deployed `/netplay` relay with retail `th09.dat` pending**. |

## Online Relay Protocol Preserved

When the player selects Netplay inside TH09's Versus menu, `libth09.so` invokes `Th09GameActivity.onNativeNetworkRequest()`, opening a native Android dialog to enter a `/netplay` WebSocket relay URL (`ws://` or `wss://`) and either create a new 12-character hex room code or join an opponent's code.

Message sequence preserved verbatim from `th09_web/scripts/netplay-relay.mjs`:
1. Client → Relay: `{"type":"create"|"join","code":"...","build":"...","unlocked":N,"difficulty":N,"focus":0|1}`
2. Relay → Client: `{"type":"room","code":"<12-HEX>","side":0|1}`
3. Relay → Both: `{"type":"prepare","seed":N,"unlocked":N,"difficulty":N,"focus":N}` → calls `nativeNetworkBegin(...)`
4. Client → Relay: `{"type":"ready"}`
5. Relay → Both: `{"type":"start"}` → unpauses simulation loop
6. Per-frame lockstep: `{"type":"input","frame":N,"keys":N,"moving":0|1,"x":F,"y":F}`
7. Every 120 frames: `{"type":"hash","frame":N,"hash":U32}` (triggers disconnect on desync)
8. Match end / leave: `{"type":"result"}` / `{"type":"leave"}` / `{"type":"ended"}`

During online netplay, `th09_android_main.cpp` enforces the exact original movement speed cap (`boost = 1.0f`) so Android players remain lockstep-deterministic with peers.

## Explicit Compatibility & Honesty Notes

- This online mode is compatible with the upstream `Ritosa2333/th09` `/netplay` WebSocket relay server (`th09_web/scripts/netplay-relay.mjs`), **not** with the original Windows DirectPlay or community Adonis/th09-caster UDP netplay clients.
- Because original retail `th09.dat` files and two physical test devices are not available in this CI environment, **live online multiplayer gameplay has NOT yet been runtime-verified end to end**.
