// Native Android SDL2 + GLES3 entry point for Touhou 10: Mountain of Faith.
//
// Adapts saekaze/th10-switch's src/main.cpp to Android (NDK + SDL2 + GLES3):
// - Removes libnx/Horizon APIs (`switch.h`, `appletMainLoop`, `consoleInit`).
// - Preserves the r7 60 Hz vsync-paced frame loop (one tick per frame, no
//   catch-up burst ticks) and all upstream simulation / rendering optimizations.
// - Integrates with TH-Android-Launcher's TouchBoardView (continuous 360-degree
//   analog movement via MotionTrack, Auto-Shoot in gameplay only, pause-menu
//   detection for vertical drag scrolling) as well as hardware keyboards and
//   hotplugged SDL2 game controllers.
// - Handles Android lifecycle (background/foreground, surface/window events,
//   AudioManager focus gating, clean native teardown, single-instance guard).
#include "platform/Application.hpp"
#include "Platform.hpp"
#include "portable/sdl/FrameCadence.hpp"
#include "portable/sdl/Renderer.hpp"
#include "portable/input/TouchController.hpp"

#include <SDL.h>
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <memory>
#include <mutex>
#include <string>

namespace th10::host {
void set_android_paths(const std::string& data_dir, const std::string& save_dir,
                       const std::string& overlay_dir);
void shutdown_logging();
void record_last_error(const std::string& message);
void clear_last_error();
} // namespace th10::host

using namespace th10;
using namespace th10::browser;

extern "C" {
FileSystem* files_create();
void files_destroy(FileSystem*);
u32 files_attach(FileSystem*, const char*);
Input* input_create();
void input_destroy(Input*);
GameState* game_state_create(Input*, u32);
void game_state_destroy(GameState*);
GraphicsDevice* graphics_create(const GraphicsPresentation*, u32);
void graphics_destroy(GraphicsDevice*);
AnimationEngine* animation_engine_create(FileSystem*, GraphicsDevice*, Rng*, Rng*, float*);
void animation_engine_destroy(AnimationEngine*);
Fonts* fonts_create(GraphicsDevice*, Rng*, u32);
void fonts_destroy(Fonts*);
Audio* audio_create(FileSystem*);
void audio_destroy(Audio*);
ScreenEffects* effects_create(AnimationEngine*, const u32*, const u32*);
void effects_destroy(ScreenEffects*);
Application* application_create(
    FileSystem*, Input*, GameState*, AnimationEngine*, Fonts*, Audio*, ScreenEffects*);
void application_destroy(Application*);
void application_touch_state(Application*, u32*);
void sdl_files_root(u32);
void sdl_audio_shutdown();
void sdl_fonts_shutdown();
void sdl_shutdown();
void sdl_audio_pump();
void sdl_audio_pause(u32);
touhou::sdl::Renderer* sdl_renderer();
}

// Monotonic running-loop clock exported to TimeHost.cpp.
extern double th10_loop_elapsed;

namespace {

struct Session {
    FileSystem* files = nullptr;
    Input* input = nullptr;
    GameState* state = nullptr;
    GraphicsDevice* device = nullptr;
    AnimationEngine* animation = nullptr;
    Fonts* fonts = nullptr;
    Audio* audio = nullptr;
    ScreenEffects* effects = nullptr;
    Application* app = nullptr;
    Rng random{};
    Rng visual{};
    float rate = 1.0f;
    u32 quitting = 0;

    ~Session() {
        if (app) application_destroy(app);
        if (effects) effects_destroy(effects);
        if (audio) audio_destroy(audio);
        sdl_audio_shutdown();
        if (fonts) fonts_destroy(fonts);
        sdl_fonts_shutdown();
        if (animation) animation_engine_destroy(animation);
        if (device) graphics_destroy(device);
        if (state) game_state_destroy(state);
        if (input) input_destroy(input);
        if (files) files_destroy(files);
        sdl_shutdown();
    }
};

std::unique_ptr<Session> g_session;
std::string g_failure;

// Single-instance guard and Android lifecycle / input atomics (no per-frame JNI).
std::atomic<bool> g_session_running{false};
std::atomic<bool> g_backgrounded{false};
std::atomic<bool> g_terminating{false};
std::atomic<bool> g_has_audio_focus{true};
std::atomic<bool> g_needs_save{false};
std::atomic<bool> g_clear_inputs{false};
std::atomic<float> g_stick_x{0.0f};
std::atomic<float> g_stick_y{0.0f};
std::atomic<int> g_in_pause_menu{0};
std::atomic<int> g_in_gameplay{0};
std::mutex g_audio_mutex;

void sync_audio_pause() {
    std::lock_guard<std::mutex> lock(g_audio_mutex);
    const bool pause = g_backgrounded.load(std::memory_order_acquire) ||
                       !g_has_audio_focus.load(std::memory_order_acquire);
    sdl_audio_pause(pause ? 1u : 0u);
}

struct FrameTiming {
    double step = 0.0;
    double present = 0.0;
    double since = 0.0;
    u32 frames = 0;

