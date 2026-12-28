// Native Android SDL2 + GLES3 entry point for Touhou 11: Subterranean Animism.
//
// Adapts saekaze/th11-switch's src/main.cpp to Android (NDK + SDL2 + GLES3):
// - Removes libnx/Horizon APIs (`switch.h`, `appletMainLoop`, `consoleInit`).
// - Preserves the upstream 60 Hz vsync-paced frame loop (bounded catch-up on
//   stalls), fontcache baking with live progress bar, replay/score persistence,
//   and all Ritosa2333/th11 gameplay and rendering fidelity.
// - Integrates with TH-Android-Launcher's TouchBoardView (continuous 360-degree
//   analog movement via `player_input.movement`, Auto-Shoot in gameplay only,
//   pause/game-over/name-entry menu detection for 2D swipe scrolling) as well
//   as hardware keyboards and hotplugged SDL2 game controllers.
// - Handles Android lifecycle (background/foreground, surface/window events,
//   AudioManager focus gating via AudioDevice::suspend, score/config saving on
//   background & exit, clean native teardown, single-instance guard).
#include "GraphicsDevice.hpp"
#include "AudioDevice.hpp"
#include "FontDevice.hpp"
#include "Platform.hpp"
#include "game/MusicCatalog.hpp"
#include "game/GameSession.hpp"
#include "game/FrameStatistics.hpp"
#include "game/AnmRenderer.hpp"
#include "portable/sdl/FrameCadence.hpp"
#include "portable/input/TouchController.hpp"

#include <SDL.h>
#include <jni.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <dirent.h>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace th11::host {
void set_android_paths(const std::string& data_dir, const std::string& save_dir,
                       const std::string& overlay_dir);
void shutdown_logging();
void record_last_error(const std::string& message);
void clear_last_error();
} // namespace th11::host

namespace th11::sdl {
namespace {

using host::paths;
std::string save_path(const char* name) { return paths().save_file(name); }

struct Application : StageResourceEffects {
    GraphicsDevice graphics;
    AudioDevice audio;
    FontDevice fonts{graphics};
    GameResources resources;
    GameSession session;
    FrameStatistics frame_statistics;
    AsciiText frame_text{session.resources.core.ascii};
    AnmRenderer renderer;
    std::vector<u8> archive;
    std::vector<u8> saved_score_state, saved_config_state;
    bool initialized = false;
    std::string error;

    Application() : renderer(graphics) { session.resources.effects = this; }

    void reset_frame_window() {
        frame_statistics.window_start = host::seconds();
        frame_statistics.frames = 0;
    }

    bool read_file(const std::string& path, std::vector<u8>& data, u32 limit) {
        return host::read_file(path, data, limit);
    }

    bool write_file(const std::string& path, const std::vector<u8>& data) {
        if (!host::write_file(path, data)) {
            error = "Unable to write " + path;
            return false;
        }
        return true;
    }

    bool save_scores() {
        if (!initialized) return true;
        if (!session.title) {
            session.scores.write_records(session.spell_records, session.clear_records);
        }
        std::vector<u8> state;
        state.reserve(7 * 0x68d4 + 0x448);
        for (const auto& character : session.scores.characters) {
            state.insert(state.end(), character.begin(), character.end());
        }
        state.insert(state.end(), session.scores.settings.begin(), session.scores.settings.end());
        if (state != saved_score_state) {
            std::vector<u8> data;
            if (!session.scores.save(data)) {
                error = "Unable to encode scores";
                return false;
            }
            if (!write_file(save_path("scoreth11.dat"), data)) return false;
            saved_score_state = std::move(state);
        }
        const auto& cfg = session.config.bytes;
        std::vector<u8> config(cfg.begin(), cfg.end());
        if (config != saved_config_state) {
            if (!write_file(save_path("th11.cfg"), config)) return false;
            saved_config_state = std::move(config);
        }
        return true;
    }

    bool save_replay(u32 slot, const char* name) {
        if (slot > 99 || !name || std::strlen(name) > 8) return false;
        std::vector<u8> data;
        if (!session.save_replay(name, data, true, frame_statistics.slowdown())) {
            error = "No active recording to save";
            return false;
        }
        const bool touch = session.recording.uses_touch();
        char file[80];
        std::snprintf(file, sizeof(file), "replay/th11_%.2u.%s", slot, touch ? "rpyx" : "rpy");
        if (!write_file(save_path(file), data)) return false;
        std::snprintf(file, sizeof(file), "replay/th11_%.2u.%s", slot, touch ? "rpy" : "rpyx");
        std::remove(save_path(file).c_str());
        return true;
    }

