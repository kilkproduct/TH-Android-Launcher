/*
 * th075_android_main.cpp — Android host for Touhou 07.5 (Immaterial and Missing Power)
 *
 * Drives the Goan114/th075 engine on Android with SDL2 + OpenGL ES 3.
 *
 * Upstream engine: Goan114/th075 (https://github.com/Goan114/th075) — zlib/libpng license.
 * Switch port reference: saekaze/th075-switch (https://github.com/saekaze/th075-switch) — zlib/libpng license.
 * This Android host: MIT License.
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
//
// If the upstream engine uses different names, add wrapper shims in
// th075_engine.cmake's patch step or here.
extern "C" int     th075_engine_init(int argc, char** argv, int render_density);
extern "C" void    th075_engine_shutdown();
extern "C" bool    th075_engine_step();
extern "C" void    th075_engine_set_audio_suspended(bool suspended);
extern "C" void    th075_engine_set_touch(float stick_x, float stick_y);
extern "C" void    th075_engine_touch_event(int phase, int finger, float x, float y);
extern "C" const char* th075_engine_last_error();
extern "C" const char* th075_engine_fatal_message();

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
// Frame pacing (Issue #17 / #24): debt-based 60 Hz cap.
//
// Replaces an unbounded SDL_Delay(1) max-speed spin. On Mali-G615 MC2 and other
// mobile GPUs this keeps the render thread from burning power/heat and prevents
// the overrun startup crashes seen on some long-play titles.
constexpr double kTargetFrameMs = 1000.0 / 60.0;
double g_frame_debt_ms = 0.0;
double g_frame_previous_ms = 0.0;
bool   g_frame_pacing_initialized = false;

inline double now_ms() {
    return static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
}

void frame_pace() {
    if (!g_frame_pacing_initialized) {
        g_frame_previous_ms = now_ms();
        g_frame_pacing_initialized = true;
        return;
    }
    const double now = now_ms();
    g_frame_debt_ms += now - g_frame_previous_ms;
    g_frame_previous_ms = now;
    if (g_frame_debt_ms < kTargetFrameMs * 0.5) {
        SDL_Delay(1);
        return;
    }
    g_frame_debt_ms = std::clamp(g_frame_debt_ms - kTargetFrameMs,
                                 -kTargetFrameMs * 0.5, kTargetFrameMs * 2.0);
}

// GPU mode -> render density. Power Saver / Balanced = 1x; Performance = 2x.
int render_density_for_gpu_mode(int mode) {
    switch (mode) {
        case 0: return 2;   // performance
        case 1: return 1;   // balanced
        case 2: return 1;   // power saver
        default: return 2;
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
    return JNI_FALSE;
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
    // Apply GPU-mode render density hint before the engine creates its window.
    const int render_density = render_density_for_gpu_mode(
        g_gpu_mode.load(std::memory_order_relaxed));
    char density_env[8];
    std::snprintf(density_env, sizeof(density_env), "%d", render_density);
    setenv("TH075_RENDER_DENSITY", density_env, 1);

    LOGI("TH07.5 Android SDL_main starting (GPU mode=%d, render density=%d)",
         g_gpu_mode.load(std::memory_order_relaxed), render_density);

    // Initialize SDL with video + audio + game controller (joystick).
    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_AUDIO | SDL_INIT_GAMECONTROLLER) != 0) {
        LOGE("SDL_Init failed: %s", SDL_GetError());
        std::strncpy(g_last_fatal, "SDL_Init failed", sizeof(g_last_fatal) - 1);
        g_last_fatal[sizeof(g_last_fatal) - 1] = '\0';
        return 1;
    }

    // Request an OpenGL ES 3 context on Android.
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_ES);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
    SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 0);
    SDL_GL_SetAttribute(SDL_GL_DOUBLEBUFFER, 1);
    SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, 24);

    // Fullscreen landscape window; Android SurfaceView owns the size.
    SDL_Window* window = SDL_CreateWindow(
        "Touhou 07.5 - Immaterial and Missing Power",
        SDL_WINDOWPOS_UNDEFINED, SDL_WINDOWPOS_UNDEFINED,
        1280, 720,
        SDL_WINDOW_OPENGL | SDL_WINDOW_FULLSCREEN | SDL_WINDOW_RESIZABLE);
    if (!window) {
        LOGE("SDL_CreateWindow failed: %s", SDL_GetError());
        std::strncpy(g_last_fatal, "SDL_CreateWindow failed", sizeof(g_last_fatal) - 1);
        g_last_fatal[sizeof(g_last_fatal) - 1] = '\0';
        SDL_Quit();
        return 1;
    }
    SDL_SetWindowFullscreen(window, SDL_TRUE);
    SDL_ShowWindow(window);

    SDL_GLContext gl_context = SDL_GL_CreateContext(window);
    if (!gl_context) {
        LOGE("SDL_GL_CreateContext failed: %s", SDL_GetError());
        std::strncpy(g_last_fatal, "SDL_GL_CreateContext failed", sizeof(g_last_fatal) - 1);
        g_last_fatal[sizeof(g_last_fatal) - 1] = '\0';
        SDL_DestroyWindow(window);
        SDL_Quit();
        return 1;
    }
    SDL_GL_MakeCurrent(window, gl_context);

    // Build argv for the engine.
    char* argv_local[4] = {
        const_cast<char*>("th075"),
        const_cast<char*>("--android"),
        nullptr,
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
        SDL_GL_DeleteContext(gl_context);
        SDL_DestroyWindow(window);
        SDL_Quit();
        return 1;
    }

    bool running = true;
    while (running) {
        // Pump SDL events (window focus, lifecycle, quit).
        SDL_Event event;
        while (SDL_PollEvent(&event)) {
            switch (event.type) {
                case SDL_QUIT:
                    running = false;
                    break;
                case SDL_EVENT_WILL_ENTER_BACKGROUND:
                case SDL_EVENT_DID_ENTER_BACKGROUND:
                    g_backgrounded.store(true, std::memory_order_relaxed);
                    break;
                case SDL_EVENT_WILL_ENTER_FOREGROUND:
                case SDL_EVENT_DID_ENTER_FOREGROUND:
                    g_backgrounded.store(false, std::memory_order_relaxed);
                    break;
                default:
                    break;
            }
        }

        // Audio suspension when backgrounded or audio focus lost.
        const bool want_suspend =
            g_backgrounded.load(std::memory_order_relaxed) ||
            !g_audio_focused.load(std::memory_order_relaxed);
        th075_engine_set_audio_suspended(want_suspend);

        if (g_backgrounded.load(std::memory_order_relaxed)) {
            SDL_Delay(50);
            continue;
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

        // Frame pacing: sleep until the next 60 Hz frame is due.
        frame_pace();

        // One engine step (input + logic + render).
        if (!th075_engine_step()) {
            running = false;
        }
    }

    th075_engine_shutdown();
    SDL_GL_DeleteContext(gl_context);
    SDL_DestroyWindow(window);
    SDL_Quit();
    LOGI("TH07.5 Android SDL_main stopped");
    return 0;
}
