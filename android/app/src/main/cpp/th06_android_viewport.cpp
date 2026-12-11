#include "th06_android_viewport_api.hpp"

#include <cstddef>

#include <SDL2/SDL.h>
#include <SDL2/SDL_opengles2.h>

#include "th06_android_viewport.hpp"
#include "th06_android_viewport_state.hpp"

// The GL half of the viewport mapping. The arithmetic lives in
// th06_android_viewport.hpp (host-tested); this file only asks SDL how big the
// drawable is and tells GL what to do with the answer.

namespace {

using th06::android_display::Viewport;
using th06::android_display::ViewportMapping;

SDL_Window *g_window = nullptr;

ViewportMapping &mapping() { return th06::android_display::mapping(); }

} // namespace

extern "C" void th06_android_display_set_window(SDL_Window *window) {
    if (window != g_window) {
        g_window = window;
        if (window != nullptr) {
            th06::android_display::reset_mapping(window);
        }
    }
}

extern "C" void th06_android_display_refresh(SDL_Window *window) {
    if (window == nullptr) {
        return;
    }
    int width = 0;
    int height = 0;
    SDL_GL_GetDrawableSize(window, &width, &height);
    ViewportMapping &current = mapping();
    // Measure once per frame; a rotation changes this and the mapping follows.
    current.update(width, height);

    if (current.is_identity()) {
        // A real 640x480 drawable: there are no bars, and the engine's own
        // glViewport(0, 0, 640, 480) is already correct.
        return;
    }

    // Until the engine issues its own viewport for this frame, cover the framebuffer
    // so anything drawn outside the 4:3 area (a sprite mid-transition, the mouse
    // cursor, a debug draw) cannot reach the bars.
    glDisable(GL_SCISSOR_TEST);
    glViewport(0, 0, width, height);
}

extern "C" void th06_android_display_map_viewport(SDL_Window *window, int x, int y, int width, int height) {
    const bool letterboxed = window != nullptr && !mapping().is_identity();
    // One rectangle, converted once. The viewport and the scissor must agree: giving
    // the viewport framebuffer pixels and the scissor engine coordinates would clip
    // every draw to a 640x480 box in the corner, which is the bug this file exists
    // to fix.
    Viewport rect{x, y, width, height};
    if (letterboxed) {
        rect = mapping().map(rect);
    }
    glViewport(rect.x, rect.y, rect.width, rect.height);

    if (!letterboxed) {
        // A real 640x480 drawable has no bars to protect; leave the scissor alone so
        // the desktop path behaves exactly as upstream wrote it.
        return;
    }

    // The engine draws inside the viewport it just set, but a primitive can overhang
    // it -- a fade sprite is exactly 640x480 while a stretched effect is not -- so
    // clipping to the same rectangle is what keeps anything from reaching the bars.
    // The engine never touches the scissor test, so this state is ours alone.
    glEnable(GL_SCISSOR_TEST);
    glScissor(rect.x, rect.y, rect.width, rect.height);
}

extern "C" void th06_android_display_get_viewport(SDL_Window *window, int *viewport) {
    if (viewport == nullptr) {
        return;
    }
    GLint rect[4] = {0, 0, 0, 0};
    glGetIntegerv(GL_VIEWPORT, rect);
    Viewport result{static_cast<int>(rect[0]), static_cast<int>(rect[1]), static_cast<int>(rect[2]),
                    static_cast<int>(rect[3])};
    if (window != nullptr) {
        result = mapping().unmap(result);
    }
    viewport[0] = result.x;
    viewport[1] = result.y;
    viewport[2] = result.width;
    viewport[3] = result.height;
}