    bool stage_music_held() const {
        return session.state.stage == 6 && session.battle &&
               session.battle->frame < 300 && !session.state.demo;
    }

    bool play_stage_music(u32 stage) {
        if (session.state.demo) return true;
        if (!audio.music(stage_music(stage))) {
            error = audio.error;
            return false;
        }
        audio.pause_music(stage == 6);
        return true;
    }

    bool pause() {
        if (!session.pause()) return false;
        if (!stage_music_held()) audio.pause_music(true);
        return true;
    }

    bool resume() {
        if (!session.resume()) return false;
        if (!stage_music_held()) audio.pause_music(false);
        return true;
    }

    bool audio_events() {
        if (session.ending) {
            auto& ending = *session.ending;
            for (const auto sound : ending.sounds) audio.effects.enqueue(sound);
            if (ending.music_request >= 0) {
                audio.pause_music(false);
                if (!audio.music(ending.music_request)) {
                    error = audio.error;
                    return false;
                }
            }
            if (ending.music_fade >= 0) audio.fade_music(ending.music_fade);
        }
        if (session.pause_menu) {
            for (const auto sound : session.pause_menu->sounds) audio.effects.enqueue(sound);
            session.pause_menu->sounds.clear();
        }
        if (session.title) {
            for (const auto sound : session.title->sounds) audio.effects.enqueue(sound);
            if (session.title->music_pause) audio.pause_music(true);
            if (session.title->music_request >= 0) {
                audio.pause_music(false);
                if (!audio.music(session.title->music_request)) {
                    error = audio.error;
                    return false;
                }
            }
            if (session.title->volume_changed) {
                audio.music_volume = session.config.music_volume();
                audio.effects.master_volume = session.config.sound_volume();
                audio.refresh_volume();
            }
            session.title->sounds.clear();
        }
        if (!session.battle) return true;
        for (const auto& event : session.battle->events) {
            switch (event.kind) {
            case BattleEventKind::Sound:
                if (event.positional) {
                    audio.effects.positioned(event.value, event.position.x);
                } else {
                    audio.effects.enqueue(event.value);
                }
                break;
            case BattleEventKind::StopSound:
                audio.effects.stop(event.value);
                break;
            case BattleEventKind::StageMusic:
                if (!play_stage_music(event.value)) return false;
                break;
            case BattleEventKind::BossMusic:
                if (!audio.music(stage_music(event.value, true))) {
                    error = audio.error;
                    return false;
                }
                break;
            case BattleEventKind::MusicResume:
                audio.pause_music(false);
                break;
            case BattleEventKind::MusicFade:
                audio.fade_music(i32(event.position.x * 60.f));
                break;
            default:
                break;
            }
        }
        session.battle->events.clear();
        return true;
    }

    bool text_events() {
        if (session.ending) {
            renderer.flush();
            for (const auto& request : session.ending->text_requests) {
                auto* vm = session.animations.find(request.animation);
                if (vm && !fonts.text(*vm, request)) {
                    error = fonts.error;
                    return false;
                }
            }
            session.ending->text_requests.clear();
        }
        if (session.title) {
            renderer.flush();
            for (const auto& request : session.title->text_requests) {
                auto* vm = session.animations.find(request.animation);
                if (vm && !fonts.text(*vm, request)) {
                    error = fonts.error;
                    return false;
                }
            }
            session.title->text_requests.clear();
        }
        if (!session.battle) return true;
        renderer.flush();
        for (const auto& request : session.battle->dialogue_text_requests) {
            auto* vm = session.animations.find(request.animation);
            if (vm && !fonts.text(*vm, request)) {
                error = fonts.error;
                return false;
            }
        }
        session.battle->dialogue_text_requests.clear();
        return true;
    }

    bool prepare(StageResources& stage) override {
        renderer.flush();
        for (auto* file : {&stage.background, &stage.logo, &stage.enemies}) {
            if (!graphics.preload(*file)) {
                error = graphics.error;
                return false;
            }
        }
        return true;
    }

    void release(StageResources& stage) override {
        renderer.flush();
        renderer.invalidate();
        for (auto* file : {&stage.background, &stage.logo, &stage.enemies}) {
            graphics.unload(*file);
        }
    }

