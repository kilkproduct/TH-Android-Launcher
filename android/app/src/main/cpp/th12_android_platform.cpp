// Android host platform layer for Touhou 12: Undefined Fantastic Object (`libth12.so`).
// Replaces `src/Platform.cpp` from saekaze/th12-switch with Android private
// storage paths, logcat + file logging, atomic writes, and error handoff.
#include "Platform.hpp"
#include "msg_jdiff.hpp"
#include <cstdlib>
#include <SDL.h>
#include <android/log.h>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <dirent.h>
#include <mutex>
#include <string>
#include <sys/stat.h>

namespace th12host::host {

namespace {
std::mutex g_log_mutex;
FILE* g_log_file = nullptr;

bool ensure_dirs_recursive(const std::string& path) {
    if (path.empty()) return false;
    std::string cur;
    cur.reserve(path.size());
    for (std::size_t i = 0; i < path.size(); ++i) {
        const char c = path[i];
        cur.push_back(c);
        if (c == '/' && i > 0) {
            mkdir(cur.c_str(), 0755);
        }
    }
    return mkdir(cur.c_str(), 0755) == 0 || exists(cur);
}
} // namespace

Paths& paths() {
    static Paths p;
    return p;
}

void set_android_paths(const std::string& data_dir, const std::string& save_dir) {
    auto& p = paths();
    p.data = data_dir;
    p.save = save_dir;
}

void locate_data(int, char**) {
    auto& p = paths();
    if (!p.save.empty()) {
        ensure_dirs_recursive(p.save);
        ensure_dirs_recursive(p.save_file("replay"));
        ensure_dirs_recursive(p.save_file("snapshot"));
        std::lock_guard<std::mutex> lock(g_log_mutex);
        if (g_log_file != nullptr) {
            std::fclose(g_log_file);
            g_log_file = nullptr;
        }
        g_log_file = std::fopen(p.save_file("th12-android.log").c_str(), "w");
    }
}

void shutdown_logging() {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file != nullptr) {
        std::fflush(g_log_file);
        std::fclose(g_log_file);
        g_log_file = nullptr;
    }
}

void record_last_error(const std::string& message) {
    const auto& p = paths();
    if (p.save.empty()) return;
    ensure_dirs_recursive(p.save);
    write_file(
        p.save_file("last_error.txt"),
        reinterpret_cast<const u8*>(message.data()),
        message.size());
}

void clear_last_error() {
    const auto& p = paths();
    if (p.save.empty()) return;
    std::remove(p.save_file("last_error.txt").c_str());
}

void log(const char* fmt, ...) {
    char line[1024];
    va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(line, sizeof(line), fmt, ap);
    va_end(ap);

    __android_log_print(ANDROID_LOG_INFO, "TH12", "%s", line);

    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file != nullptr) {
        std::fprintf(g_log_file, "%s\n", line);
        std::fflush(g_log_file);
    }
}

bool exists(const std::string& path) {
    struct stat st {};
    return stat(path.c_str(), &st) == 0;
}

bool make_directory(const std::string& path) {
    return ensure_dirs_recursive(path);
}

std::vector<std::string> list_files(const std::string& folder) {
    std::vector<std::string> names;
    DIR* d = opendir(folder.c_str());
    if (!d) return names;
    while (const dirent* e = readdir(d)) {
        if (e->d_name[0] != '.') {
            names.emplace_back(e->d_name);
        }
    }
    closedir(d);
    return names;
}

bool read_file(const std::string& path, std::vector<u8>& data, u64 limit) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    if (std::fseek(f, 0, SEEK_END) != 0) {
        std::fclose(f);
        return false;
    }
    const long size = std::ftell(f);
    if (size < 0 || static_cast<u64>(size) > limit || std::fseek(f, 0, SEEK_SET) != 0) {
        std::fclose(f);
        return false;
    }
    data.resize(static_cast<std::size_t>(size));
    const bool ok = data.empty() || std::fread(data.data(), 1, data.size(), f) == data.size();
    std::fclose(f);
    return ok;
}