    void add(double s, double p) {
        step += s;
        present += p;
        if (!frames++) {
            since = host::seconds() - s - p;
        }
    }

    bool due() const { return frames >= 600; }

    void report() {
        const double elapsed = host::seconds() - since;
        host::log(
            "timing (ms/frame): step %.2f, present %.2f, fps %.1f",
            step * 1000.0 / frames,
            present * 1000.0 / frames,
            elapsed > 0.0 ? frames / elapsed : 0.0);
        *this = {};
    }
} g_timing;

struct Key {
    const char* code;
    const char* sdl;
    u32 scan;
    u32 vk;
    bool hosted = false;
    SDL_Scancode native = SDL_SCANCODE_UNKNOWN;
};
#include "portable/input/KeyboardMap.inc"

Key* find_key(const char* code) {
    for (auto& k : keyboard_map) {
        if (std::strcmp(k.code, code) == 0) return &k;
    }
    return nullptr;
}

void set_host_key(const char* code, bool down) {
    if (auto* k = find_key(code)) {
        k->hosted = down;
    }
}

void clear_all_hosted_keys() {
    for (auto& k : keyboard_map) {
        k.hosted = false;
    }
}

void press_key(InputSnapshot& s, u32 scan, u32 vk) {
    s.scan_keys[scan] = 128;
    s.virtual_keys[vk] = 128;
    if (vk >= 160 && vk <= 165) {
        s.virtual_keys[16 + (vk - 160) / 2] = 128;
    }
}

touhou::input::TouchState read_touch_state(Application* app) {
    touhou::input::TouchState s;
    if (!app) return s;
    u32 raw[8]{};
    application_touch_state(app, raw);
    float values[5]{};
    std::memcpy(values, raw + 3, 20);
    s.context = static_cast<int>(raw[0]);
    s.instance = static_cast<int>(raw[1]);
    s.ready = raw[2] != 0;
    s.x = values[0];
    s.y = values[1];
    s.fast = values[2];
    s.slow = values[3];
    s.min_x = -184.0f;
    s.max_x = 184.0f;
    s.min_y = 32.0f;
    s.max_y = 432.0f;
    return s;
}

// Hardware SDL2 GameController support (Bluetooth / USB pads on Android).
struct PadInput {
    u32 buttons = 0;
    float x = 0.0f;
    float y = 0.0f;
    bool dleft = false;
    bool dright = false;
    bool dup = false;
    bool ddown = false;
    bool back = false;
    bool connected = false;
};

SDL_GameController* g_controller = nullptr;
SDL_JoystickID g_controller_id = -1;

void open_first_controller() {
    if (g_controller != nullptr) return;
    const int count = SDL_NumJoysticks();
    for (int i = 0; i < count; ++i) {
        if (!SDL_IsGameController(i)) continue;
        SDL_GameController* c = SDL_GameControllerOpen(i);
        if (c != nullptr) {
            g_controller = c;
            g_controller_id = SDL_JoystickInstanceID(SDL_GameControllerGetJoystick(c));
            host::log("gamepad connected: %s", SDL_GameControllerName(c));
            return;
        }
    }
}

void close_controller() {
    if (g_controller != nullptr) {
        SDL_GameControllerClose(g_controller);
        g_controller = nullptr;
        g_controller_id = -1;
    }
}

PadInput read_pad() {
    PadInput p;
    if (g_controller == nullptr || !SDL_GameControllerGetAttached(g_controller)) {
        return p;
    }
    p.connected = true;

    const auto axis = [](SDL_GameControllerAxis a) -> float {
        const Sint16 raw = SDL_GameControllerGetAxis(g_controller, a);
        const float v = static_cast<float>(raw) / 32767.0f;
        return std::abs(v) < 0.15f ? 0.0f : std::clamp(v, -1.0f, 1.0f);
    };
    const auto btn = [](SDL_GameControllerButton b) -> bool {
        return SDL_GameControllerGetButton(g_controller, b) != 0;
    };

    p.x = axis(SDL_CONTROLLER_AXIS_LEFTX);
    p.y = axis(SDL_CONTROLLER_AXIS_LEFTY);
    p.dleft = btn(SDL_CONTROLLER_BUTTON_DPAD_LEFT);
    p.dright = btn(SDL_CONTROLLER_BUTTON_DPAD_RIGHT);
    p.dup = btn(SDL_CONTROLLER_BUTTON_DPAD_UP);
    p.ddown = btn(SDL_CONTROLLER_BUTTON_DPAD_DOWN);
    p.back = btn(SDL_CONTROLLER_BUTTON_BACK);

    const bool l_trigger = SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_TRIGGERLEFT) > 8000;
    const bool r_trigger = SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_TRIGGERRIGHT) > 8000;

    // Same default TH10 button numbering as saekaze/th10-switch:
    // 0 Shot (A/South), 1 Bomb (B/East), 2 Slow (L1/L2), 3 Pause (Start),
    // 4 Skip (R1/R2), 5 Enter (X/West), 6 Retry (Y/North).
    const bool mapped[7]{
        btn(SDL_CONTROLLER_BUTTON_A),
        btn(SDL_CONTROLLER_BUTTON_B),
        btn(SDL_CONTROLLER_BUTTON_LEFTSHOULDER) || l_trigger,
        btn(SDL_CONTROLLER_BUTTON_START),
        btn(SDL_CONTROLLER_BUTTON_RIGHTSHOULDER) || r_trigger,
        btn(SDL_CONTROLLER_BUTTON_X),
        btn(SDL_CONTROLLER_BUTTON_Y),
    };
    for (u32 i = 0; i < 7; ++i) {
        if (mapped[i]) p.buttons |= (1u << i);
    }
    return p;
}

