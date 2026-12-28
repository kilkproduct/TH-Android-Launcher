// Native Android SDL3 host for Touhou 16: Hidden Star in Four Seasons (v1.00a) (`libth16.so`).
//
// Adapts Ritosa2333/eagler-touhou/ports/th16 (MIT) to run directly on Android
// ARM64 with unmodified retail `th16.dat` + optional `thbgm.dat` raw PCM BGM,
// `thpatch/` English overlays, persistent `scoreth16.dat`/`th16.cfg`/replays,
// native 360-degree analog touch steering, dedicated Season Release (`C`) button,
// and SDL3 gamepad support.

#include "Application.hpp"
#include "msg_jdiff.hpp"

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

constexpr const char* kLogTag = "TH16";

std::mutex g_paths_mutex;
std::string g_data_dir;
std::string g_save_dir;
std::string g_overlay_dir;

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
             "/system/fonts/DroidSansFallback.ttf",
             "/system/fonts/Roboto-Regular.ttf",
         }) {
        if (file_exists(sys)) return sys;
    }
    return {};
}

} // namespace

extern "C" bool th16_android_read_overlay(const char* name, std::vector<std::uint8_t>& output) {
    output.clear();
    if (!name || !*name) return false;
    std::string data_dir;
    std::string overlay_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
        overlay_dir = g_overlay_dir;
    }
    if (data_dir.empty() && overlay_dir.empty()) return false;
    const std::string key(name);
    const std::string lower_key = to_lower_copy(key);
    // Shared languages dir first, legacy <data>/thpatch/ second.
    if (!overlay_dir.empty()) {
        if (read_disk_file(overlay_dir + "/" + key, output, 64u * 1024u * 1024u)) return true;
        if (lower_key != key && read_disk_file(overlay_dir + "/" + lower_key, output, 64u * 1024u * 1024u)) return true;
    }
    if (!data_dir.empty()) {
        if (read_disk_file(data_dir + "/thpatch/" + key, output, 64u * 1024u * 1024u)) return true;
        if (lower_key != key && read_disk_file(data_dir + "/thpatch/" + lower_key, output, 64u * 1024u * 1024u)) return true;
    }
    return false;
}

// Applies a THPatch dialogue .jdiff from the overlay roots to [output]
// (the archive bytes the engine just decoded). Any failure leaves the
// bytes untouched.
extern "C" void th16_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& output) {
    if (!name || !*name || output.empty()) return;
    std::string data_dir;
    std::string overlay_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
        overlay_dir = g_overlay_dir;
    }
    if (data_dir.empty() && overlay_dir.empty()) return;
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
    msg_jdiff::apply_jdiff_if_present("th16", name, output, read_overlay);
}

