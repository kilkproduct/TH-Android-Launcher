// Native Android SDL3 host for Touhou 14: Double Dealing Character (v1.00b) (`libth14.so`).
//
// Adapts Ritosa2333/eagler-touhou/ports/th14/runtimes/th12 (MIT) to run directly
// on Android ARM64 with unmodified retail `th14.dat` + optional `thbgm.dat` raw
// PCM streaming, `thpatch/` English overlays, persistent `scoreth14.dat` /
// `th14.cfg` / replays, native 360-degree analog touch steering, and SDL3
// gamepad support.

#include <SDL3/SDL.h>
#include <SDL3/SDL_main.h>
#include <android/log.h>
#include <dirent.h>
#include <jni.h>
#include <sys/stat.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

extern "C" {
int th11_initialize();
const char* th11_error();
void th11_music_enabled(unsigned on);
void th11_loop_start();
void th11_loop_pause(unsigned on);
void th11_loop_stop();
void th11_audio_close();
void th11_touch_options(unsigned enabled, unsigned mode, float sensitivity, unsigned two_finger, unsigned double_tap);
void th11_touch_stick(float x, float y);
int th14_android_is_in_pause_menu();
int th14_android_is_in_gameplay();
}

namespace {

constexpr const char* kLogTag = "TH14";

using AsyncWork = void (*)(void*);
using AsyncFrame = int (*)(double, void*);

struct ScheduledWork {
    AsyncWork cb;
    void* data;
    Uint64 due_ms;
};

std::mutex g_paths_mutex;
std::string g_data_dir;
std::string g_save_dir;

std::mutex g_sched_mutex;
std::vector<ScheduledWork> g_scheduled;
AsyncFrame g_frame_cb = nullptr;
void* g_frame_user = nullptr;

std::atomic<bool> g_session_active{false};
std::atomic<bool> g_audio_focused{true};
std::atomic<int> g_in_pause_menu{0};
std::atomic<int> g_in_gameplay{0};
std::atomic<float> g_stick_x{0.0f};
std::atomic<float> g_stick_y{0.0f};

// Issue #17/#24: Frame pacing target (60 Hz) to prevent max-speed spin on high-refresh
// displays that causes overheating, battery drain, and Mali GPU stutter.
constexpr double kTargetFrameMs = 1000.0 / 60.0;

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

void drain_scheduled_work() {
    const Uint64 now = SDL_GetTicks();
    std::vector<ScheduledWork> ready;
    {
        std::lock_guard<std::mutex> lock(g_sched_mutex);
        auto it = g_scheduled.begin();
        while (it != g_scheduled.end()) {
            if (it->due_ms <= now) {
                ready.push_back(*it);
                it = g_scheduled.erase(it);
            } else {
                ++it;
            }
        }
    }
    for (const auto& item : ready) {
        if (item.cb) item.cb(item.data);
    }
}

} // namespace

extern "C" void th14_android_schedule(AsyncWork callback, void* data, int delay) {
    if (!callback) return;
    std::lock_guard<std::mutex> lock(g_sched_mutex);
    const Uint64 due = SDL_GetTicks() + static_cast<Uint64>(delay > 0 ? delay : 0);
    g_scheduled.push_back({callback, data, due});
}

