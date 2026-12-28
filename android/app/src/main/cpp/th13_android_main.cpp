// Native Android SDL3 host for Touhou 13: Ten Desires (v1.00c) (`libth13.so`).
//
// Adapts Ritosa2333/eagler-touhou/ports/th13 (MIT) to run directly on Android
// ARM64 with zero browser/Emscripten runtime:
//  - Streams assets directly from unmodified `th13.dat` (THA1 v13) with
//    optional `<dataDir>/thpatch/` English overlay support.
//  - Streams unmodified retail 44.1 kHz stereo 16-bit PCM directly from
//    `<dataDir>/thbgm.dat` (with optional `.ogg` fallback or silent mode).
//  - Persists scores, settings, unlocks, and replays under `<saveDir>`.
//  - Drives native 360-degree analog touch steering (`StageBattle::touch`) plus
//    multitouch buttons (Shot, Bomb, Focus, Trance/C, Skip, Pause) and gamepads.

#include "ApplicationState.hpp"
#include "game/GameInput.hpp"
#include "msg_jdiff.hpp"
#include "tha1_archive.hpp"

#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>
#include <android/log.h>
#include <dirent.h>
#include <jni.h>
#include <sys/stat.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {

constexpr const char* kLogTag = "TH13";

std::mutex g_paths_mutex;
std::string g_data_dir;
std::string g_save_dir;
std::string g_overlay_dir;

std::mutex g_archive_mutex;
touhou::tha1::ArchiveReader g_archive;

std::atomic<bool> g_session_active{false};
std::atomic<bool> g_audio_focused{true};
std::atomic<int> g_in_pause_menu{0};
std::atomic<int> g_in_gameplay{0};
std::atomic<float> g_stick_x{0.0f};
std::atomic<float> g_stick_y{0.0f};

bool file_exists(const std::string& path) {
    struct stat st {};
    return ::stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0;
}

void ensure_dir(const std::string& path) {
    if (path.empty()) return;
    ::mkdir(path.c_str(), 0700);
}

void write_last_error(const std::string& save_dir, const std::string& message) {
    if (save_dir.empty() || message.empty()) return;
    ensure_dir(save_dir);
    const std::string path = save_dir + "/last_error.txt";
    if (std::FILE* f = std::fopen(path.c_str(), "wb")) {
        std::fwrite(message.data(), 1u, message.size(), f);
        std::fclose(f);
    }
}

std::string to_lower_copy(const std::string& s) {
    std::string out = s;
    for (char& ch : out) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    }
    return out;
}

std::string find_file_case_insensitive(const std::string& dir, const char* target_lower) {
    if (dir.empty()) return {};
    const std::string exact = dir + "/" + target_lower;
    if (file_exists(exact)) return exact;
    DIR* d = ::opendir(dir.c_str());
    if (!d) return {};
    std::string found;
    while (struct dirent* ent = ::readdir(d)) {
        if (ent->d_name[0] == '.') continue;
        if (to_lower_copy(ent->d_name) == target_lower) {
            const std::string candidate = dir + "/" + ent->d_name;
            if (file_exists(candidate)) {
                found = candidate;
                break;
            }
        }
    }
    ::closedir(d);
    return found;
}

bool read_disk_file(const std::string& path, std::vector<std::uint8_t>& out, std::size_t max_bytes) {
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    if (std::fseek(f, 0, SEEK_END) != 0) {
        std::fclose(f);
        return false;
    }
    const long sz = std::ftell(f);
    if (sz <= 0 || static_cast<std::size_t>(sz) > max_bytes || std::fseek(f, 0, SEEK_SET) != 0) {
        std::fclose(f);
        return false;
    }
    out.resize(static_cast<std::size_t>(sz));
    const bool ok = std::fread(out.data(), 1u, out.size(), f) == out.size();
    std::fclose(f);
    if (!ok) out.clear();
    return ok;
}

std::string pick_primary_font(const std::string& data_dir) {
    const std::string user_gothic = find_file_case_insensitive(data_dir, "msgothic.ttc");
    if (!user_gothic.empty()) return user_gothic;
    const std::string bundled = find_file_case_insensitive(data_dir, "mplus-1p-medium.ttf");
    if (!bundled.empty()) return bundled;
    const std::string bundled_reg = find_file_case_insensitive(data_dir, "mplus1p-regular.ttf");
    if (!bundled_reg.empty()) return bundled_reg;
    for (const char* sys : {
             "/system/fonts/NotoSansCJK-Regular.ttc",
             "/system/fonts/NotoSerifCJK-Regular.ttc",
             "/system/fonts/DroidSansJapanese.ttf",
             "/system/fonts/DroidSansFallback.ttf",
             "/system/fonts/Roboto-Regular.ttf",
         }) {
        if (file_exists(sys)) return sys;
    }
    return {};
}

