// Native Android entry point for Touhou 12: Undefined Fantastic Object (`libth12.so`).
// Hosted in isolated `:th12` process via `Th12GameActivity` (`org.libsdl.app.sdl2.SDLActivity`).
//
// Preserves:
// - Full saekaze/th12-switch C++20 gameplay core (Reimu/Marisa/Sanae, UFO item
//   mechanics, 6 stages + Extra, Practice, 12 endings + staff roll, Music Room,
//   Player Data, Score Ranking + name entry, PC-compatible `scoreth12.dat`,
//   `th12.cfg`, and deterministic `.rpy` replay recording/playback).
// - GLES 3 batch renderer with 4:3 pillarboxed presentation and live EGL drawable size.
// - miniaudio software mixer + background read-ahead BGM streaming (`thbgm.dat`),
//   suspended cleanly on Android audio focus loss / backgrounding.
// - Smooth 60 Hz frame pacing across 60/90/120 Hz Android displays.
#include "Game.hpp"
#include "Platform.hpp"

#include <EGL/egl.h>
#include <SDL.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <memory>
#include <mutex>
#include <string>
#include <thread>

namespace th12host::host {
void set_android_paths(const std::string& data_dir, const std::string& save_dir);
void shutdown_logging();
void record_last_error(const std::string& message);
void clear_last_error();
} // namespace th12host::host

namespace {

using namespace th12host;

std::mutex g_paths_mutex;
std::string g_data_dir;
std::string g_save_dir;

std::atomic<bool> g_session_active{false};
std::atomic<bool> g_backgrounded{false};
std::atomic<bool> g_terminating{false};
std::atomic<bool> g_audio_focus{true};
std::atomic<bool> g_needs_pause_and_save{false};
std::atomic<bool> g_audio_dirty{true};
std::atomic<int> g_in_pause_menu{0};
std::atomic<int> g_in_gameplay{0};
std::atomic<float> g_stick_x{0.0f};
std::atomic<float> g_stick_y{0.0f};

SDL_GameController* g_controller = nullptr;
SDL_JoystickID g_controller_id = -1;

void close_controller() {
    if (g_controller != nullptr) {
        SDL_GameControllerClose(g_controller);
        g_controller = nullptr;
        g_controller_id = -1;
    }
}

void open_first_controller() {
    if (g_controller != nullptr) return;
    const int count = SDL_NumJoysticks();
    for (int i = 0; i < count; ++i) {
        if (!SDL_IsGameController(i)) continue;
        g_controller = SDL_GameControllerOpen(i);
        if (g_controller != nullptr) {
            SDL_Joystick* joy = SDL_GameControllerGetJoystick(g_controller);
            g_controller_id = joy ? SDL_JoystickInstanceID(joy) : -1;
            host::log("TH12 Android: controller connected (%s)", SDL_GameControllerName(g_controller));
            return;
        }
    }
}

struct InputSnapshot {
    PadSample sample;
    u32 direct_bits = 0;
    float stick_x = 0.0f;
    float stick_y = 0.0f;
    bool snapshot = false;
};

InputSnapshot read_input() {
    InputSnapshot out;
    const Uint8* k = SDL_GetKeyboardState(nullptr);
    if (k != nullptr) {
        auto& d = out.sample.directions;
        if (k[SDL_SCANCODE_LEFT]) d |= InLeft;
        if (k[SDL_SCANCODE_RIGHT]) d |= InRight;
        if (k[SDL_SCANCODE_UP]) d |= InUp;
        if (k[SDL_SCANCODE_DOWN]) d |= InDown;

        // Keyboard and on-screen touch buttons bypass joy_buttons remapping so
        // an imported PC th12.cfg or Key Config edit never breaks touch buttons.
        if (k[SDL_SCANCODE_Z]) out.direct_bits |= InShot;
        if (k[SDL_SCANCODE_X]) out.direct_bits |= InBomb;
        if (k[SDL_SCANCODE_LSHIFT] || k[SDL_SCANCODE_RSHIFT]) out.direct_bits |= InFocus;
        if (k[SDL_SCANCODE_LCTRL] || k[SDL_SCANCODE_RCTRL]) out.direct_bits |= InSkip;
        if (k[SDL_SCANCODE_ESCAPE] || k[SDL_SCANCODE_AC_BACK]) out.direct_bits |= InPause;
        if (k[SDL_SCANCODE_RETURN] || k[SDL_SCANCODE_KP_ENTER]) out.direct_bits |= InEnter;
        if (k[SDL_SCANCODE_R]) out.direct_bits |= InRetry;
        out.snapshot = k[SDL_SCANCODE_F12] != 0;
    }

    if (g_controller != nullptr) {
        auto& d = out.sample.directions;
        const float sx = static_cast<float>(SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_LEFTX)) / 32767.0f;
        const float sy = static_cast<float>(SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_LEFTY)) / 32767.0f;
        if (SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_DPAD_LEFT) || sx < -0.3f) d |= InLeft;
        if (SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_DPAD_RIGHT) || sx > 0.3f) d |= InRight;
        if (SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_DPAD_UP) || sy < -0.3f) d |= InUp;
        if (SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_DPAD_DOWN) || sy > 0.3f) d |= InDown;

        const bool lt = SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_TRIGGERLEFT) > 8000;
        const bool rt = SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_TRIGGERRIGHT) > 8000;
        const bool pad[7]{
            SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_A) != 0,
            SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_B) != 0,
            SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_LEFTSHOULDER) != 0 || lt,
            SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_RIGHTSHOULDER) != 0 || rt,
            SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_START) != 0,
            SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_X) != 0,
            SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_Y) != 0,
        };
        for (u32 b = 0; b < 7; ++b) {
            if (pad[b]) out.sample.buttons |= (1u << b);
        }
        if (SDL_GameControllerGetButton(g_controller, SDL_CONTROLLER_BUTTON_BACK) != 0) {
            out.snapshot = true;
        }
    }

    out.stick_x = g_stick_x.load(std::memory_order_relaxed);
    out.stick_y = g_stick_y.load(std::memory_order_relaxed);

    return out;
}