    bool prepare_animation(AnmResource& file) override {
        renderer.flush();
        return graphics.preload(file);
    }

    void release_animation(AnmResource& file) override {
        renderer.flush();
        renderer.invalidate();
        graphics.unload(file);
    }

    bool read_replay(const std::string& path, std::vector<u8>& bytes) override {
        return read_file(path, bytes, 64 * 1024 * 1024);
    }

    void loading_bar(float fraction) {
        static double last = -1.0;
        const double now = host::seconds();
        if (fraction > 0.f && fraction < 1.f && now - last < 1.0 / 30.0) return;
        last = now;
        auto& gpu = graphics.backend;
        gpu.state.target = GraphicsDevice::screen;
        gpu.state.depth = GraphicsDevice::depth;
        gpu.viewport({0, 0, 640, 480, 0, 1});
        const i32 x0 = 160, x1 = 480, y0 = 400, y1 = 412;
        const i32 fill = x0 + 2 + i32(float(x1 - x0 - 4) * std::clamp(fraction, 0.f, 1.f));
        gpu.clear(1, 0xff000000, 1, 0);
        const i32 frame[]{x0, y0, x1, y1};
        gpu.clear(1, 0xff606060, 1, 0, frame, 1);
        const i32 inner[]{x0 + 2, y0 + 2, x1 - 2, y1 - 2};
        gpu.clear(1, 0xff000000, 1, 0, inner, 1);
        if (fill > x0 + 2) {
            const i32 bar[]{x0 + 2, y0 + 2, fill, y1 - 2};
            gpu.clear(1, 0xffe0e0e0, 1, 0, bar, 1);
        }
        gpu.present(GraphicsDevice::screen);
        SDL_PumpEvents();
    }

    bool read_archive() {
        const auto path = paths().data_file("th11.dat");
        if (!read_file(path, archive, 256 * 1024 * 1024) || archive.empty()) {
            error = "Unable to read " + path;
            return false;
        }
        return resources.open_archive(archive.data(), u32(archive.size()));
    }

    bool initialize() {
        if (initialized) {
            if (!audio.initialize(resources)) {
                error = audio.error;
                return false;
            }
            return true;
        }
        if (!graphics.initialize()) {
            error = graphics.error;
            return false;
        }
        loading_bar(0.f);
        double begin = host::seconds();
        if (!read_archive()) {
            if (error.empty()) error = resources.error();
            return false;
        }
        host::log("th11.dat read in %.1fs", host::seconds() - begin);
        loading_bar(0.1f);
        if (!audio.initialize(resources)) {
            error = audio.error;
            return false;
        }
        fonts.progress = [this](float f) { loading_bar(0.1f + 0.85f * f); };
        const bool fonts_ok = fonts.initialize();
        fonts.progress = nullptr;
        if (!fonts_ok) {
            error = fonts.error;
            return false;
        }
        loading_bar(0.95f);
        begin = host::seconds();
        host::make_directory(paths().save);
        host::make_directory(save_path("replay"));
        if (host::exists(save_path("scoreth11.dat"))) {
            std::vector<u8> saved;
            if (!read_file(save_path("scoreth11.dat"), saved, 4 * 1024 * 1024) ||
                !session.load_scores(saved.data(), u32(saved.size()))) {
                error = "Invalid scoreth11.dat: " + session.scores.error;
                return false;
            }
        }
        if (host::exists(save_path("th11.cfg"))) {
            std::vector<u8> saved;
            if (!read_file(save_path("th11.cfg"), saved, 60) ||
                !session.config.open(saved.data(), u32(saved.size()))) {
                error = "Invalid th11.cfg";
                return false;
            }
            saved_config_state = saved;
        }
        audio.music_volume = session.config.music_volume();
        audio.effects.master_volume = session.config.sound_volume();
        audio.refresh_volume();
        session.recording_timestamp = u64(std::time(nullptr));
        if (!session.open_title(resources, true)) {
            error = session.error;
            return false;
        }
        auto& core = session.resources.core;
        for (AnmResource* file : {
                 &core.text, &core.ascii, &core.bullet, &core.enemy, &core.front,
                 &core.title, &core.title_variant, &core.players[0], &core.players[1]}) {
            if (!graphics.preload(*file)) {
                error = graphics.error;
                return false;
            }
        }
        renderer.viewport = {0, 0, 640, 480, 0, 1};
        host::log("title prepared in %.1fs", host::seconds() - begin);
        frame_statistics.window_start = host::seconds();
        initialized = true;
        return audio_events() && text_events();
    }

