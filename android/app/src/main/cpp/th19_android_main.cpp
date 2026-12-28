#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <string>
#include <vector>

#include "msg_jdiff.hpp"
#include "th19_render_config.hpp"

#define TH19_LOG_TAG "TH19Android"
#define TH19_LOGI(...) __android_log_print(ANDROID_LOG_INFO, TH19_LOG_TAG, __VA_ARGS__)
#define TH19_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TH19_LOG_TAG, __VA_ARGS__)

extern "C" {
uint32_t th19_game_open(uint32_t seed);
void th19_loop_start();
void th19_loop_stop();
void th19_loop_pause(uint32_t paused);
uint32_t th19_exit_requested();
void th19_game_close();
const char* th19_error();
void th19_android_step();
void th19_android_set_stick(float x, float y);
int th19_android_is_in_pause_menu();
int th19_android_is_in_gameplay();
void th19_android_set_audio_suspended(int suspended);
}

static bool th19_read_file_capped(const std::string& path, std::vector<std::uint8_t>& out) {
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    out.clear();
    std::uint8_t buf[8192];
    std::size_t n = 0;
    while ((n = std::fread(buf, 1, sizeof(buf), f)) > 0) {
        if (out.size() + n > 16u * 1024u * 1024u) {
            std::fclose(f);
            return false;
        }
        out.insert(out.end(), buf, buf + n);
    }
    std::fclose(f);
    return true;
}

// Applies a THPatch dialogue .jdiff from the overlay roots (the same env
// roots read_asset probes) to [out]. Called by staged Application.cpp
// read_asset after any successful load. Failures leave [out] untouched.
extern "C" void th19_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& out) {
    if (!name || !*name || out.empty()) return;
    auto read_overlay = [](const std::string& rel) -> std::optional<std::vector<std::uint8_t>> {
        std::vector<std::uint8_t> bytes;
        if (const char* ov = std::getenv("TH19_OVERLAY_DIR"); ov && *ov) {
            if (th19_read_file_capped(std::string(ov) + "/" + rel, bytes)) return bytes;
        }
        if (const char* dd = std::getenv("TH19_DATA_DIR"); dd && *dd) {
            if (th19_read_file_capped(std::string(dd) + "/thpatch/" + rel, bytes)) return bytes;
        }
        return std::nullopt;
    };
    msg_jdiff::apply_jdiff_if_present("th19", name, out, read_overlay);
}

