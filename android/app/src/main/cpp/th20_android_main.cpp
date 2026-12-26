#include "Host.hpp"
#include "GlImports.hpp"
#include "wasm-rt-impl.h"

#include <SDL2/SDL.h>
#include <android/log.h>
#include <jni.h>
#include <pthread.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>

#define TH20_LOG_TAG "TH20Android"
#define TH20_LOGI(...) __android_log_print(ANDROID_LOG_INFO, TH20_LOG_TAG, __VA_ARGS__)
#define TH20_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TH20_LOG_TAG, __VA_ARGS__)

namespace th20n {
w2c_th20 module;
std::uint32_t wasm_malloc(std::uint32_t bytes) { return w2c_th20_malloc(&module, bytes); }
void wasm_free(std::uint32_t address) { if (address) w2c_th20_free(&module, address); }

bool host_keys[512]{};

namespace {
// Issue #23: Mali GPUs (e.g. G615 MC2) stutter at 2x render density. Default to 1x
// so audio stays smooth; Balanced/Power Saver GPU modes keep it at 1x, Performance
// can request 2x via nativeSetRenderDensity if the engine exposes it.
int density = 1;
int targets = 1;
}
int render_density() { return density; }
int target_density() { return std::min(targets, density); }
}  // namespace th20n

using namespace th20n;

