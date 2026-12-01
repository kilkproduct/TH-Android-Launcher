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
#include <cctype>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <string>
#include <vector>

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

// ---------------------------------------------------------------- data index
// The engine asks for its six archives by one exact canonical spelling
// (紅魔郷IN.DAT, KOUMAKYO_IN.dat, ...). Real installs also use th06c_IN.dat,
// TOLOL_CM.DAT and mixed casing, and when a lookup fails the engine aborts
// startup with only a log line, which on a phone looks like the app closing
// itself. So the data root is indexed once and every read-only lookup resolves
// by ranked match. Writes never come through here.
struct DataIndexEntry
{
    std::string filename;
    std::string stemUpper; // filename without extension, upper case
    std::string extUpper;  // extension including the dot, upper case
    std::string stemKey;   // stem with a leading thNN / title prefix removed
};

std::vector<DataIndexEntry> g_dataIndex;
std::string g_indexedRoot;

std::string UpperAscii(const std::string &text)
{
    std::string out = text;
    for (char &c : out)
    {
        if (c >= 'a' && c <= 'z')
        {
            c = static_cast<char>(c - 'a' + 'A');
        }
    }
    return out;
}

// The part of a stem that identifies the role. Installs spell the same archive
// as 紅魔郷IN, KOUMAKYO_IN, th06c_IN, th06e_IN and TOLOL_IN, so the key is the
// trailing run of ASCII letters/digits: every one of those yields "IN". Splitting
// on the last '_' would not do, because the Japanese name has no separator.
std::string StemKey(const std::string &stemUpper)
{
    size_t start = stemUpper.size();
    while (start > 0)
    {
        const char c = stemUpper[start - 1];
        const bool isAsciiAlnum = (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
        if (!isAsciiAlnum)
        {
            break;
        }
        --start;
    }
    if (start == stemUpper.size())
    {
        return stemUpper;
    }
    return stemUpper.substr(start);
}

bool HasSuffixCaseInsensitive(const std::string &text, const std::string &suffix)
{
    if (text.size() < suffix.size())
    {
        return false;
    }
    return UpperAscii(text.substr(text.size() - suffix.size())) == UpperAscii(suffix);
}

void IndexDataRoot()
{
    if (g_dataRoot.empty())
    {
        return;
    }
    if (g_dataRoot.string() == g_indexedRoot)
    {
        return;
    }
    g_dataIndex.clear();
    g_indexedRoot = g_dataRoot.string();

    std::error_code ignored;
    std::filesystem::directory_iterator it(g_dataRoot, ignored);
    for (const auto &entry : it)
    {
        if (!entry.is_regular_file(ignored))
        {
            continue;
        }
        const std::string name = entry.path().filename().string();
        DataIndexEntry indexed;
        indexed.filename = name;
        const std::filesystem::path asPath(name);
        indexed.stemUpper = UpperAscii(asPath.stem().string());
        indexed.extUpper = UpperAscii(asPath.extension().string());
        indexed.stemKey = StemKey(indexed.stemUpper);
        g_dataIndex.push_back(std::move(indexed));
    }
    SDL_LogInfo(SDL_LOG_CATEGORY_APPLICATION, "TH06 data root '%s': %zu files indexed",
                g_dataRoot.string().c_str(), g_dataIndex.size());
}

// Ranking: exact name first, then same extension + same "role" stem (whether or
// not a patch prefix was present), then a unique file whose name merely ends
// with the requested stem. Ties are deliberately not resolved: two candidates
// for one role (a real archive plus a TOLOL mirror) means the install is
// ambiguous, and guessing could open the wrong archive.
std::string ResolveDataFileName(const char *relative)
{
    if (relative == nullptr || relative[0] == '\0')
    {
        return {};
    }
    const std::filesystem::path requested(relative);
    if (requested.is_absolute() || HasParentTraversal(requested))
    {
        return {};
    }
    const std::string wanted = requested.filename().string();
    IndexDataRoot();
    if (g_dataIndex.empty())
    {
        return wanted;
    }

    for (const auto &entry : g_dataIndex)
    {
        if (entry.filename == wanted)
        {
            return entry.filename;
        }
    }

    const std::string wantedStem = UpperAscii(requested.stem().string());
    const std::string wantedExt = UpperAscii(requested.extension().string());
    const std::string wantedKey = StemKey(wantedStem);
    std::vector<std::string> matches;
    for (const auto &entry : g_dataIndex)
    {
        if (entry.extUpper != wantedExt)
        {
            continue;
        }
        if (entry.stemUpper == wantedStem || entry.stemKey == wantedKey)
        {
            matches.push_back(entry.filename);
        }
    }
    if (matches.size() > 1)
    {
        // A TOLOL_ mirror is a fallback the engine itself prefers to ignore.
        std::vector<std::string> primary;
        for (const auto &candidate : matches)
        {
            if (candidate.rfind("TOLOL", 0) != 0 && candidate.rfind("TOTOL", 0) != 0)
            {
                primary.push_back(candidate);
            }
        }
        if (primary.size() == 1)
        {
            return primary.front();
        }
    }
    if (matches.size() == 1)
    {
        return matches.front();
    }

    std::vector<std::string> suffixMatches;
    for (const auto &entry : g_dataIndex)
    {
        if (HasSuffixCaseInsensitive(entry.filename, wanted) ||
            (entry.extUpper == wantedExt && HasSuffixCaseInsensitive(entry.stemUpper, wantedStem)))
        {
            suffixMatches.push_back(entry.filename);
        }
    }
    if (suffixMatches.size() == 1)
    {
        return suffixMatches.front();
    }
    return wanted;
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

namespace
{
// Set when a file the engine cannot start without fails to open. The launcher
// reads this and tells the player, because a failed startup otherwise just
// returns from main() and closes the activity with no explanation.
char g_requiredFailure[192];

void RecordRequiredFailure(const char *relative)
{
    if (g_requiredFailure[0] != '\0')
    {
        return; // Keep the first: that is the one that stopped startup.
    }
    std::snprintf(g_requiredFailure, sizeof(g_requiredFailure), "%s",
                  relative != nullptr ? relative : "(unknown)");
}

// The game's data archives are the only files whose absence is fatal. Music is
// explicitly not: thbgm.dat is asked for separately, the MIDI path is useless on
// Android, and the engine already falls back to silence. Reporting a missing
// music archive as a launch failure would tell the player the game cannot start
// when it can.
bool IsRequiredResource(const char *relative)
{
    if (relative == nullptr)
    {
        return false;
    }
    const std::filesystem::path path(relative);
    const std::string name = path.filename().string();
    if (name.find("thbgm") != std::string::npos)
    {
        return false;
    }
    std::string ext = path.extension().string();
    for (char &c : ext)
    {
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    }
    return ext == ".dat";
}

// Every read-time failure funnels through here. The engine's GameErrorContext
// only reaches log.txt, which a phone user never sees, and a failed startup
// returns from main() and closes the activity with no explanation. Mirroring to
// logcat makes "Play just exits" diagnosable without a debugger.
void ReportMissing(const char *kind, const char *requested, const std::string &resolved)
{
    SDL_LogError(SDL_LOG_CATEGORY_APPLICATION, "TH06 missing %s: requested '%s' (resolved '%s', data root '%s')",
                 kind, requested != nullptr ? requested : "(null)", resolved.c_str(), g_dataRoot.string().c_str());
}
} // namespace

// Called from the JNI layer before the engine's main() runs. Visibility default
// is required because the JNI bridge lives in libth06_validation.so, not here.
#if defined(__GNUC__)
#define TH06_EXPORT __attribute__((visibility("default")))
#else
#define TH06_EXPORT
#endif

// Returns the first required file that failed to open since the last reset, or
// an empty string. Consumed once so a later successful launch is not blamed for
// an earlier failure.
extern "C" TH06_EXPORT const char *th06_android_storage_failure(void)
{
    return g_requiredFailure;
}

extern "C" TH06_EXPORT void th06_android_storage_set_paths(const char *dataRoot, const char *saveRoot)
{
    g_dataRoot = dataRoot != nullptr ? std::filesystem::path(dataRoot) : std::filesystem::path();
    g_saveRoot = saveRoot != nullptr ? std::filesystem::path(saveRoot) : std::filesystem::path();
    g_dataIndex.clear();
    g_indexedRoot.clear();
    g_requiredFailure[0] = '\0';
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
    // Reads resolve through the index so an archive spelled th06c_IN.DAT still
    // answers a request for 紅魔郷IN.DAT. Writes are never remapped.
    const std::string dataName = writing ? std::string() : ResolveDataFileName(filepath);
    const std::filesystem::path resolved = writing ? Resolve(g_saveRoot, filepath) : Resolve(g_dataRoot, dataName.c_str());
    if (resolved.empty())
    {
        ReportMissing(writing ? "write path" : "file", filepath, {});
        return nullptr;
    }
    if (writing)
    {
        std::error_code ignored;
        std::filesystem::create_directories(resolved.parent_path(), ignored);
    }
    FILE *handle = std::fopen(resolved.string().c_str(), mode);
    if (handle == nullptr)
    {
        ReportMissing(writing ? "write path" : "file", filepath, resolved.string());
        if (!writing && IsRequiredResource(filepath))
        {
            RecordRequiredFailure(filepath);
        }
    }
    return handle;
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
