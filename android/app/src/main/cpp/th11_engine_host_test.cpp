// Host C++17 integration test linking directly against the real upstream TH11
// archive/codec implementation (`th11-upstream/game/Archive.cpp`, `Lzss.cpp`,
// `ResourceCrypt.cpp`, `GameResources.cpp`) and `th11_archive_validator.cpp`.
//
// Encodes synthetic THA1 archives using `th11::Lzss::encode` and
// `th11::encrypt_resource` across varying entry counts and byte alignments,
// then verifies BOTH `th11::importcheck::is_valid_tha1_content` AND
// `th11::GameResources::open_archive` + `read(...)` agree on every archive.
#include "th11_archive_validator.hpp"
#include "game/Archive.hpp"
#include "game/Lzss.hpp"
#include "game/ResourceCrypt.hpp"

#include <cassert>
#include <cstdint>
#include <string>
#include <utility>
#include <vector>

namespace {

void append_le32(std::vector<std::uint8_t>& out, std::uint32_t v) {
    out.push_back(static_cast<std::uint8_t>(v & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 8u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 16u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 24u) & 0xffu));
}

std::vector<std::uint8_t> build_real_th11_archive(
    const std::vector<std::pair<std::string, std::vector<std::uint8_t>>>& files) {
    constexpr th11::CryptParams ciphers[8] = {
        {27, 55, 64, 10240},
        {81, 233, 64, 12288},
        {193, 81, 128, 12800},
        {3, 25, 1024, 30720},
        {171, 205, 512, 10240},
        {18, 52, 128, 12800},
        {53, 151, 128, 10240},
        {153, 55, 1024, 8192},
    };

    std::vector<std::uint8_t> payloads;
    std::vector<std::uint8_t> index;
    std::uint32_t current_offset = 16u;
    th11::Lzss lzss;

    for (const auto& [name, content] : files) {
        std::uint8_t sum = 0u;
        for (unsigned char c : name) {
            sum = static_cast<std::uint8_t>(sum + c);
        }
        const std::uint32_t slot = sum & 7u;

        std::vector<std::uint8_t> compressed = lzss.encode(content.data(), static_cast<th11::u32>(content.size()));
        const std::vector<std::uint8_t>& body = (compressed.size() < content.size()) ? compressed : content;
        std::vector<std::uint8_t> encrypted(body.size());
        const bool ok = th11::resource_crypt(
            body.data(),
            encrypted.data(),
            static_cast<th11::u32>(body.size()),
            ciphers[slot],
            true);
        assert(ok);

        for (char c : name) {
            index.push_back(static_cast<std::uint8_t>(c));
        }
        index.push_back(0u);
        while ((index.size() & 3u) != 0u) {
            index.push_back(0u);
        }
        append_le32(index, current_offset);
        append_le32(index, static_cast<std::uint32_t>(content.size()));
        append_le32(index, 0u);

        payloads.insert(payloads.end(), encrypted.begin(), encrypted.end());
        current_offset += static_cast<std::uint32_t>(encrypted.size());
    }

    std::vector<std::uint8_t> packed_index = lzss.encode(index.data(), static_cast<th11::u32>(index.size()));
    std::vector<std::uint8_t> encrypted_index(packed_index.size());
    const bool idx_ok = th11::resource_crypt(
        packed_index.data(),
        encrypted_index.data(),
        static_cast<th11::u32>(packed_index.size()),
        th11::CryptParams{0x3eu, 0x9bu, 128u, static_cast<th11::u32>(packed_index.size())},
        true);
    assert(idx_ok);

    std::vector<std::uint8_t> plain_header;
    append_le32(plain_header, 0x31414854u); // "THA1"
    append_le32(plain_header, static_cast<std::uint32_t>(index.size()) + 123456789u);
    append_le32(plain_header, static_cast<std::uint32_t>(encrypted_index.size()) + 987654321u);
    append_le32(plain_header, static_cast<std::uint32_t>(files.size()) + 135792468u);

    std::vector<std::uint8_t> encrypted_header(16u);
    const bool hdr_ok = th11::resource_crypt(
        plain_header.data(),
        encrypted_header.data(),
        16u,
        th11::CryptParams{0x1bu, 0x37u, 16u, 16u},
        true);
    assert(hdr_ok);

    std::vector<std::uint8_t> archive;
    archive.insert(archive.end(), encrypted_header.begin(), encrypted_header.end());
    archive.insert(archive.end(), payloads.begin(), payloads.end());
    archive.insert(archive.end(), encrypted_index.begin(), encrypted_index.end());
    return archive;
}

} // namespace

int main() {
    // Exercise 24 distinct index lengths & entry name cipher slots through BOTH
    // our validator and the real upstream th11::GameResources archive reader.
    for (int extra = 0; extra < 24; ++extra) {
        std::vector<std::pair<std::string, std::vector<std::uint8_t>>> files = {
            {"th11_100a.ver", {'1', '.', '0', '0', 'a'}},
            {"thbgm.fmt", {0x54, 0x48, 0x31, 0x31, 0x00, 0x01, 0x02, 0x03}},
            {"front.anm", {0x10, 0x20, 0x30, 0x40, 0x50, 0x60}},
            {"title.anm", {0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff}},
            {"title_v.anm", {0x01, 0x01, 0x02, 0x03, 0x05, 0x08}},
            {"pl00a.sht", {0xde, 0xad, 0xbe, 0xef, 0x11, 0x22, 0x33, 0x44}},
            {"default.ecl", {'S', 'C', 'P', 'T', 1, 2, 3, 4, 5, 6, 7, 8}},
        };
        for (int i = 0; i < extra; ++i) {
            std::string name = "extra_entry_" + std::to_string(i) + "_" + std::string(static_cast<std::size_t>(i % 4), 'x') + ".dat";
            std::vector<std::uint8_t> data(static_cast<std::size_t>(16 + i * 7), static_cast<std::uint8_t>(i * 13));
            files.emplace_back(std::move(name), std::move(data));
        }

        const auto archive = build_real_th11_archive(files);
        assert(th11::importcheck::is_valid_tha1_content(archive.data(), archive.size()));

        th11::Archive reader;
        assert(reader.open(archive.data(), static_cast<th11::u32>(archive.size())));
        assert(reader.entries.size() == files.size());

        for (std::size_t idx = 0; idx < files.size(); ++idx) {
            assert(reader.entries[idx].name == files[idx].first);
            std::vector<th11::u8> actual;
            assert(reader.read(static_cast<th11::u32>(idx), actual));
            assert(actual == files[idx].second);
        }
    }

    return 0;
}