    bool tick(u32 held, bool pause_key = false) {
        if (!initialize()) return false;
        const auto before = session.state.phase;
        const GameSessionInput input{
            held, 0, 0, pause_key, bool(held & 0x100), bool(held & 0x2), frame_statistics.fps};
        if (!session.update(input)) {
            error = session.error;
            return false;
        }
        const auto after = session.state.phase;
        if (before != GameSessionPhase::stage && after == GameSessionPhase::stage &&
            session.state.frame == 0) {
            frame_statistics.reset_run();
        }
        if (session.pause_menu) session.pause_menu->slowdown = frame_statistics.slowdown();
        if (session.title && session.title->screen == TitleScreen::Results) {
            session.title->result_slowdown = frame_statistics.slowdown();
        }
        if (before != GameSessionPhase::stage && after == GameSessionPhase::stage) {
            if (before == GameSessionPhase::paused && session.state.frame != 0) {
                if (!stage_music_held()) audio.pause_music(false);
            } else {
                audio.effects.reset();
                if (!play_stage_music(session.state.stage)) return false;
            }
        }
        if (before != GameSessionPhase::paused && after == GameSessionPhase::paused &&
            !stage_music_held()) {
            audio.pause_music(true);
        }
        if (before != GameSessionPhase::game_over && after == GameSessionPhase::game_over) {
            session.pause_menu->timestamp = u64(std::time(nullptr));
            audio.pause_music(false);
            if (!audio.music(17)) {
                error = audio.error;
                return false;
            }
        }
        if (before == GameSessionPhase::ending && session.title) {
            session.title->result_timestamp = u64(std::time(nullptr));
        }
        if (session.title && session.title->replay_scan_requested) scan_replays();
        if (session.title && session.title->screen == TitleScreen::ReplaySave) {
            auto& menu = *session.title;
            if (menu.substate == 3 && !menu.pending_replay) {
                const u64 stamp = u64(std::time(nullptr));
                std::memcpy(session.recording.header.data() + 12, &stamp, 8);
                auto entry = std::make_shared<ReplayMenuEntry>();
                if (!session.save_replay("        ", entry->file, true, frame_statistics.slowdown()) ||
                    !entry->replay.open(entry->file.data(), u32(entry->file.size()))) {
                    error = "Completed replay metadata unavailable";
                    return false;
                }
                menu.pending_replay = std::move(entry);
            }
            if (menu.replay_save_requested) {
                if (!save_replay(menu.replay_file + 1, menu.entered_name.data())) return false;
                menu.replay_save_requested = false;
                menu.pending_replay.reset();
                scan_replays();
                if (!save_scores()) return false;
            }
        }
        if (session.pause_menu) {
            auto& menu = *session.pause_menu;
            if (menu.capture_requested) {
                auto* vm = session.animations.find(menu.background_animation);
                if (!vm || !vm->sprite || !vm->resource) {
                    error = "Pause screenshot sprite missing";
                    return false;
                }
                const auto& sprite = *vm->sprite;
                const u32 target = graphics.texture(*vm->resource, sprite.texture);
                renderer.flush();
                const i32 from[] = {32, 16, 416, 464};
                const i32 to[] = {
                    i32(sprite.x), i32(sprite.y),
                    i32(sprite.x + sprite.width), i32(sprite.y + sprite.height)};
                if (!graphics.backend.resample(GraphicsDevice::screen, from, target, to, nullptr, 0, 0)) {
                    error = "Pause GPU capture failed";
                    return false;
                }
                graphics.changed(target);
                renderer.invalidate();
                menu.capture_requested = false;
            }
            if (menu.scan_requested) scan_replays();
            if (menu.recording_metadata_requested) {
                menu.timestamp = u64(std::time(nullptr));
                std::memcpy(session.recording.header.data() + 12, &menu.timestamp, 8);
            }
            if (menu.save_requested) {
                if (!save_replay(menu.cursor.selected + 1, menu.entered_name.data())) return false;
                menu.save_requested = false;
                scan_replays();
                if (!save_scores()) return false;
            }
        }
        if (session.battle && after == GameSessionPhase::stage &&
            !session.battle->spell_timing.update(
                session.battle->spell_flags,
                session.battle->spells.frame_count,
                host::seconds(),
                session.state.replay)) {
            error = "Invalid spell timing state";
            return false;
        }
        if (!audio_events() || !text_events()) return false;
        audio.update();
        audio.pump();
        frame_statistics.sample(
            host::seconds(),
            after == GameSessionPhase::stage && session.battle &&
                session.battle->stage_active && !session.state.replay);
        frame_text.clear();
        const auto label = frame_statistics.label();
        frame_text.add(label.text.c_str(), label.position, label.style);
        if (!session.draw(renderer, &frame_text)) {
            error = session.error;
            return false;
        }
        graphics.present();
        return true;
    }

