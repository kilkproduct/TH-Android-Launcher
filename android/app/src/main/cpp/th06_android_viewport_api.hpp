#pragma once

// The engine-facing half of the Android display mapping: declarations only, so the
// configure-time patched engine sources can call these without compiling the GL
// implementation into every translation unit that includes GameWindow.hpp.

struct SDL_Window;

extern "C" {

// Recomputes the mapping for the window's current drawable and, when the drawable
// changed, paints the letterbox bars. Called once per frame before the engine draws.
void th06_android_display_refresh(SDL_Window *window);

// The window the engine draws into. Needed because the GL entry points the engine
// calls (SetViewport and friends) are member functions of WebGL and do not receive
// it. Called from WebGL::Create; it is a plain store, so it costs nothing per frame.
void th06_android_display_set_window(SDL_Window *window);

// glViewport, with an engine-space rectangle translated to framebuffer pixels.
void th06_android_display_map_viewport(SDL_Window *window, int x, int y, int width, int height);

// glGetIntegerv(GL_VIEWPORT), translated back to engine coordinates.
void th06_android_display_get_viewport(SDL_Window *window, int *viewport);

// glReadPixels over an engine-space rectangle (AnmManager's screenshot path).
void th06_android_display_read_pixels(SDL_Window *window, int x, int y, int width, int height,
                                      void *pixels);

// Before a swap: keeps engine drawing inside the 4:3 area, and repaints the bars on
// the frames where the engine has not already cleared the whole framebuffer.
void th06_android_display_prepare_present(SDL_Window *window);

// After a swap: forgets this frame's clear, so the next bar repaint is a full one.
void th06_android_display_end_frame(SDL_Window *window);

} // extern "C"