namespace {

w2c_env env{&module};
w2c_th20n services{&module};
w2c_wasi__snapshot__preview1 wasi{&module};
int exit_code = 0;
bool module_exited = false;
std::string fatal_message;

std::mutex g_path_mutex;
std::string g_data_dir;
std::string g_save_dir;

std::atomic<float> g_stick_x{0.0f};
std::atomic<float> g_stick_y{0.0f};
std::atomic<bool> g_audio_focus{true};
std::atomic<bool> g_backgrounded{false};
std::atomic<bool> g_quit_requested{false};

void write_last_error(const std::string& headline, const std::string& detail = {}) {
    std::string dir;
    {
        std::lock_guard<std::mutex> lock(g_path_mutex);
        dir = g_save_dir;
    }
    if (dir.empty()) return;
    const std::string path = dir + "/last_error.txt";
    if (FILE* f = std::fopen(path.c_str(), "wb")) {
        std::fprintf(f, "%s\n", headline.c_str());
        if (!detail.empty()) {
            std::fprintf(f, "\n%s\n", detail.c_str());
        }
        std::fclose(f);
    }
}

void sync_audio_suspend() {
    const bool suspended =
        g_backgrounded.load(std::memory_order_acquire) ||
        !g_audio_focus.load(std::memory_order_acquire);
    th20n::set_audio_suspended(suspended);
}

template <class F>
bool guarded(const char* what, F&& call) {
    const wasm_rt_trap_t trap = wasm_rt_trap_t(wasm_rt_impl_try());
    if (trap == WASM_RT_TRAP_NONE) {
        call();
        return !module_exited;
    }
    if (module_exited) return false;
    TH20_LOGE("%s: wasm trap: %s", what, wasm_rt_strerror(trap));
    fatal_message = std::string(what) + ": wasm trap (" + wasm_rt_strerror(trap) + ")";
    exit_code = 2;
    return false;
}

int SDLCALL th20_lifecycle_filter(void*, SDL_Event* event) {
    if (!event) return 1;
    switch (event->type) {
        case SDL_APP_WILLENTERBACKGROUND:
        case SDL_APP_DIDENTERBACKGROUND:
            g_backgrounded.store(true, std::memory_order_release);
            sync_audio_suspend();
            break;
        case SDL_APP_WILLENTERFOREGROUND:
        case SDL_APP_DIDENTERFOREGROUND:
            g_backgrounded.store(false, std::memory_order_release);
            sync_audio_suspend();
            break;
        case SDL_APP_TERMINATING:
            g_quit_requested.store(true, std::memory_order_release);
            break;
        default:
            break;
    }
    return 1;
}

void run_game() {
    wasm_rt_init();
    wasm2c_th20_instantiate(&module, &env, &services, &wasi);
    if (!guarded("initialize", [] { w2c_th20_0x5Finitialize(&module); })) {
        if (fatal_message.empty()) fatal_message = "module start-up failed";
        return;
    }
    // Mark the virtual gamepad connected BEFORE sdl_game_open so TH20's startup
    // Controller::initialize_direct_input() enumerates and binds slot 0.
    pad() = {};
    pad().connected = true;
    const double begin = now_ms();
    std::uint32_t opened = 0;
    if (!guarded("sdl_game_open", [&] { opened = w2c_th20_sdl_game_open(&module, 0, 0); }) || !opened) {
        if (fatal_message.empty()) fatal_message = "game start-up failed (check th20.dat and msgothic.ttc)";
        return;
    }
    TH20_LOGI("TH20 opened in %.1fs", (now_ms() - begin) / 1000.0);
    guarded("sdl_loop_start", [] { w2c_th20_sdl_loop_start(&module); });
    sync_audio_suspend();

    constexpr double frame_ms = 1000.0 / 60.0;
    double debt_ms = 0.0;
    double previous_ms = now_ms();
    bool running = true;

    while (running && !g_quit_requested.load(std::memory_order_acquire)) {
        SDL_Event e;
        while (SDL_PollEvent(&e)) {
            if (e.type == SDL_QUIT) running = false;
        }
        if (g_backgrounded.load(std::memory_order_acquire)) {
            SDL_Delay(25);
            previous_ms = now_ms();
            debt_ms = 0.0;
            continue;
        }

        // Fixed-step accumulator at exactly 1/60 s.
        //
        // The previous build handed each frame the accumulated real dt
        // (8–50 ms, variable). On device that was worse, not better: this
        // engine mixes audio inside the wasm frame and pushes it to a
        // queued SDL device, so a variable dt means variable sample
        // counts per push — the queue starves or floods irregularly
        // (audible glitching), and frames present at irregular intervals
        // (visible stutter). TH19 tolerates variable dt because it is a
        // native engine whose SDL audio callback pulls samples
        // independently of frame pacing; TH20's wasm host has no such
        // decoupling.
        //
        // So: run whole 1/60 steps, up to kMaxCatchUpSteps per iteration,
        // discarding any deeper backlog. Catch-up keeps real-time under
        // transient load (a 25 ms frame is followed by a double step);
        // the cap means sustained overload degrades to gentle slow-motion
        // with steady audio instead of a spiral of bursts.
        const double now = now_ms();
        debt_ms += std::clamp(now - previous_ms, 0.0, 250.0);
        previous_ms = now;
        if (debt_ms < frame_ms * 0.5) {
            SDL_Delay(1);
            continue;
        }

        constexpr int kMaxCatchUpSteps = 3;
        int steps = 0;
        bool frame_failed = false;
        while (debt_ms >= frame_ms && steps < kMaxCatchUpSteps) {
            // Feed continuous analog stick axes from Th20TouchBoard into virtual gamepad.
            auto& p = pad();
            p = {};
            p.connected = true;
            const float sx = std::clamp(g_stick_x.load(std::memory_order_relaxed), -1.0f, 1.0f);
            const float sy = std::clamp(g_stick_y.load(std::memory_order_relaxed), -1.0f, 1.0f);
            p.axes[0] = static_cast<std::int16_t>(sx * 32767.0f);
            p.axes[1] = static_cast<std::int16_t>(sy * 32767.0f);

            std::memset(host_keys, 0, sizeof host_keys);
            int key_count = 0;
            const Uint8* physical = SDL_GetKeyboardState(&key_count);
            if (physical) {
                const int limit = std::min(key_count, static_cast<int>(sizeof(host_keys)));
                for (int sc = 0; sc < limit; ++sc) {
                    if (physical[sc]) host_keys[sc] = true;
                }
                if (SDL_SCANCODE_AC_BACK < key_count && physical[SDL_SCANCODE_AC_BACK]) {
                    host_keys[SDL_SCANCODE_ESCAPE] = true;
                }
            }

            std::uint32_t status = 0;
            if (!guarded("frame", [&] { status = w2c_th20_th20n_frame(&module, 1.0 / 60.0); })) {
                frame_failed = true;
                break;
            }
            debt_ms -= frame_ms;
            steps++;
            if (std::int32_t(status) > 0) {
                TH20_LOGI("TH20 finished normally (status %d)", std::int32_t(status));
                running = false;
                break;
            }
        }
        if (frame_failed) break;
        // Drop a backlog deeper than the catch-up cap rather than
        // spiralling; keep the sub-step remainder so steady 60 Hz pacing
        // does not drift.
        if (debt_ms >= frame_ms) debt_ms = 0.0;
    }

    guarded("application_save", [] { w2c_th20_application_save(&module, 0); });
    guarded("sdl_game_close", [] { w2c_th20_sdl_game_close(&module); });
}

void* thread_entry(void*) {
    run_game();
    return nullptr;
}

}  // namespace