extern "C" bool th16_android_get_stick(float* out_x, float* out_y) {
    const float sx = g_stick_x.load(std::memory_order_relaxed);
    const float sy = g_stick_y.load(std::memory_order_relaxed);
    const float mag = std::hypot(sx, sy);
    if (mag <= 0.01f) return false;
    const float scale = mag > 1.0f ? (1.0f / mag) : 1.0f;
    if (out_x) *out_x = sx * scale;
    if (out_y) *out_y = sy * scale;
    return true;
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th16GameActivity_nativeSetPaths(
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
Java_org_touhou_android_Th16GameActivity_nativeSetAudioFocus(
    JNIEnv*, jclass, jboolean focused) {
    g_audio_focused.store(focused == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th16GameActivity_nativeSetTouchVector(
    JNIEnv*, jclass, jfloat x, jfloat y) {
    g_stick_x.store(std::clamp(static_cast<float>(x), -1.0f, 1.0f), std::memory_order_relaxed);
    g_stick_y.store(std::clamp(static_cast<float>(y), -1.0f, 1.0f), std::memory_order_relaxed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th16GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return g_in_pause_menu.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th16GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return g_in_gameplay.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

int main(int argc, char** argv) {
    (void)argc;
    (void)argv;
    if (g_session_active.exchange(true, std::memory_order_acq_rel)) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "TH16 session already active");
        return 0;
    }

    struct SessionGuard {
        ~SessionGuard() {
            g_in_pause_menu.store(0, std::memory_order_relaxed);
            g_in_gameplay.store(0, std::memory_order_relaxed);
            g_stick_x.store(0.0f, std::memory_order_relaxed);
            g_stick_y.store(0.0f, std::memory_order_relaxed);
            g_session_active.store(false, std::memory_order_release);
        }
    } guard;

    std::string data_dir;
    std::string save_dir;
    std::string overlay_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
        save_dir = g_save_dir;
        overlay_dir = g_overlay_dir;
    }
    ensure_dir(save_dir);
    ensure_dir(save_dir + "/replay");

    const std::string dat_path = find_file_case_insensitive(data_dir, "th16.dat");
    if (dat_path.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Missing th16.dat in %s", data_dir.c_str());
        write_last_error(save_dir, "Missing th16.dat in private TH16 directory.");
        return 1;
    }

    ::setenv("TH16_DATA_DIR", data_dir.c_str(), 1);
    ::setenv("TH16_SAVE_DIR", save_dir.c_str(), 1);
    const std::string cp932 = data_dir + "/cp932.bin";
    if (file_exists(cp932)) ::setenv("TH16_CP932_PATH", cp932.c_str(), 1);
    // The pack's runtime-language.txt lives in the shared languages dir;
    // fall back to a legacy install under <data>/thpatch/.
    const std::string locale_overlay =
        overlay_dir.empty() ? std::string() : overlay_dir + "/runtime-language.txt";
    const std::string locale_file = !locale_overlay.empty() && file_exists(locale_overlay)
                                        ? locale_overlay
                                        : data_dir + "/thpatch/runtime-language.txt";
    if (file_exists(locale_file)) ::setenv("TH16_LOCALE_PATH", locale_file.c_str(), 1);
    const std::string primary_font = pick_primary_font(data_dir);
    if (!primary_font.empty()) ::setenv("TH_FONT_PATH", primary_font.c_str(), 1);

    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");

    auto app = std::make_unique<th16::sdl::Application>();
    if (!app->initialize(dat_path.c_str(), 2)) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "TH16 initialize failed: %s", app->failure.c_str());
        write_last_error(save_dir, "TH16 initialize failed: " + app->failure);
        return 1;
    }

    bool running = true;
    bool backgrounded = false;
    bool audio_suspended = false;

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
                    app->audio.suspend(true);
                    audio_suspended = true;
                    break;
                case SDL_EVENT_WILL_ENTER_FOREGROUND:
                case SDL_EVENT_DID_ENTER_FOREGROUND:
                    backgrounded = false;
                    app->clock.started = false;
                    break;
                default:
                    break;
            }
        }

        const bool want_suspend = backgrounded || !g_audio_focused.load(std::memory_order_relaxed);
        if (want_suspend != audio_suspended) {
            app->audio.suspend(want_suspend);
            audio_suspended = want_suspend;
        }
        if (backgrounded) {
            SDL_Delay(50);
            continue;
        }

        const double wall_sec = static_cast<double>(SDL_GetTicksNS()) / 1000000000.0;
        if (!app->step_at(wall_sec)) {
            if (!app->failure.empty()) {
                __android_log_print(ANDROID_LOG_ERROR, kLogTag, "TH16 step failed: %s", app->failure.c_str());
                write_last_error(save_dir, "TH16 runtime error: " + app->failure);
            }
            running = false;
            break;
        }

        const bool in_game_scene = app->session.supervisor.current == th16::SceneId::Game;
        const bool in_pause = in_game_scene &&
                              (app->session.game.flags & th16::GameManager::kMenuOpen) != 0;
        const bool in_gameplay = in_game_scene && !in_pause && app->session.game_live &&
                                 app->session.game.player_live &&
                                 (app->session.game.flags & th16::GameManager::kLoading) == 0 &&
                                 app->session.game.player.state == th16::Player::kNormal &&
                                 app->session.game.mode != 1;
        g_in_pause_menu.store(in_pause ? 1 : 0, std::memory_order_relaxed);
        g_in_gameplay.store(in_gameplay ? 1 : 0, std::memory_order_relaxed);

        // Issue #17: Frame pacing — cap at 60 Hz instead of spinning at max speed
        // on high-refresh displays, preventing Mali GPU overheating and battery drain.
        constexpr double kTargetFrameMs = 1000.0 / 60.0;
        static double previous_ms = 0.0;
        const double now_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
        double debt_ms = now_ms - previous_ms;
        previous_ms = now_ms;
        if (debt_ms < kTargetFrameMs * 0.5) {
            SDL_Delay(1);
            continue;
        }
        debt_ms = std::min(debt_ms - kTargetFrameMs, kTargetFrameMs);
    }

    app.reset();
    return 0;
}