int SDLCALL android_lifecycle_watch(void*, SDL_Event* event) {
    if (!event) return 1;
    switch (event->type) {
        case SDL_APP_WILLENTERBACKGROUND:
        case SDL_APP_DIDENTERBACKGROUND:
            g_backgrounded.store(true, std::memory_order_release);
            g_needs_pause_and_save.store(true, std::memory_order_release);
            g_audio_dirty.store(true, std::memory_order_release);
            break;
        case SDL_APP_WILLENTERFOREGROUND:
        case SDL_APP_DIDENTERFOREGROUND:
            g_backgrounded.store(false, std::memory_order_release);
            g_audio_dirty.store(true, std::memory_order_release);
            break;
        case SDL_APP_TERMINATING:
            g_terminating.store(true, std::memory_order_release);
            g_needs_pause_and_save.store(true, std::memory_order_release);
            break;
        default:
            break;
    }
    return 1;
}

void fatal_exit(const std::string& message) {
    __android_log_print(ANDROID_LOG_ERROR, "TH12", "fatal: %s", message.c_str());
    host::log("fatal: %s", message.c_str());
    host::record_last_error(message);
    host::shutdown_logging();
}

void query_drawable_size(SDL_Window* window, i32& w, i32& h) {
    w = 0;
    h = 0;
    SDL_GL_GetDrawableSize(window, &w, &h);
    EGLDisplay dpy = eglGetCurrentDisplay();
    EGLSurface surf = eglGetCurrentSurface(EGL_DRAW);
    if (dpy != EGL_NO_DISPLAY && surf != EGL_NO_SURFACE) {
        EGLint ew = 0;
        EGLint eh = 0;
        if (eglQuerySurface(dpy, surf, EGL_WIDTH, &ew) &&
            eglQuerySurface(dpy, surf, EGL_HEIGHT, &eh) &&
            ew > 0 && eh > 0) {
            w = ew;
            h = eh;
        }
    }
    if (w <= 0 || h <= 0) {
        w = 640;
        h = 480;
    }
}

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th12GameActivity_nativeSetPaths(
    JNIEnv* env, jclass, jstring dataDir, jstring saveDir, jstring overlayDir) {
    std::string data;
    std::string save;
    std::string overlay;
    if (dataDir != nullptr) {
        const char* chars = env->GetStringUTFChars(dataDir, nullptr);
        if (chars) {
            data.assign(chars);
            env->ReleaseStringUTFChars(dataDir, chars);
        }
    }
    if (saveDir != nullptr) {
        const char* chars = env->GetStringUTFChars(saveDir, nullptr);
        if (chars) {
            save.assign(chars);
            env->ReleaseStringUTFChars(saveDir, chars);
        }
    }
    if (overlayDir != nullptr) {
        const char* chars = env->GetStringUTFChars(overlayDir, nullptr);
        if (chars) {
            overlay.assign(chars);
            env->ReleaseStringUTFChars(overlayDir, chars);
        }
    }
    std::lock_guard<std::mutex> lock(g_paths_mutex);
    g_data_dir = std::move(data);
    g_save_dir = std::move(save);
    // The patched Archive.cpp probe runs in an upstream TU; the shared
    // languages dir reaches it through the environment.
    if (!overlay.empty()) {
        ::setenv("TH12_OVERLAY_DIR", overlay.c_str(), 1);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th12GameActivity_nativeSetAudioFocus(
    JNIEnv*, jclass, jboolean hasFocus) {
    g_audio_focus.store(hasFocus == JNI_TRUE, std::memory_order_release);
    g_audio_dirty.store(true, std::memory_order_release);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th12GameActivity_nativeSetTouchVector(
    JNIEnv*, jclass, jfloat x, jfloat y) {
    g_stick_x.store(std::clamp(static_cast<float>(x), -1.0f, 1.0f), std::memory_order_relaxed);
    g_stick_y.store(std::clamp(static_cast<float>(y), -1.0f, 1.0f), std::memory_order_relaxed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th12GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return g_in_pause_menu.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th12GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return g_in_gameplay.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" int SDL_main(int argc, char** argv) {
    if (g_session_active.exchange(true, std::memory_order_acq_rel)) {
        __android_log_print(ANDROID_LOG_WARN, "TH12", "TH12 session already active");
        return 0;
    }

    struct SessionGuard {
        ~SessionGuard() {
            g_in_pause_menu.store(0, std::memory_order_relaxed);
            g_in_gameplay.store(0, std::memory_order_relaxed);
            g_stick_x.store(0.0f, std::memory_order_relaxed);
            g_stick_y.store(0.0f, std::memory_order_relaxed);
            close_controller();
            g_session_active.store(false, std::memory_order_release);
        }
    } guard;

    g_backgrounded.store(false, std::memory_order_release);
    g_terminating.store(false, std::memory_order_release);
    g_needs_pause_and_save.store(false, std::memory_order_release);
    g_audio_dirty.store(true, std::memory_order_release);
    g_stick_x.store(0.0f, std::memory_order_relaxed);
    g_stick_y.store(0.0f, std::memory_order_relaxed);

    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        host::set_android_paths(g_data_dir, g_save_dir);
    }
    host::locate_data(argc, argv);
    host::clear_last_error();

    host::log("th12-android: data=%s save=%s",
              host::paths().data.c_str(),
              host::paths().save.c_str());

    if (!host::exists(host::paths().data_file("th12.dat"))) {
        fatal_exit("th12.dat not found in private TH12 storage. Re-import your Touhou 12 game files.");
        return 1;
    }
    if (!host::exists(host::paths().data_file("th12.exe"))) {
        fatal_exit("th12.exe (v1.00b) not found in private TH12 storage. Re-import your Touhou 12 game files.");
        return 1;
    }

    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");
    SDL_SetHint(SDL_HINT_ANDROID_BLOCK_ON_PAUSE, "0");

    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_EVENTS | SDL_INIT_GAMECONTROLLER) != 0) {
        fatal_exit(std::string("SDL init failed: ") + SDL_GetError());
        return 1;
    }

    SDL_AddEventWatch(android_lifecycle_watch, nullptr);
    open_first_controller();

    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
    SDL_GL_SetAttribute(SDL_GL_DOUBLEBUFFER, 1);

    SDL_Window* window = SDL_CreateWindow(
        "Touhou 12",
        SDL_WINDOWPOS_UNDEFINED,
        SDL_WINDOWPOS_UNDEFINED,
        0,
        0,
        SDL_WINDOW_OPENGL | SDL_WINDOW_FULLSCREEN_DESKTOP);
    if (!window) {
        fatal_exit(std::string("SDL window failed: ") + SDL_GetError());
        SDL_DelEventWatch(android_lifecycle_watch, nullptr);
        SDL_Quit();
        return 1;
    }

    SDL_GLContext context = SDL_GL_CreateContext(window);
    if (!context) {
        fatal_exit(std::string("OpenGL ES 3 context failed: ") + SDL_GetError());
        SDL_DestroyWindow(window);
        SDL_DelEventWatch(android_lifecycle_watch, nullptr);
        SDL_Quit();
        return 1;
    }
    SDL_GL_SetSwapInterval(1);

    auto game = std::make_unique<Game>();
    const double boot_start = host::seconds();
    if (!game->boot()) {
        const std::string why = game->error.empty() ? "Unable to start Touhou 12." : game->error;
        game.reset();
        SDL_GL_DeleteContext(context);
        SDL_DestroyWindow(window);
        SDL_DelEventWatch(android_lifecycle_watch, nullptr);
        SDL_Quit();
        fatal_exit(why);
        return 1;
    }
    host::log("th12-android: booted in %.2fs", host::seconds() - boot_start);

    auto sync_audio = [&]() {
        const bool paused = g_backgrounded.load(std::memory_order_acquire) ||
                            !g_audio_focus.load(std::memory_order_acquire);
        game->set_audio_suspended(paused);
    };
    sync_audio();

    // Locked 60 Hz frame pacing (safe on 60/90/120 Hz Android screens; bounded catch-up up to 4 ticks).
    constexpr double interval = 1.0 / 60.0;
    double debt = 0.0;
    double previous = host::seconds();
    double next_deadline = previous + interval;
    bool running = true;
    bool ok = true;
    bool snapshot_held = false;

    while (running && !g_terminating.load(std::memory_order_acquire)) {
        SDL_Event e;
        while (SDL_PollEvent(&e)) {
            if (e.type == SDL_QUIT || e.type == SDL_APP_TERMINATING) {
                running = false;
            } else if (e.type == SDL_CONTROLLERDEVICEADDED) {
                open_first_controller();
            } else if (e.type == SDL_CONTROLLERDEVICEREMOVED) {
                if (e.cdevice.which == g_controller_id) {
                    close_controller();
                    open_first_controller();
                }
            } else if (e.type == SDL_WINDOWEVENT) {
                if (e.window.event == SDL_WINDOWEVENT_FOCUS_LOST ||
                    e.window.event == SDL_WINDOWEVENT_MINIMIZED) {
                    game->focus_lost();
                    game->save_now();
                } else if (e.window.event == SDL_WINDOWEVENT_FOCUS_GAINED ||
                           e.window.event == SDL_WINDOWEVENT_RESTORED) {
                    previous = host::seconds();
                    next_deadline = previous + interval;
                    debt = 0.0;
                    g_audio_dirty.store(true, std::memory_order_release);
                }
            }
        }

        if (g_audio_dirty.exchange(false, std::memory_order_acq_rel)) {
            sync_audio();
        }

        if (g_needs_pause_and_save.exchange(false, std::memory_order_acq_rel)) {
            game->focus_lost();
            game->save_now();
        }

        if (g_backgrounded.load(std::memory_order_acquire)) {
            SDL_Delay(20);
            previous = host::seconds();
            next_deadline = previous + interval;
            debt = 0.0;
            continue;
        }

        // High-refresh-rate (90/120 Hz) pacing guard: sleep cleanly until 60 Hz boundary.
        double now = host::seconds();
        if (now + 0.001 < next_deadline) {
            const double wait_sec = next_deadline - now - 0.0005;
            if (wait_sec > 0.0) {
                std::this_thread::sleep_for(
                    std::chrono::microseconds(static_cast<long long>(wait_sec * 1e6)));
            }
            now = host::seconds();
        }

        const double delta = std::clamp(now - previous, 0.0, 0.1);
        previous = now;
        next_deadline = std::max(now, next_deadline + interval);
        if (next_deadline - now > interval * 2.0) {
            next_deadline = now + interval;
        }

        debt += delta;
        u32 ticks = static_cast<u32>(std::floor((debt + interval * 0.5) / interval));
        ticks = std::min(4u, std::max(ticks, 1u));
        debt = std::clamp(debt - static_cast<double>(ticks) * interval, -interval * 0.5, 0.1);

        const InputSnapshot input = read_input();
        game->set_android_direct_bits(input.direct_bits);
        game->set_android_stick(input.stick_x, input.stick_y);
        if (!game->frame(input.sample, ticks, now * 1000.0)) {
            ok = game->error.empty();
            break;
        }
        g_in_pause_menu.store(game->is_in_pause_menu() ? 1 : 0, std::memory_order_relaxed);
        g_in_gameplay.store(game->is_in_gameplay() ? 1 : 0, std::memory_order_relaxed);

        if (input.snapshot && !snapshot_held) {
            game->snapshot();
        }
        snapshot_held = input.snapshot;

        i32 w = 0;
        i32 h = 0;
        query_drawable_size(window, w, h);
        const double shown = host::seconds();
        game->present(w, h);
        SDL_GL_SwapWindow(window);
        game->presented((host::seconds() - shown) * 1000.0);
    }

    const std::string why = game->error;
    game->save_now();
    game.reset();

    SDL_DelEventWatch(android_lifecycle_watch, nullptr);
    SDL_GL_DeleteContext(context);
    SDL_DestroyWindow(window);
    SDL_Quit();

    if (!ok) {
        fatal_exit(why.empty() ? "Touhou 12 stopped unexpectedly." : why);
        return 1;
    }

    host::shutdown_logging();
    return 0;
}
