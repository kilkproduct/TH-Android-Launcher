#include "ApplicationState.hpp"
#include "LoadingScreen.hpp"
#include "Platform.hpp"
#include "SdlCompat.hpp"
#include "GameKeyboard.hpp"
#include "FrameCadence.hpp"
#include "TouchController.hpp"

#include <SDL.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "msg_jdiff.hpp"

#define TH15_LOG_TAG "TH15Android"
#define TH15_LOGI(...) __android_log_print(ANDROID_LOG_INFO, TH15_LOG_TAG, __VA_ARGS__)
#define TH15_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TH15_LOG_TAG, __VA_ARGS__)

// Applies a THPatch dialogue .jdiff from the overlay roots (the same roots
// the staged Application.cpp overlay probes) to freshly loaded bytes.
// Failures leave [bytes] untouched.
void th15_android_apply_jdiff(const std::string& name, std::vector<std::uint8_t>& bytes) {
    if (name.empty() || bytes.empty()) return;
    auto read_overlay = [](const std::string& rel) -> std::optional<std::vector<std::uint8_t>> {
        std::vector<std::uint8_t> out;
        std::string base = rel;
        if (const auto slash = rel.find_last_of("/\\"); slash != std::string::npos) {
            base = rel.substr(slash + 1);
        }
        auto probe = [&](const std::string& path) {
            out.clear();
            return th15::host::read_file(path, out, 16ull * 1024ull * 1024ull);
        };
        if (const char* ov = std::getenv("TH15_OVERLAY_DIR"); ov && *ov) {
            const std::string root = std::string(ov) + "/";
            if (probe(root + rel)) return out;
            if (base != rel && probe(root + base)) return out;
        }
        const std::string legacy = th15::host::paths().data + "/thpatch/";
        if (probe(legacy + rel)) return out;
        if (base != rel && probe(legacy + base)) return out;
        return std::nullopt;
    };
    msg_jdiff::apply_jdiff_if_present("th15", name, bytes, read_overlay);
}

