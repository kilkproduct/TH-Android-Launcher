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
#if defined(__ANDROID__)
#include "GameManager.hpp"
#endif

#include <SDL2/SDL.h>

#include <cstdio>
#include <cctype>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <string>
#include <vector>

#include "msg_jdiff.hpp"
#include "pbg3/Pbg3Archive.hpp"
#include "th06_android_storage_extra.hpp"
#include "utils.hpp"

u32 g_LastFileSize;

namespace
{
// Set by th06_android_storage_set_paths() from Kotlin before the engine starts.
std::filesystem::path g_dataRoot;
std::filesystem::path g_saveRoot;
// Shared languages dir (Android/media/.../languages/th06): loose overlay
// files and translated archives live here now; empty until set.
std::filesystem::path g_overlayRoot;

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
    // Directory the file was indexed from: the shared languages dir for a
    // translated archive, the data root otherwise. Overlay entries are
    // indexed first and shadow same-role data-root files.
    std::filesystem::path root;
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
    const std::string cacheKey = g_dataRoot.string() + "|" + g_overlayRoot.string();
    if (cacheKey == g_indexedRoot)
    {
        return;
    }
    g_dataIndex.clear();
    g_indexedRoot = cacheKey;

    // The languages dir is scanned first: a translated archive there must
    // shadow the original archive of the same role in the data root, or the
    // ranking below would call the pair ambiguous and the engine would open
    // the untranslated file. Role keys already indexed from the overlay
    // therefore suppress their data-root twins.
    std::vector<std::string> overlayRoleKeys;
    const std::filesystem::path scanRoots[] = {g_overlayRoot, g_dataRoot};
    for (int r = 0; r < 2; ++r)
    {
        const std::filesystem::path &scanRoot = scanRoots[r];
        if (scanRoot.empty())
        {
            continue;
        }
        std::error_code ignored;
        std::filesystem::directory_iterator it(scanRoot, ignored);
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
            indexed.root = scanRoot;
            if (r > 0)
            {
                const std::string roleKey = indexed.stemKey + "|" + indexed.extUpper;
                bool shadowed = false;
                for (const std::string &key : overlayRoleKeys)
                {
                    if (key == roleKey)
                    {
                        shadowed = true;
                        break;
                    }
                }
                if (shadowed)
                {
                    continue;
                }
            }
            else
            {
                overlayRoleKeys.push_back(indexed.stemKey + "|" + indexed.extUpper);
            }
            g_dataIndex.push_back(std::move(indexed));
        }
    }
    SDL_LogInfo(SDL_LOG_CATEGORY_APPLICATION, "TH06 data root '%s': %zu files indexed",
                g_dataRoot.string().c_str(), g_dataIndex.size());
}

// On-disk path for an indexed filename: its own root (languages dir for a
// translated archive) when indexed, the data root otherwise.
std::filesystem::path IndexedPath(const std::string &filename)
{
    for (const auto &entry : g_dataIndex)
    {
        if (entry.filename == filename && !entry.root.empty())
        {
            return entry.root / filename;
        }
    }
    return g_dataRoot / filename;
}

// Ranking: exact name first, then same extension + same "role" stem (whether or
// not a patch prefix was present), then a unique file whose name merely ends
// with the requested stem. Ties are deliberately not resolved: two candidates
// for one role (a real archive plus a TOLOL mirror) means the install is
// ambiguous, and guessing could open the wrong archive.
std::string ResolveDataFileName(const char *relative);

// Same lookup, but rebuilds the index first. The cache is only invalidated when
// the data root changes, so without this a file that appears after the first
// lookup (a translation installed while the app runs, or a test that writes its
// fixtures in stages) can never be found.
void InvalidateDataIndex()
{
    g_indexedRoot.clear();
}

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

