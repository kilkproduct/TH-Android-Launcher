// Android-private filesystem adapter for the pinned upstream TH07 engine.
// The engine's original FileSystem.cpp selects public external storage under
// TH_EXTERNAL_ASSETS. This implementation keeps imported assets and mutable
// saves inside this app's private files directory instead.
#include "th07-upstream/src/FileSystem.hpp"

#include <SDL3/SDL.h>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <string>
#include <string_view>

#include "th07-upstream/src/GameErrorContext.hpp"
#include "th07-upstream/src/Supervisor.hpp"
#include "th07-upstream/src/pbg4/Pbg4Archive.hpp"
#include "th07_filesystem_path.hpp"

u32 g_LastFileSize;

namespace {
std::filesystem::path privateRoot() {
    const char* path = SDL_GetAndroidInternalStoragePath();
    if (path == nullptr || path[0] == '\0') return {};
    return std::filesystem::path(path);
}
bool safeRelative(const std::filesystem::path& path) {
    if (path.is_absolute()) return false;
    for (const auto& component : path) if (component == "..") return false;
    return true;
}
std::string assetPath(const char* filename) {
    const std::filesystem::path relative(filename);
    if (!safeRelative(relative)) return {};
    const std::filesystem::path privatePath = privateRoot();
    if (privatePath.empty()) return {};
    const std::filesystem::path root = privatePath / "games" / "th07";
    return (root / relative).lexically_normal().string();
}
u8* readPatchOverride(std::string_view entry) {
    const std::filesystem::path privatePath = privateRoot();
    if (privatePath.empty() || entry.empty()) return nullptr;
    const std::filesystem::path patchRoot = privatePath / "games" / "th07" / "thpatch";
    const std::filesystem::path rel(entry);
    std::filesystem::path candidates[2];
    int count = 0;
    if (safeRelative(rel)) {
        candidates[count++] = (patchRoot / rel).lexically_normal();
    }
    const std::filesystem::path base = rel.filename();
    if (!base.empty() && safeRelative(base)) {
        const std::filesystem::path byBase = (patchRoot / base).lexically_normal();
        if (count == 0 || byBase != candidates[0]) {
            candidates[count++] = byBase;
        }
    }
    for (int i = 0; i < count; ++i) {
        SDL_IOStream* stream = SDL_IOFromFile(candidates[i].string().c_str(), "rb");
        if (stream == nullptr) continue;
        if (SDL_SeekIO(stream, 0, SDL_IO_SEEK_END) < 0) {
            SDL_CloseIO(stream);
            continue;
        }
        const Sint64 length = SDL_TellIO(stream);
        if (length <= 0 || static_cast<Uint64>(length) > UINT32_MAX) {
            SDL_CloseIO(stream);
            continue;
        }
        auto* buffer = static_cast<u8*>(std::malloc(static_cast<std::size_t>(length)));
        if (buffer == nullptr) {
            SDL_CloseIO(stream);
            return nullptr;
        }
        if (SDL_SeekIO(stream, 0, SDL_IO_SEEK_SET) < 0 ||
            SDL_ReadIO(stream, buffer, static_cast<std::size_t>(length)) != static_cast<std::size_t>(length)) {
            std::free(buffer);
            SDL_CloseIO(stream);
            continue;
        }
        SDL_CloseIO(stream);
        g_LastFileSize = static_cast<u32>(length);
        return buffer;
    }
    return nullptr;
}
std::string savePath(const char* filename) {
    const std::filesystem::path relative(filename == nullptr ? "" : filename);
    if (!safeRelative(relative)) return {};
    const std::filesystem::path privatePath = privateRoot();
    if (privatePath.empty()) return {};
    const std::filesystem::path root = privatePath / "saves" / "th07";
    const std::filesystem::path path = (root / relative).lexically_normal();
    std::error_code error;
    std::filesystem::create_directories(path.parent_path(), error);
    return path.string();
}
}

namespace FileSystem {
ZunBool CheckFileExists(const char* filename) {
    const std::string path = savePath(filename);
    if (path.empty()) return 0;
    SDL_IOStream* stream = SDL_IOFromFile(path.c_str(), "rb");
    if (stream == nullptr) return 0;
    SDL_CloseIO(stream);
    return 1;
}

u8* OpenFile(const char* filepath, ZunBool isExternalResource) {
    if (filepath == nullptr) return nullptr;
    if (!isExternalResource) {
        const std::string_view entry = th07::android_filesystem::archive_entry_name(filepath);
        if (u8* patched = readPatchOverride(entry); patched != nullptr) {
            return patched;
        }
        const std::string filename(entry);
        const u32 size = g_Pbg4Archive.GetEntrySize(filename.c_str());
        g_LastFileSize = size;
        if (size == 0U) {
            g_GameErrorContext.Fatal("error : %s is not found in arcfile.\n", filename.c_str());
            return nullptr;
        }
        auto* buffer = static_cast<u8*>(std::malloc(size));
        if (buffer == nullptr) return nullptr;
        u8* decoded = g_Pbg4Archive.ReadDecompressEntry(filename.c_str(), buffer);
        if (decoded == nullptr) {
            std::free(buffer);
            return nullptr;
        }
        return decoded;
    }

    SDL_IOStream* stream = SDL_IOFromFile(filepath, "rb");
    if (stream == nullptr) return nullptr;
    if (SDL_SeekIO(stream, 0, SDL_IO_SEEK_END) < 0) {
        SDL_CloseIO(stream);
        return nullptr;
    }
    const Sint64 length = SDL_TellIO(stream);
    if (length <= 0 || static_cast<Uint64>(length) > UINT32_MAX) {
        SDL_CloseIO(stream);
        return nullptr;
    }
    auto* buffer = static_cast<u8*>(std::malloc(static_cast<std::size_t>(length)));
    if (buffer == nullptr) {
        SDL_CloseIO(stream);
        return nullptr;
    }
    if (SDL_SeekIO(stream, 0, SDL_IO_SEEK_SET) < 0 ||
        SDL_ReadIO(stream, buffer, static_cast<std::size_t>(length)) != static_cast<std::size_t>(length)) {
        std::free(buffer);
        SDL_CloseIO(stream);
        return nullptr;
    }
    SDL_CloseIO(stream);
    g_LastFileSize = static_cast<u32>(length);
    return buffer;
}

i32 WriteDataToFile(const char* filename, const void* data, u32 length) {
    const std::string path = savePath(filename);
    if (path.empty()) return -1;
    SDL_IOStream* stream = SDL_IOFromFile(path.c_str(), "wb");
    if (stream == nullptr) return -1;
    const std::size_t written = SDL_WriteIO(stream, data, length);
    const bool closed = SDL_CloseIO(stream);
    return written == length && closed ? 0 : -2;
}

std::string GetBasePath(const char* filename) {
    if (filename == nullptr) return {};
    const std::filesystem::path input(filename);
    if (input.is_absolute()) return input.string();
    return assetPath(filename);
}

std::string GetPrefPath(const char* filename) {
    if (filename == nullptr) return savePath("");
    return savePath(filename);
}
} // namespace FileSystem