extern "C" [[noreturn]] void th20n_module_exit(int code) {
    module_exited = true;
    exit_code = code;
    TH20_LOGI("TH20 module exit(%d)", code);
    wasm_rt_trap(WASM_RT_TRAP_UNREACHABLE);
}

extern "C" {

JNIEXPORT void JNICALL
Java_org_touhou_android_Th20GameActivity_nativeSetPaths(
    JNIEnv* env_jni,
    jclass,
    jstring jDataDir,
    jstring jSaveDir,
    jstring jOverlayDir
) {
    auto read = [&](jstring s) -> std::string {
        if (!s) return {};
        const char* p = env_jni->GetStringUTFChars(s, nullptr);
        std::string out = p ? p : "";
        if (p) env_jni->ReleaseStringUTFChars(s, p);
        return out;
    };
    std::string overlay = read(jOverlayDir);
    {
        std::lock_guard<std::mutex> lock(g_path_mutex);
        g_data_dir = read(jDataDir);
        g_save_dir = read(jSaveDir);
    }
    // The patched Wasi.cpp probe runs in an upstream TU; the shared
    // languages dir reaches it through the environment.
    if (!overlay.empty()) {
        ::setenv("TH20_OVERLAY_DIR", overlay.c_str(), 1);
    }
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th20GameActivity_nativeSetAudioFocus(JNIEnv*, jclass, jboolean focused) {
    g_audio_focus.store(focused == JNI_TRUE, std::memory_order_release);
    sync_audio_suspend();
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th20GameActivity_nativeSetTouchVector(JNIEnv*, jclass, jfloat x, jfloat y) {
    g_stick_x.store(x, std::memory_order_relaxed);
    g_stick_y.store(y, std::memory_order_relaxed);
}

// Issue #23: GPU-aware render density for Mali GPUs. The launcher only asks
// for 2x on an explicit Performance choice (Th20GameActivity gates on the
// gpu_mode pref being present); default installs stay at 1x.
JNIEXPORT void JNICALL
Java_org_touhou_android_Th20GameActivity_nativeSetRenderDensity(JNIEnv*, jclass, jint density_value) {
    density = std::max(1, std::min(2, static_cast<int>(density_value)));
    TH20_LOGI("render density -> %d (requested %d)", density, static_cast<int>(density_value));
}

int SDL_main(int argc, char* argv[]) {
    (void)argc;
    (void)argv;

    exit_code = 0;
    module_exited = false;
    fatal_message.clear();
    g_quit_requested.store(false, std::memory_order_release);
    g_backgrounded.store(false, std::memory_order_release);

    {
        std::lock_guard<std::mutex> lock(g_path_mutex);
        paths().data = g_data_dir;
        paths().save = g_save_dir;
    }
    make_directory(paths().save);
    TH20_LOGI("Starting TH20 (data=%s, save=%s, density=%d)", paths().data.c_str(), paths().save.c_str(), density);

    if (!exists(paths().data + "/th20.dat")) {
        write_last_error("TH20 could not start", "Missing th20.dat in " + paths().data);
        return 1;
    }

    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_EVENTS) != 0) {
        write_last_error("TH20 could not initialize SDL2", SDL_GetError());
        return 1;
    }

    SDL_AddEventWatch(th20_lifecycle_filter, nullptr);

    // wasm2c compiles wasm call frames into native stack frames; allocate a 16 MiB stack.
    constexpr std::size_t kStackSize = 16 * 1024 * 1024;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setstacksize(&attr, kStackSize);
    pthread_t thread{};
    if (pthread_create(&thread, &attr, thread_entry, nullptr) != 0) {
        pthread_attr_destroy(&attr);
        write_last_error("TH20 could not start", "Failed to create game thread");
        SDL_DelEventWatch(th20_lifecycle_filter, nullptr);
        SDL_Quit();
        return 1;
    }
    pthread_attr_destroy(&attr);
    pthread_join(thread, nullptr);

    SDL_DelEventWatch(th20_lifecycle_filter, nullptr);
    SDL_Quit();

    if (!fatal_message.empty()) {
        TH20_LOGE("TH20 fatal: %s", fatal_message.c_str());
        write_last_error("TH20 could not start", fatal_message);
        return exit_code ? exit_code : 1;
    }
    TH20_LOGI("TH20 exited cleanly");
    return exit_code;
}

}  // extern "C"