// Absolute path of a read-only game file, for the few engine call sites that
// open a file directly instead of going through FopenUTF8/OpenPath (the TTF font
// and the WAV header). Without this they pass a bare relative name, which on
// Android resolves against "/" and always fails -- the font failure aborts
// startup, which is what made Play look like it simply closed the app.
//
// The result is the resolved on-disk spelling, so an install whose font is named
// MSGOTHIC.TTC still loads. An empty string means no data root is configured; the
// caller then fails the same way it would have before, with the missing file
// reported through the usual channel.
std::string FileSystem::ResolveDataPath(const char *filepath)
{
    if (filepath == nullptr || filepath[0] == '\0' || g_dataRoot.empty())
    {
        return {};
    }
    const std::filesystem::path requested(filepath);
    if (requested.is_absolute() || HasParentTraversal(requested))
    {
        return {};
    }
    if (requested.has_parent_path())
    {
        // A path with directories (bgm/th06_01.wav) is not part of the archive
        // index; resolve it directly under the data root.
        const std::filesystem::path direct = (g_dataRoot / requested).lexically_normal();
        std::error_code ignored;
        if (std::filesystem::is_regular_file(direct, ignored))
        {
            return direct.string();
        }
        // Nothing there. The importer installs TH06's music flat -- one copy of
        // `th06_01.wav` beside the archives -- because the data index is one
        // level deep, while the engine asks for `bgm/th06_01.wav`. That is the
        // only reader of BGM audio (SoundPlayer::LoadWav), so answering with a
        // missing `bgm/` path made every install play silently no matter how the
        // folder was laid out. Fall back to the indexed basename: it is the same
        // ranked, case-insensitive match FopenUTF8 uses, so `TH06_01.WAV` on disk
        // answers the request too. The index is rescanned first because the track
        // may have been copied after the first lookup.
        InvalidateDataIndex();
        const std::string flat = ResolveDataFileName(filepath);
        const std::filesystem::path resolved = IndexedPath(flat).lexically_normal();
        if (std::filesystem::is_regular_file(resolved, ignored))
        {
            return resolved.string();
        }
        // Keep the direct answer on a total miss: the caller reports the path it
        // tried, which is the one a player would expect to exist.
        return direct.string();
    }
    return IndexedPath(ResolveDataFileName(filepath)).lexically_normal().string();
}

// Visibility default is required because the entry points below are called from
// libth06_validation.so (the JNI bridge), not from this library.
#if defined(__GNUC__)
#define TH06_EXPORT __attribute__((visibility("default")))
#else
#define TH06_EXPORT
#endif

// The engine's first fatal message for this launch.
//
// A missing archive is now recorded with its name, but startup can also fail for
// reasons that are not a file: no usable GL context, a corrupt config, the font
// failing to load. Those all end in GameErrorContext::Fatal, which upstream only
// writes to a log file nobody on Android can read, and then returns from main()
// so the activity simply closes. Keeping the message lets the launcher say what
// happened instead of leaving the player with a window that vanished.
static char g_fatalMessage[512];

extern "C" TH06_EXPORT const char *th06_android_fatal_message(void)
{
    return g_fatalMessage;
}

extern "C" TH06_EXPORT int th06_android_in_pause_menu(void)
{
#if defined(__ANDROID__)
    return (g_GameManager.isInGameMenu != 0 || g_GameManager.isInRetryMenu != 0) ? 1 : 0;
#else
    return 0;
#endif
}

extern "C" TH06_EXPORT void th06_android_record_fatal(const char *message)
{
    if (g_fatalMessage[0] != '\0' || message == nullptr)
    {
        // Only the first failure is kept: later ones are consequences of it.
        return;
    }
    // Engine messages are multi-line and often only meaningful next to the path
    // they tried. Keep the first line, trimmed, so the launcher can show one
    // sentence rather than a stack of diagnostics.
    std::size_t length = 0;
    while (message[length] != '\0' && message[length] != '\n' && length + 1 < sizeof(g_fatalMessage))
    {
        g_fatalMessage[length] = message[length];
        ++length;
    }
    while (length > 0 && (g_fatalMessage[length - 1] == '\r' || g_fatalMessage[length - 1] == ' '))
    {
        --length;
    }
    g_fatalMessage[length] = '\0';
}

// Returns the first required file that failed to open since the last reset, or
// an empty string. Consumed once so a later successful launch is not blamed for
// an earlier failure.
extern "C" TH06_EXPORT const char *th06_android_storage_failure(void)
{
    return g_requiredFailure;
}

