// Host test for th19_render_config.hpp (Issue #18): the GPU-mode preset
// mapping, the clamping rules, and the TH19_RENDER_W/H environment parsing
// that the staged GraphicsDevice and Application.cpp read at engine start.
// Pure arithmetic and getenv - no GL context, no SDL, no Android.
#include "th19_render_config.hpp"

#include <cstdio>
#include <cstdlib>

static int failures = 0;

static void expect(bool cond, const char* what) {
    if (!cond) {
        std::fprintf(stderr, "FAIL: %s\n", what);
        ++failures;
    }
}

static void expect_eq(int got, int want, const char* what) {
    if (got != want) {
        std::fprintf(stderr, "FAIL: %s (got %d, want %d)\n", what, got, want);
        ++failures;
    }
}

int main() {
    using namespace th19_render;

    // clamp_dim keeps every framebuffer inside a sane range.
    expect_eq(clamp_dim(0), 64, "clamp low bound");
    expect_eq(clamp_dim(63), 64, "clamp below min");
    expect_eq(clamp_dim(64), 64, "clamp min passes");
    expect_eq(clamp_dim(960), 960, "clamp mid passes");
    expect_eq(clamp_dim(4096), 4096, "clamp max passes");
    expect_eq(clamp_dim(4097), 4096, "clamp above max");
    expect_eq(clamp_dim(-5), 64, "clamp negative");

    // preset_for_mode: the launcher's three modes plus unknown values. Every
    // preset is 4:3, matching the game's design space, so the projection
    // never stretches.
    int w = 0, h = 0;
    preset_for_mode(0, w, h);
    expect(w == 1280 && h == 960, "performance -> native 1280x960");
    preset_for_mode(1, w, h);
    expect(w == 960 && h == 720, "balanced -> 960x720");
    preset_for_mode(2, w, h);
    expect(w == 640 && h == 480, "power saver -> 640x480");
    preset_for_mode(3, w, h);
    expect(w == 1280 && h == 960, "unknown mode -> native");
    preset_for_mode(-1, w, h);
    expect(w == 1280 && h == 960, "negative mode -> native");
    for (int mode = 0; mode <= 2; ++mode) {
        preset_for_mode(mode, w, h);
        expect(w * 3 == h * 4, "preset keeps 4:3 design aspect");
    }

    // env_dim: missing / empty / garbage / out-of-range values fall back or
    // clamp instead of producing a broken framebuffer size.
    unsetenv("TH19_TEST_DIM");
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 1280, "missing -> fallback");
    setenv("TH19_TEST_DIM", "", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 1280, "empty -> fallback");
    setenv("TH19_TEST_DIM", "abc", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 1280, "non-numeric -> fallback");
    setenv("TH19_TEST_DIM", "0", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 1280, "zero -> fallback");
    setenv("TH19_TEST_DIM", "-100", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 1280, "negative -> fallback");
    setenv("TH19_TEST_DIM", "960", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 960, "valid value passes");
    setenv("TH19_TEST_DIM", "63", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 64, "under min clamps up");
    setenv("TH19_TEST_DIM", "99999", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 4096, "over max clamps down");
    setenv("TH19_TEST_DIM", "99999999999999999999", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 4096, "strtol overflow clamps");
    setenv("TH19_TEST_DIM", "960x", 1);
    expect_eq(env_dim("TH19_TEST_DIM", 1280), 1280, "trailing garbage -> fallback");
    unsetenv("TH19_TEST_DIM");

    // dims() reads the pair together: both keys, defaults, one key missing.
    unsetenv("TH19_RENDER_W");
    unsetenv("TH19_RENDER_H");
    w = -1;
    h = -1;
    dims(w, h);
    expect(w == 1280 && h == 960, "dims default pair");
    setenv("TH19_RENDER_W", "800", 1);
    setenv("TH19_RENDER_H", "600", 1);
    dims(w, h);
    expect(w == 800 && h == 600, "dims env pair");
    unsetenv("TH19_RENDER_W");
    dims(w, h);
    expect(w == 1280 && h == 600, "dims missing width falls back alone");
    unsetenv("TH19_RENDER_H");

    if (failures != 0) {
        std::fprintf(stderr, "%d check(s) failed\n", failures);
        return 1;
    }
    std::puts("th19_render_config: all checks passed");
    return 0;
}