void update_android_ui_state(Application* app, const touhou::input::TouchState& ts) {
    const bool pause_menu =
        app && app->world && app->world->actors.session &&
        ((app->world->actors.session->session_flags & 0x70u) != 0u);
    const bool gameplay = (ts.context == 1 || ts.context == 2) && ts.ready && !pause_menu;
    g_in_pause_menu.store(pause_menu ? 1 : 0, std::memory_order_relaxed);
    g_in_gameplay.store(gameplay ? 1 : 0, std::memory_order_relaxed);
}

void native_input(Application* app) {
    const PadInput pad = read_pad();
    set_host_key("ArrowLeft", pad.dleft || pad.x < -0.5f);
    set_host_key("ArrowRight", pad.dright || pad.x > 0.5f);
    set_host_key("ArrowUp", pad.dup || pad.y < -0.5f);
    set_host_key("ArrowDown", pad.ddown || pad.y > 0.5f);
    set_host_key("Enter", (pad.buttons & (1u << 5)) != 0u);
    set_host_key("KeyR", (pad.buttons & (1u << 6)) != 0u);
    set_host_key("KeyP", pad.back);

    auto& snapshot = app->input.snapshot;
    std::memset(&snapshot, 0, sizeof(snapshot));
    snapshot.focused = 1;

    int num_keys = 0;
    const u8* physical = SDL_GetKeyboardState(&num_keys);
    for (const auto& k : keyboard_map) {
        const bool phys_down =
            k.native != SDL_SCANCODE_UNKNOWN &&
            static_cast<int>(k.native) < num_keys &&
            physical[k.native] != 0;
        if (k.hosted || phys_down) {
            press_key(snapshot, k.scan, k.vk);
        }
    }
    if (static_cast<int>(SDL_SCANCODE_AC_BACK) < num_keys &&
        physical[SDL_SCANCODE_AC_BACK] != 0) {
        if (const auto* esc = find_key("Escape")) {
            press_key(snapshot, esc->scan, esc->vk);
        }
    }

    if (pad.connected) {
        snapshot.connected[0] = 1;
        auto& d = snapshot.direct[0];
        auto& l = snapshot.legacy[0];
        l.size = 52;
        l.flags = 255;
        const float axes[6]{std::clamp(pad.x, -1.0f, 1.0f), std::clamp(pad.y, -1.0f, 1.0f), 0, 0, 0, 0};
        for (int n = 0; n < 6; ++n) {
            d.axes[n] = static_cast<i32>(std::floor(axes[n] * 1000.0 + 0.5));
            (&l.x)[n] = static_cast<u32>(std::floor((axes[n] + 1.0) * 32767.5 + 0.5));
        }
        for (u32 n = 0; n < 7; ++n) {
            if (pad.buttons & (1u << n)) {
                d.buttons[n] = 128;
                l.buttons |= (1u << n);
            }
        }
        l.pov = ~0u;
        for (int n = 0; n < 4; ++n) d.pov[n] = ~0u;
        if (l.buttons) l.button_number = static_cast<u32>(__builtin_ctz(l.buttons) + 1);
    }

    const auto ts = read_touch_state(app);
    update_android_ui_state(app, ts);

    // Continuous 360-degree analog steering from TouchBoardView via TH10's MotionTrack.
    const float sx = g_stick_x.load(std::memory_order_relaxed);
    const float sy = g_stick_y.load(std::memory_order_relaxed);
    const bool arrows =
        snapshot.virtual_keys[37] || snapshot.virtual_keys[38] ||
        snapshot.virtual_keys[39] || snapshot.virtual_keys[40];
    if (app->world) {
        if ((ts.context == 1 || ts.context == 2) && ts.ready && !arrows &&
            (sx != 0.0f || sy != 0.0f)) {
            const bool slow = snapshot.virtual_keys[16] != 0;
            const float speed = slow ? ts.slow : ts.fast;
            const float tx = std::clamp(ts.x + sx * speed, ts.min_x, ts.max_x);
            const float ty = std::clamp(ts.y + sy * speed, ts.min_y, ts.max_y);
            app->world->motion.target(1, tx, ty);
        } else {
            app->world->motion.target(0, 0.0f, 0.0f);
        }
    }
}