bool write_file(const std::string& path, const u8* data, size_t size) {
    const auto slash = path.find_last_of('/');
    if (slash != std::string::npos && slash > 0) {
        ensure_dirs_recursive(path.substr(0, slash));
    }
    const std::string temporary = path + ".tmp";
    FILE* f = std::fopen(temporary.c_str(), "wb");
    if (!f) return false;
    const bool written = (size == 0) || std::fwrite(data, 1, size, f) == size;
    const bool closed = std::fclose(f) == 0;
    if (!written || !closed) {
        std::remove(temporary.c_str());
        return false;
    }
    if (std::rename(temporary.c_str(), path.c_str()) != 0) {
        std::remove(path.c_str());
        if (std::rename(temporary.c_str(), path.c_str()) != 0) {
            std::remove(temporary.c_str());
            return false;
        }
    }
    return true;
}

double seconds() {
    return static_cast<double>(SDL_GetPerformanceCounter()) /
           static_cast<double>(SDL_GetPerformanceFrequency());
}

i64 unix_time() {
    return static_cast<i64>(std::time(nullptr));
}

LocalTime local_time(i64 sec) {
    LocalTime t;
    const std::time_t v = static_cast<std::time_t>(sec);
    std::tm tm {};
    localtime_r(&v, &tm);
    t.year = tm.tm_year + 1900;
    t.month = tm.tm_mon + 1;
    t.day = tm.tm_mday;
    t.hour = tm.tm_hour;
    t.minute = tm.tm_min;
    return t;
}

} // namespace th12host::host

namespace {

// First existing overlay candidate for an engine-relative name: the shared
// languages dir (TH12_OVERLAY_DIR, full path then basename then lowercase),
// then the legacy <data>/thpatch/ install the same way. Empty when absent.
std::string th12_find_overlay(const std::string& rel) {
    std::string base = rel;
    const std::size_t slash = rel.find_last_of("/\\");
    if (slash != std::string::npos) base = rel.substr(slash + 1);
    if (base.empty()) return {};
    std::string lower_rel = rel;
    std::string lower_base = base;
    for (char& c : lower_rel) if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    for (char& c : lower_base) if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    const char* ov = std::getenv("TH12_OVERLAY_DIR");
    const std::string overlay_dir = (ov && *ov) ? ov : "";
    const std::string& data_dir = th12host::host::paths().data;
    const std::string candidates[6] = {
        overlay_dir.empty() ? std::string() : overlay_dir + "/" + rel,
        overlay_dir.empty() ? std::string() : overlay_dir + "/" + base,
        overlay_dir.empty() ? std::string() : overlay_dir + "/" + lower_base,
        data_dir.empty() ? std::string() : data_dir + "/thpatch/" + rel,
        data_dir.empty() ? std::string() : data_dir + "/thpatch/" + base,
        data_dir.empty() ? std::string() : data_dir + "/thpatch/" + lower_base,
    };
    for (const std::string& candidate : candidates) {
        if (!candidate.empty() && th12host::host::exists(candidate)) return candidate;
    }
    return {};
}

std::optional<std::vector<std::uint8_t>> th12_read_overlay_file(const std::string& rel) {
    const std::string path = th12_find_overlay(rel);
    if (path.empty()) return std::nullopt;
    std::vector<std::uint8_t> bytes;
    if (th12host::host::read_file(path, bytes, 16ULL * 1024ULL * 1024ULL)) return bytes;
    return std::nullopt;
}

} // namespace

extern "C" bool th12_android_jdiff_overlay(const char* name) {
    if (name == nullptr || *name == '\0') return false;
    return !th12_find_overlay(std::string(name) + ".jdiff").empty();
}

extern "C" void th12_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& output) {
    if (name == nullptr || *name == '\0' || output.empty()) return;
    msg_jdiff::apply_jdiff_if_present(
        "th12", name, output,
        [](const std::string& rel) { return th12_read_overlay_file(rel); });
}
