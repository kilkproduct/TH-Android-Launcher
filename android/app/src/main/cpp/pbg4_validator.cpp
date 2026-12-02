#include "pbg4_validator.hpp"
#include <algorithm>
#include <array>
#include <cstring>
#include <limits>
#include <string_view>
#include <vector>
namespace th07::importcheck {
namespace {
constexpr std::size_t kMaxArchive = 1024U * 1024U * 1024U;
constexpr std::uint32_t kMaxEntries = 100000U;
constexpr std::uint32_t kMaxTable = 64U * 1024U * 1024U;
constexpr std::uint32_t kMaxVersion = 1024U * 1024U;
constexpr std::uint32_t kMaxEntry = 256U * 1024U * 1024U;
constexpr std::uint64_t kMaxExpandedTotal = 4ULL * 1024ULL * 1024ULL * 1024ULL;
constexpr std::size_t kHeaderSize = 16U;
std::uint32_t u32(const std::uint8_t* p) noexcept {
    return static_cast<std::uint32_t>(p[0]) | (static_cast<std::uint32_t>(p[1]) << 8U) |
           (static_cast<std::uint32_t>(p[2]) << 16U) | (static_cast<std::uint32_t>(p[3]) << 24U);
}
class Bits {
public:
    Bits(const std::uint8_t* p, std::size_t n) : p_(p), n_(n) {}
    bool read(unsigned count, std::uint32_t& value) noexcept {
        value = 0;
        for (unsigned i = 0; i < count; ++i) {
            if (byte_ >= n_) return false;
            value = (value << 1U) | ((p_[byte_] >> (7U - bit_)) & 1U);
            if (++bit_ == 8U) { bit_ = 0; ++byte_; }
        }
        return true;
    }
private:
    const std::uint8_t* p_; std::size_t n_; std::size_t byte_ = 0; unsigned bit_ = 0;
};
bool decompress(const std::uint8_t* src, std::size_t srcLen, std::uint8_t* dst,
                std::size_t expected) noexcept {
    Bits bits(src, srcLen);
    std::array<std::uint8_t, 8192> dict{};
    std::size_t out = 0; std::size_t head = 1;
    while (out < expected) {
        std::uint32_t flag = 0;
        if (!bits.read(1U, flag)) return false;
        if (flag != 0U) {
            std::uint32_t value = 0;
            if (!bits.read(8U, value)) return false;
            if (dst != nullptr) dst[out] = static_cast<std::uint8_t>(value);
            ++out;
            dict[head] = static_cast<std::uint8_t>(value); head = (head + 1U) & 8191U;
        } else {
            std::uint32_t offset = 0;
            if (!bits.read(13U, offset) || offset == 0U) return false;
            std::uint32_t length = 0;
            if (!bits.read(4U, length)) return false;
            const std::size_t count = static_cast<std::size_t>(length) + 3U;
            if (count > expected - out) return false;
            for (std::size_t i = 0; i < count; ++i) {
                const std::uint8_t value = dict[(static_cast<std::size_t>(offset) + i) & 8191U];
                if (dst != nullptr) dst[out] = value;
                ++out; dict[head] = value; head = (head + 1U) & 8191U;
            }
        }
    }
    // Decoder must encounter the zero-offset terminator after the exact advertised output.
    std::uint32_t flag = 0, offset = 0;
    return bits.read(1U, flag) && flag == 0U && bits.read(13U, offset) && offset == 0U;
}
struct Entry { std::string_view name; std::uint32_t offset; std::uint32_t size; };
bool safe_name(std::string_view name) noexcept {
    if (name.empty() || name.size() > 1024U || name.front() == '/' || name.back() == '/' ||
        name.front() == '\\') return false;
    std::size_t start = 0;
    while (start < name.size()) {
        const std::size_t end = name.find('/', start);
        const std::size_t stop = end == std::string_view::npos ? name.size() : end;
        const std::string_view component = name.substr(start, stop - start);
        if (component.empty() || component == "." || component == "..") return false;
        for (char c : component) if (c == '\\' || c == ':' || c < 0x20) return false;
        if (end == std::string_view::npos) break;
        start = end + 1U;
    }
    return true;
}
bool valid_bgm_format(const std::uint8_t* source, std::size_t compressedSize, std::uint32_t expandedSize) noexcept {
    if (expandedSize < 0x68U || expandedSize > 64U * 1024U || expandedSize % 0x34U != 0U) return false;
    std::vector<std::uint8_t> data;
    try { data.resize(expandedSize); } catch (...) { return false; }
    if (!decompress(source, compressedSize, data.data(), data.size())) return false;
    const std::size_t records = data.size() / 0x34U;
    for (std::size_t i = 0; i < records; ++i) {
        const std::uint8_t* record = data.data() + i * 0x34U;
        if (record[0] == 0U) return i > 0U;
        if (std::memchr(record, 0, 16U) == nullptr) return false;
    }
    return false;
}
}
bool has_supported_game_version(const std::uint8_t* b, std::size_t n) noexcept {
    if (b == nullptr || n < kHeaderSize || n > kMaxArchive || std::memcmp(b, "PBG4", 4) != 0) return false;
    const std::uint32_t count = u32(b + 4), tableOffset = u32(b + 8), tableSize = u32(b + 12);
    if (count == 0U || count > kMaxEntries || tableOffset < kHeaderSize || tableOffset >= n ||
        tableSize == 0U || tableSize > kMaxTable) return false;
    std::vector<std::uint8_t> table;
    try { table.resize(tableSize); } catch (...) { return false; }
    if (!decompress(b + tableOffset, n - tableOffset, table.data(), table.size())) return false;
    std::vector<Entry> entries;
    try { entries.reserve(count); } catch (...) { return false; }
    std::size_t pos = 0;
    std::uint32_t previousOffset = 0;
    std::uint64_t expandedTotal = 0;
    bool found = false;
    for (std::uint32_t i = 0; i < count; ++i) {
        if (pos >= table.size()) return false;
        const std::size_t start = pos;
        while (pos < table.size() && table[pos] != 0U) ++pos;
        if (pos == table.size()) return false;
        const std::string_view name(reinterpret_cast<const char*>(table.data() + start), pos - start);
        ++pos;
        if (!safe_name(name) || table.size() - pos < 12U) return false;
        const std::uint32_t offset = u32(table.data() + pos);
        const std::uint32_t unpacked = u32(table.data() + pos + 4U);
        pos += 12U; // offset, decompressed size, game-specific field
        if (offset < kHeaderSize || offset <= previousOffset || offset > tableOffset || unpacked == 0U ||
            unpacked > kMaxEntry) return false;
        expandedTotal += unpacked;
        if (expandedTotal > kMaxExpandedTotal) return false;
        previousOffset = offset;
        entries.push_back({name, offset, unpacked});
        if (name == "th07_0100b.ver") {
            if (unpacked > kMaxVersion) return false;
            found = true;
        }
        if (name == "thbgm.fmt") {
            if (unpacked < 0x68U || unpacked > 64U * 1024U || unpacked % 0x34U != 0U) return false;
        }
    }
    // thbgm.fmt is validated when it is there, but it is not required. The copy of the
    // game that ships without a track table has no such entry, and refusing it made a
    // game that plays (silently) look like a corrupt archive.
    if (pos != table.size() || !found || entries.back().offset >= tableOffset) return false;
    // Validate all data ranges using the next entry offset (the archive has no explicit final-size field).
    for (std::size_t i = 0; i < entries.size(); ++i) {
        const std::uint32_t end = (i + 1U < entries.size()) ? entries[i + 1U].offset : tableOffset;
        if (end <= entries[i].offset || end > tableOffset) return false;
        if (entries[i].name == "th07_0100b.ver" && end - entries[i].offset > kMaxVersion + 65536U) return false;
        // Validate each compressed payload against its advertised output length without allocating that output.
        if (!decompress(b + entries[i].offset, end - entries[i].offset, nullptr, entries[i].size)) return false;
        if (entries[i].name == "thbgm.fmt" &&
            !valid_bgm_format(b + entries[i].offset, end - entries[i].offset, entries[i].size)) return false;
    }
    return true;
}
}