Application* open_game(u32 seed) {
    g_session = std::make_unique<Session>();
    auto& s = *g_session;
    sdl_files_root(0);
    const u32 rng[]{seed, 0};
    std::memcpy(&s.random, rng, 8);
    std::memcpy(&s.visual, rng, 8);
    s.files = files_create();
    if (!s.files || !files_attach(s.files, "th10.dat")) {
        g_failure = "Unable to open th10.dat. Re-import your Touhou 10 game files.";
        return nullptr;
    }
    const u32 parameters[]{640, 480, 22, 1, 0, 0, 1, 0, 1, 1, 80, 0, 0, 0};
    s.input = input_create();
    s.state = game_state_create(s.input, 0);
    s.device = graphics_create(reinterpret_cast<const GraphicsPresentation*>(parameters), 0x40);
    if (!s.device) {
        g_failure = "Unable to create the OpenGL ES 3 renderer.";
        return nullptr;
    }
    s.animation = animation_engine_create(s.files, s.device, &s.random, &s.visual, &s.rate);
    s.fonts = fonts_create(s.device, &s.random, 0);
    s.audio = audio_create(s.files);
    s.effects = effects_create(s.animation, &s.quitting, nullptr);
    s.app = application_create(s.files, s.input, s.state, s.animation, s.fonts, s.audio, s.effects);
    if (!s.app) {
        g_failure = "Unable to initialize Touhou 10 startup resources.";
        return nullptr;
    }
    return s.app;
}

// Synchronous Android lifecycle watcher: runs on the UI thread immediately
// before EGL surface teardown so rendering and audio stop safely.
int SDLCALL android_lifecycle_watch(void*, SDL_Event* event) {
    if (!event) return 1;
    switch (event->type) {
    case SDL_APP_WILLENTERBACKGROUND:
    case SDL_APP_DIDENTERBACKGROUND:
        g_backgrounded.store(true, std::memory_order_release);
        g_needs_save.store(true, std::memory_order_release);
        g_clear_inputs.store(true, std::memory_order_release);
        g_stick_x.store(0.0f, std::memory_order_relaxed);
        g_stick_y.store(0.0f, std::memory_order_relaxed);
        sync_audio_pause();
        break;
    case SDL_APP_WILLENTERFOREGROUND:
    case SDL_APP_DIDENTERFOREGROUND:
        g_backgrounded.store(false, std::memory_order_release);
        sync_audio_pause();
        break;
    case SDL_APP_TERMINATING:
        g_terminating.store(true, std::memory_order_release);
        g_backgrounded.store(true, std::memory_order_release);
        sync_audio_pause();
        break;
    default:
        break;
    }
    return 1;
}

