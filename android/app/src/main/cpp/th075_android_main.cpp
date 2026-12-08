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
// When the upstream API differs, patch th075_engine.cmake to expose these names.
//
// int   th075_engine_init(int argc, char** argv, int render_density);
// void  th075_engine_shutdown();
// bool  th075_engine_step();            // returns false when the engine wants to exit
// void  th075_engine_set_audio_suspended(bool suspended);
// void  th075_engine_set_touch(float stick_x, float stick_y);
// void  th075_engine_touch_event(int phase, int finger, float x, float y);
//
// If the upstream engine uses different names, add wrapper shims in
// th075_engine.cmake's patch step or here.
extern "C" int   th075_engine_init(int argc, char** argv, int render_density);
extern "C" void  th075_engine_shutdown();
extern "C" bool  th075_engine_step();
extern "C" void  th075_engine_set_audio_suspended(bool suspended);
extern "C" void  th075_engine_set_touch(float stick_x, float stick_y);
extern "C" void  th075_engine_touch_event(int phase, int finger, float x, float y);

// ---------------------------------------------------------------------------
// JNI-injected configuration, set by Th075GameActivity before the engine starts.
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
// Android host entry point: called from Th075GameActivity via JNI after the
// SDL surface and OpenGL context exist. Runs the engine main loop on this
// (SDL) thread with frame pacing and audio-focus/background handling.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075GameActivity_th075AndroidRun(JNIEnv* env, jclass) {
    const int render_density = render_density_for_gpu_mode(
        g_gpu_mode.load(std::memory_order_relaxed));

    LOGI("TH07.5 Android host starting (GPU mode=%d, render density=%d)",
         g_gpu_mode.load(std::memory_order_relaxed), render_density);

    // Build argv for the engine. th075 reads its data/save roots from argv or
    // from the TH075_DATA_DIR / TH075_SAVE_DIR environment variables set by
    // nativeSetPaths.
    char* argv[4] = {
        const_cast<char*>("th075"),
        const_cast<char*>("--android"),
        nullptr,
        nullptr,
    };
    int argc = 2;

    if (th075_engine_init(argc, argv, render_density) != 0) {
        LOGE("th075_engine_init failed");
        return;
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
    LOGI("TH07.5 Android host stopped");
}

// ---------------------------------------------------------------------------
// JNI exports called from Th075GameActivity.

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075GameActivity_nativeSetPaths(JNIEnv* env, jclass,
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

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075GameActivity_nativeSetAudioFocus(JNIEnv*, jclass, jboolean focused) {
    g_audio_focused.store(focused != JNI_FALSE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075GameActivity_nativeSetTouchVector(JNIEnv*, jclass,
                                                               jfloat x, jfloat y) {
    g_stick_x.store(x, std::memory_order_relaxed);
    g_stick_y.store(y, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075GameActivity_nativeSetTouchEvent(JNIEnv*, jclass,
                                                              jint phase, jint finger,
                                                              jfloat x, jfloat y) {
    g_touch_phase.store(phase, std::memory_order_relaxed);
    g_touch_finger.store(finger, std::memory_order_relaxed);
    g_touch_x.store(x, std::memory_order_relaxed);
    g_touch_y.store(y, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th075GameActivity_nativeSetGpuMode(JNIEnv*, jclass, jint mode) {
    g_gpu_mode.store(static_cast<int>(mode), std::memory_order_relaxed);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_touhou_android_Th075GameActivity_nativeGetGpuMode(JNIEnv*, jclass) {
    return g_gpu_mode.load(std::memory_order_relaxed);
}

extern "C" JNIEXPORT jint JNICALL
Java_org_touhou_android_Th075GameActivity_nativeGetRenderDensity(JNIEnv*, jclass) {
    return render_density_for_gpu_mode(g_gpu_mode.load(std::memory_order_relaxed));
}