std::string pick_fallback_font() {
    for (const char* sys : {
             "/system/fonts/NotoSansCJK-Regular.ttc",
             "/system/fonts/DroidSansFallback.ttf",
             "/system/fonts/Roboto-Regular.ttf",
         }) {
        if (file_exists(sys)) return sys;
    }
    return {};
}

void load_saved_replays(th13::sdl::ApplicationState& app, const std::string& save_dir) {
    const std::string replay_dir = save_dir + "/replay";
    DIR* d = ::opendir(replay_dir.c_str());
    if (!d) return;
    std::vector<std::string> names;
    while (struct dirent* ent = ::readdir(d)) {
        if (ent->d_name[0] == '.') continue;
        std::string name(ent->d_name);
        std::string lower = to_lower_copy(name);
        if (lower.size() > 4 && lower.compare(lower.size() - 4, 4, ".rpy") == 0) {
            names.push_back(std::move(name));
        }
    }
    ::closedir(d);
    std::sort(names.begin(), names.end());
    for (const auto& name : names) {
        std::vector<std::uint8_t> bytes;
        if (read_disk_file(replay_dir + "/" + name, bytes, 4u * 1024u * 1024u)) {
            app.import_replay_bytes(bytes.data(), bytes.size(), name);
        }
    }
}

th13::u32 sample_inputs(SDL_Gamepad* gamepad, const th13::sdl::ApplicationState& app) {
    using th13::u32;
    u32 keys = 0;

    int num_keys = 0;
    const bool* k = SDL_GetKeyboardState(&num_keys);
    auto pressed = [k, num_keys](SDL_Scancode sc) -> bool {
        return k != nullptr && static_cast<int>(sc) < num_keys && k[sc];
    };

    if (pressed(SDL_SCANCODE_Z)) keys |= 0x1u;                                     // Shot / Confirm
    if (pressed(SDL_SCANCODE_X)) keys |= 0x2u;                                     // Bomb / Cancel
    if (pressed(SDL_SCANCODE_LSHIFT) || pressed(SDL_SCANCODE_RSHIFT)) keys |= 0x8u; // Focus
    if (pressed(SDL_SCANCODE_UP)) keys |= 0x10u;                                   // Up
    if (pressed(SDL_SCANCODE_DOWN)) keys |= 0x20u;                                 // Down
    if (pressed(SDL_SCANCODE_LEFT)) keys |= 0x40u;                                 // Left
    if (pressed(SDL_SCANCODE_RIGHT)) keys |= 0x80u;                                // Right
    if (pressed(SDL_SCANCODE_ESCAPE) || pressed(SDL_SCANCODE_AC_BACK)) keys |= 0x100u; // Pause
    if (pressed(SDL_SCANCODE_LCTRL) || pressed(SDL_SCANCODE_RCTRL)) keys |= 0x200u; // Skip
    if (pressed(SDL_SCANCODE_C)) keys |= 0xa00u;                                   // Trance (0x800|0x200)
    if (pressed(SDL_SCANCODE_RETURN) || pressed(SDL_SCANCODE_KP_ENTER)) keys |= 0x80000u; // Enter
    if (pressed(SDL_SCANCODE_R)) keys |= 0x200000u;                                // Retry

    if (gamepad != nullptr) {
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_SOUTH)) keys |= 0x1u;
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_EAST)) keys |= 0x2u;
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_WEST) ||
            SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_NORTH)) {
            keys |= 0xa00u; // Trance
        }
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_LEFT_SHOULDER) ||
            SDL_GetGamepadAxis(gamepad, SDL_GAMEPAD_AXIS_LEFT_TRIGGER) > 8000) {
            keys |= 0x8u;
        }
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER) ||
            SDL_GetGamepadAxis(gamepad, SDL_GAMEPAD_AXIS_RIGHT_TRIGGER) > 8000) {
            keys |= 0x200u;
        }
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_START)) keys |= 0x100u;

        const float gx = static_cast<float>(SDL_GetGamepadAxis(gamepad, SDL_GAMEPAD_AXIS_LEFTX)) / 32767.0f;
        const float gy = static_cast<float>(SDL_GetGamepadAxis(gamepad, SDL_GAMEPAD_AXIS_LEFTY)) / 32767.0f;
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_DPAD_UP) || gy < -0.35f) keys |= 0x10u;
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_DPAD_DOWN) || gy > 0.35f) keys |= 0x20u;
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_DPAD_LEFT) || gx < -0.35f) keys |= 0x40u;
        if (SDL_GetGamepadButton(gamepad, SDL_GAMEPAD_BUTTON_DPAD_RIGHT) || gx > 0.35f) keys |= 0x80u;
    }

    (void)app;
    return keys;
}