    void scan_replays() {
        if (!session.title && !session.pause_menu) return;
        auto load = [&](u32 slot, const std::string& path) {
            std::vector<u8> bytes;
            if (!read_file(path, bytes, 64 * 1024 * 1024)) return;
            auto entry = std::make_shared<TitleMenu::ReplayEntry>();
            if (!entry->replay.open(bytes.data(), u32(bytes.size()))) return;
            entry->path = path;
            entry->replay.retain_metadata();
            if (session.title) {
                session.title->replay_files[slot] = std::move(entry);
            } else if (slot < 25) {
                session.pause_menu->replay_files[slot] = std::move(entry);
            }
        };
        for (u32 slot = 0; slot < 25; ++slot) {
            char file[80];
            std::snprintf(file, sizeof(file), "replay/th11_%.2u.rpy", slot + 1);
            const auto path = save_path(file);
            load(slot, path);
            load(slot, path + "x");
        }
        if (session.title && session.title->screen == TitleScreen::Replays) {
            std::vector<std::string> names;
            auto* dir = opendir(save_path("replay").c_str());
            if (dir) {
                while (auto* e = readdir(dir)) {
                    const std::string n = e->d_name;
                    if (n.size() >= 15 && n.rfind("th11_ud", 0) == 0 &&
                        (n.substr(11) == ".rpy" || n.substr(11) == ".rpyx")) {
                        names.push_back(n);
                    }
                }
                closedir(dir);
            }
            std::sort(names.begin(), names.end());
            for (u32 i = 0; i < names.size() && i < 50; ++i) {
                load(25 + i, save_path("replay/") + names[i]);
            }
        }
        if (session.title && session.title->screen == TitleScreen::Replays) {
            session.title->replay_scan_complete();
        }
    }
};

std::unique_ptr<Application> g_app;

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

void sync_audio_suspend() {
    std::lock_guard<std::mutex> lock(g_audio_mutex);
    if (!g_app) return;
    const bool pause = g_backgrounded.load(std::memory_order_acquire) ||
                       !g_has_audio_focus.load(std::memory_order_acquire);
    g_app->audio.suspend(pause);
}

struct Key {
    const char* code;
    const char* sdl;
    u32 scan;
    u32 vk;
    bool hosted = false;
    SDL_Scancode native = SDL_SCANCODE_UNKNOWN;
};
#include "portable/input/KeyboardMap.inc"

std::array<u8, 256> g_previous_scans{};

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

void clear_inputs() {
    for (auto& k : keyboard_map) {
        k.hosted = false;
    }
    g_previous_scans.fill(0);
    g_stick_x.store(0.0f, std::memory_order_relaxed);
    g_stick_y.store(0.0f, std::memory_order_relaxed);
    if (g_app && g_app->session.battle) {
        g_app->session.battle->player_input.movement.touch_mode = 0;
    }
}

touhou::input::TouchState read_touch_state() {
    touhou::input::TouchState s;
    if (!g_app) return s;
    auto& session = g_app->session;
    if (session.state.phase != GameSessionPhase::stage ||
        !session.battle || !session.battle->player) {
        return s;
    }
    if (session.state.replay) {
        s.context = 3;
        return s;
    }
    if (session.battle->dialogue && session.battle->dialogue->active) {
        s.context = 2;
        return s;
    }
    const auto& player = *session.battle->player;
    const auto& p = player.motion.state;
    s.context = 1;
    s.instance = int(session.state.stage);
    s.ready = player.state.life_state == 1;
    s.x = p.position.x;
    s.y = p.position.y;
    s.fast = float(p.normal_speed) / 128.0f;
    s.slow = float(p.focus_speed) / 128.0f;
    s.min_x = -184.0f;
    s.max_x = 184.0f;
    s.min_y = 32.0f;
    s.max_y = 432.0f;
    return s;
}

void update_android_ui_state(const touhou::input::TouchState& ts) {
    if (!g_app) {
        g_in_pause_menu.store(0, std::memory_order_relaxed);
        g_in_gameplay.store(0, std::memory_order_relaxed);
        return;
    }
    const auto& session = g_app->session;
    const bool pause_or_name_menu =
        session.state.phase == GameSessionPhase::paused ||
        session.state.phase == GameSessionPhase::game_over ||
        (session.title != nullptr &&
         (session.title->screen == TitleScreen::Results ||
          session.title->screen == TitleScreen::ReplaySave));
    const bool gameplay = (ts.context == 1 || ts.context == 2) && ts.ready && !pause_or_name_menu;
    g_in_pause_menu.store(pause_or_name_menu ? 1 : 0, std::memory_order_relaxed);
    g_in_gameplay.store(gameplay ? 1 : 0, std::memory_order_relaxed);
}

// Hardware SDL2 GameController support (Bluetooth / USB gamepads on Android).
struct PadInput {
    u8 buttons[128]{};
    u32 pressed = 0;
    i32 x = 0;
    i32 y = 0;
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
    if (g_controller == nullptr) return p;