extern "C" TH06_EXPORT void th06_android_storage_set_paths(const char *dataRoot, const char *saveRoot, const char *overlayRoot)
{
    g_dataRoot = dataRoot != nullptr ? std::filesystem::path(dataRoot) : std::filesystem::path();
    g_saveRoot = saveRoot != nullptr ? std::filesystem::path(saveRoot) : std::filesystem::path();
    g_overlayRoot = overlayRoot != nullptr ? std::filesystem::path(overlayRoot) : std::filesystem::path();
    g_dataIndex.clear();
    g_indexedRoot.clear();
    g_requiredFailure[0] = '\0';
    g_fatalMessage[0] = '\0';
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
    // dataName is an indexed basename (or the request's own filename), never
    // a traversable path, so joining it under its indexed root is safe. An
    // empty dataName means the request was refused (absolute or traversal);
    // IndexedPath("") would name the root directory itself, which fopen
    // happily opens read-only — keep the refusal instead.
    const std::filesystem::path resolved =
        writing ? Resolve(g_saveRoot, filepath)
                : (dataName.empty() ? std::filesystem::path() : IndexedPath(dataName).lexically_normal());
    // Kept for the failure message, which must name the path actually tried.
    std::filesystem::path resolvedForReport = resolved;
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
    if (handle == nullptr && !writing)
    {
        // The index may predate the file: a translation installed while this
        // process is alive, or a copy that finished after the first lookup. Rescan
        // once and retry, so a stale index cannot masquerade as a missing archive.
        InvalidateDataIndex();
        const std::string retryName = ResolveDataFileName(filepath);
        const std::filesystem::path retried =
            retryName.empty() ? std::filesystem::path() : IndexedPath(retryName).lexically_normal();
        if (!retried.empty())
        {
            handle = std::fopen(retried.string().c_str(), mode);
            resolvedForReport = retried;
        }
    }
    if (handle == nullptr)
    {
        ReportMissing(writing ? "write path" : "file", filepath, resolvedForReport.string());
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

namespace
{
// Applies an overlay THPatch dialogue .jdiff (same roots/probe order as the
// loose overlay above) to freshly loaded bytes. On success returns a newly
// malloc'd buffer (the input is freed) and updates [size]; on any failure
// the input buffer is returned unchanged.
u8 *ApplyOverlayJdiff(const char *filepath, const char *entryname, u8 *data, size_t size,
                      size_t &newSize)
{
    newSize = size;
    if (data == nullptr || size == 0 || g_dataRoot.empty())
    {
        return data;
    }
    const std::filesystem::path roots[] = {g_overlayRoot, g_dataRoot / "thpatch"};
    auto readOverlay = [&](const std::string &rel) -> std::optional<std::vector<std::uint8_t>>
    {
        std::error_code ec;
        for (const std::filesystem::path &root : roots)
        {
            if (root.empty())
            {
                continue;
            }
            std::filesystem::path path = Resolve(root, rel.c_str());
            if (path.empty() || !std::filesystem::is_regular_file(path, ec))
            {
                continue;
            }
            FILE *f = std::fopen(path.string().c_str(), "rb");
            if (f == nullptr)
            {
                continue;
            }
            std::vector<std::uint8_t> bytes;
            std::uint8_t buf[8192];
            size_t n = 0;
            bool ok = true;
            while ((n = std::fread(buf, 1, sizeof(buf), f)) > 0)
            {
                if (bytes.size() + n > 16u * 1024u * 1024u)
                {
                    ok = false;
                    break;
                }
                bytes.insert(bytes.end(), buf, buf + n);
            }
            std::fclose(f);
            if (ok)
            {
                return bytes;
            }
        }
        return std::nullopt;
    };
    std::vector<std::uint8_t> vec(data, data + size);
    if (!msg_jdiff::apply_jdiff_if_present(
            "th06", entryname != nullptr ? entryname : filepath, vec, readOverlay))
    {
        return data;
    }
    u8 *out = static_cast<u8 *>(std::malloc(vec.size()));
    if (out == nullptr)
    {
        return data;
    }
    std::memcpy(out, vec.data(), vec.size());
    std::free(data);
    newSize = vec.size();
    return out;
}
} // namespace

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

        // Check installed loose-file overlays before falling back to the
        // user's unmodified PBG3 archives: the shared languages dir first,
        // then a legacy install under <dataRoot>/thpatch/.
        if (!g_dataRoot.empty())
        {
            const std::filesystem::path roots[] = {g_overlayRoot, g_dataRoot / "thpatch"};
            std::error_code ec;
            for (const std::filesystem::path &patchRoot : roots)
            {
                if (patchRoot.empty())
                {
                    continue;
                }
                std::filesystem::path patchPath = Resolve(patchRoot, filepath);
                if (patchPath.empty() || !std::filesystem::is_regular_file(patchPath, ec))
                {
                    patchPath = Resolve(patchRoot, entryname);
                }
                if (patchPath.empty() || !std::filesystem::is_regular_file(patchPath, ec))
                {
                    continue;
                }
                FILE *patchFile = std::fopen(patchPath.string().c_str(), "rb");
                if (patchFile != nullptr)
                {
                    std::fseek(patchFile, 0, SEEK_END);
                    const long end = std::ftell(patchFile);
                    std::fseek(patchFile, 0, SEEK_SET);
                    if (end > 0)
                    {
                        const size_t patchSize = static_cast<size_t>(end);
                        u8 *patchData = static_cast<u8 *>(std::malloc(patchSize));
                        if (patchData != nullptr && std::fread(patchData, 1, patchSize, patchFile) == patchSize)
                        {
                            std::fclose(patchFile);
                            size_t patchedSize = patchSize;
                            u8 *patchedData =
                                ApplyOverlayJdiff(filepath, entryname, patchData, patchSize, patchedSize);
                            g_LastFileSize = static_cast<u32>(patchedSize);
                            return patchedData;
                        }
                        std::free(patchData);
                    }
                    std::fclose(patchFile);
                }
            }
        }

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
        {
            const size_t entrySize = static_cast<size_t>(g_Pbg3Archives[pbg3Idx]->GetEntrySize(entryIdx));
            size_t patchedSize = entrySize;
            data = ApplyOverlayJdiff(filepath, entryname, data, entrySize, patchedSize);
            g_LastFileSize = static_cast<u32>(patchedSize);
        }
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
