#pragma once
// Runtime loader for the six user-imported TH06 PBG3 archives.
// Kotlin resolves the exact file names (it owns the naming rules) and passes
// six absolute paths in role order CM, ED, IN, MD, ST, TL; this loader
// re-validates every archive at launch before any gameplay starts.

#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace th06::data {

inline constexpr std::size_t kArchiveCount = 6U;
inline constexpr std::size_t kStageNameDisplayLimit = 16U;

enum class LoadError : std::uint8_t {
    None = 0,
    MissingFile = 1,
    BadArchive = 2,
    MissingVersion = 3,
};

struct LoadedData {
    // FNV-1a over every parsed entry name and raw index field. Identical data
    // always yields the same value; it is not a security primitive.
    std::uint64_t fingerprint = 0U;
    std::uint64_t totalEntries = 0U;
    std::array<std::uint32_t, kArchiveCount> entriesPerArchive{};
    // First entries of the ST archive (index 4), for the engine's data screen.
    std::vector<std::string> stageEntryNames;
};

struct LoadResult {
    bool ok = false;
    LoadError error = LoadError::None;
    std::size_t archiveIndex = 0U;  // meaningful when error != None
    LoadedData data;
};

// All six paths are required. On failure `data` is left zeroed and
// archiveIndex identifies the first failing file (0..5).
LoadResult load(const std::array<std::string, kArchiveCount>& paths);

const char* error_message(LoadError error);

}  // namespace th06::data
