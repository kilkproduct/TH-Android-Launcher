// Android host platform layer for Touhou 10: Mountain of Faith (`libth10.so`).
// Replaces src/Platform.cpp from saekaze/th10-switch with Android private
// storage paths, logcat + file logging, and crash/error handoff to MainActivity.
#include "Platform.hpp"
#include "msg_jdiff.hpp"
#include <map>
#include <SDL.h>
#include <android/log.h>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <sys/stat.h>

namespace th10::host {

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
        std::lock_guard<std::mutex> lock(g_log_mutex);
        if (g_log_file != nullptr) {
            std::fclose(g_log_file);
            g_log_file = nullptr;
        }
        g_log_file = std::fopen(p.save_file("th10-android.log").c_str(), "w");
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

    __android_log_print(ANDROID_LOG_INFO, "TH10", "%s", line);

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

} // namespace th10::host

namespace {
// First existing overlay candidate for an engine-relative name: the shared
// languages dir first (full path, then basename), then the legacy
// <data>/thpatch/ install the same way.
std::string th10_thpatch_candidate(const char* name) {
    const auto& data_dir = th10::host::paths().data;
    const std::string& overlay_dir = th10::host::overlay_dir();
    if (data_dir.empty() && overlay_dir.empty()) return {};
    const char* base = name;
    for (const char* p = name; *p; ++p) {
        if (*p == '/' || *p == '\\') base = p + 1;
    }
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
        const std::string& candidate = candidates[i];
        struct stat st {};
        if (stat(candidate.c_str(), &st) == 0 && S_ISREG(st.st_mode)) {
            return candidate;
        }
    }
    return {};
}
} // namespace

extern "C" std::uint32_t th10_android_thpatch_size(const char* name) {
    if (name == nullptr || *name == '\0') return 0;
    const std::string overlay = th10_thpatch_candidate(name);
    if (overlay.empty()) return 0;
    struct stat st {};
    if (stat(overlay.c_str(), &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0 ||
        static_cast<std::uint64_t>(st.st_size) > 64ULL * 1024ULL * 1024ULL) {
        return 0;
    }
    return static_cast<std::uint32_t>(st.st_size);
}

extern "C" bool th10_android_thpatch_read(const char* name, std::uint8_t* out, std::uint32_t capacity) {
    if (name == nullptr || *name == '\0' || out == nullptr || capacity == 0) return false;
    const std::string overlay = th10_thpatch_candidate(name);
    if (overlay.empty()) return false;
    FILE* f = std::fopen(overlay.c_str(), "rb");
    if (!f) return false;
    const bool ok = std::fread(out, 1, capacity, f) == capacity;
    std::fclose(f);
    return ok;
}

namespace {

std::mutex g_jdiff_mutex;
std::map<std::string, std::vector<std::uint8_t>> g_jdiff_cache;

std::optional<std::vector<std::uint8_t>> th10_read_jdiff_candidate(const std::string& rel) {
    const std::string path = th10_thpatch_candidate(rel.c_str());
    if (path.empty()) return std::nullopt;
    std::vector<std::uint8_t> bytes;
    if (th10::host::read_file(path, bytes, 16u * 1024u * 1024u)) return bytes;
    return std::nullopt;
}

} // namespace

extern "C" bool th10_android_jdiff_overlay(const char* name) {
    if (name == nullptr || *name == '\0') return false;
    return !th10_thpatch_candidate((std::string(name) + ".jdiff").c_str()).empty();
}

extern "C" bool th10_android_jdiff_cached(const char* name, std::vector<std::uint8_t>& out) {
    if (name == nullptr || *name == '\0') return false;
    std::lock_guard<std::mutex> lock(g_jdiff_mutex);
    const auto it = g_jdiff_cache.find(name);
    if (it == g_jdiff_cache.end()) return false;
    out = it->second;
    return true;
}

// Applies the overlay dialogue diff for [name] to the given archive base
// bytes and caches the patched result for size()/read() serving. Returns
// false (caller keeps the original bytes) when no diff applies.
extern "C" bool th10_android_jdiff_store(const char* name, const std::uint8_t* base,
                                         std::uint32_t base_size, std::uint32_t& patched_size) {
    if (name == nullptr || *name == '\0' || base == nullptr || base_size == 0) return false;
    std::vector<std::uint8_t> data(base, base + base_size);
    const bool applied = msg_jdiff::apply_jdiff_if_present(
        "th10", name, data,
        [](const std::string& rel) { return th10_read_jdiff_candidate(rel); });
    if (!applied) return false;
    std::lock_guard<std::mutex> lock(g_jdiff_mutex);
    if (g_jdiff_cache.size() > 256) g_jdiff_cache.clear();
    patched_size = static_cast<std::uint32_t>(data.size());
    g_jdiff_cache[name] = std::move(data);
    return true;
}