void apply_touch_steering(th13::sdl::ApplicationState& app, th13::u32 keys) {
    if (!app.run) return;
    auto& battle = app.run->battle;
    const bool in_pause = app.pause && app.pause->active();
    if (app.replay_active || in_pause || (keys & 0xf0u) != 0u) {
        battle.touch.mode = 0;
        return;
    }
    const float sx = g_stick_x.load(std::memory_order_relaxed);
    const float sy = g_stick_y.load(std::memory_order_relaxed);
    const float mag = std::hypot(sx, sy);
    if (mag <= 0.01f) {
        battle.touch.mode = 0;
        return;
    }
    const float scale = mag > 1.0f ? (1.0f / mag) : 1.0f;
    const bool focus = (keys & 0x08u) != 0u;
    const float max_speed =
        static_cast<float>(focus ? battle.speed_orth_focus : battle.speed_orth) / 128.0f;
    // Scale by 1.5x so Marisa's Trance speed boost (3/2x) is still reachable at full stick
    // while StageBattle::step clamps actual displacement to exact per-frame speed limits.
    const float reach = max_speed * 1.5f;
    battle.touch.mode = 1;
    battle.touch.x = battle.player_x + sx * scale * reach;
    battle.touch.y = battle.player_y + sy * scale * reach;
}

} // namespace

// Applies a THPatch dialogue .jdiff from the overlay roots to [out] when
// [key] is a message-family file (msg_jdiff.hpp). Any failure leaves [out]
// untouched: the engine keeps the original bytes.
static void th13_apply_jdiff(const std::string& overlay_dir, const std::string& data_dir,
                             const std::string& key, std::vector<std::uint8_t>& out) {
    auto read_overlay = [&](const std::string& rel) -> std::optional<std::vector<std::uint8_t>> {
        std::vector<std::uint8_t> bytes;
        const std::string lower = to_lower_copy(rel);
        if (!overlay_dir.empty()) {
            if (read_disk_file(overlay_dir + "/" + rel, bytes, 16u * 1024u * 1024u)) return bytes;
            if (lower != rel && read_disk_file(overlay_dir + "/" + lower, bytes, 16u * 1024u * 1024u)) return bytes;
        }
        if (!data_dir.empty()) {
            const std::string root = data_dir + "/thpatch";
            if (read_disk_file(root + "/" + rel, bytes, 16u * 1024u * 1024u)) return bytes;
            if (lower != rel && read_disk_file(root + "/" + lower, bytes, 16u * 1024u * 1024u)) return bytes;
        }
        return std::nullopt;
    };
    msg_jdiff::apply_jdiff_if_present("th13", key, out, read_overlay);
}

// Hooks invoked by staged upstream TH13 SDL files.
extern "C" bool th13_android_read_asset(const char* base, std::vector<std::uint8_t>& out) {
    out.clear();
    if (!base || !*base) return false;
    std::string data_dir;
    std::string overlay_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
        overlay_dir = g_overlay_dir;
    }
    // Check optional Touhou Patch Center loose overlay before th13.dat:
    // shared languages dir first, legacy <data>/thpatch/ second.
    bool loaded = false;
    if (!overlay_dir.empty() || !data_dir.empty()) {
        const std::string key(base);
        const std::string lower_key = to_lower_copy(key);
        if (!overlay_dir.empty()) {
            loaded = read_disk_file(overlay_dir + "/" + key, out, 64u * 1024u * 1024u) ||
                     (lower_key != key &&
                      read_disk_file(overlay_dir + "/" + lower_key, out, 64u * 1024u * 1024u));
        }
        if (!loaded && !data_dir.empty()) {
            const std::string p1 = data_dir + "/thpatch/" + key;
            loaded = read_disk_file(p1, out, 64u * 1024u * 1024u) ||
                     (lower_key != key &&
                      read_disk_file(data_dir + "/thpatch/" + lower_key, out, 64u * 1024u * 1024u));
        }
    }
    if (!loaded) {
        std::lock_guard<std::mutex> lock(g_archive_mutex);
        loaded = g_archive.read_entry(base, out);
    }
    if (loaded) th13_apply_jdiff(overlay_dir, data_dir, base, out);
    return loaded;
}

