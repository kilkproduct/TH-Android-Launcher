// Host test for the TH06 Android viewport mapping.
//
// This is the arithmetic that decides where the game appears on a phone, so it is
// tested without a device: the screenshot that prompted the fix measured the game at
// 642x480 inside a 2412x1080 screen, and every case below is a shape the phone
// actually has or a rounding case that could put the image back in a corner.
#include "th06_android_viewport.hpp"

#include <cstdio>

namespace {
int failures = 0;

void check(bool condition, const char *label) {
    std::printf("%s  %s\n", condition ? "PASS" : "FAIL", label);
    if (!condition) {
        ++failures;
    }
}

using th06::android_display::letterbox;
using th06::android_display::Viewport;
using th06::android_display::ViewportMapping;
} // namespace

int main() {
    // The reported device: 2412x1080 landscape, which is 20:9.
    {
        const Viewport box = letterbox(2412, 1080);
        check(box.height == 1080, "a 20:9 screen uses the full height");
        check(box.width == 1440, "the 4:3 area is 1440 wide (1080 * 4 / 3)");
        check(box.x == (2412 - 1440) / 2, "it is centred horizontally");
        check(box.y == 0, "it needs no vertical offset when height is the limit");
        check(box.width * 3 == box.height * 4, "the mapped area is exactly 4:3");
    }

    // A portrait-ish drawable, which happens during rotation: width is the limit.
    {
        const Viewport box = letterbox(1200, 1600);
        check(box.width == 1200, "a tall drawable uses the full width");
        check(box.height == 900, "height is 1200 * 3 / 4");
        check(box.x == 0, "it is flush because width is the limit");
        check(box.y == (1600 - 900) / 2, "it is centred vertically");
        check(box.width * 3 == box.height * 4, "the mapped area is still exactly 4:3");
    }

    // The screenshot path (the pause menu's background) is the only readback in the
    // engine, and it is where TH06 died on a phone. AnmManager::TakeScreenshot sizes
    // its buffer from the rectangle it *asks* for -- engine pixels, 640x480 -- but
    // glReadPixels writes framebuffer pixels, which on a phone is the whole letterboxed
    // 4:3 area. Reading straight into that buffer therefore wrote megabytes past its
    // end the first time the pause button was pressed.
    {
        ViewportMapping m;
        m.update(2412, 1080);
        const Viewport requested{0, 0, 640, 480};
        const ViewportMapping::Readback plan = m.readback(requested);
        check(plan.resample, "a phone-sized drawable needs the readback resampled");
        check(plan.framebuffer.width * plan.framebuffer.height >= requested.width * requested.height,
              "the framebuffer rectangle is at least as big as the engine expects");
        check(plan.framebuffer.width * plan.framebuffer.height * 4 > requested.width * requested.height * 4,
              "reading it straight would overrun the engine's buffer (this is the pause crash)");
        check(plan.framebuffer.width * 3 == plan.framebuffer.height * 4,
              "the readback covers exactly the 4:3 area the engine drew into");
    }

    // A real 640x480 drawable -- a desktop build -- must keep the engine's own
    // readback untouched, byte for byte, resample or no resample.
    {
        ViewportMapping m;
        m.update(640, 480);
        const Viewport requested{16, 24, 320, 240};
        const ViewportMapping::Readback plan = m.readback(requested);
        check(!plan.resample, "an identity mapping never resamples");
        check(plan.framebuffer == requested, "an identity mapping hands the rectangle back unchanged");
    }

    // A readback of part of the game area is mapped to the same part of the
    // framebuffer: the engine's own viewport for a screenshot is the whole area, but a
    // partial read must not be silently clamped to the corner.
    {
        ViewportMapping m;
        m.update(2412, 1080);
        const Viewport whole = m.readback(Viewport{0, 0, 640, 480}).framebuffer;
        const Viewport half = m.readback(Viewport{0, 240, 640, 240}).framebuffer;
        check(half.y >= whole.y && half.y + half.height <= whole.y + whole.height,
              "a partial readback stays inside the mapped area");
        check(half.height * 2 >= whole.height, "a half-height read keeps about half the rows");
    }

    // Never larger than the drawable, at any size. A viewport one pixel too wide
    // draws off-screen; this pins the rounding direction.
    {
        bool fits = true;
        for (int w = 640; w <= 2560; w += 7) {
            for (int h = 480; h <= 1600; h += 11) {
                const Viewport box = letterbox(w, h);
                if (box.x < 0 || box.y < 0 || box.x + box.width > w || box.y + box.height > h) {
                    fits = false;
                    std::printf("FAIL  letterbox(%d,%d) = %d,%d %dx%d escapes the drawable\n", w, h, box.x,
                                box.y, box.width, box.height);
                }
            }
        }
        check(fits, "no drawable size produces a viewport outside the drawable");
    }

    // The native size is the identity, so nothing about the engine's own path
    // changes when the window really is 640x480 (desktop, and the host build).
    {
        const Viewport box = letterbox(640, 480);
        check(box == (Viewport{0, 0, 640, 480}), "640x480 maps to itself");
        ViewportMapping mapping;
        mapping.update(640, 480);
        check(mapping.is_identity(), "the native size is recognised as identity");
        const Viewport engineRect{0, 0, 640, 480};
        check(mapping.map(engineRect) == engineRect, "identity mapping returns the rectangle untouched");
        const Viewport odd{10, 20, 30, 40};
        check(mapping.map(odd) == odd, "identity mapping leaves sub-rectangles untouched too");
    }

    // Degenerate input must not produce a zero-sized viewport: glViewport(0,0,0,0)
    // silently draws nothing, which is worse than a wrong size.
    {
        check(letterbox(0, 0) == (Viewport{0, 0, 640, 480}), "a zero drawable falls back to native size");
        check(letterbox(-5, -5) == (Viewport{0, 0, 640, 480}), "a negative drawable falls back to native size");
        const Viewport tiny = letterbox(320, 240);
        check(tiny.width > 0 && tiny.height > 0, "a drawable smaller than native still yields a usable size");
        check(tiny.width <= 320 && tiny.height <= 240, "and it stays inside the drawable");
    }

    // The engine's Get()/Set() round trip. AnmManager::TakeScreenshot reads the
    // viewport back and expects 640x480; if Set() narrowed it to 1440x1080 the
    // readback would be scaled twice.
    {
        ViewportMapping mapping;
        mapping.update(2412, 1080);
        const Viewport full{0, 0, 640, 480};
        const Viewport mapped = mapping.map(full);
        check(mapped == (Viewport{486, 0, 1440, 1080}), "the full engine area becomes the 4:3 area");
        check(mapping.unmap(mapped) == full, "reading it back returns the engine's own rectangle");
    }

    // Sub-rectangles: the aspect-select screen sets a 640x480 viewport and the pause
    // menu narrows it, so the mapping must be linear and cover the area exactly.
    {
        ViewportMapping mapping;
        mapping.update(2412, 1080);
        const Viewport half = mapping.map(Viewport{0, 0, 320, 240});
        check(half == (Viewport{486, 0, 720, 540}), "a quarter area maps to a quarter of the 4:3 area");
        const Viewport other = mapping.map(Viewport{320, 240, 320, 240});
        check(other.x == half.x + half.width, "the right half starts where the left half ends");
        check(other.y == half.y + half.height, "and the bottom half starts where the top half ends");

        // Adjacent engine-space bands must tile the mapped area with no gap and no
        // overlap, whatever the rounding.
        bool tiles = true;
        const int mappedBottom = mapping.mapping().y + mapping.mapping().height;
        for (int band = 1; band < 480; band += 13) {
            const Viewport a = mapping.map(Viewport{0, 0, 640, band});
            const Viewport b = mapping.map(Viewport{0, band, 640, 480 - band});
            if (a.y + a.height != b.y || a.x != b.x || a.width != b.width) {
                tiles = false;
                std::printf("FAIL  bands split at y=%d leave a seam\n", band);
            }
            // The upper band starts at the top of the mapped area and the lower band
            // ends at its bottom; between them there must be nothing missing.
            if (a.y != mapping.mapping().y || b.y + b.height != mappedBottom) {
                tiles = false;
                std::printf("FAIL  bands split at y=%d do not span the mapped area\n", band);
            }
        }
        check(tiles, "engine-space bands tile the mapped area without seams");
    }

    // One instance, many frames: a rotation must be noticed, and a steady screen must
    // not be recomputed (this runs once per frame).
    {
        ViewportMapping mapping;
        check(mapping.update(2412, 1080), "the first update computes a mapping");
        check(!mapping.update(2412, 1080), "an unchanged drawable is not recomputed");
        check(mapping.update(1080, 2412), "a rotation is noticed");
        check(mapping.mapping() == letterbox(1080, 2412), "and recomputed for the new shape");
    }

    if (failures != 0) {
        std::printf("%d check(s) failed\n", failures);
        return 1;
    }
    std::printf("all checks passed\n");
    return 0;
}