    const auto btn = [](SDL_GameControllerButton b) -> bool {
        return SDL_GameControllerGetButton(g_controller, b) != 0;
    };
    const bool shot = btn(SDL_CONTROLLER_BUTTON_A);
    const bool bomb = btn(SDL_CONTROLLER_BUTTON_B);
    const bool focus =
        btn(SDL_CONTROLLER_BUTTON_LEFTSHOULDER) ||
        SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_TRIGGERLEFT) > 10000;
    const bool skip =
        btn(SDL_CONTROLLER_BUTTON_RIGHTSHOULDER) ||
        SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_TRIGGERRIGHT) > 10000;
    const bool pause = btn(SDL_CONTROLLER_BUTTON_START);
    const bool confirm = btn(SDL_CONTROLLER_BUTTON_X);
    const bool retry = btn(SDL_CONTROLLER_BUTTON_Y);

    const bool map[7] = {shot, bomb, focus, skip, pause, confirm, retry};
    for (u32 b = 0; b < 7; ++b) {
        if (map[b]) {
            p.buttons[b] = 128;
            p.pressed |= 1u << b;
        }
    }

    const int raw_x = SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_LEFTX);
    const int raw_y = SDL_GameControllerGetAxis(g_controller, SDL_CONTROLLER_AXIS_LEFTY);
    p.x = std::clamp(raw_x * 1000 / 32767, -1000, 1000);
    p.y = std::clamp(raw_y * 1000 / 32767, -1000, 1000);
    if (btn(SDL_CONTROLLER_BUTTON_DPAD_LEFT)) p.x = -1000;
    if (btn(SDL_CONTROLLER_BUTTON_DPAD_RIGHT)) p.x = 1000;
    if (btn(SDL_CONTROLLER_BUTTON_DPAD_UP)) p.y = -1000;
    if (btn(SDL_CONTROLLER_BUTTON_DPAD_DOWN)) p.y = 1000;
    return p;
}