std::string th13_android_bgm_path() {
    std::string data_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
    }
    return find_file_case_insensitive(data_dir, "thbgm.dat");
}

std::string th13_android_ogg_path() {
    std::string data_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
    }
    return find_file_case_insensitive(data_dir, "thbgm.ogg");
}

namespace th13::sdl {
std::string th13_android_replay_path(int slot) {
    std::string save_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        save_dir = g_save_dir;
    }
    const std::string replay_dir = save_dir + "/replay";
    ensure_dir(replay_dir);
    char buf[32];
    std::snprintf(buf, sizeof(buf), "th13_%02d.rpy", slot);
    return replay_dir + "/" + buf;
}
} // namespace th13::sdl

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th13GameActivity_nativeSetPaths(
    JNIEnv* env, jclass, jstring data_dir, jstring save_dir, jstring overlay_dir) {
    const char* d = data_dir ? env->GetStringUTFChars(data_dir, nullptr) : nullptr;
    const char* s = save_dir ? env->GetStringUTFChars(save_dir, nullptr) : nullptr;
    const char* o = overlay_dir ? env->GetStringUTFChars(overlay_dir, nullptr) : nullptr;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        g_data_dir = d ? d : "";
        g_save_dir = s ? s : "";
        g_overlay_dir = o ? o : "";
    }
    if (d) env->ReleaseStringUTFChars(data_dir, d);
    if (s) env->ReleaseStringUTFChars(save_dir, s);
    if (o) env->ReleaseStringUTFChars(overlay_dir, o);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th13GameActivity_nativeSetAudioFocus(
    JNIEnv*, jclass, jboolean focused) {
    g_audio_focused.store(focused == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th13GameActivity_nativeSetTouchVector(
    JNIEnv*, jclass, jfloat x, jfloat y) {
    g_stick_x.store(std::clamp(static_cast<float>(x), -1.0f, 1.0f), std::memory_order_relaxed);
    g_stick_y.store(std::clamp(static_cast<float>(y), -1.0f, 1.0f), std::memory_order_relaxed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th13GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return g_in_pause_menu.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th13GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return g_in_gameplay.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

int main(int argc, char** argv) {
    (void)argc;
    (void)argv;
    if (g_session_active.exchange(true, std::memory_order_acq_rel)) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "TH13 session already active");
        return 0;
    }

    struct SessionGuard {
        ~SessionGuard() {
            g_in_pause_menu.store(0, std::memory_order_relaxed);
            g_in_gameplay.store(0, std::memory_order_relaxed);
            g_stick_x.store(0.0f, std::memory_order_relaxed);
            g_stick_y.store(0.0f, std::memory_order_relaxed);
            {
                std::lock_guard<std::mutex> lock(g_archive_mutex);
                g_archive.close();
            }
            g_session_active.store(false, std::memory_order_release);
        }
    } guard;

    std::string data_dir;
    std::string save_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
        save_dir = g_save_dir;
    }
    ensure_dir(save_dir);
    ensure_dir(save_dir + "/replay");

    const std::string dat_path = find_file_case_insensitive(data_dir, "th13.dat");
    if (dat_path.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Missing th13.dat in %s", data_dir.c_str());
        write_last_error(save_dir, "Missing th13.dat in private TH13 directory.");
        return 1;
    }
    {
        std::lock_guard<std::mutex> lock(g_archive_mutex);
        if (!g_archive.open(dat_path, 13)) {
            __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Failed to open THA1 archive: %s", dat_path.c_str());
            write_last_error(save_dir, "Failed to open th13.dat (invalid or unsupported THA1 archive).");
            return 1;
        }
    }

    const std::string save_file = save_dir + "/th13-save.bin";
    ::setenv("TH13_SAVE_PATH", save_file.c_str(), 1);
    const std::string primary_font = pick_primary_font(data_dir);
    if (!primary_font.empty()) ::setenv("TH_FONT_PATH", primary_font.c_str(), 1);
    const std::string fallback_font = pick_fallback_font();
    if (!fallback_font.empty()) ::setenv("TH_FONT_FALLBACK_PATH", fallback_font.c_str(), 1);

    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");

    auto app = std::make_unique<th13::sdl::ApplicationState>();
    if (!app->initialize(true)) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "TH13 initialize failed: %s", app->failure.c_str());
        write_last_error(save_dir, "TH13 initialize failed: " + app->failure);
        return 1;
    }
    app->graphics.backend.defer = true;
    load_saved_replays(*app, save_dir);

    SDL_InitSubSystem(SDL_INIT_GAMEPAD);
    SDL_Gamepad* gamepad = nullptr;
    {
        int count = 0;
        SDL_JoystickID* ids = SDL_GetGamepads(&count);
        if (ids && count > 0) gamepad = SDL_OpenGamepad(ids[0]);
        if (ids) SDL_free(ids);
    }

    th13::GameInput controls{};
    bool running = true;
    bool backgrounded = false;
    bool audio_suspended = false;

    constexpr double kFrameMs = 1000.0 / 60.0;
    double last_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
    double accumulator = kFrameMs;
    float fps = 60.0f;
    double fps_window_ms = 0.0;
    int fps_frames = 0;

    while (running) {
        SDL_Event ev;
        while (SDL_PollEvent(&ev)) {
            switch (ev.type) {
                case SDL_EVENT_QUIT:
                case SDL_EVENT_TERMINATING:
                    running = false;
                    break;
                case SDL_EVENT_WILL_ENTER_BACKGROUND:
                case SDL_EVENT_DID_ENTER_BACKGROUND:
                    backgrounded = true;
                    app->audio_device.suspend(true);
                    audio_suspended = true;
                    app->files.save();
                    break;
                case SDL_EVENT_WILL_ENTER_FOREGROUND:
                case SDL_EVENT_DID_ENTER_FOREGROUND:
                    backgrounded = false;
                    last_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
                    accumulator = 0.0;
                    break;
                case SDL_EVENT_GAMEPAD_ADDED:
                    if (!gamepad) gamepad = SDL_OpenGamepad(ev.gdevice.which);
                    break;
                case SDL_EVENT_GAMEPAD_REMOVED:
                    if (gamepad && SDL_GetGamepadID(gamepad) == ev.gdevice.which) {
                        SDL_CloseGamepad(gamepad);
                        gamepad = nullptr;
                    }
                    break;
                default:
                    break;
            }
        }

        const bool want_suspend = backgrounded || !g_audio_focused.load(std::memory_order_relaxed);
        if (want_suspend != audio_suspended) {
            app->audio_device.suspend(want_suspend);
            audio_suspended = want_suspend;
        }
        if (backgrounded) {
            SDL_Delay(50);
            continue;
        }

        const double now_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
        double delta = now_ms - last_ms;
        last_ms = now_ms;
        if (delta < 0.0) delta = 0.0;
        if (delta > 50.0) delta = 50.0;
        accumulator += delta;

        int ticks = 0;
        while (accumulator >= kFrameMs && ticks < 2) {
            const th13::u32 keys = sample_inputs(gamepad, *app);
            controls.update(keys);
            apply_touch_steering(*app, keys);
            if (!app->step(controls, fps, false)) {
                if (!app->failure.empty()) {
                    __android_log_print(ANDROID_LOG_ERROR, kLogTag, "TH13 step failed: %s", app->failure.c_str());
                    write_last_error(save_dir, "TH13 runtime error: " + app->failure);
                }
                running = false;
                break;
            }
            accumulator -= kFrameMs;
            ++ticks;
            ++fps_frames;
        }

        if (ticks > 0) {
            app->graphics.backend.commit(false);
        }
        app->audio_device.pump();

        fps_window_ms += delta;
        if (fps_window_ms >= 500.0) {
            fps = static_cast<float>(std::clamp(static_cast<double>(fps_frames) * 1000.0 / fps_window_ms, 1.0, 60.0));
            fps_window_ms = 0.0;
            fps_frames = 0;
        }

        const bool in_pause = app->pause && app->pause->active();
        const bool in_gameplay = app->run != nullptr && !in_pause && !app->ending && !app->replay_active;
        g_in_pause_menu.store(in_pause ? 1 : 0, std::memory_order_relaxed);
        g_in_gameplay.store(in_gameplay ? 1 : 0, std::memory_order_relaxed);

        if (ticks == 0) {
            const double remaining_ms = kFrameMs - accumulator;
            if (remaining_ms > 1.5) {
                SDL_DelayNS(static_cast<Uint64>((remaining_ms - 1.0) * 1000000.0));
            }
        }
    }

    app->files.save();
    if (gamepad) SDL_CloseGamepad(gamepad);
    app.reset();
    return 0;
}
