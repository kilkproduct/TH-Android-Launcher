/*
 * th075_engine_shim.cpp — Issue #22: the th075_engine_* C host interface that
 * th075_android_main.cpp drives, implemented on top of the vendored
 * saekaze/th075-switch engine (th075-upstream/, CC0-1.0).
 *
 * th075_android_main.cpp owns the SDL lifecycle glue the launcher needs (JNI,
 * frame pacing, lifecycle events); this file replaces the role
 * th075-upstream/src/main.cpp plays on desktop and Switch: locate the imported
 * game data, create the Application, sample input once per tick, run the
 * cadence-bounded tick loop, commit the frame and pump audio.
 *
 * Input mapping (the launcher's shared TouchBoard sends synthetic SDL keys;
 * see Th075TouchBoard):
 *   SHOOT  -> Z  -> A (weak attack)          also emits S -> D (dash), so the
 *                                             shoot button attacks while dashing
 *   BOMB   -> X  -> B (strong attack)
 *   FOCUS  -> SHIFT -> C (spell card)
 *   PAUSE  -> ESC -> keys[1] (set-1 Escape: the engine's pause / menu-cancel /
 *             title-Exit path, the same bit the web build filled)
 *   arrows / analog stick -> the eight-direction held bits, with the Switch
 *             port's tilt thresholds (.25 radius, .38 per axis)
 * The game also accepts RETURN as cancel (nothing on the board sends it).
 *
 * MIT License (same as th075_android_main.cpp).
 */

#include "src/Application.hpp"
#include "src/Platform.hpp"
#include "portable/sdl/FrameCadence.hpp"

#include <SDL.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <memory>
#include <string>

namespace {
std::unique_ptr<th075::sdl::Application> app;
namespace host = th075::host;
using th075::u32;
using th075::u8;

std::string last_error;
float stick_x = 0.0f, stick_y = 0.0f;
std::array<th075::ControlCounts, 2> control_counts;
std::array<th075::i32, 2> cancel_counts{};
touhou::sdl::FrameCadence cadence;
double previous_seconds = 0.0;

void clear_inputs() {
    for (auto& counts : control_counts) counts.clear();
    cancel_counts.fill(0);
}

// Physical gamepad (SDL_GameController): the launcher board sends synthetic
// keys, but a Bluetooth/USB pad arrives as controller state, never as keys.
// The first attached pad is merged into the same held bits the board
// produces, sampled independently per button so simultaneous inputs work:
//   D-pad / left stick  -> directions (same .38 gate as the touch stick)
//   South (A)           -> Z weak attack + S dash (mirrors touch SHOOT)
//   East  (B)           -> X strong attack
//   West  (X)           -> S dash
//   North (Y)           -> C spell card
//   Start / Back        -> Escape (keys[1]: pause / menu cancel)
bool merge_gamepad(u8& held, bool& pause) {
    static SDL_GameController* pad = nullptr;
    if (!pad) {
        // Probe indices directly instead of counting controllers first: the
        // vendored Android SDL2 headers do not declare
        // SDL_NumGameControllers (dry-run 51654408139 failed to compile on
        // it), and SDL_GameControllerOpen on an unoccupied index returns
        // null, so probing 0..15 finds the first attached pad.
        for (int i = 0; i < 16 && !pad; ++i) {
            pad = SDL_GameControllerOpen(i);
        }
        if (!pad) return false;
    }
    if (!SDL_GameControllerGetAttached(pad)) {
        SDL_GameControllerClose(pad);
        pad = nullptr;
        return false;
    }
    const auto axis = [&](SDL_GameControllerAxis a) -> float {
        const float v = static_cast<float>(SDL_GameControllerGetAxis(pad, a)) / 32767.0f;
        return std::abs(v) < 0.15f ? 0.0f : v;
    };
    const auto btn = [&](SDL_GameControllerButton b) -> bool {
        return SDL_GameControllerGetButton(pad, b) != 0;
    };
    const float x = axis(SDL_CONTROLLER_AXIS_LEFTX);
    const float y = axis(SDL_CONTROLLER_AXIS_LEFTY);
    if (x * x + y * y >= 0.25f) {
        if (x < -0.38f) held |= 1;
        if (x > 0.38f) held |= 2;
        if (y < -0.38f) held |= 4;
        if (y > 0.38f) held |= 8;
    }
    if (btn(SDL_CONTROLLER_BUTTON_DPAD_LEFT)) held |= 1;
    if (btn(SDL_CONTROLLER_BUTTON_DPAD_RIGHT)) held |= 2;
    if (btn(SDL_CONTROLLER_BUTTON_DPAD_UP)) held |= 4;
    if (btn(SDL_CONTROLLER_BUTTON_DPAD_DOWN)) held |= 8;
    if (btn(SDL_CONTROLLER_BUTTON_A)) held |= 16 | 128;  // weak attack + dash, like touch SHOOT
    if (btn(SDL_CONTROLLER_BUTTON_B)) held |= 32;        // strong attack
    if (btn(SDL_CONTROLLER_BUTTON_X)) held |= 128;       // dash
    if (btn(SDL_CONTROLLER_BUTTON_Y)) held |= 64;        // spell card
    pause = btn(SDL_CONTROLLER_BUTTON_START) || btn(SDL_CONTROLLER_BUTTON_BACK);
    return true;
}

// One input sample, mirroring src/main.cpp's sample() with a single touch pad
// (the launcher board) merged with the analog stick vector.
th075::BattleSystemInput sample() {
    using namespace th075;
    BattleSystemInput input;
    const auto* keys = SDL_GetKeyboardState(nullptr);
    u8 held = 0;
    if (keys[SDL_SCANCODE_LEFT]) held |= 1;
    if (keys[SDL_SCANCODE_RIGHT]) held |= 2;
    if (keys[SDL_SCANCODE_UP]) held |= 4;
    if (keys[SDL_SCANCODE_DOWN]) held |= 8;
    if (keys[SDL_SCANCODE_Z]) held |= 16;   // A: weak attack
    if (keys[SDL_SCANCODE_X]) held |= 32;   // B: strong attack
    // C: spell card. Upstream's desktop keyboard uses the C key itself; Shift stays
    // so the shared board's FOCUS button keeps working where it is still drawn.
    if (keys[SDL_SCANCODE_LSHIFT] || keys[SDL_SCANCODE_C]) held |= 64;
    if (keys[SDL_SCANCODE_S]) held |= 128;  // D: dash (SHOOT's second key)
    // Analog stick -> the same held bits the Switch port derives from its
    // pad (half-way radius, .38 per-axis gate); y is positive downward, as
    // Th075Native.setTouchVector documents.
    const float x = stick_x, y = stick_y;
    if (x * x + y * y >= 0.25f) {
        if (x < -0.38f) held |= 1;
        if (x > 0.38f) held |= 2;
        if (y < -0.38f) held |= 4;
        if (y > 0.38f) held |= 8;
    }
    // Physical gamepad merges into the same held bits (see merge_gamepad).
    bool pad_pause = false;
    merge_gamepad(held, pad_pause);

    // The engine reads set-1 scan codes from keys[]: 1 = Escape (pause toggle
    // at three frames, menu cancel, title Exit). The board's PAUSE button
    // sends Android ESCAPE -> SDL_SCANCODE_ESCAPE; a pad's Start/Back merge
    // into the same bit.
    input.keys[1] = (keys[SDL_SCANCODE_ESCAPE] || pad_pause) ? 1 : 0;

    const bool cancel = keys[SDL_SCANCODE_RETURN] != 0;
    const u8 active = (app && app->selection.activePlayer < 2)
                          ? app->selection.activePlayer
                          : 0;
    u8 held_sides[2]{};
    bool cancel_sides[2]{};
    held_sides[active] = held;
    cancel_sides[active] = cancel;
    for (u32 side = 0; side < 2; ++side) {
        control_counts[side].from_held(held_sides[side]);
        input.players[side] = control_counts[side];
        cancel_counts[side] = cancel_sides[side]
                                  ? th075::increment_wrapped(cancel_counts[side], 1)
                                  : 0;
        input.cancel[side] = cancel_counts[side];
    }
    return input;
}
}  // namespace

