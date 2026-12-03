// Native Android SDL3 entry point & host integration for Touhou 9
// (Phantasmagoria of Flower View, adapted from Ritosa2333/th09).
//
// Replaces Emscripten's browser animation loop, MEMFS/IDBFS virtual paths, and
// EM_JS callbacks with a native SDL3 loop, Android private storage, smooth 360°
// analog stick delivery, audio-focus/lifecycle handling, and JNI netplay hooks.

#include "th09_android_paths.hpp"
#include "android_move_vector.hpp"
#include "Assets.hpp"
#include "AudioDevice.hpp"
#include "FontDevice.hpp"
#include "GamePresentation.hpp"
#include "TitleMenus.hpp"
#include "GameSession.hpp"
#include "MusicCatalog.hpp"
#include "GameConfiguration.hpp"
#include "KeyboardInput.hpp"
#include "NetworkInput.hpp"
#include "FrameCadence.hpp"
#include "TouchController.hpp"

#include <SDL3/SDL.h>
#include <android/log.h>
#include <dirent.h>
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
#include <vector>

namespace th09::android {
namespace {

std::mutex g_paths_mutex;
std::string g_data_dir;
std::string g_save_dir;

std::string trim_trailing_slash(std::string value) {
    while (value.size() > 1 && value.back() == '/') {
        value.pop_back();
    }
    return value;
}

void ensure_default_paths() {
    if (!g_data_dir.empty() && !g_save_dir.empty()) {
        return;
    }
    const char* internal = SDL_GetAndroidInternalStoragePath();
    if (internal && *internal) {
        const std::string base = trim_trailing_slash(internal);
        if (g_data_dir.empty()) g_data_dir = base + "/games/th09";
        if (g_save_dir.empty()) g_save_dir = base + "/saves/th09";
    }
}

} // namespace

void set_paths(const std::string& data_dir, const std::string& save_dir) {
    std::lock_guard<std::mutex> lock(g_paths_mutex);
    if (!data_dir.empty()) g_data_dir = trim_trailing_slash(data_dir);
    if (!save_dir.empty()) g_save_dir = trim_trailing_slash(save_dir);
}

std::string data_dir() {
    std::lock_guard<std::mutex> lock(g_paths_mutex);
    ensure_default_paths();
    return g_data_dir;
}

std::string save_dir() {
    std::lock_guard<std::mutex> lock(g_paths_mutex);
    ensure_default_paths();
    return g_save_dir;
}

std::string data_path(const char* relative) {
    const std::string root = data_dir();
    if (!relative || !*relative) return root;
    if (relative[0] == '/') return root + relative;
    return root + "/" + relative;
}

std::string save_path(const char* relative) {
    const std::string root = save_dir();
    if (!relative || !*relative) return root;
    if (relative[0] == '/') return root + relative;
    return root + "/" + relative;
}

void record_error(const std::string& message) {
    __android_log_print(ANDROID_LOG_ERROR, "TH09Android", "%s", message.c_str());
    const std::string dir = save_dir();
    if (dir.empty()) return;
    SDL_CreateDirectory(dir.c_str());
    const std::string file = save_path("last_error.txt");
    if (auto* io = SDL_IOFromFile(file.c_str(), "wb")) {
        SDL_WriteIO(io, message.data(), message.size());
        SDL_CloseIO(io);
    }
}

void clear_error() {
    const std::string file = save_path("last_error.txt");
    if (!file.empty()) {
        std::remove(file.c_str());
    }
}

} // namespace th09::android