extern "C" void th06_android_display_read_pixels(SDL_Window *window, int x, int y, int width, int height,
                                                 void *pixels) {
    if (pixels == nullptr || width <= 0 || height <= 0) {
        return;
    }
    // An engine-space rectangle in, framebuffer pixels out. The identity mapping
    // returns its input unchanged, so the 640x480 desktop path stays byte-for-byte
    // as upstream wrote it.
    if (window == nullptr) {
        glReadPixels(x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        return;
    }

    const ViewportMapping::Readback plan = mapping().readback(Viewport{x, y, width, height});
    if (!plan.resample) {
        glReadPixels(x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        return;
    }

    // Resampled readback, and the reason it exists.
    //
    // AnmManager::TakeScreenshot -- the pause and retry menu backgrounds, the only
    // glReadPixels in the engine -- allocates its buffer from the rectangle it asks
    // for, which is in engine pixels: 640x480, 1.2 MB. GL can only read framebuffer
    // pixels, and on a phone that rectangle is the whole letterboxed 4:3 area:
    // 1440x1080, 6.2 MB. Passing the mapped rectangle straight through therefore wrote
    // 5 MB past the end of a heap buffer, and the first press of the pause button
    // killed the process. So read the framebuffer into scratch memory and scale it
    // down into the caller's buffer, which is the size the engine allocated.
    //
    // Failing to allocate the scratch buffer leaves the destination untouched rather
    // than returning a half-written capture: a pause menu over a stale background is a
    // cosmetic bug, a heap overrun is not.
    void *const scratch = SDL_malloc(static_cast<std::size_t>(plan.framebuffer.width) *
                                     static_cast<std::size_t>(plan.framebuffer.height) * 4u);
    if (scratch == nullptr) {
        return;
    }

    glReadPixels(plan.framebuffer.x, plan.framebuffer.y, plan.framebuffer.width, plan.framebuffer.height, GL_RGBA,
                 GL_UNSIGNED_BYTE, scratch);

    SDL_Surface *source = SDL_CreateRGBSurfaceWithFormatFrom(scratch, plan.framebuffer.width,
                                                             plan.framebuffer.height, 32,
                                                             plan.framebuffer.width * 4, SDL_PIXELFORMAT_RGBA32);
    SDL_Surface *destination =
        SDL_CreateRGBSurfaceWithFormatFrom(pixels, width, height, 32, width * 4, SDL_PIXELFORMAT_RGBA32);
    if (source != nullptr && destination != nullptr) {
        const SDL_Rect sourceRect{0, 0, plan.framebuffer.width, plan.framebuffer.height};
        const SDL_Rect destinationRect{0, 0, width, height};
        SDL_SoftStretchLinear(source, &sourceRect, destination, &destinationRect);
    }
    SDL_FreeSurface(destination);
    SDL_FreeSurface(source);
    SDL_free(scratch);
}

extern "C" void th06_android_display_prepare_present(SDL_Window *window) {
    if (window == nullptr) {
        return;
    }
    const ViewportMapping &current = mapping();
    if (current.is_identity()) {
        return;
    }

    int drawableWidth = 0;
    int drawableHeight = 0;
    SDL_GL_GetDrawableSize(window, &drawableWidth, &drawableHeight);
    const Viewport &area = current.mapping();

    // Every frame, because the engine's own clear is clipped to the 4:3 area by the
    // scissor this file sets: without this the bars would keep the first frame
    // forever. Two narrow strips is the whole cost of a letterboxed frame.
    //
    // Clearing can be restricted by the scissor test, which is what makes it cheap.
    glEnable(GL_SCISSOR_TEST);
    glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
    const int rightEdge = area.x + area.width;
    if (area.x > 0) {
        glScissor(0, 0, area.x, drawableHeight);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    if (rightEdge < drawableWidth) {
        glScissor(rightEdge, 0, drawableWidth - rightEdge, drawableHeight);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    // Zero for a 4:3 area fitted into a wider drawable, but a taller drawable gets
    // its bars above and below instead.
    if (area.y > 0) {
        glScissor(0, 0, drawableWidth, area.y);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    const int topEdge = area.y + area.height;
    if (topEdge < drawableHeight) {
        glScissor(0, topEdge, drawableWidth, drawableHeight - topEdge);
        glClear(GL_COLOR_BUFFER_BIT);
    }
}

extern "C" void th06_android_display_end_frame(SDL_Window *window) {
    (void)window;
    // A new frame begins with no engine viewport set yet, and with the scissor off so
    // the bars repaint is not narrowed by the previous frame's rectangle.
    glDisable(GL_SCISSOR_TEST);
}

namespace th06::android_display {

ViewportMapping &mapping() {
    static ViewportMapping instance;
    return instance;
}

void reset_mapping(SDL_Window *window) {
    (void)window;
    // A default mapping has measured nothing yet, so the next update() takes a fresh
    // measurement instead of trusting the previous window's size.
    mapping() = ViewportMapping{};
}

} // namespace th06::android_display
