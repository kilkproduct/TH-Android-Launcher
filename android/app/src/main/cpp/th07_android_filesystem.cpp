// Android-private filesystem adapter for the pinned upstream TH07 engine.
// The engine's original FileSystem.cpp selects public external storage under
// TH_EXTERNAL_ASSETS. This implementation keeps imported assets and mutable
// saves inside this app's private files directory instead.
#include "msg_jdiff.hpp"
#include "th07-upstream/src/FileSystem.hpp"

#include <SDL3/SDL.h>
#include <jni.h>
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
// Roots injected by Th07GameActivity before SDL_main (shared saves/languages
// layout). Empty until set; lookups then fall back to the legacy app-private
// layout, which keeps host tests and any pre-set call working.
std::filesystem::path g_dataRoot;
std::filesystem::path g_saveRoot;
std::filesystem::path g_overlayRoot;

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
    std::filesystem::path root = g_dataRoot;
    if (root.empty()) {
        const std::filesystem::path privatePath = privateRoot();
        if (privatePath.empty()) return {};
        root = privatePath / "games" / "th07";
    }
    return (root / relative).lexically_normal().string();
}
u8* readPatchOverride(std::string_view entry) {
    if (entry.empty()) return nullptr;
    // Shared languages dir first, legacy <data>/thpatch/ second; within a
    // root the full engine-relative name wins over the basename.
    std::filesystem::path roots[2];
    int rootCount = 0;
    if (!g_overlayRoot.empty()) {
        roots[rootCount++] = g_overlayRoot;
    }
    const std::filesystem::path privatePath = privateRoot();
    if (!privatePath.empty()) {
        roots[rootCount++] = privatePath / "games" / "th07" / "thpatch";
    }
    if (rootCount == 0) return nullptr;
    const std::filesystem::path rel(entry);
    std::filesystem::path candidates[4];
    int count = 0;
    for (int r = 0; r < rootCount; ++r) {
        if (safeRelative(rel)) {
            candidates[count++] = (roots[r] / rel).lexically_normal();
        }
        const std::filesystem::path base = rel.filename();
        if (!base.empty() && safeRelative(base)) {
            const std::filesystem::path byBase = (roots[r] / base).lexically_normal();
            bool duplicate = false;
            for (int i = 0; i < count; ++i) {
                if (candidates[i] == byBase) duplicate = true;
            }
            if (!duplicate) {
                candidates[count++] = byBase;
            }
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
// Applies an overlay THPatch dialogue .jdiff to freshly loaded bytes (the
// .jdiff itself is fetched through the same override probe). On success
// returns a newly malloc'd buffer (input freed) and updates g_LastFileSize;
// on any failure the input buffer is returned unchanged. The reader probe
// clobbers g_LastFileSize as a side effect, so it is saved/restored.
u8* applyOverlayJdiff(std::string_view entry, u8* data, u32 size) {
    if (data == nullptr || size == 0) return data;
    const u32 savedSize = g_LastFileSize;
    std::vector<std::uint8_t> vec(data, data + size);
    auto reader = [](const std::string& rel) -> std::optional<std::vector<std::uint8_t>> {
        u8* bytes = readPatchOverride(rel);
        if (bytes == nullptr) return std::nullopt;
        std::vector<std::uint8_t> out(bytes, bytes + g_LastFileSize);
        std::free(bytes);
        return out;
    };
    const bool applied =
        msg_jdiff::apply_jdiff_if_present("th07", std::string(entry), vec, reader);
    g_LastFileSize = savedSize;
    if (!applied) return data;
    u8* out = static_cast<u8*>(std::malloc(vec.size()));
    if (out == nullptr) return data;
    std::memcpy(out, vec.data(), vec.size());
    std::free(data);
    g_LastFileSize = static_cast<u32>(vec.size());
    return out;
}

std::string savePath(const char* filename) {
    const std::filesystem::path relative(filename == nullptr ? "" : filename);
    if (!safeRelative(relative)) return {};
    std::filesystem::path root = g_saveRoot;
    if (root.empty()) {
        const std::filesystem::path privatePath = privateRoot();
        if (privatePath.empty()) return {};
        root = privatePath / "saves" / "th07";
    }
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
            return applyOverlayJdiff(entry, patched, g_LastFileSize);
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
        return applyOverlayJdiff(entry, decoded, size);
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

// Declared in Th07GameActivity. SDLActivity loads the library first, so this
// runs before SDL_main touches any path.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th07GameActivity_nativeSetPaths(JNIEnv* env, jclass, jstring dataDir, jstring saveDir, jstring overlayDir) {
    auto read = [env](jstring value) {
        std::filesystem::path out;
        if (value != nullptr) {
            const char* utf = env->GetStringUTFChars(value, nullptr);
            if (utf != nullptr) {
                out = utf;
                env->ReleaseStringUTFChars(value, utf);
            }
        }
        return out;
    };
    g_dataRoot = read(dataDir);
    g_saveRoot = read(saveDir);
    g_overlayRoot = read(overlayDir);
}