void fatal_exit(const std::string& message) {
    host::log("fatal: %s", message.c_str());
    host::record_last_error(message);
    close_controller();
    g_session.reset();
    g_in_pause_menu.store(0, std::memory_order_relaxed);
    g_in_gameplay.store(0, std::memory_order_relaxed);
    SDL_Quit();
    host::shutdown_logging();
}

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th10GameActivity_nativeSetPaths(
    JNIEnv* env, jclass, jstring data_dir, jstring save_dir, jstring overlay_dir) {
    std::string data;
    std::string save;
    std::string overlay;
    if (data_dir != nullptr) {
        if (const char* utf = env->GetStringUTFChars(data_dir, nullptr)) {
            data = utf;
            env->ReleaseStringUTFChars(data_dir, utf);
        }
    }
    if (save_dir != nullptr) {
        if (const char* utf = env->GetStringUTFChars(save_dir, nullptr)) {
            save = utf;
            env->ReleaseStringUTFChars(save_dir, utf);
        }
    }
    if (overlay_dir != nullptr) {
        if (const char* utf = env->GetStringUTFChars(overlay_dir, nullptr)) {
            overlay = utf;
            env->ReleaseStringUTFChars(overlay_dir, utf);
        }
    }
    th10::host::set_android_paths(data, save, overlay);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th10GameActivity_nativeSetAudioFocus(
    JNIEnv*, jclass, jboolean focused) {
    g_has_audio_focus.store(focused != JNI_FALSE, std::memory_order_release);
    sync_audio_pause();
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th10GameActivity_nativeSetTouchVector(
    JNIEnv*, jclass, jfloat x, jfloat y) {
    g_stick_x.store(std::clamp(static_cast<float>(x), -1.0f, 1.0f), std::memory_order_relaxed);
    g_stick_y.store(std::clamp(static_cast<float>(y), -1.0f, 1.0f), std::memory_order_relaxed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th10GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return g_in_pause_menu.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th10GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return g_in_gameplay.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

int main(int argc, char** argv) {
    // Prevent duplicate engine instances inside the :th10 process.
    bool expected = false;
    if (!g_session_running.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) {
        host::log("th10-android: duplicate engine instance prevented");
        return 0;
    }
    struct Guard {
        ~Guard() { g_session_running.store(false, std::memory_order_release); }
    } instance_guard;

    g_backgrounded.store(false, std::memory_order_release);
    g_terminating.store(false, std::memory_order_release);
    g_needs_save.store(false, std::memory_order_release);
    g_clear_inputs.store(false, std::memory_order_release);
    g_stick_x.store(0.0f, std::memory_order_relaxed);
    g_stick_y.store(0.0f, std::memory_order_relaxed);
    g_in_pause_menu.store(0, std::memory_order_relaxed);
    g_in_gameplay.store(0, std::memory_order_relaxed);
    g_failure.clear();
    g_timing = {};
    th10_loop_elapsed = 0.0;

    host::locate_data(argc, argv);
    host::clear_last_error();
    host::log(
        "th10-android: data=%s save=%s",
        host::paths().data.c_str(),
        host::paths().save.c_str());

    if (!host::exists(host::paths().data_file("th10.dat"))) {
        fatal_exit("th10.dat not found in private TH10 storage. Re-import your Touhou 10 files.");
        return 1;
    }

    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");
    SDL_SetHint(SDL_HINT_ANDROID_BLOCK_ON_PAUSE, "1");
    SDL_SetHint(SDL_HINT_ANDROID_TRAP_BACK_BUTTON, "1");

    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_AUDIO | SDL_INIT_EVENTS | SDL_INIT_GAMECONTROLLER) != 0) {
        fatal_exit(std::string("SDL2 initialization failed: ") + SDL_GetError());
        return 1;
    }

    SDL_AddEventWatch(android_lifecycle_watch, nullptr);
    open_first_controller();

    for (auto& k : keyboard_map) {
        k.hosted = false;
        k.native = SDL_GetScancodeFromName(k.sdl);
    }

    const u32 seed = static_cast<u32>(std::time(nullptr));
    Application* app = open_game(seed);
    if (!app) {
        SDL_DelEventWatch(android_lifecycle_watch, nullptr);
        fatal_exit(g_failure.empty() ? "Unable to start Touhou 10." : g_failure);
        return 1;
    }

    sync_audio_pause();

    // Preserved saekaze/th10-switch r7 vsync-paced 60 Hz loop (one tick per frame,
    // no catch-up bursts).
    constexpr double interval = touhou::sdl::FrameCadence::interval;
    double unpaced = 0.0;
    double previous = host::seconds();
    double audio_remainder = 0.0;
    bool running = true;
    int result = 0;

    while (running && !result && !g_terminating.load(std::memory_order_acquire)) {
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
                    clear_all_hosted_keys();
                    g_stick_x.store(0.0f, std::memory_order_relaxed);
                    g_stick_y.store(0.0f, std::memory_order_relaxed);
                    if (app->world) app->world->motion.target(0, 0.0f, 0.0f);
                } else if (e.window.event == SDL_WINDOWEVENT_RESTORED ||
                           e.window.event == SDL_WINDOWEVENT_FOCUS_GAINED) {
                    previous = host::seconds();
                    unpaced = 0.0;
                    sync_audio_pause();
                }
            }
        }

        if (g_clear_inputs.exchange(false, std::memory_order_acq_rel)) {
            clear_all_hosted_keys();
            if (app->world) app->world->motion.target(0, 0.0f, 0.0f);
        }

        if (g_needs_save.exchange(false, std::memory_order_acq_rel)) {
            app->save();
        }

        if (g_backgrounded.load(std::memory_order_acquire)) {
            SDL_Delay(20);
            previous = host::seconds();
            unpaced = 0.0;
            continue;
        }

        const double now = host::seconds();
        const double delta = std::clamp(now - previous, 0.0, 0.1);
        previous = now;

        th10_loop_elapsed += delta;
        audio_remainder += delta * 1000.0;
        const auto milliseconds = static_cast<u32>(std::floor(audio_remainder));
        audio_remainder -= milliseconds;
        app->audio.advance(milliseconds);

        auto* renderer = sdl_renderer();
        if (app->world && app->world->loading) {
            const double deadline = host::seconds() + 0.012;
            do {
                app->world->advance_loading_step();
            } while (app->world->loading && host::seconds() < deadline);
            app->sync_views();
            if (app->world->loading) {
                app->engine.device.present_frame();
                sdl_audio_pump();
                unpaced = 0.0;
                continue;
            }
        }

        u32 ticks = 1;
        if (delta < interval * 0.5) {
            unpaced += delta;
            if (unpaced < interval) {
                ticks = 0;
            } else {
                unpaced -= interval;
            }
        } else {
            unpaced = 0.0;
        }
        if (!ticks) {
            sdl_audio_pump();
            const double remaining_ms = (interval - unpaced) * 1000.0;
            if (remaining_ms >= 2.0) {
                SDL_Delay(static_cast<Uint32>(std::min(remaining_ms - 1.0, 12.0)));
            } else {
                SDL_Delay(1);
            }
            continue;
        }

        if (renderer) renderer->defer = true;
        const double started = host::seconds();
        for (u32 n = 0; n < ticks && !result; ++n) {
            native_input(app);
            result = app->step(true);
        }
        const double stepped = host::seconds();
        if (renderer) {
            renderer->commit();
            renderer->defer = false;
        }
        sdl_audio_pump();

        g_timing.add(stepped - started, host::seconds() - stepped);
        if (g_timing.due()) g_timing.report();
    }

    SDL_DelEventWatch(android_lifecycle_watch, nullptr);

    if (result == 2) {
        fatal_exit("Touhou 10 stopped with an engine error (" + std::to_string(app->error) + ").");
        return 1;
    }

    app->save();
    close_controller();
    g_in_pause_menu.store(0, std::memory_order_relaxed);
    g_in_gameplay.store(0, std::memory_order_relaxed);
    g_session.reset();
    SDL_Quit();
    host::shutdown_logging();
    return 0;
}
