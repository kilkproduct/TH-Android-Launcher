// Android host platform layer for Touhou 11: Subterranean Animism (`libth11.so`).
// Replaces src/Platform.cpp from saekaze/th11-switch with Android private
// storage paths, logcat + file logging, and crash/error handoff to MainActivity.
#include "Platform.hpp"
#include "msg_jdiff.hpp"
#include <SDL.h>
#include <android/log.h>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <sys/stat.h>
#include <vector>

namespace th11::host {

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
    static Paths instance;
    return instance;
}

namespace {
std::string g_overlay_dir;
}

void set_android_paths(const std::string& data_dir, const std::string& save_dir,
                       const std::string& overlay_dir) {
    auto& p = paths();
    p.data = data_dir;
    p.save = save_dir;
    g_overlay_dir = overlay_dir;
}

// Shared languages dir holding installed translation packs. Kept beside
// Paths (an upstream struct) rather than inside it.
const std::string& overlay_dir() {
    return g_overlay_dir;
}

void locate_data(int, char**) {
    auto& p = paths();
    if (!p.save.empty()) {
        ensure_dirs_recursive(p.save);
        ensure_dirs_recursive(p.save_file("replay"));
        ensure_dirs_recursive(p.save_file("snapshot"));
        ensure_dirs_recursive(p.save_file("fontcache"));
        std::lock_guard<std::mutex> lock(g_log_mutex);
        if (g_log_file != nullptr) {
            std::fclose(g_log_file);
            g_log_file = nullptr;
        }
        g_log_file = std::fopen(p.save_file("th11-android.log").c_str(), "w");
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

    __android_log_print(ANDROID_LOG_INFO, "TH11", "%s", line);

    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file != nullptr) {
        std::fprintf(g_log_file, "%s\n", line);
        std::fflush(g_log_file);
    }
}

bool exists(const std::string& path) {
    struct stat st {};
    return !path.empty() && stat(path.c_str(), &st) == 0;
}

bool make_directory(const std::string& path) {
    return ensure_dirs_recursive(path);
}

bool read_file(const std::string& path, std::vector<u8>& data, u64 limit) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    std::fseek(f, 0, SEEK_END);
    const long size = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    if (size < 0 || static_cast<u64>(size) > limit) {
        std::fclose(f);
        return false;
    }
    data.resize(static_cast<std::size_t>(size));
    const bool ok = data.empty() || std::fread(data.data(), 1, data.size(), f) == data.size();
    std::fclose(f);
    return ok;
}

bool write_file(const std::string& path, const u8* data, size_t size) {
    const std::string temporary = path + ".tmp";
    FILE* f = std::fopen(temporary.c_str(), "wb");
    if (!f) return false;
    const bool written = !size || std::fwrite(data, 1, size, f) == size;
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

} // namespace th11::host

extern "C" bool th11_android_try_read_thpatch(const char* name, std::vector<std::uint8_t>& out) {
    if (name == nullptr || *name == '\0') return false;
    const auto& data_dir = th11::host::paths().data;
    const std::string& overlay_dir = th11::host::overlay_dir();
    if (data_dir.empty() && overlay_dir.empty()) return false;
    const char* base = name;
    for (const char* p = name; *p; ++p) {
        if (*p == '/' || *p == '\\') base = p + 1;
    }
    if (*base == '\0') return false;
    // Shared languages dir first, then the legacy <data>/thpatch/ install;
    // within a root the full engine-relative name wins over the basename.
    std::string candidates[4];
    int count = 0;
    if (!overlay_dir.empty()) {
        candidates[count++] = overlay_dir + "/" + name;
        candidates[count++] = overlay_dir + "/" + base;
    }
    if (!data_dir.empty()) {
        candidates[count++] = data_dir + "/thpatch/" + name;
        candidates[count++] = data_dir + "/thpatch/" + base;
    }
    for (int i = 0; i < count; ++i) {
        const std::string& overlay = candidates[i];
        if (th11::host::exists(overlay) &&
            th11::host::read_file(overlay, out, 64ULL * 1024ULL * 1024ULL)) {
            return true;
        }
    }
    return false;
}

namespace {

// First existing overlay candidate for an engine-relative name (full path,
// then basename; shared languages dir, then <data>/thpatch/), or empty.
std::string th11_find_overlay(const std::string& rel) {
    const auto& data_dir = th11::host::paths().data;
    const std::string& overlay_dir = th11::host::overlay_dir();
    if (data_dir.empty() && overlay_dir.empty()) return {};
    std::string base = rel;
    const std::size_t slash = rel.find_last_of("/\\");
    if (slash != std::string::npos) base = rel.substr(slash + 1);
    if (base.empty()) return {};
    const std::string candidates[4] = {
        overlay_dir.empty() ? std::string() : overlay_dir + "/" + rel,
        overlay_dir.empty() ? std::string() : overlay_dir + "/" + base,
        data_dir.empty() ? std::string() : data_dir + "/thpatch/" + rel,
        data_dir.empty() ? std::string() : data_dir + "/thpatch/" + base,
    };
    for (const std::string& candidate : candidates) {
        if (!candidate.empty() && th11::host::exists(candidate)) return candidate;
    }
    return {};
}

std::optional<std::vector<std::uint8_t>> th11_read_overlay_file(const std::string& rel) {
    const std::string path = th11_find_overlay(rel);
    if (path.empty()) return std::nullopt;
    std::vector<std::uint8_t> bytes;
    if (th11::host::read_file(path, bytes, 16ULL * 1024ULL * 1024ULL)) return bytes;
    return std::nullopt;
}

} // namespace

// Whether the overlay carries a .jdiff for [name] (engine Archive::read
// uses this to decide on the guarded recursive re-read that produces the
// unpatched archive bytes for the applier).
extern "C" bool th11_android_jdiff_overlay(const char* name) {
    if (name == nullptr || *name == '\0') return false;
    return !th11_find_overlay(std::string(name) + ".jdiff").empty();
}

// Applies the overlay dialogue diff for [name] to the archive bytes in
// [out]. Any failure leaves the bytes untouched.
extern "C" void th11_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& out) {
    if (name == nullptr || *name == '\0' || out.empty()) return;
    msg_jdiff::apply_jdiff_if_present(
        "th11", name, out,
        [](const std::string& rel) { return th11_read_overlay_file(rel); });
}
