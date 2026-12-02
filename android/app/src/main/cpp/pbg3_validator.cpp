#include "pbg3_validator.hpp"
#include <array>
#include <string>

namespace th06::importcheck {
namespace {
class Bits {
public:
    Bits(const std::uint8_t* bytes, std::size_t length) : bytes_(bytes), length_(length) {}
    bool bit(bool& out) {
        if (bit_ >= length_ * 8U) return false;
        const auto byte = bytes_[bit_ / 8U];
        out = (byte & static_cast<std::uint8_t>(0x80U >> (bit_ % 8U))) != 0;
        ++bit_;
        return true;
    }
    bool integer(unsigned n, std::uint32_t& out) {
        out = 0;
        for (unsigned i = 0; i < n; ++i) { bool b{}; if (!bit(b)) return false; out = static_cast<std::uint32_t>((out << 1U) | (b ? 1U : 0U)); }
        return true;
    }
    bool varint(std::uint32_t& out) {
        bool a{}, b{}; if (!bit(a) || !bit(b)) return false;
        const unsigned tag = (a ? 2U : 0U) | (b ? 1U : 0U);
        const unsigned count = std::array<unsigned,4>{8U,16U,24U,32U}[tag];
        return integer(count, out);
    }
    bool align_byte() { bit_ = (bit_ + 7U) & ~std::size_t{7U}; return bit_ <= length_ * 8U; }
    bool byte(std::uint8_t& out) { std::uint32_t v{}; if (!integer(8U,v)) return false; out=static_cast<std::uint8_t>(v); return true; }
    bool seek(std::size_t byte_offset) { if (byte_offset >= length_) return false; bit_=byte_offset*8U; return true; }
private:
    const std::uint8_t* bytes_; std::size_t length_; std::size_t bit_{0};
};
}

bool read_archive_entries(const std::uint8_t* data, std::size_t size,
                          std::vector<ArchiveEntry>& out) {
    out.clear();
    constexpr std::size_t kMaxEntries = 100000U;
    if (data == nullptr || size < 8U || size > 512U * 1024U * 1024U) return false;
    Bits bits(data,size);
    std::uint32_t magic{};
    for (unsigned i=0; i<4U; ++i) { std::uint32_t b{}; if (!bits.integer(8U,b)) return false; magic |= b << (i*8U); }
    if (magic != 0x33474250U) return false;
    std::uint32_t count{}, table{};
    if (!bits.varint(count) || !bits.varint(table) || count == 0U || count > kMaxEntries || table >= size) return false;
    if (!bits.align_byte() || !bits.seek(table)) return false;
    std::uint32_t previous=0;
    for (std::uint32_t i=0; i<count; ++i) {
        ArchiveEntry entry;
        for (auto& field : entry.fields) if (!bits.varint(field)) { out.clear(); return false; }
        const auto data_offset=entry.fields[3];
        if (data_offset >= table || (i != 0U && data_offset < previous)) { out.clear(); return false; }
        previous=data_offset;
        bool terminated=false;
        for (std::size_t j=0; j<256U; ++j) {
            std::uint8_t c{};
            if (!bits.byte(c)) { out.clear(); return false; }
            if (c == 0U) { terminated=true; break; }
            entry.name.push_back(static_cast<char>(c));
        }
        if (!terminated) { out.clear(); return false; }
        out.push_back(std::move(entry));
    }
    return true;
}

bool has_game_version_archive(const std::uint8_t* data, std::size_t size, std::string_view version_entry) {
    if (version_entry.empty()) return false;
    std::vector<ArchiveEntry> entries;
    if (!read_archive_entries(data, size, entries)) return false;
    for (const ArchiveEntry& entry : entries) {
        if (entry.name == version_entry) return true;
    }
    return false;
}
}
