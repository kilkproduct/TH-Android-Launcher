#pragma once
// Synthetic PBG3 index fixtures shared by host tests. Everything here is
// bounded, bit-exact test data authored for this repository; no original game
// content is used or needed.
#include <cstdint>
#include <string_view>
#include <utility>
#include <vector>

namespace th06::testfixture {

class BitWriter {
public:
    void bit(bool value) { bits_.push_back(value ? 1U : 0U); }
    void integer(unsigned width, std::uint32_t value) {
        for (unsigned i = width; i > 0U; --i) bit(((value >> (i - 1U)) & 1U) != 0U);
    }
    void varint(std::uint32_t value) {
        unsigned tag = 0U, width = 8U;
        if (value >= (1U << 8U)) { tag = 1U; width = 16U; }
        if (value >= (1U << 16U)) { tag = 2U; width = 24U; }
        if (value >= (1U << 24U)) { tag = 3U; width = 32U; }
        bit((tag & 2U) != 0U); bit((tag & 1U) != 0U); integer(width, value);
    }
    void byte(std::uint8_t value) { integer(8U, value); }
    void pad_to_byte() { while (bits_.size() % 8U) bit(false); }
    std::vector<std::uint8_t> bytes() const {
        std::vector<std::uint8_t> out((bits_.size() + 7U) / 8U, 0U);
        for (std::size_t i = 0; i < bits_.size(); ++i) {
            if (bits_[i]) out[i / 8U] |= static_cast<std::uint8_t>(0x80U >> (i % 8U));
        }
        return out;
    }

private:
    std::vector<unsigned> bits_;
};

inline void write_entry(BitWriter& writer, std::uint32_t offset, std::string_view name) {
    writer.varint(0U); writer.varint(0U); writer.varint(0U); writer.varint(offset); writer.varint(0U);
    for (const char c : name) writer.byte(static_cast<std::uint8_t>(c));
    writer.byte(0U);
}

// Builds a PBG3 archive whose index starts at byte 16 with the given
// (data offset, name) entries in file order. Entries are bit-packed with no
// inter-entry padding, matching the production parser.
inline std::vector<std::uint8_t> make_archive(
    const std::vector<std::pair<std::uint32_t, std::string_view>>& entries) {
    BitWriter writer;
    writer.byte('P'); writer.byte('B'); writer.byte('G'); writer.byte('3');
    writer.varint(static_cast<std::uint32_t>(entries.size())); writer.varint(16U);
    writer.pad_to_byte();
    while (writer.bytes().size() < 16U) writer.byte(0U);
    for (const auto& entry : entries) write_entry(writer, entry.first, entry.second);
    return writer.bytes();
}

inline std::vector<std::uint8_t> make_valid_archive() {
    return make_archive({{8U, "ver0102.dat"}});
}

// Two-entry archive: data offsets 4 and 8 both sit before the table at 16.
inline std::vector<std::uint8_t> make_two_entry_archive() {
    return make_archive({{4U, "ver0102.dat"}, {8U, "stage01.ecl"}});
}

// Two entries whose data offsets decrease instead of advancing.
inline std::vector<std::uint8_t> make_non_monotonic_archive() {
    return make_archive({{8U, "first.dat"}, {4U, "second.dat"}});
}

}  // namespace th06::testfixture
