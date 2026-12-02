#pragma once

// Storage for the one viewport mapping this app can have.
//
// SDL2's Android driver refuses a second window ("Android only supports one
// window"), and the engine creates exactly one, so a single mapping is not a
// simplification -- it is the whole space. It is touched only from the GL thread
// (SDLActivity runs the engine there), which is why there is no lock: adding one
// would imply a concurrency this code does not have.

struct SDL_Window;

namespace th06::android_display {

class ViewportMapping;

// The mapping for the current window. Created on first use.
ViewportMapping &mapping();

// Forgets the geometry of the previous window, so a recreated surface or a
// rotation starts from a fresh measurement rather than the old screen's.
void reset_mapping(SDL_Window *window);

} // namespace th06::android_display
