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
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <sys/stat.h>

#include "msg_jdiff.hpp"
#include <ucontext.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstdio>
#include <cstdint>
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
int th14_android_session_finished();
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
std::string g_overlay_dir;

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

bool read_file_capped(const std::string& path, std::vector<std::uint8_t>& out, std::size_t max_bytes) {
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    out.clear();
    std::uint8_t buf[8192];
    std::size_t n = 0;
    while ((n = std::fread(buf, 1, sizeof(buf), f)) > 0) {
        if (out.size() + n > max_bytes) {
            std::fclose(f);
            return false;
        }
        out.insert(out.end(), buf, buf + n);
    }
    std::fclose(f);
    return true;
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

// ── Crash breadcrumb ───────────────────────────────────────────────────────
//
// "TH14 crashes after a short while of playing" is unactionable from a bug report
// alone: a native crash kills the process without running any of the error paths
// below, so the launcher had nothing to show and the player saw the game vanish.
//
// The handler writes one line naming the signal and the faulting address into
// `last_error.txt`, in the same file and the same format the launcher already reads
// through Th14LaunchConfig. It is deliberately allocation-free and only touches
// open/read/write, because a handler that allocates can deadlock on the allocator's
// own lock, which is exactly the state a crashed game leaves behind.
//
// A signal name and one address were not enough to identify the fault: the address
// alone says neither which module was executing nor whether the app was running as a
// 32-bit process, and the same number means different things in each case. So the
// record also carries the faulting instruction pointer, the return address of its
// frame, the pointer size of the ABI, and `/proc/self/maps` as it stood at the crash.
// The pointer size is what tells a 32-bit crash from a 64-bit one; a map line is what
// turns a raw address into "that is inside libth14.so, at offset 0x...". Both are
// plain reads of kernel-provided data, safe in a handler.
char g_crash_dir[512] = {0};
volatile sig_atomic_t g_crash_armed = 0;

// The instruction and return address of the faulting frame, when this ABI's
// ucontext exposes them. Zero means "not available", which the record says.
void crash_frame(const void* context, unsigned long& pc, unsigned long& lr) {
    pc = 0;
    lr = 0;
    if (context == nullptr) return;
#if defined(__aarch64__)
    const auto* frame = static_cast<const ucontext_t*>(context);
    pc = static_cast<unsigned long>(frame->uc_mcontext.pc);
    lr = static_cast<unsigned long>(frame->uc_mcontext.regs[30]);
#elif defined(__arm__)
    const auto* frame = static_cast<const ucontext_t*>(context);
    pc = static_cast<unsigned long>(frame->uc_mcontext.arm_pc);
    lr = static_cast<unsigned long>(frame->uc_mcontext.arm_lr);
#else
    (void)context;
#endif
}

// Copies `/proc/self/maps` into an open descriptor, bounded so a pathological map
// cannot fill the player's storage from inside a crash. A static buffer keeps the
// handler off the stack's deep end and off the heap.
void append_memory_map(int fd) {
    const int maps = ::open("/proc/self/maps", O_RDONLY);
    if (maps < 0) return;
    static char buffer[2048];
    std::size_t written = 0;
    const std::size_t limit = 16u * 1024u;
    for (;;) {
        const ssize_t got = ::read(maps, buffer, sizeof(buffer));
        if (got <= 0) break;
        if (written >= limit) break;
        std::size_t chunk = static_cast<std::size_t>(got);
        if (written + chunk > limit) chunk = limit - written;
        const ssize_t ignored = ::write(fd, buffer, chunk);
        (void)ignored;
        written += chunk;
    }
    ::close(maps);
}

const char* signal_name(int sig) {
    switch (sig) {
        case SIGSEGV: return "SIGSEGV";
        case SIGBUS: return "SIGBUS";
        case SIGABRT: return "SIGABRT";
        case SIGILL: return "SIGILL";
        case SIGFPE: return "SIGFPE";
        default: return "signal";
    }
}

void append(char* buffer, int& used, const char* text) {
    while (*text && used < 480) buffer[used++] = *text++;
}

void append_hex(char* buffer, int& used, unsigned long value) {
    char digits[18];
    int n = 0;
    if (value == 0) {
        digits[n++] = '0';
    } else {
        while (value > 0 && n < 17) {
            const int nibble = static_cast<int>(value & 0xFul);
            digits[n++] = static_cast<char>(nibble < 10 ? '0' + nibble : 'a' + (nibble - 10));
            value >>= 4;
        }
    }
    if (used < 480) buffer[used++] = '0';
    if (used < 480) buffer[used++] = 'x';
    while (n > 0 && used < 480) buffer[used++] = digits[--n];
}

void th14_crash_handler(int sig, siginfo_t* info, void* context) {
    if (g_crash_armed) {
        g_crash_armed = 0;
        char path[600];
        int used = 0;
        append(path, used, g_crash_dir);
        append(path, used, "/last_error.txt");
        path[used] = '\0';
        const int fd = ::open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
        if (fd >= 0) {
            char text[512];
            int n = 0;
            append(text, n, "TH14 stopped with a native crash: ");
            append(text, n, signal_name(sig));
            append(text, n, " at ");
            append_hex(text, n, static_cast<unsigned long>(reinterpret_cast<uintptr_t>(info ? info->si_addr : nullptr)));
            append(text, n, ".\n");
            unsigned long pc = 0;
            unsigned long lr = 0;
            crash_frame(context, pc, lr);
            append(text, n, "faulting instruction ");
            append_hex(text, n, pc);
            append(text, n, ", caller ");
            append_hex(text, n, lr);
            append(text, n, ", ");
            if (sizeof(void*) == 8) {
                append(text, n, "64-bit");
            } else {
                append(text, n, "32-bit");
            }
            append(text, n, " process.\n");
            append(text, n, "Re-import th14.dat if this keeps happening after the same stage.\n");
            append(text, n, "memory map at the crash (find the range holding the instruction):\n");
            const ssize_t ignored = ::write(fd, text, static_cast<size_t>(n));
            (void)ignored;
            append_memory_map(fd);
            ::close(fd);
        }
    }
    // Put the default handler back and let the crash happen for real, so the system
    // tombstone and the launcher's exit code stay what they would have been.
    ::signal(sig, SIG_DFL);
    ::raise(sig);
}

void install_crash_handler() {
    if (g_crash_armed) return;
    struct sigaction action {};
    action.sa_sigaction = th14_crash_handler;
    action.sa_flags = SA_SIGINFO | SA_RESETHAND;
    sigemptyset(&action.sa_mask);
    const int signals[] = {SIGSEGV, SIGBUS, SIGABRT, SIGILL, SIGFPE};
    for (int sig : signals) {
        ::sigaction(sig, &action, nullptr);
    }
    g_crash_armed = 1;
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

// Applies a THPatch dialogue .jdiff from the single overlay root (the same
// choice as the TH14_THPATCH_DIR env at launch) to [data]. Any failure
// leaves the bytes untouched. Called by staged GameResources::read.
extern "C" void th14_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& data) {
    if (!name || !*name || data.empty()) return;
    std::string data_dir;
    std::string overlay_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
        overlay_dir = g_overlay_dir;
    }
    std::string root;
    if (!overlay_dir.empty() && file_exists(overlay_dir + "/.installed")) {
        root = overlay_dir;
    } else if (!data_dir.empty()) {
        root = data_dir + "/thpatch";
    }
    if (root.empty()) return;
    auto read_overlay = [&](const std::string& rel) -> std::optional<std::vector<std::uint8_t>> {
        std::vector<std::uint8_t> bytes;
        if (read_file_capped(root + "/" + rel, bytes, 16u * 1024u * 1024u)) return bytes;
        const std::string lower = to_lower_copy(rel);
        if (lower != rel && read_file_capped(root + "/" + lower, bytes, 16u * 1024u * 1024u)) return bytes;
        return std::nullopt;
    };
    msg_jdiff::apply_jdiff_if_present("th14", name, data, read_overlay);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th14GameActivity_nativeSetPaths(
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
    if (s) {
        int used = 0;
        for (const char* p = s; *p && used < 480; ++p) g_crash_dir[used++] = *p;
        g_crash_dir[used] = '\0';
        install_crash_handler();
    }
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
    std::string overlay_dir;
    {
        std::lock_guard<std::mutex> lock(g_paths_mutex);
        data_dir = g_data_dir;
        save_dir = g_save_dir;
        overlay_dir = g_overlay_dir;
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
    // The env root is single-valued upstream, so it names the shared
    // languages dir only when an install marker is present there; a legacy
    // <data>/thpatch/ install (pre-migration) still resolves.
    const std::string thpatch_dir =
        !overlay_dir.empty() && file_exists(overlay_dir + "/.installed")
            ? overlay_dir
            : data_dir + "/thpatch";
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

        // Quit on the title finishes the session, and the engine has no host to
        // tell: in the browser the page simply stays where it is. Here the run is
        // over, so leave the loop and let SDLActivity finish the activity.
        if (th14_android_session_finished()) {
            __android_log_print(ANDROID_LOG_INFO, kLogTag, "TH14 quit from the title menu");
            running = false;
            break;
        }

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
