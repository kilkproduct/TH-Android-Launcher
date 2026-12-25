/*
 * th075_android_main.cpp — Android host for Touhou 07.5 (Immaterial and Missing Power)
 *
 * Drives the vendored saekaze/th075-switch engine on Android with
 * SDL2 + OpenGL ES 3.
 *
 * Upstream engine: saekaze/th075-switch (https://github.com/saekaze/th075-switch)
 * — CC0-1.0, with game logic descending from Goan114/th075 (now 404).
 * This Android host and th075_engine_shim.cpp: MIT License.
 *
 * Users must import their own TH07.5 game data via the launcher's folder picker;
 * the APK ships no Touhou copyrighted assets.
 *
 * Part of Issue #22 (TH07.5 native Android ARM64 port) and Issue #17
 * (debt-based 60 Hz frame pacing for Mali GPU overheating / battery).
 */

#include <SDL.h>
#include <SDL_opengles2.h>
#include <EGL/egl.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>

static const char* kLogTag = "TH075Android";

#define LOGI(...)  __android_log_print(ANDROID_LOG_INFO,    kLogTag, __VA_ARGS__)
#define LOGE(...)  __android_log_print(ANDROID_LOG_ERROR,   kLogTag, __VA_ARGS__)
#define LOGW(...)  __android_log_print(ANDROID_LOG_WARN,    kLogTag, __VA_ARGS__)

// ---------------------------------------------------------------------------
// The th075 engine exposes a C host interface. These are declared here and
// implemented by the upstream engine source (compiled into libth075.so).
//
// int   th075_engine_init(int argc, char** argv, int render_density);
// void  th075_engine_shutdown();
// bool  th075_engine_step();            // returns false when the engine wants to exit
// void  th075_engine_set_audio_suspended(bool suspended);
// void  th075_engine_set_touch(float stick_x, float stick_y);
// void  th075_engine_touch_event(int phase, int finger, float x, float y);
// const char* th075_engine_last_error();    // last file that failed to open, or ""
// const char* th075_engine_fatal_message(); // engine's own fatal message, or ""
// bool        th075_engine_is_in_pause_menu();
//
// Implemented by th075_engine_shim.cpp on top of the vendored
// saekaze/th075-switch Application (the role upstream's src/main.cpp plays
// on desktop and Switch).
extern "C" int     th075_engine_init(int argc, char** argv, int render_density);
extern "C" void    th075_engine_shutdown();
extern "C" bool    th075_engine_step();
extern "C" void    th075_engine_set_audio_suspended(bool suspended);
extern "C" void    th075_engine_set_touch(float stick_x, float stick_y);
extern "C" void    th075_engine_touch_event(int phase, int finger, float x, float y);
extern "C" const char* th075_engine_last_error();
extern "C" const char* th075_engine_fatal_message();
extern "C" bool    th075_engine_is_in_pause_menu();

// ---------------------------------------------------------------------------
// JNI-injected configuration, set by Th075Native / Th075GameActivity.
std::atomic<bool>   g_audio_focused{true};
std::atomic<bool>   g_backgrounded{false};
std::atomic<int>    g_gpu_mode{0};         // 0=performance, 1=balanced, 2=power saver
std::atomic<float>  g_stick_x{0.0f};
std::atomic<float>  g_stick_y{0.0f};
std::atomic<int>    g_touch_phase{-1};     // -1 none, 0 down, 1 move, 2 up
std::atomic<int>    g_touch_finger{-1};
std::atomic<float>  g_touch_x{0.0f};
std::atomic<float>  g_touch_y{0.0f};

// Storage roots passed from Java (data dir + save dir).
char g_data_dir[4096]  = "";
char g_save_dir[4096]  = "";

// Last error / fatal message for the current launch.
char g_last_error[4096]   = "";
char g_last_fatal[4096]   = "";

// ---------------------------------------------------------------------------
// Frame pacing (Issue #17 / #24): the SDL thread sleeps in
// SDL_WaitEventTimeout until the next 60 Hz step is due (see the main loop).
// The sleep wakes immediately for touch/lifecycle events, so input latency
// does not grow while the thread stops busy-polling between ticks. The old
// scheme ran a second debt accumulator in the host on top of the engine
// cadence and stepped even when no tick was due, which on Mali-G615 MC2 and
// other mobile GPUs burned power/heat in a ~1000 Hz poll/pump spin. The
// engine's FrameCadence still bounds catch-up ticks after a real stall.