bool sample_and_tick() {
    const PadInput pad = read_pad();
    const u8* config = g_app->session.config.bytes.data();
    const auto bound = [&](i16 button) {
        for (u32 n = 0; n < 9; ++n) {
            i16 v = 0;
            std::memcpy(&v, config + 4 + n * 2, 2);
            if (v == button) return true;
        }
        return false;
    };
    set_host_key("Enter", pad.buttons[5] && !bound(5));
    set_host_key("KeyR", pad.buttons[6] && !bound(6));

    bool keys[256]{};
    std::array<u8, 256> scans{};
    const auto* physical = SDL_GetKeyboardState(nullptr);
    for (const auto& k : keyboard_map) {
        if (k.hosted || (k.native != SDL_SCANCODE_UNKNOWN && physical[k.native])) {
            if (k.scan < 256) scans[k.scan] = 128;
            if (k.vk < 256) keys[k.vk] = true;
            if (k.vk >= 160 && k.vk <= 165) keys[16 + (k.vk - 160) / 2] = true;
            if (k.scan == 28 || k.scan == 156) keys[13] = true;
        }
    }
    // Map Android hardware Back button (SDL_SCANCODE_AC_BACK) to Escape.
    if (physical[SDL_SCANCODE_AC_BACK]) {
        scans[1] = 128;
        keys[27] = true;
    }

    if (g_app->session.title) {
        auto& title = *g_app->session.title;
        for (u32 i = 0; i < 256; ++i) {
            title.key_edges[i] = scans[i] & ~g_previous_scans[i];
        }
        title.number_keys = 0;
        for (u32 i = 0; i < 9; ++i) {
            if (keys[49 + i]) title.number_keys |= 1u << i;
        }
        title.controller_buttons = pad.pressed;
    }
    g_previous_scans = scans;

    const touhou::input::TouchState ts = read_touch_state();
    update_android_ui_state(ts);

    // Apply continuous 360-degree analog steering from TouchBoardView during gameplay.
    if (auto* b = g_app->session.battle.get()) {
        const float sx = g_stick_x.load(std::memory_order_relaxed);
        const float sy = g_stick_y.load(std::memory_order_relaxed);
        const float mag = std::hypot(sx, sy);
        const bool key_arrows = keys[37] || keys[38] || keys[39] || keys[40];
        if ((ts.context == 1 || ts.context == 2) && ts.ready && mag > 0.01f && !key_arrows &&
            std::abs(pad.x) < 250 && std::abs(pad.y) < 250) {
            const bool focused = keys[16] || (pad.buttons[2] != 0);
            const float step = focused ? ts.slow : ts.fast;
            const float clamped_mag = std::min(mag, 1.0f);
            const float dx = (sx / mag) * clamped_mag * step;
            const float dy = (sy / mag) * clamped_mag * step;
            b->player_input.movement.touch_mode = 1;
            b->player_input.movement.touch_x = std::clamp(ts.x + dx, ts.min_x, ts.max_x);
            b->player_input.movement.touch_y = std::clamp(ts.y + dy, ts.min_y, ts.max_y);
        } else {
            b->player_input.movement.touch_mode = 0;
            b->player_input.movement.touch_x = 0.0f;
            b->player_input.movement.touch_y = 0.0f;
        }
    }

    const u32 raw = controller_keys(0, pad.buttons, 128, pad.x, pad.y, config) | keyboard_keys(keys);
    const u32 held = (raw & ~0x80100u) | ((raw & 0x80000u) ? 256u : 0u);
    const bool ok = g_app->tick(held, (raw & 256u) != 0);
    update_android_ui_state(read_touch_state());
    return ok;
}

