#pragma once

// Maps the engine's fixed 640x480 drawing area onto whatever framebuffer Android
// actually gave us.
//
// The engine draws into a GL viewport of exactly GAME_WINDOW_WIDTH x
// GAME_WINDOW_HEIGHT and never changes it (ZunMath.cpp: ZunViewport::Set() uses the
// compile-time scale macros in GameWindow.hpp, which are 1 when GAME_WINDOW_*_REAL
// equals GAME_WINDOW_*). SDL2's Android video driver, meanwhile, ignores the size
// passed to SDL_CreateWindow and sizes the window to the real surface
// (SDL_androidwindow.c: "window->w = Android_SurfaceWidth"). The two disagree, so
// the game renders 640x480 in the corner of a 2412x1080 screen.
//
// The fix is not to change the engine's coordinate space -- it is that viewport,
// enlarged to the largest centred 4:3 area of the drawable, with the rest left
// black. This header holds only the arithmetic, so it can be tested on a host with
// no GL and no device.

#include <algorithm>
#include <cstdint>

namespace th06::android_display {

// The engine's drawing area. Kept as local constants rather than including
// GameWindow.hpp, because this file is also compiled by the host test, where the
// engine's headers drag in SDL2 and a backend interface.
constexpr int kGameWidth = 640;
constexpr int kGameHeight = 480;

// A destination rectangle in GL's bottom-left-origin framebuffer coordinates.
struct Viewport {
    int x;
    int y;
    int width;
    int height;

    friend bool operator==(const Viewport &lhs, const Viewport &rhs) {
        return lhs.x == rhs.x && lhs.y == rhs.y && lhs.width == rhs.width && lhs.height == rhs.height;
    }
    friend bool operator!=(const Viewport &lhs, const Viewport &rhs) { return !(lhs == rhs); }
};

// The largest centred 4:3 rectangle that fits in `width` x `height`.
//
// Integer division rounds *down*, so the result never exceeds the drawable by a
// pixel -- a viewport one pixel too wide is a GL_INVALID_VALUE-free way to draw
// off-screen, and on some drivers a clipped edge. A drawable smaller than 4x3
// still yields a positive rectangle; a nonsense drawable (zero or negative) yields
// the engine's own size, which is the historical behaviour and never worse.
inline Viewport letterbox(int width, int height) {
    if (width < kGameWidth || height < kGameHeight) {
        // Too small for even the native size, or a bogus size. Use the whole
        // drawable if it is usable, so a small window still shows the game.
        if (width > 0 && height > 0) {
            // Keep 4:3 as far as the drawable allows.
            int h = width * kGameHeight / kGameWidth;
            if (h > height) {
                h = height;
                width = height * kGameWidth / kGameHeight;
            }
            if (h <= 0 || width <= 0) {
                return Viewport{0, 0, kGameWidth, kGameHeight};
            }
            return Viewport{0, 0, std::max(width, 1), std::max(h, 1)};
        }
        return Viewport{0, 0, kGameWidth, kGameHeight};
    }

    int fittedWidth = height * kGameWidth / kGameHeight;
    int fittedHeight = height;
    if (fittedWidth > width) {
        fittedWidth = width;
        fittedHeight = width * kGameHeight / kGameWidth;
    }
    const int offsetX = (width - fittedWidth) / 2;
    const int offsetY = (height - fittedHeight) / 2;
    return Viewport{offsetX, offsetY, fittedWidth, fittedHeight};
}

// Scales an engine-space rectangle (the 640x480 drawing area) to framebuffer
// pixels, rounding outwards so a rounded-down destination can never leave a seam
// between two adjacent engine-space rectangles.
inline Viewport scale_rect(const Viewport &mapping, int x, int y, int width, int height) {
    if (mapping.width <= 0 || mapping.height <= 0) {
        return Viewport{x, y, width, height};
    }
    auto sx = [&](int value) {
        return mapping.x + static_cast<int>((static_cast<std::int64_t>(value) * mapping.width) / kGameWidth);
    };
    auto sy = [&](int value) {
        return mapping.y + static_cast<int>((static_cast<std::int64_t>(value) * mapping.height) / kGameHeight);
    };
    const int x0 = sx(x);
    const int y0 = sy(y);
    const int x1 = sx(x + width);
    const int y1 = sy(y + height);
    return Viewport{x0, y0, std::max(x1 - x0, 1), std::max(y1 - y0, 1)};
}

// The inverse, for the engine's Get() round trip: the engine reads the GL viewport
// back and expects engine-space numbers. Only meaningful for a viewport that is the
// mapping itself; ViewportMapping::Get exists for that case.
inline Viewport unscale_rect(const Viewport &mapping, const Viewport &rect) {
    if (mapping.width <= 0 || mapping.height <= 0) {
        return rect;
    }
    auto ux = [&](int value) {
        return static_cast<int>((static_cast<std::int64_t>(value - mapping.x) * kGameWidth) / mapping.width);
    };
    auto uy = [&](int value) {
        return static_cast<int>((static_cast<std::int64_t>(value - mapping.y) * kGameHeight) / mapping.height);
    };
    const int x0 = ux(rect.x);
    const int y0 = uy(rect.y);
    const int x1 = ux(rect.x + rect.width);
    const int y1 = uy(rect.y + rect.height);
    return Viewport{x0, y0, x1 - x0, y1 - y0};
}

// Remembers the framebuffer size the mapping was computed for, so the per-frame
// path costs an integer comparison and a rotation does not need a restart.
class ViewportMapping {
  public:
    // Recomputes the mapping if the drawable changed. Returns true if it did.
    bool update(int drawableWidth, int drawableHeight) {
        if (drawableWidth == drawableWidth_ && drawableHeight == drawableHeight_) {
            return false;
        }
        drawableWidth_ = drawableWidth;
        drawableHeight_ = drawableHeight;
        mapping_ = letterbox(drawableWidth, drawableHeight);
        return true;
    }