namespace th15::sdl {
namespace {

std::unique_ptr<ApplicationState> app;
struct Key {
    const char* code;
    const char* sdl;
    u32 scan, vk;
    bool hosted = false;
    SDL_Scancode native = SDL_SCANCODE_UNKNOWN;
};
#include "KeyboardMap.inc"

GameInput controls;
double window_start = 0;
u32 window_ticks = 0;
float measured_fps = 60;
double presentation_start = -1;
u32 presentation_frames = 0;
float presentation_fps = 60;
FrameCallback fps_drawing;

std::mutex g_path_mutex;
std::string g_data_dir;
std::string g_save_dir;

std::atomic<float> g_stick_x{0.0f};
std::atomic<float> g_stick_y{0.0f};
std::atomic<bool> g_audio_focus{true};
std::atomic<bool> g_backgrounded{false};
std::atomic<bool> g_quit_requested{false};
std::atomic<bool> g_in_pause_menu{false};
std::atomic<bool> g_in_gameplay{false};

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

i32 draw_frame_rate(void*) {
    if (!app || app->title || app->ending || !app->run) return 1;
    HudTextStyle style;
    style.font = 1;
    style.color = presentation_fps < 30 ? 0xff5050ff : presentation_fps < 40 ? 0xffa0a0ff : 0xffffffff;
    char text[32];
    std::snprintf(text, sizeof text, "%2.1ffps", double(presentation_fps) + .05);
    return app->captions.enqueue({{588, 470, 0}, style, text}) ? 1 : 5;
}

void clear_inputs() {
    for (auto& k : keyboard_map) k.hosted = false;
    controls = {};
    if (app) {
        app->keyboard_state = {};
        app->touch = {};
        if (app->scene()) app->scene()->battle.player->motion.touch = {};
    }
}

touhou::input::TouchState touch_state() {
    touhou::input::TouchState value;
    if (!app || !app->scene() || !app->session) return value;
    if (app->pause && app->pause->state.screen != PauseScreen::Inactive) return value;
    if (app->progress.replay) {
        value.context = 3;
        return value;
    }
    auto& stage = *app->scene();
    if (stage.messages.active()) {
        value.context = 2;
        return value;
    }
    auto& player = *stage.battle.player;
    auto& motion = player.motion;
    value.context = 1;
    value.instance = app->progress.stage;
    value.ready = player.life.state == 1 && !(app->progress.scene_flags & (4 | 0x70 | 0x4000 | 0x10000));
    value.x = motion.position.x;
    value.y = motion.position.y;
    value.fast = float(motion.normal_speed) / 128.0f;
    value.slow = float(motion.focus_speed) / 128.0f;
    value.min_x = -184.0f;
    value.max_x = 184.0f;
    value.min_y = 32.0f;
    value.max_y = 432.0f;
    return value;
}

void update_state_flags() {
    const bool paused = app && app->pause && app->pause->state.screen != PauseScreen::Inactive;
    g_in_pause_menu.store(paused, std::memory_order_relaxed);
    const auto ts = touch_state();
    g_in_gameplay.store(ts.context == 1 && ts.ready, std::memory_order_relaxed);
}

void sync_audio_suspend() {
    if (!app) return;
    const bool suspended =
        g_backgrounded.load(std::memory_order_acquire) ||
        !g_audio_focus.load(std::memory_order_acquire);
    app->audio_device.suspend(suspended);
}

bool sample_and_tick() {
    bool keys[256]{};
    const auto* physical = SDL_GetKeyboardState(nullptr);
    for (const auto& k : keyboard_map) {
        if (k.hosted || (k.native != SDL_SCANCODE_UNKNOWN && physical[k.native])) {
            if (k.vk < 256) keys[k.vk] = true;
            if (k.vk >= 160 && k.vk <= 165) keys[16 + (k.vk - 160) / 2] = true;
            if (k.scan == 28 || k.scan == 156) keys[13] = true;
        }
    }
    if (physical[SDL_SCANCODE_AC_BACK]) {
        keys[27] = true;
    }

    app->keyboard_state.format = 2;
    for (u32 i = 0; i < 256; i++) app->keyboard_state.keys[i] = keys[i] ? 128 : 0;

    // Continuous 360-degree analog steering from Th15TouchBoard during live gameplay.
    const auto ts = touch_state();
    const float sx = g_stick_x.load(std::memory_order_relaxed);
    const float sy = g_stick_y.load(std::memory_order_relaxed);
    const float smag = std::hypot(sx, sy);
    if (ts.context == 1 && ts.ready && smag > 0.08f) {
        const float speed = keys[16] ? ts.slow : ts.fast;
        const float clamped = smag > 1.0f ? 1.0f : smag;
        const float dx = (sx / smag) * speed * clamped;
        const float dy = (sy / smag) * speed * clamped;
        const float nx = std::clamp(ts.x + dx, ts.min_x, ts.max_x);
        const float ny = std::clamp(ts.y + dy, ts.min_y, ts.max_y);
        app->touch = {1, nx, ny};
    } else {
        app->touch = {};
    }

    const u32 held = keyboard_keys(keys);
    controls.update(held);
    app->controller_buttons = 0;
    app->numbered_chapter = 0;
    for (u32 i = 1; i <= 9; i++) {
        if (keys[48 + i]) {
            app->numbered_chapter = i;
            break;
        }
    }

    const bool ok = app->step(controls.held, controls.pressed, controls.repeated, measured_fps, false);
    update_state_flags();

    const double now = host::seconds();
    if (!window_start) window_start = now;
    if (ok) {
        window_ticks++;
        const double duration = now - window_start;
        if (duration >= 1.0) {
            measured_fps = float(window_ticks / duration);
            window_ticks = 0;
            window_start = now;
        }
    }
    return ok;
}

void black() {
    auto& gpu = app->graphics.backend;
    gpu.state.target = GraphicsDevice::screen;
    gpu.state.depth = GraphicsDevice::depth;
    gpu.viewport({0, 0, 640, 480, 0, 1});
    gpu.clear(1, 0xff000000, 1, 0);
    gpu.present(GraphicsDevice::screen);
    SDL_PumpEvents();
}

bool start() {
    app = std::make_unique<ApplicationState>();
    if (!app->graphics.initialize()) {
        app->failure = app->graphics.error;
        return false;
    }
    black();
    const double begin = host::seconds();
    auto loading = std::make_unique<LoadingScreen>(*app);
    auto* screen = loading.get();
    const auto pump = [screen] { screen->pump(); };
    app->loading_ready = [screen] { screen->start(); };
    app->loading_step = app->graphics.prepared = pump;
    app->fonts.progress = [screen](float) { screen->pump(); };
    const bool ok = app->initialize(true);
    screen->stop();
    app->loading_ready = app->loading_step = app->graphics.prepared = nullptr;
    app->fonts.progress = nullptr;
    loading.reset();
    if (!ok) return false;

    TH15_LOGI("TH15 initialized in %.1fs", host::seconds() - begin);
    fps_drawing.owner = nullptr;
    fps_drawing.enabled = true;
    fps_drawing.run = draw_frame_rate;
    if (app->scheduler.add(fps_drawing, FramePass::Draw, 72) < 0) {
        return app->fail("Frame-rate draw callback registration failed");
    }
    for (auto& k : keyboard_map) k.native = SDL_GetScancodeFromName(k.sdl);
    clear_inputs();
    sync_audio_suspend();
    update_state_flags();
    return true;
}

int SDLCALL th15_lifecycle_filter(void*, SDL_Event* event) {
    if (!event) return 1;
    switch (event->type) {
        case SDL_APP_WILLENTERBACKGROUND:
        case SDL_APP_DIDENTERBACKGROUND:
            g_backgrounded.store(true, std::memory_order_release);
            clear_inputs();
            sync_audio_suspend();
            if (app) app->save_settings();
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

}  // namespace
}  // namespace th15::sdl

extern "C" {

JNIEXPORT void JNICALL
Java_org_touhou_android_Th15GameActivity_nativeSetPaths(
    JNIEnv* env,
    jclass,
    jstring jDataDir,
    jstring jSaveDir,
    jstring jOverlayDir
) {
    auto read = [&](jstring s) -> std::string {
        if (!s) return {};
        const char* p = env->GetStringUTFChars(s, nullptr);
        std::string out = p ? p : "";
        if (p) env->ReleaseStringUTFChars(s, p);
        return out;
    };
    std::string overlay = read(jOverlayDir);
    {
        std::lock_guard<std::mutex> lock(th15::sdl::g_path_mutex);
        th15::sdl::g_data_dir = read(jDataDir);
        th15::sdl::g_save_dir = read(jSaveDir);
    }
    // The patched Application.cpp probe runs in an upstream TU; the shared
    // languages dir reaches it through the environment.
    if (!overlay.empty()) {
        ::setenv("TH15_OVERLAY_DIR", overlay.c_str(), 1);
    }
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th15GameActivity_nativeSetAudioFocus(JNIEnv*, jclass, jboolean focused) {
    th15::sdl::g_audio_focus.store(focused == JNI_TRUE, std::memory_order_release);
    th15::sdl::sync_audio_suspend();
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th15GameActivity_nativeSetTouchVector(JNIEnv*, jclass, jfloat x, jfloat y) {
    th15::sdl::g_stick_x.store(x, std::memory_order_relaxed);
    th15::sdl::g_stick_y.store(y, std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th15GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return th15::sdl::g_in_pause_menu.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th15GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return th15::sdl::g_in_gameplay.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

int SDL_main(int argc, char* argv[]) {
    (void)argc;
    (void)argv;
    using namespace th15::sdl;
    namespace host = th15::host;
    using th15::u32;

    g_quit_requested.store(false, std::memory_order_release);
    g_backgrounded.store(false, std::memory_order_release);
    g_in_pause_menu.store(false, std::memory_order_relaxed);
    g_in_gameplay.store(false, std::memory_order_relaxed);

    {
        std::lock_guard<std::mutex> lock(g_path_mutex);
        host::paths().data = g_data_dir;
        host::paths().save = g_save_dir;
    }
    host::make_directory(host::paths().save);
    TH15_LOGI("Starting TH15 (data=%s, save=%s)", host::paths().data.c_str(), host::paths().save.c_str());

    if (!host::exists(host::paths().data_file("th15.dat"))) {
        write_last_error("TH15 could not start", "Missing th15.dat in " + host::paths().data);
        return 1;
    }

    SDL_AddEventWatch(th15_lifecycle_filter, nullptr);

    if (!start()) {
        const std::string err = app ? app->failure : "start-up failed";
        TH15_LOGE("TH15 start failed: %s", err.c_str());
        write_last_error("TH15 could not start", err);
        SDL_DelEventWatch(th15_lifecycle_filter, nullptr);
        app.reset();
        SDL_Quit();
        return 1;
    }

    constexpr double interval = touhou::sdl::FrameCadence::interval;
    double debt = 0.0;
    double previous = host::seconds();
    bool running = true;
    bool ok = true;
    presentation_start = previous;

    while (running && ok && !g_quit_requested.load(std::memory_order_acquire)) {
        SDL_Event e;
        while (SDL_PollEvent(&e)) {
            if (e.type == SDL_QUIT) running = false;
            else if (e.type == SDL_WINDOWEVENT && e.window.event == SDL_WINDOWEVENT_FOCUS_LOST) {
                clear_inputs();
            }
        }
        if (g_backgrounded.load(std::memory_order_acquire)) {
            SDL_Delay(25);
            previous = host::seconds();
            debt = 0.0;
            continue;
        }
        const double now = host::seconds();
        debt += std::clamp(now - previous, 0.0, 0.1);
        previous = now;
        if (debt < interval * 0.5) {
            SDL_Delay(1);
            continue;
        }
        u32 ticks = u32(std::floor((debt + interval * 0.5) / interval));
        ticks = std::min(4u, std::max(ticks, 1u));
        debt = std::clamp(debt - ticks * interval, -interval * 0.5, 0.1);

        app->graphics.backend.defer = true;
        u32 completed = 0;
        for (u32 n = 0; n < ticks && ok; ++n) {
            ok = sample_and_tick();
            ++completed;
            if (app->exiting) break;
        }
        app->graphics.backend.commit();
        app->graphics.backend.defer = false;
        app->audio_device.pump();

        if (ok && completed) ++presentation_frames;
        const double elapsed = host::seconds() - presentation_start;
        if (elapsed >= 1.0) {
            presentation_fps = float(presentation_frames / elapsed);
            presentation_start = host::seconds();
            presentation_frames = 0;
        }
        if (ok && app->exiting) running = false;
    }

    if (!ok) {
        const std::string err = app && !app->failure.empty() ? app->failure : "game stopped unexpectedly";
        TH15_LOGE("TH15 runtime failure: %s", err.c_str());
        write_last_error("TH15 stopped unexpectedly", err);
    } else if (app) {
        app->save_settings();
    }

    SDL_DelEventWatch(th15_lifecycle_filter, nullptr);
    app.reset();
    SDL_Quit();
    TH15_LOGI("TH15 exited");
    return ok ? 0 : 1;
}

}  // extern "C"