int SDLCALL android_lifecycle_watch(void*, SDL_Event* event) {
    if (!event) return 1;
    switch (event->type) {
    case SDL_APP_WILLENTERBACKGROUND:
    case SDL_APP_DIDENTERBACKGROUND:
        g_backgrounded.store(true, std::memory_order_release);
        g_clear_inputs.store(true, std::memory_order_release);
        g_needs_save.store(true, std::memory_order_release);
        sync_audio_suspend();
        break;
    case SDL_APP_WILLENTERFOREGROUND:
    case SDL_APP_DIDENTERFOREGROUND:
        g_backgrounded.store(false, std::memory_order_release);
        g_clear_inputs.store(true, std::memory_order_release);
        sync_audio_suspend();
        break;
    case SDL_APP_TERMINATING:
        g_terminating.store(true, std::memory_order_release);
        g_needs_save.store(true, std::memory_order_release);
        sync_audio_suspend();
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
    g_app.reset();
    g_in_pause_menu.store(0, std::memory_order_relaxed);
    g_in_gameplay.store(0, std::memory_order_relaxed);
    SDL_Quit();
    host::shutdown_logging();
}

} // namespace
} // namespace th11::sdl

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th11GameActivity_nativeSetPaths(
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
    th11::host::set_android_paths(data, save, overlay);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th11GameActivity_nativeSetAudioFocus(
    JNIEnv*, jclass, jboolean focused) {
    th11::sdl::g_has_audio_focus.store(focused != JNI_FALSE, std::memory_order_release);
    th11::sdl::sync_audio_suspend();
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th11GameActivity_nativeSetTouchVector(
    JNIEnv*, jclass, jfloat x, jfloat y) {
    th11::sdl::g_stick_x.store(std::clamp(static_cast<float>(x), -1.0f, 1.0f), std::memory_order_relaxed);
    th11::sdl::g_stick_y.store(std::clamp(static_cast<float>(y), -1.0f, 1.0f), std::memory_order_relaxed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th11GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return th11::sdl::g_in_pause_menu.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th11GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return th11::sdl::g_in_gameplay.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

int main(int argc, char** argv) {
    using namespace th11::sdl;
    using th11::u32;

    // Prevent duplicate engine instances inside the :th11 process.
    bool expected = false;
    if (!g_session_running.compare_exchange_strong(expected, true, std::memory_order_acq_rel)) {
        th11::host::log("th11-android: duplicate engine instance prevented");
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

    th11::host::locate_data(argc, argv);
    th11::host::clear_last_error();
    th11::host::log(
        "th11-android: data=%s save=%s",
        th11::host::paths().data.c_str(),
        th11::host::paths().save.c_str());

    if (!th11::host::exists(th11::host::paths().data_file("th11.dat"))) {
        fatal_exit("th11.dat not found in private TH11 storage. Re-import your Touhou 11 files.");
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

    g_app = std::make_unique<Application>();
    if (!g_app->initialize()) {
        SDL_DelEventWatch(android_lifecycle_watch, nullptr);
        fatal_exit(g_app->error.empty() ? "Unable to start Touhou 11." : g_app->error);
        return 1;
    }

    for (auto& k : keyboard_map) {
        k.hosted = false;
        k.native = SDL_GetScancodeFromName(k.sdl);
    }
    clear_inputs();
    sync_audio_suspend();
    g_app->reset_frame_window();

    constexpr double interval = touhou::sdl::FrameCadence::interval;
    double debt = 0.0;
    double previous = th11::host::seconds();
    bool running = true;
    bool ok = true;

    while (running && ok && !g_terminating.load(std::memory_order_acquire)) {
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
                    clear_inputs();
                    if (g_app->session.state.phase == th11::GameSessionPhase::stage) {
                        g_app->pause();
                    }
                    g_app->save_scores();
                } else if (e.window.event == SDL_WINDOWEVENT_FOCUS_GAINED ||
                           e.window.event == SDL_WINDOWEVENT_RESTORED) {
                    clear_inputs();
                    sync_audio_suspend();
                    previous = th11::host::seconds();
                    debt = 0.0;
                }
            }
        }

        if (g_needs_save.exchange(false, std::memory_order_acq_rel)) {
            if (g_app->session.state.phase == th11::GameSessionPhase::stage) {
                g_app->pause();
            }
            g_app->save_scores();
        }
        if (g_clear_inputs.exchange(false, std::memory_order_acq_rel)) {
            clear_inputs();
        }

        if (g_backgrounded.load(std::memory_order_acquire)) {
            SDL_Delay(20);
            previous = th11::host::seconds();
            debt = 0.0;
            continue;
        }

        const double now = th11::host::seconds();
        debt += std::clamp(now - previous, 0.0, 0.1);
        previous = now;
        if (debt < interval * 0.85) {
            g_app->audio.pump();
            const double remaining_ms = (interval - debt) * 1000.0;
            if (remaining_ms >= 2.0) {
                SDL_Delay(static_cast<Uint32>(std::min(remaining_ms - 1.0, 12.0)));
            } else {
                SDL_Delay(1);
            }
            continue;
        }
        u32 ticks = u32(std::floor((debt + interval * 0.15) / interval));
        ticks = std::min(4u, std::max(ticks, 1u));
        debt = std::clamp(debt - ticks * interval, -interval * 0.25, 0.1);

        g_app->graphics.backend.defer = true;
        for (u32 n = 0; n < ticks && ok; ++n) {
            ok = sample_and_tick();
        }
        g_app->graphics.backend.commit();
        g_app->graphics.backend.defer = false;
        g_app->audio.pump();

        if (ok && g_app->session.state.phase == th11::GameSessionPhase::finished) {
            running = false;
        }
    }

    SDL_DelEventWatch(android_lifecycle_watch, nullptr);

    if (!ok) {
        fatal_exit(g_app->error.empty() ? "Touhou 11 stopped unexpectedly." : g_app->error);
        return 1;
    }

    g_app->save_scores();
    close_controller();
    g_in_pause_menu.store(0, std::memory_order_relaxed);
    g_in_gameplay.store(0, std::memory_order_relaxed);
    g_app.reset();
    SDL_Quit();
    th11::host::shutdown_logging();
    return 0;
}
