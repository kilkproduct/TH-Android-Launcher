#include "pbg4_validator.hpp"
#include <cassert>
#include <cstdint>
#include <string>
#include <vector>
namespace {
class BitWriter {
public:
    void write(std::uint32_t value, unsigned count) {
        for (unsigned i = count; i > 0U; --i) {
            if (bits_ == 0U) bytes_.push_back(0U);
            if (((value >> (i - 1U)) & 1U) != 0U) bytes_.back() |= static_cast<std::uint8_t>(1U << (7U - bits_));
            bits_ = (bits_ + 1U) & 7U;
        }
    }
    void literal(std::uint8_t value) { write(1U, 1U); write(value, 8U); }
    void backref(std::uint32_t offset, std::uint32_t lengthCode) {
        write(0U, 1U); write(offset, 13U); write(lengthCode, 4U);
    }
    std::vector<std::uint8_t> finish() { write(0U, 1U); write(0U, 13U); return bytes_; }
private:
    std::vector<std::uint8_t> bytes_;
    unsigned bits_ = 0U;
};
std::vector<std::uint8_t> encoded(const std::vector<std::uint8_t>& bytes) {
    BitWriter writer;
    for (const auto value : bytes) writer.literal(value);
    return writer.finish();
}
void put32(std::vector<std::uint8_t>& out, std::uint32_t value) {
    out.push_back(static_cast<std::uint8_t>(value));
    out.push_back(static_cast<std::uint8_t>(value >> 8U));
    out.push_back(static_cast<std::uint8_t>(value >> 16U));
    out.push_back(static_cast<std::uint8_t>(value >> 24U));
}
std::vector<std::uint8_t> validArchive(const std::string& secondName = "thbgm.fmt") {
    BitWriter markerWriter;
    markerWriter.literal('a');
    markerWriter.backref(1U, 0U); // repeat the literal three times from the initialized LZSS dictionary
    const auto marker = markerWriter.finish();
    std::vector<std::uint8_t> fmt(0x68U, 0U);
    const std::string trackName = "BGM01";
    for (std::size_t i = 0; i < trackName.size(); ++i) fmt[i] = static_cast<std::uint8_t>(trackName[i]);
    const auto secondPayload = encoded(fmt);
    const std::uint32_t secondOffset = static_cast<std::uint32_t>(16U + marker.size());
    const std::uint32_t tableOffset = secondOffset + static_cast<std::uint32_t>(secondPayload.size());
    std::vector<std::uint8_t> table;
    const std::string versionName = "th07_0100b.ver";
    table.insert(table.end(), versionName.begin(), versionName.end()); table.push_back(0U);
    put32(table, 16U); put32(table, 4U); put32(table, 0U);
    table.insert(table.end(), secondName.begin(), secondName.end()); table.push_back(0U);
    put32(table, secondOffset); put32(table, 0x68U); put32(table, 0U);
    const auto compressedTable = encoded(table);
    std::vector<std::uint8_t> archive{'P','B','G','4'};
    put32(archive, 2U); put32(archive, tableOffset); put32(archive, static_cast<std::uint32_t>(table.size()));
    archive.insert(archive.end(), marker.begin(), marker.end());
    archive.insert(archive.end(), secondPayload.begin(), secondPayload.end());
    archive.insert(archive.end(), compressedTable.begin(), compressedTable.end());
    return archive;
}
}
int main() {
    // An archive with no thbgm.fmt is still a TH07 archive. The bundled copy of the
    // game has no track table, and requiring one refused a game that plays. A second
    // archive entry is all the validator can legitimately require.
    const auto noMusicTable = validArchive("stg1bgm.dat");
    assert(th07::importcheck::has_supported_game_version(noMusicTable.data(), noMusicTable.size()));
    const auto archive = validArchive();
    assert(th07::importcheck::has_supported_game_version(archive.data(), archive.size()));
    const auto traversal = validArchive("../escape");
    assert(!th07::importcheck::has_supported_game_version(traversal.data(), traversal.size()));
    assert(!th07::importcheck::has_supported_game_version(nullptr, 10U));
    assert(!th07::importcheck::has_supported_game_version(archive.data(), 15U));
    auto bad = archive; bad[0] = 'X';
    assert(!th07::importcheck::has_supported_game_version(bad.data(), bad.size()));
    bad = archive; bad[4] = 0xffU; bad[5] = 0xffU; bad[6] = 0xffU; bad[7] = 0x7fU;
    assert(!th07::importcheck::has_supported_game_version(bad.data(), bad.size()));
    bad = archive; bad[8] = 0xffU; bad[9] = 0xffU; bad[10] = 0xffU; bad[11] = 0x7fU;
    assert(!th07::importcheck::has_supported_game_version(bad.data(), bad.size()));
    bad = archive; bad.back() ^= 0xffU;
    assert(!th07::importcheck::has_supported_game_version(bad.data(), bad.size()));
}