extern "C" int th14_android_request_frames(AsyncFrame callback, void* data) {
    std::lock_guard<std::mutex> lock(g_sched_mutex);
    g_frame_cb = callback;
    g_frame_user = data;
    return 1;
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th14GameActivity_nativeSetPaths(
    JNIEnv* env, jclass, jstring data_dir, jstring save_dir) {
    const char* d = data_dir ? env->GetStringUTFChars(data_dir, nullptr) : nullptr;
    const char* s = save_dir ? env->GetStringUTFChars(save_dir, nullptr) : nullptr;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        g_data_dir = d ? d : "";
        g_save_dir = s ? s : "";
    }
    if (d) env->ReleaseStringUTFChars(data_dir, d);
    if (s) env->ReleaseStringUTFChars(save_dir, s);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th14GameActivity_nativeSetAudioFocus(
    JNIEnv*, jclass, jboolean focused) {
    g_audio_focused.store(focused == JNI_TRUE, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th14GameActivity_nativeSetTouchVector(
    JNIEnv*, jclass, jfloat x, jfloat y) {
    g_stick_x.store(std::clamp(static_cast<float>(x), -1.0f, 1.0f), std::memory_order_relaxed);
    g_stick_y.store(std::clamp(static_cast<float>(y), -1.0f, 1.0f), std::memory_order_relaxed);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th14GameActivity_nativeIsInPauseMenu(JNIEnv*, jclass) {
    return g_in_pause_menu.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th14GameActivity_nativeIsInGameplay(JNIEnv*, jclass) {
    return g_in_gameplay.load(std::memory_order_relaxed) != 0 ? JNI_TRUE : JNI_FALSE;
}

int main(int argc, char** argv) {
    (void)argc;
    (void)argv;
    if (g_session_active.exchange(true, std::memory_order_acq_rel)) {
        __android_log_print(ANDROID_LOG_WARN, kLogTag, "TH14 session already active");
        return 0;
    }

    struct SessionGuard {
        ~SessionGuard() {
            {
                std::lock_guard<std::mutex> lock(g_sched_mutex);
                g_scheduled.clear();
                g_frame_cb = nullptr;
                g_frame_user = nullptr;
            }
            g_in_pause_menu.store(0, std::memory_order_relaxed);
            g_in_gameplay.store(0, std::memory_order_relaxed);
            g_stick_x.store(0.0f, std::memory_order_relaxed);
            g_stick_y.store(0.0f, std::memory_order_relaxed);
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

    const std::string dat_path = find_file_case_insensitive(data_dir, "th14.dat");
    if (dat_path.empty()) {
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "Missing th14.dat in %s", data_dir.c_str());
        write_last_error(save_dir, "Missing th14.dat in private TH14 directory.");
        return 1;
    }

    ::setenv("TH14_DAT_PATH", dat_path.c_str(), 1);
    ::setenv("TH14_SAVE_DIR", save_dir.c_str(), 1);
    const std::string thpatch_dir = data_dir + "/thpatch";
    ::setenv("TH14_THPATCH_DIR", thpatch_dir.c_str(), 1);

    const std::string bgm_path = find_file_case_insensitive(data_dir, "thbgm.dat");
    if (!bgm_path.empty()) {
        ::setenv("TH14_BGM_PATH", bgm_path.c_str(), 1);
    } else {
        ::unsetenv("TH14_BGM_PATH");
    }

    const std::string cp932 = data_dir + "/cp932.bin";
    if (file_exists(cp932)) ::setenv("TH14_CP932_PATH", cp932.c_str(), 1);
    const std::string primary_font = pick_primary_font(data_dir);
    if (!primary_font.empty()) ::setenv("TH_FONT_PATH", primary_font.c_str(), 1);

    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");

    if (!th11_initialize()) {
        const char* err = th11_error();
        const std::string msg = std::string("TH14 initialize failed: ") + (err ? err : "unknown error");
        __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s", msg.c_str());
        write_last_error(save_dir, msg);
        return 1;
    }

    th11_music_enabled(bgm_path.empty() ? 0u : 1u);
    // Mode 3 enables TouchController's virtual analog stick (stick_x/stick_y -> PlayerTouch).
    // Mode 0 leaves TouchController ignoring th11_touch_stick() while Th14TouchBoard suppresses
    // directional keys during gameplay, which prevented all character movement.
    th11_touch_options(1u, 3u, 1.0f, 0u, 0u);
    th11_loop_start();

    bool running = true;
    bool backgrounded = false;
    bool loop_paused = false;

    while (running) {
        SDL_Event ev;
        while (SDL_PeepEvents(&ev, 1, SDL_GETEVENT, SDL_EVENT_QUIT, SDL_EVENT_DID_ENTER_FOREGROUND) > 0) {
            switch (ev.type) {
                case SDL_EVENT_QUIT:
                case SDL_EVENT_TERMINATING:
                    running = false;
                    break;
                case SDL_EVENT_WILL_ENTER_BACKGROUND:
                case SDL_EVENT_DID_ENTER_BACKGROUND:
                    backgrounded = true;
                    break;
                case SDL_EVENT_WILL_ENTER_FOREGROUND:
                case SDL_EVENT_DID_ENTER_FOREGROUND:
                    backgrounded = false;
                    break;
                default:
                    break;
            }
        }

        const bool want_pause = backgrounded || !g_audio_focused.load(std::memory_order_relaxed);
        if (want_pause != loop_paused) {
            th11_loop_pause(want_pause ? 1u : 0u);
            loop_paused = want_pause;
        }
        if (backgrounded) {
            SDL_Delay(50);
            continue;
        }

        if (g_in_gameplay.load(std::memory_order_relaxed) != 0) {
            th11_touch_stick(
                g_stick_x.load(std::memory_order_relaxed) * 32767.0f,
                g_stick_y.load(std::memory_order_relaxed) * 32767.0f
            );
        } else {
            th11_touch_stick(0.0f, 0.0f);
        }

        drain_scheduled_work();

        AsyncFrame cb = nullptr;
        void* user = nullptr;
        {
            std::lock_guard<std::mutex> lock(g_sched_mutex);
            cb = g_frame_cb;
            user = g_frame_user;
        }
        if (cb) {
            const double now_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
            if (!cb(now_ms, user)) {
                const char* err = th11_error();
                if (err && *err) {
                    __android_log_print(ANDROID_LOG_ERROR, kLogTag, "TH14 runtime error: %s", err);
                    write_last_error(save_dir, std::string("TH14 runtime error: ") + err);
                }
                running = false;
                break;
            }
        }

        g_in_pause_menu.store(th14_android_is_in_pause_menu(), std::memory_order_relaxed);
        g_in_gameplay.store(th14_android_is_in_gameplay(), std::memory_order_relaxed);

        // Issue #17/#24: Frame pacing — cap at 60 Hz instead of spinning at max speed.
        // SDL_Delay(1) previously caused the loop to run as fast as the display allows,
        // which overheats Mali GPUs, drains battery, and can trigger timing-dependent
        // crashes (e.g. Sakuya gameplay, exit-time memory corruption).
        const double now_ms = static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
        static double previous_ms = 0.0;
        double debt_ms = now_ms - previous_ms;
        previous_ms = now_ms;
        if (debt_ms < kTargetFrameMs * 0.5) {
            SDL_Delay(1);
            continue;
        }
        debt_ms = std::min(debt_ms - kTargetFrameMs, kTargetFrameMs);
    }

    th11_loop_stop();
    th11_audio_close();
    return 0;
}
