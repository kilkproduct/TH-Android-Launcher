/*
 * th095_android_port.hpp — force-included first for every TH09.5 translation
 * unit (game, compatibility backend, platform layer) in the Android build.
 *
 * Upstream N0zoM1z0/th095 reconstructs the VC7.1 i386 target: hundreds of
 * compile-time layout oracles (`typedef char X[(offsetof(...) == N) ? 1 : -1]`)
 * and C_ASSERT checks encode that exact 32-bit layout. They are true for the
 * i386 preview lane and cannot hold for AArch64 (8-byte pointers) or for
 * Android ARMv7 (EABI alignment differs from VC7.1 in places). The staged
 * sources are rewritten at configure time to OR this macro into every oracle;
 * on the exact i386 target the macro is 0 and upstream behavior is unchanged.
 *
 * Runtime code never reads the numeric oracle offsets - members are accessed
 * through normal C++ names - so relaxing the oracles on Android changes no
 * behavior; it only stops the build from enforcing a layout this ABI cannot
 * have. Serialized formats keep their fixed-width fields (see upstream
 * docs/ROADMAP.md: host pointers must not leak into file formats).
 *
 * Part of the TH09.5 Android integration; MIT (like the launcher sources).
 */
#pragma once

#if defined(__ANDROID__) || !defined(__i386__)
#define TH095_LAYOUT_RELAXED 1
#else
#define TH095_LAYOUT_RELAXED 0
#endif

// Launch-stage trail for crash diagnostics: the Android host
// (th095_android_main.cpp) mirrors WinMain startup progress into
// modern-stage.txt so a signal death still reports how far startup got.
// Declared here — force-included first into every TU, game sources
// included — so th095_engine.cmake can patch stage calls into the staged
// Main.cpp without touching its includes. A no-op on host lanes, which
// neither run this host nor need the trail. (The trail file itself is
// written on Android regardless of the Developer-Mode diagnostics gate —
// stage words only, in the game's own directory, like the backend's
// modern-crash.txt; ingestion stays gated.)
#if defined(__ANDROID__)
extern "C" void th095_android_set_launch_stage(const char *stage);
#else
#define th095_android_set_launch_stage(stage) ((void)(stage))
#endif
