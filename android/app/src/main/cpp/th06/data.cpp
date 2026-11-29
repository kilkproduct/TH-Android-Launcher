#include "data.hpp"

#include "pbg3_validator.hpp"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cstring>

namespace th06::data {
namespace {

constexpr std::uint64_t kFnvOffset = 14695981039346656037ULL;
constexpr std::uint64_t kFnvPrime = 1099511628211ULL;
constexpr std::uint64_t kMaxArchiveBytes = 512ULL * 1024ULL * 1024ULL;
constexpr char kVersionEntry[] = "ver0102.dat";

void mix(std::uint64_t& hash, std::uint8_t byte) {
    hash ^= byte;
    hash *= kFnvPrime;
}

void mixU32(std::uint64_t& hash, std::uint32_t value) {
    for (unsigned shift = 0U; shift < 32U; shift += 8U) {
        mix(hash, static_cast<std::uint8_t>((value >> shift) & 0xFFU));
    }
}

struct Mapping {
    int fd = -1;
    void* memory = MAP_FAILED;
    std::size_t length = 0U;

    Mapping() = default;
    Mapping(const Mapping&) = delete;
    Mapping& operator=(const Mapping&) = delete;
    ~Mapping() {
        if (memory != MAP_FAILED) munmap(memory, length);
        if (fd >= 0) close(fd);
    }
};

LoadResult fail(LoadError error, std::size_t index) {
    LoadResult result;
    result.ok = false;
    result.error = error;
    result.archiveIndex = index;
    return result;
}

}  // namespace

LoadResult load(const std::array<std::string, kArchiveCount>& paths) {
    LoadResult result;
    result.ok = true;
    std::uint64_t hash = kFnvOffset;
    for (std::size_t i = 0; i < kArchiveCount; ++i) {
        const std::string& path = paths[i];
        if (path.empty()) return fail(LoadError::MissingFile, i);

        Mapping mapping;
        mapping.fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (mapping.fd < 0) return fail(LoadError::MissingFile, i);

        struct stat info {};
        if (fstat(mapping.fd, &info) != 0 || info.st_size <= 0 ||
            static_cast<std::uint64_t>(info.st_size) > kMaxArchiveBytes) {
            return fail(LoadError::BadArchive, i);
        }
        mapping.length = static_cast<std::size_t>(info.st_size);
        mapping.memory = mmap(nullptr, mapping.length, PROT_READ, MAP_PRIVATE, mapping.fd, 0);
        if (mapping.memory == MAP_FAILED) return fail(LoadError::BadArchive, i);

        const auto* bytes = static_cast<const std::uint8_t*>(mapping.memory);
        std::vector<th06::importcheck::ArchiveEntry> entries;
        if (!th06::importcheck::read_archive_entries(bytes, mapping.length, entries)) {
            return fail(LoadError::BadArchive, i);
        }
        bool hasVersion = false;
        for (const auto& entry : entries) {
            if (entry.name == kVersionEntry) {
                hasVersion = true;
                break;
            }
        }
        if (!hasVersion) return fail(LoadError::MissingVersion, i);

        mix(hash, static_cast<std::uint8_t>(i));
        for (const auto& entry : entries) {
            for (const char c : entry.name) mix(hash, static_cast<std::uint8_t>(c));
            mix(hash, 0U);
            for (const std::uint32_t field : entry.fields) mixU32(hash, field);
        }
        result.data.entriesPerArchive[i] = static_cast<std::uint32_t>(entries.size());
        result.data.totalEntries += entries.size();
        if (i == 4U) {
            for (const auto& entry : entries) {
                if (result.data.stageEntryNames.size() >= kStageNameDisplayLimit) break;
                result.data.stageEntryNames.push_back(entry.name);
            }
        }
    }
    result.data.fingerprint = hash == 0U ? 1U : hash;
    result.ok = true;
    return result;
}

const char* error_message(LoadError error) {
    switch (error) {
        case LoadError::None:
            return "";
        case LoadError::MissingFile:
            return "A required TH06 archive is missing or unreadable.";
        case LoadError::BadArchive:
            return "A TH06 archive failed structural validation.";
        case LoadError::MissingVersion:
            return "A TH06 archive is missing the ver0102.dat entry.";
    }
    return "Unknown data error.";
}

}  // namespace th06::data
