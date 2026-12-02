#include "th06_android_viewport_api.hpp"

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

// Whether the engine has already cleared the entire framebuffer this frame. The
// engine's own full-screen clear runs while a scissor test is active (the previous
// frame's), which confines it to the 4:3 area and leaves the bars showing the old
// frame. When that happens the bars must be cleared again here, once, rather than
// every frame.
bool g_full_clear_pending = true;

} // namespace

extern "C" void th06_android_display_set_window(SDL_Window *window) {
    if (window != g_window) {
        g_window = window;
        g_full_clear_pending = true;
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
    const bool changed = current.update(width, height);

    if (changed) {
        // SwapBuffers from an older drawable must not be trusted to have cleared
        // the new one.
        g_full_clear_pending = true;
    }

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
    ViewportMapping &current = mapping();
    if (window != nullptr && !current.is_identity()) {
        const Viewport rect = current.map(Viewport{x, y, width, height});
        glViewport(rect.x, rect.y, rect.width, rect.height);
    } else {
        glViewport(x, y, width, height);
    }
    // The engine only draws inside the viewport it just set. Clipping to the same
    // rectangle is what keeps a drawing primitive that overhangs it -- the
    // full-screen fade sprites are exactly 640x480 but a stretched effect is not --
    // from painting into the bars. The engine itself never touches the scissor test,
    // so this state is ours alone.
    glEnable(GL_SCISSOR_TEST);
    glScissor(x, y, width, height);
    if (window != nullptr) {
        const Viewport &area = current.mapping();
        const Viewport mapped = current.map(Viewport{x, y, width, height});
        if (mapped.x <= area.x && mapped.y <= area.y && mapped.x + mapped.width >= area.x + area.width &&
            mapped.y + mapped.height >= area.y + area.height) {
            // A full-screen viewport is about to clear the whole 4:3 area; the
            // scissor above would stop it, so it is lifted for exactly this case.
            // The engine's clears are the only reason a full-area viewport exists.
            glDisable(GL_SCISSOR_TEST);
        }
    }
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
    // An engine-space rectangle in, framebuffer pixels out. The identity mapping
    // returns its input unchanged, so the 640x480 desktop path stays byte-for-byte
    // as upstream wrote it.
    if (window != nullptr) {
        const Viewport rect = mapping().map(Viewport{x, y, width, height});
        x = rect.x;
        y = rect.y;
        width = rect.width;
        height = rect.height;
    }
    glReadPixels(x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
}

extern "C" void th06_android_display_prepare_present(SDL_Window *window) {
    if (window == nullptr) {
        return;
    }
    const ViewportMapping &current = mapping();
    if (current.is_identity() || !g_full_clear_pending) {
        return;
    }
    const Viewport &area = current.mapping();
    // Clearing ignores the scissor test, so this paints the bars without disturbing
    // the engine's draw state. Only the bars are touched when the scissor is set
    // again below for the rest of the frame; here the whole framebuffer is cleared
    // once, which is the cost of a letterboxed frame and nothing more.
    glDisable(GL_SCISSOR_TEST);
    glEnable(GL_SCISSOR_TEST);
    glScissor(0, 0, area.x, area.y + area.height); // left bar
    glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);
    // Clearing honours the scissor test, which is what makes the bar repaint cheap:
    // two narrow strips instead of the whole screen.
    const int rightX = area.x + area.width;
    int drawableWidth = 0;
    int drawableHeight = 0;
    SDL_GL_GetDrawableSize(window, &drawableWidth, &drawableHeight);
    if (rightX < drawableWidth) {
        glScissor(rightX, 0, drawableWidth - rightX, drawableHeight);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    // These are always zero for a 4:3 area fitted into a wider drawable, but a 4:3
    // area fitted into a *taller* one has bars above and below instead.
    if (area.y > 0 || area.y + area.height < drawableHeight) {
        glScissor(0, 0, drawableWidth, area.y);
        glClear(GL_COLOR_BUFFER_BIT);
        glScissor(0, area.y + area.height, drawableWidth, drawableHeight - (area.y + area.height));
        glClear(GL_COLOR_BUFFER_BIT);
    }
    g_full_clear_pending = false;
}

extern "C" void th06_android_display_end_frame(SDL_Window *window) {
    (void)window;
    // A new frame begins with no engine viewport set yet.
    g_full_clear_pending = true;
    glDisable(GL_SCISSOR_TEST);
}

namespace th06::android_display {

ViewportMapping &mapping() {
    static ViewportMapping instance;
    return instance;
}

void reset_mapping(SDL_Window *window) {
    (void)window;
    // Assigning a fresh mapping leaves it uninitialised, so the next update()
    // measures the drawable again instead of trusting the old size.
    mapping() = ViewportMapping{};
}

} // namespace th06::android_display