    const Viewport &mapping() const { return mapping_; }

    // True when an engine-space rectangle already covers the whole drawable area, in
    // which case the rect needs no translation. Used to keep the engine's own
    // Get()/Set() round trips exact (AnmManager screenshots set a 640x480 viewport
    // and read it back).
    bool is_identity() const { return mapping_ == Viewport{0, 0, kGameWidth, kGameHeight}; }

    // The engine asks for a rectangle in its own coordinates; this is what GL must
    // be given. An identity mapping returns the input untouched, byte for byte.
    Viewport map(const Viewport &engineRect) const {
        if (is_identity()) {
            return engineRect;
        }
        return scale_rect(mapping_, engineRect.x, engineRect.y, engineRect.width, engineRect.height);
    }

    // The engine reading the viewport back wants its own coordinates again.
    Viewport unmap(const Viewport &framebufferRect) const {
        if (is_identity()) {
            return framebufferRect;
        }
        return unscale_rect(mapping_, framebufferRect);
    }

    /**
     * What a `glReadPixels` of an engine-space rectangle actually has to do.
     *
     * `framebuffer` is the rectangle GL must be given. `resample` is true when that
     * rectangle is not the one the caller asked for, which is the case on every phone:
     * the engine sizes the destination buffer from its *own* rectangle (640x480 for the
     * pause menu's background, 1.2 MB) while the framebuffer rectangle is the whole
     * letterboxed 4:3 area (1440x1080 on a 20:9 screen, 6.2 MB). Handing the mapped
     * rectangle straight to `glReadPixels` wrote 5 MB past the end of that buffer, and
     * the first press of the pause button killed the process. A resample says: read the
     * framebuffer rectangle into scratch memory, then scale it down into the caller's
     * buffer, which is the size the engine allocated.
     */
    struct Readback {
        Viewport framebuffer;
        bool resample;
    };

    Readback readback(const Viewport &engineRect) const {
        if (is_identity()) {
            return Readback{engineRect, false};
        }
        const Viewport framebuffer = scale_rect(mapping_, engineRect.x, engineRect.y, engineRect.width,
                                                engineRect.height);
        return Readback{framebuffer, framebuffer.width != engineRect.width || framebuffer.height != engineRect.height};
    }

  private:
    int drawableWidth_ = 0;
    int drawableHeight_ = 0;
    Viewport mapping_{0, 0, kGameWidth, kGameHeight};
};

} // namespace th06::android_display
