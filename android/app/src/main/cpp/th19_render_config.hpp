// TH19 render-resolution configuration (Issue #18).
//
// Th19GameActivity calls nativeSetGpuMode() before SDL starts; that maps the
// launcher's GPU / power mode onto a 4:3 render resolution and publishes it
// through TH19_RENDER_W / TH19_RENDER_H. The staged GraphicsDevice and the
// staged Application.cpp read the same values here so the SCREEN framebuffer,
// the game's viewport scaling, and the world/title capture textures always
// agree on one size.
//
// The environment is written exactly once (onCreate, before SDL_main) and is
// never rewritten while the engine runs, so every reader sees the same pair.
//
// Pure helpers live in this header so the host test suite can exercise the
// preset mapping and the environment parsing without a GL context.
#pragma once

#include <cstdlib>

namespace th19_render {

// Render dimensions are clamped to a range that keeps the GLES3 framebuffer
// and the 4:3 design-space projection sane on every device we support.
inline int clamp_dim(int value) {
    if (value < 64) return 64;
    if (value > 4096) return 4096;
    return value;
}

// Reads a positive decimal dimension from the environment. Missing, empty,
// non-numeric, trailing-garbage or non-positive values fall back to
// `fallback` (still clamped). strtol saturates on overflow, so the range
// check happens before the long -> int conversion; accepted values go
// through clamp_dim so both paths land inside [64, 4096].
inline int env_dim(const char* name, int fallback) {
    const char* raw = std::getenv(name);
    if (raw == nullptr || raw[0] == '\0') return clamp_dim(fallback);
    char* end = nullptr;
    const long parsed = std::strtol(raw, &end, 10);
    if (end == raw || *end != '\0' || parsed <= 0) return clamp_dim(fallback);
    if (parsed > 4096) return 4096;
    return clamp_dim(static_cast<int>(parsed));
}

// Both values are read together so callers can never mix two snapshots.
inline void dims(int& width, int& height) {
    width = env_dim("TH19_RENDER_W", 1280);
    height = env_dim("TH19_RENDER_H", 960);
}

// GPU / power mode -> render resolution. Every preset is 4:3, matching the
// game's native design space, so the projection never stretches:
//   0 performance   -> 1280x960 (native design resolution, the default)
//   1 balanced      ->  960x720 (the size v1.3.0 release notes promised)
//   2 power saver   ->  640x480 (lowest GPU load)
// Unknown modes fall back to the native resolution.
inline void preset_for_mode(int mode, int& width, int& height) {
    switch (mode) {
        case 1: width = 960;  height = 720; return;
        case 2: width = 640;  height = 480; return;
        default: width = 1280; height = 960; return;
    }
}

}  // namespace th19_render