namespace {

static std::atomic<bool> g_quit_requested{false};
static std::atomic<bool> g_app_backgrounded{false};
static std::atomic<bool> g_audio_focus{true};
static std::string g_save_dir;

static void sync_audio_suspension() {
    const bool suspended =
        g_app_backgrounded.load(std::memory_order_acquire) ||
        !g_audio_focus.load(std::memory_order_acquire);
    th19_android_set_audio_suspended(suspended ? 1 : 0);
}

static void write_last_error(const char* headline, const char* detail) {
    if (g_save_dir.empty()) return;
    std::string path = g_save_dir + "/last_error.txt";
    if (FILE* f = std::fopen(path.c_str(), "wb")) {
        std::fprintf(f, "%s\n", headline ? headline : "TH19 failed to start");
        if (detail && *detail) {
            std::fprintf(f, "\n%s\n", detail);
        }
        std::fclose(f);
    }
}

static bool SDLCALL th19_lifecycle_watcher(void*, SDL_Event* event) {
    if (!event) return true;
    switch (event->type) {
        case SDL_EVENT_WILL_ENTER_BACKGROUND:
        case SDL_EVENT_DID_ENTER_BACKGROUND:
            g_app_backgrounded.store(true, std::memory_order_release);
            th19_loop_pause(1);
            sync_audio_suspension();
            break;
        case SDL_EVENT_WILL_ENTER_FOREGROUND:
        case SDL_EVENT_DID_ENTER_FOREGROUND:
            g_app_backgrounded.store(false, std::memory_order_release);
            sync_audio_suspension();
            th19_loop_pause(0);
            break;
        case SDL_EVENT_TERMINATING:
        case SDL_EVENT_QUIT:
            g_quit_requested.store(true, std::memory_order_release);
            break;
        default:
            break;
    }
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_org_touhou_android_Th19GameActivity_nativeSetPaths(
    JNIEnv* env,
    jclass,
    jstring jDataDir,
    jstring jSaveDir,
    jstring jOverlayDir
) {
    auto read_jstr = [&](jstring js) -> std::string {
        if (!js) return {};
        const char* utf = env->GetStringUTFChars(js, nullptr);
        std::string val = utf ? utf : "";
        if (utf) env->ReleaseStringUTFChars(js, utf);
        return val;
    };

    const std::string data_dir = read_jstr(jDataDir);
    g_save_dir = read_jstr(jSaveDir);

    if (!data_dir.empty()) {
        setenv("TH19_DATA_DIR", data_dir.c_str(), 1);
        const std::string dat_path = data_dir + "/th19.dat";
        const std::string bgm_path = data_dir + "/thbgm.dat";
        const std::string font_path = data_dir + "/msgothic.ttc";
        setenv("TH19_DAT_PATH", dat_path.c_str(), 1);
        setenv("TH19_BGM_PATH", bgm_path.c_str(), 1);
        setenv("TH_FONT_PATH", font_path.c_str(), 1);
    }
    if (!g_save_dir.empty()) {
        setenv("TH19_SAVE_DIR", g_save_dir.c_str(), 1);
    }
    const std::string overlay_dir = read_jstr(jOverlayDir);
    if (!overlay_dir.empty()) {
        setenv("TH19_OVERLAY_DIR", overlay_dir.c_str(), 1);
    }
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th19GameActivity_nativeSetAudioFocus(JNIEnv*, jclass, jboolean focused) {
    g_audio_focus.store(focused == JNI_TRUE, std::memory_order_release);
    sync_audio_suspension();
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th19GameActivity_nativeSetTouchVector(JNIEnv*, jclass, jfloat x, jfloat y) {
    th19_android_set_stick(x, y);
}

// Issue #17/#18: GPU / power mode -> render-resolution preset, published to
// the staged engine through TH19_RENDER_W/H (th19_render_config.hpp). Runs
// from Th19GameActivity.onCreate before SDL_main, so GraphicsDevice::
// initialize() reads the final values.
JNIEXPORT void JNICALL
Java_org_touhou_android_Th19GameActivity_nativeSetGpuMode(JNIEnv*, jclass, jint mode) {
    int width = 1280, height = 960;
    th19_render::preset_for_mode(static_cast<int>(mode), width, height);
    setenv("TH19_RENDER_W", std::to_string(width).c_str(), 1);
    setenv("TH19_RENDER_H", std::to_string(height).c_str(), 1);
    TH19_LOGI("GPU mode %d -> render resolution %dx%d", static_cast<int>(mode), width, height);
}

JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th19GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return th19_android_is_in_pause_menu() != 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th19GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return th19_android_is_in_gameplay() != 0 ? JNI_TRUE : JNI_FALSE;
}

int main(int argc, char* argv[]) {
    (void)argc;
    (void)argv;
    g_quit_requested.store(false, std::memory_order_release);
    g_app_backgrounded.store(false, std::memory_order_release);

    SDL_AddEventWatch(th19_lifecycle_watcher, nullptr);

    const uint32_t seed = static_cast<uint32_t>(std::time(nullptr)) ^ 0x19A5C3E1u;
    TH19_LOGI("Opening Touhou 19 (seed=%u)", seed);
    if (!th19_game_open(seed)) {
        const char* err = th19_error();
        TH19_LOGE("th19_game_open failed: %s", err ? err : "(unknown)");
        write_last_error("Could not start Touhou 19", err ? err : "Failed to initialize renderer or open th19.dat.");
        SDL_RemoveEventWatch(th19_lifecycle_watcher, nullptr);
        return 1;
    }

    sync_audio_suspension();
    th19_loop_start();

    // Pace to 60 Hz BEFORE stepping (same debt scheme as the TH20 host). The
    // old loop stepped first and then computed a frame debt it discarded, so
    // on high-refresh panels the engine was called back-to-back and the SDL
    // thread burned a core polling events between ticks.
    constexpr double kFrameMs = 1000.0 / 60.0;
    double debt_ms = 0.0;
    double previous_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;

    while (!g_quit_requested.load(std::memory_order_acquire) && !th19_exit_requested()) {
        SDL_Event event;
        while (SDL_PollEvent(&event)) {
            if (event.type == SDL_EVENT_QUIT || event.type == SDL_EVENT_TERMINATING) {
                g_quit_requested.store(true, std::memory_order_release);
            }
        }
        if (g_app_backgrounded.load(std::memory_order_acquire)) {
            SDL_Delay(25);
            previous_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
            debt_ms = 0.0;
            continue;
        }

        const double now_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
        debt_ms += std::clamp(now_ms - previous_ms, 0.0, 50.0);
        previous_ms = now_ms;
        if (debt_ms < kFrameMs * 0.5) {
            SDL_Delay(1);
            continue;
        }
        debt_ms = std::min(debt_ms - kFrameMs, kFrameMs);

        th19_android_step();
    }

    th19_game_close();
    SDL_RemoveEventWatch(th19_lifecycle_watcher, nullptr);
    TH19_LOGI("Touhou 19 exited cleanly");
    return 0;
}

}  // extern "C"