namespace {

using namespace th09;
using namespace th09::sdl;

// Thread-safe bridge between Android Activity / Netplay Kotlin threads and the
// SDL3 render/simulation thread.
std::mutex g_netplay_mutex;
JavaVM* g_jvm = nullptr;
jobject g_activity_ref = nullptr;
jmethodID g_on_net_request = nullptr;
jmethodID g_on_net_send = nullptr;
jmethodID g_on_net_result = nullptr;
jmethodID g_on_net_hash = nullptr;

std::atomic<bool> g_audio_focused{true};
std::atomic<bool> g_in_pause_menu{false};
std::atomic<bool> g_in_gameplay{false};
std::atomic<bool> g_auto_shoot{false};
std::atomic<bool> g_netplay_pause_loop{false};

// Non-repeat key-downs observed since the last simulation tick so rapid taps
// that both press and release between frames are never silently dropped.
bool g_latched_scancodes[SDL_SCANCODE_COUNT]{};
u32 g_auto_fire_frame = 0;

struct PendingNetBegin {
    bool pending = false;
    u32 seed = 0;
    i32 side = 0;
    u32 unlocked = 0;
    u32 difficulty = 0;
    u32 focus = 0;
};

struct PendingNetInput {
    u32 frame = 0;
    u32 keys = 0;
    u32 moving = 0;
    float x = 0.f;
    float y = 0.f;
};

PendingNetBegin g_pending_begin{};
std::vector<PendingNetInput> g_pending_inputs;
bool g_pending_end = false;
u32 g_cached_net_info[6]{};

JNIEnv* attach_jni_env(bool& did_attach) {
    did_attach = false;
    if (!g_jvm) return nullptr;
    JNIEnv* env = nullptr;
    const jint res = g_jvm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (res == JNI_OK) return env;
    if (res == JNI_EDETACHED && g_jvm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
        did_attach = true;
        return env;
    }
    return nullptr;
}

void notify_network_request() {
    bool attached = false;
    JNIEnv* env = attach_jni_env(attached);
    if (env && g_activity_ref && g_on_net_request) {
        env->CallVoidMethod(g_activity_ref, g_on_net_request);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (attached && g_jvm) g_jvm->DetachCurrentThread();
}

void notify_network_send(u32 frame, u32 keys, i32 moving, float x, float y) {
    bool attached = false;
    JNIEnv* env = attach_jni_env(attached);
    if (env && g_activity_ref && g_on_net_send) {
        env->CallVoidMethod(
            g_activity_ref, g_on_net_send,
            jint(frame), jint(keys), jint(moving), jfloat(x), jfloat(y));
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (attached && g_jvm) g_jvm->DetachCurrentThread();
}

void notify_network_result() {
    bool attached = false;
    JNIEnv* env = attach_jni_env(attached);
    if (env && g_activity_ref && g_on_net_result) {
        env->CallVoidMethod(g_activity_ref, g_on_net_result);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (attached && g_jvm) g_jvm->DetachCurrentThread();
}

void notify_network_hash(u32 frame, u32 hash) {
    bool attached = false;
    JNIEnv* env = attach_jni_env(attached);
    if (env && g_activity_ref && g_on_net_hash) {
        env->CallVoidMethod(g_activity_ref, g_on_net_hash, jint(frame), jlong(u64(hash)));
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (attached && g_jvm) g_jvm->DetachCurrentThread();
}

struct Key {
    const char* code;
    const char* sdl;
    u32 scan, vk;
    bool hosted = false;
    SDL_Scancode native = SDL_SCANCODE_UNKNOWN;
};
#include "KeyboardMap.inc"

SDL_Joystick* g_controllers[2]{};
u32 g_last_hash_frame = 0;

void close_controllers() {
    for (auto*& p : g_controllers) {
        if (p) {
            SDL_CloseJoystick(p);
            p = nullptr;
        }
    }
}

void add_controller(SDL_JoystickID id) {
    for (const auto* p : g_controllers) {
        if (p && SDL_GetJoystickID(const_cast<SDL_Joystick*>(p)) == id) return;
    }
    for (auto*& p : g_controllers) {
        if (!p) {
            p = SDL_OpenJoystick(id);
            break;
        }
    }
}

i32 joy_button(i32 n) {
    if (n < 0 || n > 1 || !g_controllers[n]) return 32;
    const i32 count = std::min(32, SDL_GetNumJoystickButtons(g_controllers[n]));
    for (i32 i = 0; i < count; ++i) {
        if (SDL_GetJoystickButton(g_controllers[n], i)) return i;
    }
    return 32;
}

bool write_binary_file(const std::string& path, const void* bytes, u32 size) {
    auto* file = SDL_IOFromFile(path.c_str(), "wb");
    if (!file) return false;
    const bool ok = !size || SDL_WriteIO(file, bytes, size) == size;
    SDL_CloseIO(file);
    return ok;
}

NetworkInput g_network;

struct AndroidApplication final
    : GameMedia, InGameMenuServices, TitleServices, EndingServices {
    Assets assets;
    GraphicsDevice graphics;
    FontDevice fonts{graphics};
    AudioDevice audio;
    EclWorldState state;
    AnmExecutor executor{state.random};
    GameResources resources{assets, graphics, executor};
    GamePresentation presentation{graphics, resources, *this};
    InGameMenus menus{resources, *this};

    std::array<u8, 2> local_focus{};
    i32 local_versus = 1;
    PlayerRecords records;
    bool clock_running = true;
    bool host_music_enabled = true;
    TitleSettings settings;
    GameConfiguration saved_configuration;
    std::unique_ptr<TitleMenus> title;
    bool in_title = false;
    bool launch_pending = false;
    std::map<std::string, u32> title_images;
    u32 background_image = 0;
    std::unique_ptr<GameSession> session;
    GameWorld* world = nullptr;
    WorldConfiguration configuration;
    InputFrame device;
    InputFrame left_device;
    InputFrame right_device;
    ReplayFile pending_replay;
    u32 replay_stage = 0;
    bool replay_pending = false;
    bool demo_pending = false;
    u32 ending_image = 0;
    u32 ending_width = 640;
    u32 ending_height = 480;
    bool paused = false;
    bool over = false;
    bool complete = false;
    u32 frames = 0;
    i32 pending_action = -1;
    i32 requested_transition = -1;
    std::string error;

    void release_network() {
        g_network.end();
        settings.auto_focus = local_focus;
        settings.versus = local_versus;
        sync_records();
    }

    bool initialize_platform() {
        if (!graphics.initialize()) {
            error = graphics.error;
            return false;
        }
        if (!assets.open(th09::android::data_path("th09.dat").c_str())) {
            error = assets.error;
            return false;
        }
        if (!fonts.initialize()) {
            error = fonts.error;
            return false;
        }
        fonts.prewarm_game(assets);
        if (!audio.initialize(assets)) {
            error = audio.error;
            return false;
        }

        const std::string saves = th09::android::save_dir();
        SDL_CreateDirectory(saves.c_str());
        SDL_CreateDirectory(th09::android::save_path("replay").c_str());

        // Seed imported score.dat / th09.cfg from `<dataDir>` into `<saveDir>` on first run.
        const std::string cfg_save = th09::android::save_path("th09.cfg");
        const std::string score_save = th09::android::save_path("score.dat");
        std::vector<u8> bytes;
        if (read_file(cfg_save.c_str(), bytes) ||
            read_file(th09::android::data_path("th09.cfg").c_str(), bytes)) {
            saved_configuration.load(bytes.data(), u32(bytes.size()));
        }
        saved_configuration.apply(settings);
        title_configuration();
        write_binary_file(cfg_save, saved_configuration.data().data(), 204);

        bytes.clear();
        if (read_file(score_save.c_str(), bytes) ||
            read_file(th09::android::data_path("score.dat").c_str(), bytes)) {
            records.load(bytes.data(), u32(bytes.size()));
        }
        sync_records();
        records.application_clock = records.game_clock = u32(SDL_GetTicks());
        return true;
    }

    void update_clocks() {
        const u32 now = u32(SDL_GetTicks());
        if (clock_running) records.update_application_clock(now);
        else records.application_clock = now;
        if (clock_running && !in_title && !paused && !over && !complete &&
            session && session->phase == SessionPhase::match) {
            records.update_game_clock(now);
        } else {
            records.game_clock = now;
        }
    }

    void clock_pause(bool on) {
        update_clocks();
        clock_running = !on;
    }

    bool open_title() {
        if (!initialize_platform()) return false;
        state.random = {0x7531, 0, 0};
        title = std::make_unique<TitleMenus>(resources, *this, state.random, settings);
        if (!title->initialize() ||
            !resources.load(AnimationFile::ascii, "ascii.anm") ||
            !presentation.ascii.initialize()) {
            error = "Title initialization failed: " + title->error + " " + resources.error;
            return false;
        }
        in_title = true;
        return true;
    }

    bool start() {
        presentation.renderer.flush();
        presentation.world = nullptr;
        world = nullptr;
        session.reset();
        executor.invalid = false;
        session = std::make_unique<GameSession>(state, resources, executor, presentation, *this, records);
        bool ok = false;
        if (replay_pending) {
            replay_pending = false;
            ok = session->play(pending_replay, replay_stage, demo_pending);
        } else {
            ReplayMetadata meta;
            meta.configuration = saved_configuration.data();
            meta.mode = u8(configuration.selection.mode);
            meta.difficulty = u8(configuration.selection.difficulty);
            meta.versus = u8(settings.versus == 4 ? 0 : settings.versus);
            for (i32 side = 0; side < 2; ++side) {
                meta.health[side] = u8(configuration.health[side]);
                meta.alternate[side] = configuration.alternate[side];
                meta.configuration[0xb4 + side] = configuration.automatic_focus[side];
            }
            meta.configuration[0xac] = u8(configuration.starting_extra_lives);
            const auto now = std::time(nullptr);
            char date[10] = "--/--/--";
            if (const auto* local = std::localtime(&now)) {
                std::strftime(date, sizeof(date), "%y/%m/%d", local);
            }
            ok = session->begin(configuration, meta, date);
        }
        if (!ok) {
            error = session->error;
            return false;
        }
        world = session->world.get();
        presentation.world = world;
        if (!presentation.ascii.initialize()) {
            error = "ASCII initialization failed";
            return false;
        }
        paused = over = complete = false;
        menus.pause = {};
        menus.game_over = {};
        menus.match_end = {};
        requested_transition = -1;
        return true;
    }

    void save_configuration() {
        if (g_network.active) return;
        if (saved_configuration.capture(settings)) {
            title_configuration();
            write_binary_file(th09::android::save_path("th09.cfg"), saved_configuration.data().data(), 204);
        }
    }

    void save_snapshot() {
        update_clocks();
        auto rng = state.random;
        const auto bytes = records.save(rng);
        save_configuration();
        write_binary_file(th09::android::save_path("score.dat"), bytes.data(), u32(bytes.size()));
    }

    bool render_text(AnmVm& a, const char* s, u32 color, u32 shadow) override {
        if (!fonts.text(a, s, color, shadow)) {
            error = fonts.error;
            return false;
        }
        return true;
    }
    void sound(i32 id, i32 pan) override { audio.effects.enqueue(id, pan); }
    void positioned_sound(i32 id, float x) override { audio.effects.positioned(id, x); }
    void music(i32 n) override {
        if (!audio.music(n)) error = audio.error;
        else if (const auto* entry = music_track(n)) {
            if (!session || !session->is_replay) records.music_unlocked[entry->unlock] = 1;
        }
    }
    void fade_music() override { audio.fade_music(); }
    void encountered(i32 c) override { if (!session || !session->is_replay) records.count_encounter(c); }
    void defeated(i32 c) override { if (c >= 0 && c < 16 && (!session || !session->is_replay)) records.versus_unlocked[c] = 1; }
    void overlay() override {
        if (paused) menus.draw_pause();
        if (over) menus.draw_game_over();
        if (complete) menus.draw_match_end();
    }
    void menu_sound(i32 n) override { sound(n, 0); }
    void menu_action(InGameAction action) override {
        if (action == InGameAction::resume) {
            paused = false;
            world->paused = false;
            audio.pause_music(false);
        } else {
            pending_action = i32(action);
        }
    }
    void menu_view() override { presentation.begin_field(2); }
    void menu_sprite(AnmVm& a) override { presentation.renderer.draw_no_rotation(a); }

    bool title_background(const char* name) override {
        const auto it = title_images.find(name);
        if (it != title_images.end()) {
            background_image = it->second;
            return true;
        }
        std::vector<u8> bytes;
        if (!assets.read(name, bytes)) {
            error = "Missing title image " + std::string(name);
            return false;
        }
        const auto texture = graphics.image(bytes.data(), u32(bytes.size()));
        if (!texture.handle) {
            error = graphics.error;
            return false;
        }
        background_image = title_images[name] = texture.handle;
        return true;
    }
    void title_sound(i32 id) override { sound(id, 0); }
    void title_music(i32 id) override { music(id); }
    void title_music_file(const char* name) override { if (!audio.music_file(name)) error = audio.error; }
    void title_music_pause(bool p) override { audio.pause_music(p); }
    void title_music_fade() override { audio.fade_music(); }
    void title_text(AnmVm& a, const char* s, u32 c, u32 shadow) override { render_text(a, s, c, shadow); }
    void title_sprite(AnmVm& a, bool rotate) override {
        if (rotate) presentation.renderer.draw_2d(a);
        else presentation.renderer.draw_no_rotation(a);
    }
    void title_begin_draw() override {
        presentation.begin_field(2);
        presentation.renderer.flush();
        if (!background_image) return;
        PipelineState pipeline;
        pipeline.depthTest = false;
        pipeline.depthWrite = false;
        pipeline.fog = false;
        pipeline.blend = false;
        pipeline.color.operation = pipeline.alpha.operation = ColorOperation::First;
        pipeline.color.first = pipeline.alpha.first = {ArgumentSource::Texture};
        const SpriteVertex corners[4] = {
            {{-.5f, -.5f, 0}, 1, 0xffffffff, {0, 0}},
            {{639.5f, -.5f, 0}, 1, 0xffffffff, {1, 0}},
            {{-.5f, 479.5f, 0}, 1, 0xffffffff, {0, 1}},
            {{639.5f, 479.5f, 0}, 1, 0xffffffff, {1, 1}},
        };
        graphics.draw(pipeline, background_image, Topology::Strip, VertexLayout::ScreenColorUv, corners, 4);
    }
    void title_configuration() override {
        audio.music_volume = settings.music_volume;
        audio.music_enabled = host_music_enabled && settings.music_mode != 0;
        audio.effects.enabled = settings.effects != 0;
        audio.effects.master_volume = settings.sound_volume;
        audio.refresh_volume();
    }
    u32 title_clear_count(i32 c, i32 d) override { return records.clear_count(c, d); }
    PlayerRecords& title_records() override { return records; }
    void title_save_records() override {
        update_clocks();
        auto local_random = state.random;
        auto bytes = records.save(g_network.active ? local_random : state.random);
        write_binary_file(th09::android::save_path("score.dat"), bytes.data(), u32(bytes.size()));
    }
    void title_ascii(const Vec3& p, const char* text, u32 color, const Vec2& scale) override {
        presentation.ascii.color = color;
        presentation.ascii.scale = scale;
        presentation.ascii.field_view = 0;
        presentation.ascii.text(p, text);
    }
    i32 title_joy_button(i32 dev) override { return joy_button(dev); }

    static std::string replay_path(const char* name) {
        std::string path = name ? name : "";
        if (path.rfind("./", 0) == 0) path.erase(0, 2);
        if (path.rfind("replay/", 0) != 0 || path.find("..") != std::string::npos ||
            path.find('\\') != std::string::npos || path.find('/', 7) != std::string::npos ||
            path.size() > 64) {
            return {};
        }
        return th09::android::save_path(path.c_str());
    }

    bool title_read_replay(const char* name, std::vector<u8>& bytes) override {
        const auto path = replay_path(name);
        return !path.empty() && read_file(path.c_str(), bytes);
    }
    std::vector<std::string> title_imported_replays() override {
        std::vector<std::string> names;
        const std::string dir_path = th09::android::save_path("replay");
        auto* dir = opendir(dir_path.c_str());
        if (dir) {
            while (auto* entry = readdir(dir)) {
                std::string n = entry->d_name;
                if (n.rfind("th9_ud", 0) == 0 && n.size() == 14) names.push_back(n);
            }
            closedir(dir);
        }
        std::sort(names.begin(), names.end());
        return names;
    }
    bool title_save_replay(const char* name, const char* player) override {
        const auto path = replay_path(name);
        if (!session || path.empty()) return false;
        auto replay = session->save_replay(player);
        const auto bytes = replay.encode();
        if (bytes.empty()) {
            error = session->error;
            return false;
        }
        return write_binary_file(path, bytes.data(), u32(bytes.size()));
    }
    bool title_replay_exists(const char* name) override {
        const auto path = replay_path(name);
        auto* file = path.empty() ? nullptr : SDL_IOFromFile(path.c_str(), "rb");
        if (!file) return false;
        SDL_CloseIO(file);
        return true;
    }
    void title_play_replay(const ReplayFile& file, u32 stage, const char*) override {
        pending_replay = file;
        replay_stage = stage;
        replay_pending = launch_pending = true;
        demo_pending = false;
    }
    void title_launch(const WorldConfiguration& c) override {
        configuration = c;
        configuration.starting_extra_lives = saved_configuration.extra_lives();
        for (i32 n = 0; n < 2; ++n) {
            configuration.automatic_focus[n] = settings.auto_focus[n] != 0;
        }
        launch_pending = true;
    }
    void title_demo(u32 index) override {
        char name[24];
        std::snprintf(name, sizeof(name), "demorpy%u.rpy", index % 3);
        std::vector<u8> bytes;
        if (!assets.read(name, bytes) || !pending_replay.decode(bytes.data(), u32(bytes.size()))) {
            error = "Invalid demonstration replay";
            return;
        }
        replay_stage = 9;
        replay_pending = launch_pending = demo_pending = true;
    }
    void title_network() override { notify_network_request(); }
    void title_exit() override {
        title_save_records();
        save_configuration();
        requested_transition = 0;
    }
    void sync_records() {
        settings.versus_unlocked = records.versus_unlocked;
        settings.story_unlocked = records.story_unlocked;
        settings.extra_unlocked = records.extra_unlocked;
        settings.music_unlocked = records.music_unlocked;
    }
    bool return_title(bool score) {
        presentation.renderer.flush();
        const bool was_network = g_network.active;
        if (was_network) release_network();
        sync_records();
        title = std::make_unique<TitleMenus>(resources, *this, state.random, settings);
        if (!title->initialize()) {
            error = title->error;
            return false;
        }
        title->leaving = false;
        in_title = true;
        paused = over = complete = false;
        audio.pause_music(false);
        if (session) {
            settings.game_flags = session->world ? session->world->battle->state.flags : 0;
            if (session->is_replay) score = false;
            if (session->is_demo()) settings.game_flags &= ~10u;
            if (!session->recordable) settings.game_flags |= 0x2000;
            title->score_candidate = session->result;
            title->result_mode = GameMode(
                session->result.difficulty == 4
                    ? 1
                    : (session->world ? i32(session->world->rules.mode) : 0));
            settings.difficulty = session->result.difficulty;
        }
        title->state.screen = score ? TitleScreen::score_name : TitleScreen::main;
        title->state.selection = 0;
        device = left_device = right_device = {};
        presentation.ascii.clear_text();
        title_save_records();
        if (was_network) notify_network_result();
        return true;
    }

    bool ending_picture(const char* path) override {
        std::string name = path ? path : "";
        const auto slash = name.find_last_of("/\\");
        if (slash != std::string::npos) name.erase(0, slash + 1);
        std::vector<u8> bytes;
        if (!assets.read(name.c_str(), bytes)) return false;
        const auto image = graphics.image(bytes.data(), u32(bytes.size()));
        if (!image.handle) return false;
        presentation.renderer.flush();
        if (ending_image) graphics.destroy(ending_image);
        ending_image = image.handle;
        ending_width = image.width;
        ending_height = image.height;
        return true;
    }
    void ending_music(i32 track) override {
        if (track < 0 || audio.statistics()[5] != u32(track)) music(track);
    }
    void ending_music_fade(i32 seconds) override { audio.fade_music(seconds * 60); }
    void ending_text(AnmVm& vm, const char* text, u32 color) override { render_text(vm, text, color, 0); }
    void ending_background(i32 x, i32 y) override {
        presentation.begin_field(2);
        presentation.renderer.flush();
        if (!ending_image) return;
        PipelineState pipeline;
        pipeline.depthTest = false;
        pipeline.depthWrite = false;
        pipeline.fog = false;
        pipeline.blend = false;
        pipeline.color.operation = pipeline.alpha.operation = ColorOperation::First;
        pipeline.color.first = pipeline.alpha.first = {ArgumentSource::Texture};
        const float u0 = float(x) / ending_width;
        const float v0 = float(y) / ending_height;
        const float u1 = float(x + 640) / ending_width;
        const float v1 = float(y + 480) / ending_height;
        const SpriteVertex quad[4] = {
            {{-.5f, -.5f, 0}, 1, 0xffffffff, {u0, v0}},
            {{639.5f, -.5f, 0}, 1, 0xffffffff, {u1, v0}},
            {{-.5f, 479.5f, 0}, 1, 0xffffffff, {u0, v1}},
            {{639.5f, 479.5f, 0}, 1, 0xffffffff, {u1, v1}},
        };
        graphics.draw(pipeline, ending_image, Topology::Strip, VertexLayout::ScreenColorUv, quad, 4);
    }
    void ending_sprite(AnmVm& vm) override { presentation.renderer.draw_2d(vm); }
    void ending_cover(u32 color) override { presentation.renderer.rectangle(0, 0, 640, 480, color, color); }

    bool tick_title(u16 left, u16 right, u16 keys, bool render) {
        update_clocks();
        device.update(keys);
        left_device.update(left);
        right_device.update(right);
        if (!title || !error.empty()) return false;
        title->update(left_device, right_device, device);
        if (g_network.active && title->state.screen == TitleScreen::versus_type) {
            release_network();
            title->state = {};
            notify_network_result();
        }
        save_configuration();
        if (!title->error.empty()) {
            error = title->error;
            return false;
        }
        if (launch_pending) {
            launch_pending = false;
            in_title = false;
            if (!start()) return false;
        } else {
            if (render) draw();
            audio.update();
            audio.pump();
            ++frames;
        }
        return error.empty();
    }

    bool tick_inputs(u16 left, u16 right, u16 keys, bool render) {
        if (in_title) return tick_title(left, right, keys, render);
        if (!session || !world || !error.empty()) return false;
        update_clocks();
        device.update(keys);
        mode = world->rules.mode;
        difficulty = world->configuration.selection.difficulty;
        game_flags = world->battle->state.flags;
        continues = session->continues;

        PopupFrame popup;
        popup.paused = paused;
        popup.game_over = over;
        popup.game_flags = game_flags;
        for (i32 s = 0; s < 2; ++s) {
            popup.field_flags[s] = world->battle->fields[s].script.flags;
        }
        presentation.ascii.update(popup);

        if (paused) menus.update_pause(device);
        else if (over) menus.update_game_over(device);
        else if (complete) menus.update_match_end(device);
        else if (!session->is_demo() && (device.pressed & 8) && session->phase == SessionPhase::match) {
            paused = world->paused = true;
            sound(34, 0);
            audio.pause_music(true);
        }

        if (pending_action >= 0) {
            const auto action = InGameAction(pending_action);
            pending_action = -1;
            if (action == InGameAction::retry || action == InGameAction::replay_retry ||
                action == InGameAction::restart_extra) {
                presentation.renderer.flush();
                if (!session->retry()) {
                    error = session->error;
                    return false;
                }
                world = session->world.get();
                presentation.world = world;
                paused = over = complete = false;
                menus.pause = {};
                menus.game_over = {};
                menus.match_end = {};
                audio.pause_music(false);
            } else if (action == InGameAction::continue_match) {
                audio.pause_music(true);
                if (!session->continue_game()) {
                    error = "Unable to continue";
                    return false;
                }
                paused = over = complete = false;
                audio.pause_music(false);
            } else {
                session->finish();
                return return_title(action == InGameAction::save_score);
            }
        }

        if (!paused && !over && !complete) {
            presentation.renderer.flush();
            if (!session->update(left, right, keys)) {
                error = session->error;
                return false;
            }
            world = session->world.get();
            presentation.world = world;
        }

        over = session->phase == SessionPhase::game_over;
        complete = session->phase == SessionPhase::match_complete;
        if (session->phase == SessionPhase::finished) {
            return return_title(!session->is_replay);
        }
        requested_transition = world->transition_pending ? 100 + i32(world->transition) : -1;
        if (render) draw();
        audio.update();
        audio.pump();
        session->warm_resources();
        ++frames;
        return error.empty();
    }

    void draw() {
        presentation.begin_frame();
        if (in_title) {
            title->draw();
            presentation.ascii.draw_text();
            presentation.ascii.clear_text();
        } else if (session->phase == SessionPhase::ending) {
            session->ending->draw();
        } else {
            world->draw();
        }
        presentation.finish_frame();
        graphics.present();
    }

    u32 network_hash() const {
        u32 hash = 2166136261u;
        const auto word = [&](u32 value) {
            for (u32 n = 0; n < 4; ++n) {
                hash ^= u8(value >> (n * 8));
                hash *= 16777619u;
            }
        };
        const auto real = [&](float f) {
            u32 value = 0;
            std::memcpy(&value, &f, 4);
            word(value);
        };
        word(state.random.seed);
        word(state.random.calls);
        word(in_title);
        word(paused);
        word(over);
        word(complete);
        if (in_title && title) {
            const auto& t = title->state;
            word(u32(i32(t.screen)));
            word(u32(t.state));
            word(u32(t.frames));
            word(u32(t.selection));
            for (u32 side = 0; side < 2; ++side) {
                word(u32(t.character_selection[side]));
                word(u32(t.confirmed[side]));
                word(u32(t.health[side]));
            }
        } else if (world) {
            const auto& w = *world;
            word(w.battle->state.flags);
            word(u32(w.scene->phase));
            word(u32(w.dialogue->id));
            word(u32(w.rules.progress.round));
            for (u32 side = 0; side < 2; ++side) {
                const auto& p = *w.battle->fields[side].player;
                real(p.motion.position.x);
                real(p.motion.position.y);
                real(p.motion.health);
                real(p.control.charge);
                real(p.control.available);
                word(u32(p.control.player_state));
                word(w.rules.scores[side].points);
                word(u32(p.combo_state.best_hits));
            }
        }
        return hash;
    }

    void update_cached_network_info() const {
        std::lock_guard<std::mutex> lock(g_netplay_mutex);
        u32 unlocked = 0;
        for (u32 n = 0; n < 16; ++n) {
            if (records.versus_unlocked[n]) unlocked |= 1u << n;
        }
        g_cached_net_info[0] = unlocked;
        g_cached_net_info[1] = std::min(3u, u32(settings.difficulty));
        g_cached_net_info[2] = settings.auto_focus[0];
        g_cached_net_info[3] = g_network.frame();
        g_cached_net_info[4] = g_network.active ? 1u : 0u;
        g_cached_net_info[5] = u32(g_network.side);
    }
};

u16 joy_keys(const AndroidApplication& app, i32 side) {
    if (side < 0 || side > 1) return 0;
    const u32 dev = app.settings.devices[side];
    if (dev > 1 || !g_controllers[dev]) return 0;
    auto* p = g_controllers[dev];
    u16 keys = 0;
    const i32 count = SDL_GetNumJoystickButtons(p);
    for (i32 n = 0; n < 9; ++n) {
        const i32 button = app.settings.bindings[side].gamepad[n];
        if (button >= 0 && button < count && SDL_GetJoystickButton(p, button)) {
            keys |= u16(1u << n);
        }
    }
    const i32 axes = SDL_GetNumJoystickAxes(p);
    const i32 x = axes > 0 ? SDL_GetJoystickAxis(p, 0) : 0;
    const i32 y = axes > 1 ? SDL_GetJoystickAxis(p, 1) : 0;
    const i32 hat = SDL_GetNumJoystickHats(p) ? SDL_GetJoystickHat(p, 0) : 0;
    if (x < -19660 || (hat & SDL_HAT_LEFT)) keys |= 64;
    if (x > 19660 || (hat & SDL_HAT_RIGHT)) keys |= 128;
    if (y < -19660 || (hat & SDL_HAT_UP)) keys |= 16;
    if (y > 19660 || (hat & SDL_HAT_DOWN)) keys |= 32;
    return keys;
}

bool is_active_gameplay(const AndroidApplication& app) {
    return !app.in_title && app.session && app.world &&
           !app.paused && !app.over && !app.complete &&
           !app.session->is_demo() && !app.session->is_replay &&
           app.session->phase == SessionPhase::match &&
           app.world->dialogue->id < 0 && app.world->dialogue->id != -2;
}

void sample_inputs(AndroidApplication& app, u16 out[3]) {
    bool keys[256]{};
    const auto* physical = SDL_GetKeyboardState(nullptr);
    for (const auto& k : keyboard_map) {
        const bool down = k.hosted ||
            (k.native != SDL_SCANCODE_UNKNOWN &&
             (physical[k.native] || g_latched_scancodes[k.native]));
        if (down) {
            if (k.vk) keys[k.vk] = true;
            if (k.vk >= 160 && k.vk <= 165) keys[16 + (k.vk - 160) / 2] = true;
            if (k.scan == 28 || k.scan == 156) keys[13] = true;
        }
    }
    if (physical[SDL_SCANCODE_AC_BACK] || g_latched_scancodes[SDL_SCANCODE_AC_BACK]) {
        keys[27] = true;
    }
    std::memset(g_latched_scancodes, 0, sizeof(g_latched_scancodes));

    if (app.session) {
        app.session->clear_motion();
    }

    const bool gameplay = is_active_gameplay(app);

    // Authentic TH09 auto-shoot: in TH09 holding Z for >=10 frames stops firing
    // and enters spell-charge mode, so latched AUTO must pulse Z every 6 frames
    // (3 frames pressed, 3 frames released, matching upstream Application.cpp).
    // Holding manual SHOOT (keys[90] already true) seamlessly overrides AUTO so
    // the player can still charge Lv1-Lv4 attacks while AUTO is latched on.
    if (gameplay && g_auto_shoot.load(std::memory_order_relaxed) && !keys[90]) {
        keys[90] = ((g_auto_fire_frame++ % 6) < 3);
    } else {
        g_auto_fire_frame = 0;
    }

    // Apply smooth 360-degree continuous analog vector from TouchBoardView during gameplay.
    float stick[2] = {0.f, 0.f};
    if (gameplay && android_move_vector_get(stick)) {
        const i32 side = g_network.active
            ? g_network.side
            : (app.world->configuration.controllers[0] ? 1 : 0);
        if (!app.world->configuration.controllers[side]) {
            const auto& player = *app.world->battle->fields[side].player;
            const bool focus = app.world->configuration.automatic_focus[side]
                ? player.input.fire_frames >= 7
                : keys[16];
            // Keep exact original speed cap during online netplay so both peers stay in lockstep;
            // apply the launcher's 1.15x mobile responsiveness boost in local/offline modes.
            const float boost = g_network.active ? 1.0f : 1.15f;
            const float speed = (focus ? player.resource.movement.focused : player.resource.movement.normal) * boost;
            const float vx = stick[0] * speed;
            const float vy = stick[1] * speed;
            app.session->motion_input[side] = {true, vx, vy, !g_network.active};
            // Keep synthetic 8-way direction bits out of the digital stream while
            // the continuous touch vector is driving the player.
            keys[37] = keys[38] = keys[39] = keys[40] = false;
        }
    }

    out[2] = keyboard_input(keys, 2) | joy_keys(app, 0) | joy_keys(app, 1);
    const bool paired = app.in_title
        ? (app.settings.versus == 0 && app.title &&
           app.title->state.screen == TitleScreen::versus_character)
        : (app.world && app.world->rules.mode == GameMode::versus &&
           !app.world->configuration.controllers[0] && !app.world->configuration.controllers[1]);
    for (i32 side = 0; side < 2; ++side) {
        out[side] = paired
            ? (keyboard_input(keys, app.settings.devices[side]) | joy_keys(app, side))
            : out[2];
    }
}

void drain_netplay_queue(AndroidApplication& app) {
    PendingNetBegin begin_copy{};
    std::vector<PendingNetInput> inputs_copy;
    bool end_copy = false;
    {
        std::lock_guard<std::mutex> lock(g_netplay_mutex);
        begin_copy = g_pending_begin;
        g_pending_begin.pending = false;
        inputs_copy.swap(g_pending_inputs);
        end_copy = g_pending_end;
        g_pending_end = false;
    }

    if (end_copy && g_network.active) {
        app.release_network();
        app.requested_transition = -1;
        app.settings.game_flags = 0;
        if (app.session && !app.in_title) {
            app.session->finish();
            app.return_title(false);
        } else if (app.title) {
            app.return_title(false);
        }
        app.sync_records();
        g_last_hash_frame = 0;
    }

    if (begin_copy.pending && app.in_title && !g_network.active &&
        begin_copy.side >= 0 && begin_copy.side <= 1 && begin_copy.difficulty <= 3) {
        app.local_focus = app.settings.auto_focus;
        app.local_versus = app.settings.versus == 4 ? 1 : app.settings.versus;
        app.state.random = {u16(begin_copy.seed), 0, 0};
        app.settings.versus = 4;
        app.settings.difficulty = u8(begin_copy.difficulty);
        app.settings.game_flags = 0;
        app.settings.characters[0] = 0;
        app.settings.characters[1] = 1;
        for (u32 n = 0; n < 16; ++n) {
            app.settings.versus_unlocked[n] = bool(begin_copy.unlocked & (1u << n));
        }
        for (u32 n = 0; n < 2; ++n) {
            app.settings.auto_focus[n] = bool(begin_copy.focus & (1u << n));
            app.settings.health[n] = 10;
            app.settings.alternate[n] = false;
        }
        app.title->state = {};
        app.title->leaving = false;
        app.title->change(TitleScreen::versus_difficulty);
        app.device = app.left_device = app.right_device = {};
        g_network.begin(begin_copy.side);
        g_last_hash_frame = 0;
    }

    for (const auto& msg : inputs_copy) {
        if (g_network.active && msg.keys <= 65535 && msg.moving <= 1) {
            g_network.submit(1 - g_network.side, msg.frame, u16(msg.keys), msg.moving != 0, msg.x, msg.y);
        }
    }
}

} // namespace

// Include SDL_main.h after TitleScreen::main references so SDL3's `#define main SDL_main`
// does not rewrite the enum enumerator.
#include <SDL3/SDL_main.h>

// Native Android SDL3 main entry point invoked by org.libsdl.app.SDLActivity.
int main(int, char**) {
    th09::android::clear_error();
    g_network.end();
    close_controllers();
    android_move_vector_clear();
    g_in_pause_menu.store(false, std::memory_order_relaxed);
    g_in_gameplay.store(false, std::memory_order_relaxed);
    g_auto_shoot.store(false, std::memory_order_relaxed);
    g_auto_fire_frame = 0;
    std::memset(g_latched_scancodes, 0, sizeof(g_latched_scancodes));

    SDL_InitSubSystem(SDL_INIT_JOYSTICK);
    i32 joy_count = 0;
    if (auto* ids = SDL_GetJoysticks(&joy_count)) {
        for (i32 n = 0; n < joy_count; ++n) {
            add_controller(ids[n]);
        }
        SDL_free(ids);
    }
    for (auto& k : keyboard_map) {
        k.native = SDL_GetScancodeFromName(k.sdl);
    }

    auto app = std::make_unique<AndroidApplication>();
    if (!app->open_title()) {
        th09::android::record_error(app->error.empty() ? "TH09 failed to initialize" : app->error);
        close_controllers();
        return 1;
    }

    const u32 seed = u32(SDL_GetTicksNS() & 0xffffu);
    app->state.random = {u16(seed ? seed : 0x7531u), 0, 0};
    app->update_cached_network_info();

    touhou::sdl::FrameCadence cadence;
    bool running = true;
    bool backgrounded = false;
    u64 prev_ns = SDL_GetTicksNS();

    while (running) {
        SDL_Event event;
        while (SDL_PollEvent(&event)) {
            switch (event.type) {
                case SDL_EVENT_QUIT:
                case SDL_EVENT_TERMINATING:
                    running = false;
                    break;
                case SDL_EVENT_KEY_DOWN:
                    if (!event.key.repeat &&
                        event.key.scancode > SDL_SCANCODE_UNKNOWN &&
                        event.key.scancode < SDL_SCANCODE_COUNT) {
                        g_latched_scancodes[event.key.scancode] = true;
                    }
                    break;
                case SDL_EVENT_WILL_ENTER_BACKGROUND:
                case SDL_EVENT_DID_ENTER_BACKGROUND:
                    backgrounded = true;
                    app->clock_pause(true);
                    app->audio.suspend(true);
                    app->save_snapshot();
                    android_move_vector_clear();
                    std::memset(g_latched_scancodes, 0, sizeof(g_latched_scancodes));
                    break;
                case SDL_EVENT_WILL_ENTER_FOREGROUND:
                case SDL_EVENT_DID_ENTER_FOREGROUND:
                    backgrounded = false;
                    prev_ns = SDL_GetTicksNS();
                    cadence.reset();
                    app->clock_pause(false);
                    app->audio.suspend(!g_audio_focused.load(std::memory_order_relaxed));
                    break;
                case SDL_EVENT_JOYSTICK_ADDED:
                    add_controller(event.jdevice.which);
                    break;
                case SDL_EVENT_JOYSTICK_REMOVED:
                    for (auto*& p : g_controllers) {
                        if (p && SDL_GetJoystickID(p) == event.jdevice.which) {
                            SDL_CloseJoystick(p);
                            p = nullptr;
                        }
                    }
                    break;
                default:
                    break;
            }
        }

        if (!running) break;

        drain_netplay_queue(*app);

        const bool audio_should_suspend =
            backgrounded || !g_audio_focused.load(std::memory_order_relaxed);
        app->audio.suspend(audio_should_suspend);

        if (backgrounded || g_netplay_pause_loop.load(std::memory_order_relaxed)) {
            cadence.reset();
            prev_ns = SDL_GetTicksNS();
            SDL_Delay(16);
            continue;
        }

        const u64 now_ns = SDL_GetTicksNS();
        const double dt = double(now_ns - prev_ns) / 1e9;
        prev_ns = now_ns;

        const u32 ticks = cadence.advance(dt);
        if (ticks == 0) {
            const double remaining_s = std::max(0.0, cadence.interval - cadence.debt);
            const u64 remaining_ns = std::min<u64>(u64(remaining_s * 1e9), 8000000ull);
            if (remaining_ns > 1500000ull) {
                SDL_DelayNS(remaining_ns - 1000000ull);
            } else if (remaining_ns > 0) {
                SDL_DelayPrecise(remaining_ns);
            }
            continue;
        }

        for (u32 n = 0; n < ticks && running; ++n) {
            const bool render = (n + 1 == ticks);
            u16 keys[3]{};

            if (g_network.active) {
                if (g_network.wants_input()) {
                    sample_inputs(*app, keys);
                    const u32 frame = g_network.sending_frame();
                    const auto m = (app->session && !app->in_title)
                        ? app->session->motion_input[g_network.side]
                        : GameSession::MotionSample{};
                    if (!g_network.submit(g_network.side, frame, keys[2], m.enabled, m.x, m.y)) {
                        app->error = "Network input submission failed";
                        running = false;
                        break;
                    }
                    notify_network_send(frame, keys[2], m.enabled ? 1 : 0, m.x, m.y);
                }
                if (g_network.failed) {
                    app->error = "Network input order invalid";
                    running = false;
                    break;
                }
                NetworkInput::Motion motion[2];
                if (!g_network.take(keys, motion)) {
                    cadence.reset();
                    break;
                }
                if (app->session) {
                    for (i32 s = 0; s < 2; ++s) {
                        app->session->motion_input[s] = {motion[s].enabled, motion[s].x, motion[s].y};
                    }
                }
                if (!app->tick_inputs(keys[0], keys[1], keys[2], render)) {
                    running = false;
                    break;
                }
                const u32 nf = g_network.frame();
                if (nf > 0 && nf % 120 == 0 && nf != g_last_hash_frame) {
                    g_last_hash_frame = nf;
                    notify_network_hash(nf, app->network_hash());
                }
            } else {
                sample_inputs(*app, keys);
                bool ok = true;
                for (u32 extra = 0; extra < 3 && ok; ++extra) {
                    ok = app->tick_inputs(keys[0], keys[1], keys[2], false);
                    if (!ok || app->in_title || app->paused || app->over || app->complete ||
                        !app->session || !app->session->is_replay ||
                        app->session->phase != SessionPhase::match ||
                        app->session->playback_schedule() != 6) {
                        break;
                    }
                }
                if (ok && render) {
                    app->draw();
                }
                if (!ok) {
                    running = false;
                    break;
                }
            }

            if (app->requested_transition == 0) {
                running = false;
                break;
            }
        }

        const bool in_menu = !app->in_title && (app->paused || app->over || app->complete);
        g_in_pause_menu.store(in_menu, std::memory_order_relaxed);
        g_in_gameplay.store(is_active_gameplay(*app), std::memory_order_relaxed);
        app->update_cached_network_info();
    }

    if (!app->error.empty()) {
        th09::android::record_error(app->error);
    } else {
        app->save_snapshot();
    }

    g_in_pause_menu.store(false, std::memory_order_relaxed);
    g_in_gameplay.store(false, std::memory_order_relaxed);
    g_auto_shoot.store(false, std::memory_order_relaxed);
    g_network.end();
    close_controllers();
    app.reset();
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th09GameActivity_nativeSetPaths(
    JNIEnv* env, jobject activity, jstring dataDir, jstring saveDir) {
    if (env && g_jvm == nullptr) {
        env->GetJavaVM(&g_jvm);
    }
    if (env && activity) {
        std::lock_guard<std::mutex> lock(g_netplay_mutex);
        if (g_activity_ref) {
            env->DeleteGlobalRef(g_activity_ref);
            g_activity_ref = nullptr;
        }
        g_activity_ref = env->NewGlobalRef(activity);
        jclass cls = env->GetObjectClass(activity);
        if (cls) {
            g_on_net_request = env->GetMethodID(cls, "onNativeNetworkRequest", "()V");
            g_on_net_send = env->GetMethodID(cls, "onNativeNetworkSend", "(IIIFF)V");
            g_on_net_result = env->GetMethodID(cls, "onNativeNetworkResult", "()V");
            g_on_net_hash = env->GetMethodID(cls, "onNativeNetworkHash", "(IJ)V");
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->DeleteLocalRef(cls);
        }
    }

    std::string data;
    std::string save;
    if (dataDir) {
        if (const char* utf = env->GetStringUTFChars(dataDir, nullptr)) {
            data = utf;
            env->ReleaseStringUTFChars(dataDir, utf);
        }
    }
    if (saveDir) {
        if (const char* utf = env->GetStringUTFChars(saveDir, nullptr)) {
            save = utf;
            env->ReleaseStringUTFChars(saveDir, utf);
        }
    }
    th09::android::set_paths(data, save);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th09GameActivity_nativeSetAudioFocus(JNIEnv*, jclass, jboolean focused) {
    g_audio_focused.store(focused == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th09GameActivity_nativeSetTouchVector(JNIEnv*, jclass, jfloat x, jfloat y) {
    android_move_vector_set(x, y);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th09GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return g_in_pause_menu.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th09GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return g_in_gameplay.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th09GameActivity_nativeSetAutoShoot(JNIEnv*, jclass, jboolean enabled) {
    g_auto_shoot.store(enabled == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th09GameActivity_nativeSetPausedForNetplay(JNIEnv*, jclass, jboolean paused) {
    g_netplay_pause_loop.store(paused == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th09GameActivity_nativeNetworkBegin(
    JNIEnv*, jclass, jint seed, jint side, jint unlocked, jint difficulty, jint focus) {
    std::lock_guard<std::mutex> lock(g_netplay_mutex);
    g_pending_begin = {true, u32(seed), i32(side), u32(unlocked), u32(difficulty), u32(focus)};
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th09GameActivity_nativeNetworkReceive(
    JNIEnv*, jclass, jint frame, jint keys, jint moving, jfloat x, jfloat y) {
    std::lock_guard<std::mutex> lock(g_netplay_mutex);
    g_pending_inputs.push_back({u32(frame), u32(keys), u32(moving), x, y});
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th09GameActivity_nativeNetworkEnd(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(g_netplay_mutex);
    g_pending_end = true;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_org_touhou_android_Th09GameActivity_nativeNetworkInfo(JNIEnv* env, jclass) {
    jintArray arr = env->NewIntArray(6);
    if (!arr) return nullptr;
    jint copy[6]{};
    {
        std::lock_guard<std::mutex> lock(g_netplay_mutex);
        for (int i = 0; i < 6; ++i) copy[i] = jint(g_cached_net_info[i]);
    }
    env->SetIntArrayRegion(arr, 0, 6, copy);
    return arr;
}
