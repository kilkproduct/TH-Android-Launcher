// Android storage adapter for the pinned TH06 engine (GensokyoClub/th06 portable).
//
// The portable fork opens every path relative to the process working directory,
// which does not exist for an Android app. This unit replaces its four
// FileSystem entry points so that:
//   * read-only game files resolve inside the imported data directory, and
//   * writes (config, scores, replays, screenshots) resolve inside the app's
//     private save directory, created on demand.
//
// Absolute paths and ".." traversal are rejected, so a malformed game file name
// can never escape either directory.
//
// To avoid duplicate symbols, th06_engine.cmake excludes the upstream
// FileSystem.cpp from the engine target and compiles this file instead.

#include "FileSystem.hpp"

#include <SDL2/SDL.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <string>

#include "pbg3/Pbg3Archive.hpp"
#include "utils.hpp"

u32 g_LastFileSize;

namespace
{
// Set by th06_android_storage_set_paths() from Kotlin before the engine starts.
std::filesystem::path g_dataRoot;
std::filesystem::path g_saveRoot;

bool HasParentTraversal(const std::filesystem::path &path)
{
    for (const auto &component : path)
    {
        if (component == "..")
        {
            return true;
        }
    }
    return false;
}

// Returns an absolute path inside `root`, or an empty path when the request is
// absolute, escapes the root, or no root has been configured yet.
std::filesystem::path Resolve(const std::filesystem::path &root, const char *relative)
{
    if (relative == nullptr || relative[0] == '\0' || root.empty())
    {
        return {};
    }
    const std::filesystem::path requested(relative);
    if (requested.is_absolute() || HasParentTraversal(requested))
    {
        return {};
    }
    return (root / requested).lexically_normal();
}
} // namespace

// Called from the JNI layer before the engine's main() runs. Visibility default
// is required because the JNI bridge lives in libth06_validation.so, not here.
#if defined(__GNUC__)
#define TH06_EXPORT __attribute__((visibility("default")))
#else
#define TH06_EXPORT
#endif

extern "C" TH06_EXPORT void th06_android_storage_set_paths(const char *dataRoot, const char *saveRoot)
{
    g_dataRoot = dataRoot != nullptr ? std::filesystem::path(dataRoot) : std::filesystem::path();
    g_saveRoot = saveRoot != nullptr ? std::filesystem::path(saveRoot) : std::filesystem::path();
    if (!g_saveRoot.empty())
    {
        std::error_code ignored;
        std::filesystem::create_directories(g_saveRoot, ignored);
    }
}

// Writes go to the private save root; anything else is treated as a game file
// read from the imported data root.
FILE *FileSystem::FopenUTF8(const char *filepath, const char *mode)
{
    const bool writing = mode != nullptr && (std::strchr(mode, 'w') != nullptr || std::strchr(mode, 'a') != nullptr ||
                                             std::strchr(mode, '+') != nullptr);
    const std::filesystem::path resolved = writing ? Resolve(g_saveRoot, filepath) : Resolve(g_dataRoot, filepath);
    if (resolved.empty())
    {
        return nullptr;
    }
    if (writing)
    {
        std::error_code ignored;
        std::filesystem::create_directories(resolved.parent_path(), ignored);
    }
    return std::fopen(resolved.string().c_str(), mode);
}

void FileSystem::CreateDir(const char *path)
{
    const std::filesystem::path resolved = Resolve(g_saveRoot, path);
    if (resolved.empty())
    {
        return;
    }
    std::error_code ignored;
    std::filesystem::create_directories(resolved, ignored);
}

u8 *FileSystem::OpenPath(const char *filepath, int isExternalResource)
{
    u8 *data = nullptr;
    FILE *file = nullptr;
    size_t fsize = 0;
    i32 entryIdx = -1;
    const char *entryname = nullptr;
    i32 pbg3Idx = 0;

    if (filepath == nullptr)
    {
        return nullptr;
    }

    if (isExternalResource == 0)
    {
        // Same basename extraction as upstream: strip the last '\\' then '/'.
        entryname = std::strrchr(filepath, '\\');
        entryname = entryname == nullptr ? filepath : entryname + 1;
        entryname = std::strrchr(entryname, '/');
        entryname = entryname == nullptr ? filepath : entryname + 1;

        if (g_Pbg3Archives != nullptr)
        {
            for (pbg3Idx = 0; pbg3Idx < 0x10; pbg3Idx += 1)
            {
                if (g_Pbg3Archives[pbg3Idx] != nullptr)
                {
                    entryIdx = g_Pbg3Archives[pbg3Idx]->FindEntry(entryname);
                    if (entryIdx >= 0)
                    {
                        break;
                    }
                }
            }
        }
    }

    if (entryIdx >= 0)
    {
        utils::DebugPrint2("%s Decode ... \n", entryname);
        data = g_Pbg3Archives[pbg3Idx]->ReadDecompressEntry(entryIdx, entryname);
        g_LastFileSize = g_Pbg3Archives[pbg3Idx]->GetEntrySize(entryIdx);
        return data;
    }

    file = FopenUTF8(filepath, "rb");
    if (file == nullptr)
    {
        utils::DebugPrint2("error : %s is not found.\n", filepath);
        return nullptr;
    }
    std::fseek(file, 0, SEEK_END);
    const long end = std::ftell(file);
    std::fseek(file, 0, SEEK_SET);
    if (end <= 0)
    {
        std::fclose(file);
        return nullptr;
    }
    fsize = static_cast<size_t>(end);
    data = static_cast<u8 *>(std::malloc(fsize));
    if (data == nullptr)
    {
        std::fclose(file);
        return nullptr;
    }
    if (std::fread(data, 1, fsize, file) != fsize)
    {
        std::free(data);
        std::fclose(file);
        return nullptr;
    }
    std::fclose(file);
    g_LastFileSize = static_cast<u32>(fsize);
    return data;
}

int FileSystem::WriteDataToFile(const char *path, const void *data, size_t size)
{
    FILE *f = FopenUTF8(path, "wb");
    if (f == nullptr)
    {
        return -1;
    }
    if (std::fwrite(data, 1, size, f) != size)
    {
        std::fclose(f);
        return -2;
    }
    std::fclose(f);
    return 0;
}