extern "C" {

int th075_engine_init(int argc, char** argv, int render_density) {
    // Re-entry safety: SDLActivity can recreate the activity in one process.
    app.reset();
    last_error.clear();
    clear_inputs();
    cadence.reset();
    previous_seconds = host::seconds();

    host::locate_data(argc, argv);
    host::log("th075 android: data %s save %s density %d",
              host::paths().data.c_str(), host::paths().save.c_str(),
              render_density);
    if (!host::exists(host::paths().data_file("th075.dat"))) {
        last_error = "th075.dat not found in " + host::paths().data +
                     " - import your TH07.5 game folder (th075.dat, th075b.dat,"
                     " msgothic.ttc; th075bgm.dat optional)";
        return 1;
    }
    app = std::make_unique<th075::sdl::Application>();
    // GraphicsDevice::initialize accepts scale 1 or 2 only.
    const u32 scale = render_density >= 2 ? 2u : 1u;
    if (!app->initialize(scale)) {
        last_error = app->error.empty() ? std::string("TH07.5 start-up failed")
                                        : app->error;
        app.reset();
        return 1;
    }
    clear_inputs();
    return 0;
}

void th075_engine_shutdown() {
    if (!app) return;
    app->save_scores();
    app.reset();
}

bool th075_engine_step() {
    if (!app) return false;
    // Cadence-bounded ticks, as src/main.cpp: one tick per 60 Hz interval,
    // catch-up after a real stall, bounded to four so a slow frame never
    // spirals (Issue #17: Mali overheating / battery).
    const double now = host::seconds();
    const u32 ticks = cadence.advance(now - previous_seconds);
    previous_seconds = now;

    app->graphics.renderer.defer = true;
    bool ok = true;
    for (u32 n = 0; n < ticks && ok; ++n) {
        ok = app->tick(sample(), u32(SDL_GetTicks()));
        if (app->exiting) break;
    }
    app->graphics.renderer.commit();
    app->graphics.renderer.defer = false;
    app->audio.pump();

    if (app->exiting) return false;  // title menu Exit: clean stop
    if (!ok) {
        last_error = app->error.empty() ? std::string("TH07.5 stopped unexpectedly")
                                        : app->error;
        return false;
    }
    return true;
}

void th075_engine_set_audio_suspended(bool suspended) {
    if (app) app->audio.suspend(suspended);
}

void th075_engine_set_touch(float x, float y) {
    stick_x = x;
    stick_y = y;
}

void th075_engine_touch_event(int, int, float, float) {
    // No producer: Th075Native exposes no touch-event entry point. Buttons
    // arrive as SDL keys (see the mapping table at the top of this file) and
    // movement as set_touch / the stick vector.
}

const char* th075_engine_last_error() { return last_error.c_str(); }

const char* th075_engine_fatal_message() { return ""; }

bool th075_engine_is_in_pause_menu() {
    // Application::phase(): 2 = in-battle pause overlay, the flag
    // Th075TouchBoard asks about.
    return app && app->phase() == 2;
}

}  // extern "C"