inline double now_ms() {
    // SDL2 (this engine links SDL2::SDL2): SDL_GetTicks64 already returns
    // milliseconds - the SDL3 ns-returning SDL_GetTicksNS does not exist here.
    return static_cast<double>(SDL_GetTicks64());
}

// GPU mode -> render density. Power Saver / Balanced = 1x; Performance = 2x.
// Unknown modes stay at 1x: an unrecognized value must never silently pick
// the expensive path on a Mali device (Issue #23's failure class).
int render_density_for_gpu_mode(int mode) {
    switch (mode) {
        case 0: return 2;   // performance (explicit choice only)
        case 1: return 1;   // balanced
        case 2: return 1;   // power saver
        default: return 1;
    }
}

// ---------------------------------------------------------------------------
// JNI exports called from Th075Native (Java_org_touhou_android_Th075Native_*).
// These match the `external fun` declarations in Th075Native.kt.

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_setStoragePaths(JNIEnv* env, jclass,
                                                    jstring data_dir, jstring save_dir) {
    auto copy = [env](jstring s, char* out, size_t out_size) {
        if (!s) { out[0] = '\0'; return; }
        const char* c = env->GetStringUTFChars(s, nullptr);
        if (!c) { out[0] = '\0'; return; }
        std::strncpy(out, c, out_size - 1);
        out[out_size - 1] = '\0';
        env->ReleaseStringUTFChars(s, c);
    };
    copy(data_dir, g_data_dir, sizeof(g_data_dir));
    copy(save_dir, g_save_dir, sizeof(g_save_dir));
    setenv("TH075_DATA_DIR", g_data_dir, 1);
    setenv("TH075_SAVE_DIR", g_save_dir, 1);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th075Native_lastLaunchFailure(JNIEnv* env, jclass) {
    return env->NewStringUTF(g_last_error[0] ? g_last_error : "");
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th075Native_lastFatalMessage(JNIEnv* env, jclass) {
    return env->NewStringUTF(g_last_fatal[0] ? g_last_fatal : "");
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_setTouchVector(JNIEnv*, jclass,
                                                   jfloat x, jfloat y) {
    g_stick_x.store(x, std::memory_order_relaxed);
    g_stick_y.store(y, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_setGpuMode(JNIEnv*, jclass, jint mode) {
    g_gpu_mode.store(static_cast<int>(mode), std::memory_order_relaxed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th075Native_isInPauseMenu(JNIEnv*, jclass) {
    return th075_engine_is_in_pause_menu() ? JNI_TRUE : JNI_FALSE;
}

// This file is only compiled when th075-upstream is present, so its presence is
// the answer: the library the host loaded is the engine, not the stub.
extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th075Native_engineBundled(JNIEnv*, jclass) {
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_beginSession(JNIEnv*, jclass) {
    g_last_error[0] = '\0';
    g_last_fatal[0] = '\0';
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_endSession(JNIEnv*, jclass) {
    // Nothing to clean up here; engine shutdown happens via SDL_main return.
}

// ---------------------------------------------------------------------------
// SDL_main: the engine runs on the SDL thread, started by SDLActivity.
//
// SDLActivity loads SDL2 + libth075.so and calls SDL_main. This is the engine
// entry point. It applies GPU-mode render density, then runs the engine's own
// main loop with debt-based 60 Hz frame pacing.
extern "C" int SDL_main(int argc, char* argv[]) {
    (void)argc;
    (void)argv;
    // GPU-mode render density: 2 only for an explicit Performance choice
    // (Th075GameActivity gates on the gpu_mode pref being present - Issue #23
    // class: default installs stay at 1x on Mali).
    const int render_density = render_density_for_gpu_mode(
        g_gpu_mode.load(std::memory_order_relaxed));

    LOGI("TH07.5 Android SDL_main starting (GPU mode=%d, render density=%d)",
         g_gpu_mode.load(std::memory_order_relaxed), render_density);

    // SDL video/audio subsystems are opened by the engine itself (Renderer::
    // initialize and AudioDevice::initialize), exactly as upstream's main()
    // relies on; SDL_Init here only guarantees the event/keyboard state the
    // input sampler reads.
    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_AUDIO | SDL_INIT_GAMECONTROLLER) != 0) {
        LOGE("SDL_Init failed: %s", SDL_GetError());
        std::strncpy(g_last_fatal, "SDL_Init failed", sizeof(g_last_fatal) - 1);
        g_last_fatal[sizeof(g_last_fatal) - 1] = '\0';
        return 1;
    }

    // argv[1] seeds locate_data with the imported data root; the save root
    // travels as TH075_SAVE_DIR (both published by setStoragePaths).
    char* argv_local[3] = {
        const_cast<char*>("th075"),
        g_data_dir[0] ? g_data_dir : const_cast<char*>("."),
        nullptr,
    };
    int argc_local = 2;

    // Initialize the engine. If it fails, record the error and return.
    if (th075_engine_init(argc_local, argv_local, render_density) != 0) {
        const char* err = th075_engine_last_error();
        std::strncpy(g_last_error, err ? err : "engine init failed",
                     sizeof(g_last_error) - 1);
        g_last_error[sizeof(g_last_error) - 1] = '\0';
        LOGE("th075_engine_init failed: %s", g_last_error);
        SDL_Quit();
        return 1;
    }

    bool running = true;
    auto handle_event = [&](const SDL_Event& event) {
        switch (event.type) {
            case SDL_QUIT:
                running = false;
                break;
            // SDL2 lifecycle event names (SDL3 would call these
            // SDL_EVENT_WILL_ENTER_BACKGROUND and friends).
            case SDL_APP_WILLENTERBACKGROUND:
            case SDL_APP_DIDENTERBACKGROUND:
                g_backgrounded.store(true, std::memory_order_relaxed);
                break;
            case SDL_APP_WILLENTERFOREGROUND:
            case SDL_APP_DIDENTERFOREGROUND:
                g_backgrounded.store(false, std::memory_order_relaxed);
                break;
            default:
                break;
        }
    };

    constexpr double kStepIntervalMs = 1000.0 / 60.0;
    double next_step_ms = now_ms() + kStepIntervalMs;
    while (running) {
        // Audio suspension when backgrounded or audio focus lost.
        const bool want_suspend =
            g_backgrounded.load(std::memory_order_relaxed) ||
            !g_audio_focused.load(std::memory_order_relaxed);
        th075_engine_set_audio_suspended(want_suspend);

        if (g_backgrounded.load(std::memory_order_relaxed)) {
            SDL_Delay(50);
            // Drop the owed slots: a foreground return must not burst them.
            next_step_ms = now_ms() + kStepIntervalMs;
            continue;
        }

        // Sleep until the next 60 Hz step is due. WaitEventTimeout wakes for
        // touch/lifecycle events immediately, so arriving input is handled
        // at the top of the next iteration without a polling spin.
        const double now = now_ms();
        if (now < next_step_ms) {
            SDL_Event event;
            const auto wait_ms =
                static_cast<Uint32>(std::ceil(next_step_ms - now));
            if (SDL_WaitEventTimeout(&event, wait_ms)) {
                handle_event(event);
            }
            if (now_ms() < next_step_ms) {
                continue;
            }
        }

        // Pump SDL events (window focus, lifecycle, quit).
        SDL_Event event;
        while (SDL_PollEvent(&event)) {
            handle_event(event);
        }

        // Deliver pending touch event to the engine (one per frame).
        int phase = g_touch_phase.exchange(-1, std::memory_order_acq_rel);
        if (phase >= 0) {
            th075_engine_touch_event(
                phase,
                g_touch_finger.load(std::memory_order_relaxed),
                g_touch_x.load(std::memory_order_relaxed),
                g_touch_y.load(std::memory_order_relaxed));
        }

        // Joystick / virtual stick vector (TouchBoard feeds this every frame).
        th075_engine_set_touch(
            g_stick_x.load(std::memory_order_relaxed),
            g_stick_y.load(std::memory_order_relaxed));

        // One engine step (input + logic + render).
        if (!th075_engine_step()) {
            // Distinguish a clean title-menu Exit from a failure: the report
            // path reads g_last_error in onDestroy.
            const char* err = th075_engine_last_error();
            if (err && err[0]) {
                std::strncpy(g_last_error, err, sizeof(g_last_error) - 1);
                g_last_error[sizeof(g_last_error) - 1] = '\0';
                LOGE("th075_engine_step failed: %s", g_last_error);
            }
            running = false;
        }
        next_step_ms += kStepIntervalMs;
        const double after_ms = now_ms();
        if (next_step_ms < after_ms - 4.0 * kStepIntervalMs) {
            // Long stall (debugger, GC, background return): resync instead
            // of bursting. Shorter overruns keep their owed slots — the
            // loop runs them back-to-back and the cadence's retained debt
            // emits the matching ticks, so game time tracks real time
            // instead of silently slowing whenever a frame runs long.
            next_step_ms = after_ms + kStepIntervalMs;
        }
    }

    th075_engine_shutdown();
    SDL_Quit();
    LOGI("TH07.5 Android SDL_main stopped");
    return 0;
}
