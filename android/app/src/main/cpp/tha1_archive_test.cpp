#include "tha1_archive.hpp"

#include <algorithm>
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace {

struct CipherKey {
    std::uint8_t key;
    std::uint8_t step;
    std::size_t block;
    std::size_t limit;
};

constexpr CipherKey kHeaderCipher{0x1bu, 0x37u, 16u, 16u};
constexpr CipherKey kTh13Ciphers[8] = {
    {0x1bu, 0x73u, 0x100u, 0x3800u},
    {0x12u, 0x43u, 0x200u, 0x3e00u},
    {0x35u, 0x79u, 0x400u, 0x3c00u},
    {0x03u, 0x91u, 0x80u, 0x6400u},
    {0xabu, 0xdcu, 0x80u, 0x6e00u},
    {0x51u, 0x9eu, 0x100u, 0x4000u},
    {0xc1u, 0x15u, 0x400u, 0x2c00u},
    {0x99u, 0x7du, 0x80u, 0x4400u},
};
constexpr CipherKey kTh14Ciphers[8] = {
    {0x1bu, 0x73u, 0x100u, 0x3800u},
    {0x12u, 0x43u, 0x200u, 0x3e00u},
    {0x35u, 0x79u, 0x400u, 0x3c00u},
    {0x03u, 0x91u, 0x80u, 0x6400u},
    {0xabu, 0xdcu, 0x80u, 0x7000u},
    {0x51u, 0x9eu, 0x100u, 0x4000u},
    {0xc1u, 0x15u, 0x400u, 0x2c00u},
    {0x99u, 0x7du, 0x80u, 0x4400u},
};

void write_le32(std::vector<std::uint8_t>& out, std::uint32_t v) {
    out.push_back(static_cast<std::uint8_t>(v & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 8u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 16u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 24u) & 0xffu));
}

std::vector<std::uint8_t> block_encrypt(
    const std::vector<std::uint8_t>& src,
    const CipherKey& cipher) {
    const std::size_t length = src.size();
    std::vector<std::uint8_t> out = src;
    const std::size_t remainder = length % cipher.block;
    const std::size_t odd_tail = length & 1u;
    const std::size_t short_tail = (remainder < (cipher.block / 4u)) ? remainder : 0u;
    const std::size_t skip = odd_tail + short_tail;
    std::size_t remaining = (length > skip) ? (length - skip) : 0u;
    std::size_t limit = cipher.limit;
    std::size_t block = cipher.block;
    std::uint8_t key = cipher.key;
    std::size_t offset = 0u;

    while (remaining > 0u && limit > 0u) {
        if (block > remaining) block = remaining;
        std::size_t sequential = offset;
        for (std::size_t lane = 0u; lane < 2u; ++lane) {
            for (std::size_t step_idx = 0u; step_idx < (block - lane + 1u) / 2u; ++step_idx) {
                const std::size_t index = block - 1u - lane - (step_idx * 2u);
                out[sequential] = static_cast<std::uint8_t>(src[offset + index] ^ key);
                key = static_cast<std::uint8_t>(key + cipher.step);
                ++sequential;
            }
        }
        offset += block;
        remaining -= block;
        limit = (limit > block) ? (limit - block) : 0u;
    }
    return out;
}

// LZSS encoder for repeated runs (tests both literal and back-reference decoding).
std::vector<std::uint8_t> lzss_encode_repeated(std::uint8_t byte, std::size_t count) {
    std::vector<std::uint8_t> out;
    std::uint8_t cur = 0;
    int bits = 0;
    auto push_bit = [&](std::uint32_t b) {
        cur = static_cast<std::uint8_t>((static_cast<std::uint32_t>(cur) << 1u) | (b & 1u));
        if (++bits == 8) {
            out.push_back(cur);
            cur = 0;
            bits = 0;
        }
    };
    auto push_bits = [&](std::uint32_t v, int n) {
        for (int i = n - 1; i >= 0; --i) push_bit((v >> i) & 1u);
    };
    if (count > 0u) {
        // First literal goes into dict[1].
        push_bit(1u);
        push_bits(byte, 8);
        std::size_t emitted = 1u;
        while (emitted < count) {
            const std::size_t run = std::min<std::size_t>(18u, count - emitted);
            if (run >= 3u) {
                push_bit(0u);
                push_bits(1u, 13); // offset 1 = dict[1]
                push_bits(static_cast<std::uint32_t>(run - 3u), 4);
                emitted += run;
            } else {
                push_bit(1u);
                push_bits(byte, 8);
                ++emitted;
            }
        }
    }
    push_bits(0u, 14);
    if (bits > 0) {
        cur = static_cast<std::uint8_t>(cur << (8 - bits));
        out.push_back(cur);
    }
    return out;
}
std::vector<std::uint8_t> lzss_encode_literals(const std::vector<std::uint8_t>& raw) {
    std::vector<std::uint8_t> out;
    std::uint8_t cur = 0;
    int bits = 0;
    auto push_bit = [&](std::uint32_t b) {
        cur = static_cast<std::uint8_t>((static_cast<std::uint32_t>(cur) << 1u) | (b & 1u));
        if (++bits == 8) {
            out.push_back(cur);
            cur = 0;
            bits = 0;
        }
    };
    for (std::uint8_t byte : raw) {
        push_bit(1u);
        for (int i = 7; i >= 0; --i) {
            push_bit((static_cast<std::uint32_t>(byte) >> i) & 1u);
        }
    }
    for (int i = 0; i < 14; ++i) push_bit(0u);
    if (bits > 0) {
        cur = static_cast<std::uint8_t>(cur << (8 - bits));
        out.push_back(cur);
    }
    return out;
}

struct SynthEntry {
    std::string name;
    std::vector<std::uint8_t> payload;
    bool compress = false;
};

std::vector<std::uint8_t> build_tha1(int game_number, const std::vector<SynthEntry>& items) {
    std::vector<std::uint8_t> body;
    std::vector<std::uint8_t> dir_raw;
    const CipherKey* table = (game_number == 13) ? kTh13Ciphers : kTh14Ciphers;

    for (const auto& item : items) {
        const auto offset = static_cast<std::uint32_t>(16u + body.size());
        std::vector<std::uint8_t> stored =
            item.compress ? lzss_encode_repeated(item.payload[0], item.payload.size()) : item.payload;
        std::uint8_t sum = 0;
        for (char c : item.name) {
            sum = static_cast<std::uint8_t>(sum + static_cast<std::uint8_t>(static_cast<unsigned char>(c)));
        }
        const auto enc = block_encrypt(stored, table[sum & 7u]);
        body.insert(body.end(), enc.begin(), enc.end());

        for (char c : item.name) dir_raw.push_back(static_cast<std::uint8_t>(c));
        dir_raw.push_back(0u);
        while ((dir_raw.size() & 3u) != 0u) dir_raw.push_back(0u);
        write_le32(dir_raw, offset);
        write_le32(dir_raw, static_cast<std::uint32_t>(item.payload.size()));
        write_le32(dir_raw, 0u);
    }

    const auto packed_dir = lzss_encode_literals(dir_raw);
    const CipherKey dir_cipher{0x3eu, 0x9bu, 128u, packed_dir.size()};
    const auto enc_dir = block_encrypt(packed_dir, dir_cipher);

    std::vector<std::uint8_t> hdr_raw;
    write_le32(hdr_raw, 0x31414854u);
    write_le32(hdr_raw, static_cast<std::uint32_t>(dir_raw.size()) + 123456789u);
    write_le32(hdr_raw, static_cast<std::uint32_t>(enc_dir.size()) + 987654321u);
    write_le32(hdr_raw, static_cast<std::uint32_t>(items.size()) + 135792468u);
    const auto enc_hdr = block_encrypt(hdr_raw, kHeaderCipher);

    std::vector<std::uint8_t> archive;
    archive.insert(archive.end(), enc_hdr.begin(), enc_hdr.end());
    archive.insert(archive.end(), body.begin(), body.end());
    archive.insert(archive.end(), enc_dir.begin(), enc_dir.end());
    return archive;
}

} // namespace

int main() {
    const std::vector<std::uint8_t> fmt_payload = {'T', 'H', '1', '3', '_', '0', '1', '.', 'w', 'a', 'v', 0};
    const std::vector<std::uint8_t> anm_payload(256u, 0x5au);

    const auto th13 = build_tha1(13, {
        {"th13_100c.ver", {'v', '1'}, false},
        {"thbgm.fmt", fmt_payload, false},
        {"title.anm", anm_payload, true},
        {"astral.anm", {1, 2, 3, 4}, false},
    });
    assert(touhou::tha1::is_valid_content_archive(th13.data(), th13.size(), 13));
    assert(!touhou::tha1::is_valid_content_archive(th13.data(), th13.size(), 14));
    assert(!touhou::tha1::is_valid_content_archive(th13.data(), th13.size(), 16));

    const auto th14 = build_tha1(14, {
        {"th14_100b.ver", {'v', '1'}, false},
        {"thbgm.fmt", fmt_payload, false},
        {"title.anm", anm_payload, false},
    });
    assert(touhou::tha1::is_valid_content_archive(th14.data(), th14.size(), 14));
    assert(!touhou::tha1::is_valid_content_archive(th14.data(), th14.size(), 13));

    // Verify streaming ArchiveReader round-trip for TH13 (both raw and LZSS entries).
    const std::string tmp_path = "/tmp/tha1_test_th13.dat";
    {
        std::FILE* f = std::fopen(tmp_path.c_str(), "wb");
        assert(f != nullptr);
        assert(std::fwrite(th13.data(), 1u, th13.size(), f) == th13.size());
        std::fclose(f);
    }
    touhou::tha1::ArchiveReader reader;
    assert(reader.open(tmp_path, 13));
    std::vector<std::uint8_t> read_back;
    assert(reader.read_entry("thbgm.fmt", read_back));
    assert(read_back == fmt_payload);
    assert(reader.read_entry("TITLE.ANM", read_back));
    assert(read_back == anm_payload);
    assert(!reader.read_entry("missing.anm", read_back));
    reader.close();
    std::remove(tmp_path.c_str());

    // Verify ZWAV BGM header check.
    const std::uint8_t good_bgm[16] = {'Z', 'W', 'A', 'V', 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    const std::uint8_t bad_bgm[16] = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    assert(touhou::tha1::is_valid_bgm_header(good_bgm, sizeof(good_bgm), 1024u));
    assert(!touhou::tha1::is_valid_bgm_header(good_bgm, sizeof(good_bgm), 16u));
    assert(!touhou::tha1::is_valid_bgm_header(bad_bgm, sizeof(bad_bgm), 1024u));
    assert(!touhou::tha1::is_valid_content_archive(bad_bgm, sizeof(bad_bgm), 13));

    // Adversarial boundary & cross-game checks (TH15..TH20 + malformed inputs).
    assert(!touhou::tha1::is_valid_content_archive(nullptr, 0u, 13));
    assert(!touhou::tha1::is_valid_content_archive(th13.data(), 15u, 13));
    assert(!touhou::tha1::is_valid_content_archive(th13.data(), th13.size() - 1u, 13));
    assert(!touhou::tha1::is_valid_bgm_header(nullptr, 16u, 1024u));
    assert(!touhou::tha1::is_valid_bgm_header(good_bgm, 15u, 1024u));

    // Corrupt packed directory bytes so LZSS decompression fails cleanly.
    auto bad_dir = th14;
    for (std::size_t i = bad_dir.size() - 8u; i < bad_dir.size(); ++i) {
        bad_dir[i] ^= 0xffu;
    }
    assert(!touhou::tha1::is_valid_content_archive(bad_dir.data(), bad_dir.size(), 14));

    // Verify TH15, TH16, TH17, TH19, TH20 version-stamped archives accept only their own title.
    for (int game : {15, 16, 17, 19, 20}) {
        const std::string ver = "th" + std::to_string(game) + "_100a.ver";
        const auto arc = build_tha1(game, {
            {ver, {'v', '1'}, false},
            {"thbgm.fmt", fmt_payload, false},
            {"title.anm", anm_payload, false},
        });
        assert(touhou::tha1::is_valid_content_archive(arc.data(), arc.size(), game));
        const int other = (game == 20) ? 19 : 20;
        assert(!touhou::tha1::is_valid_content_archive(arc.data(), arc.size(), other));
    }

    // Reject impossible entry count in header (> kMaxEntryCount).
    {
        std::vector<std::uint8_t> hdr_raw;
        write_le32(hdr_raw, 0x31414854u);
        write_le32(hdr_raw, 64u + 123456789u);
        write_le32(hdr_raw, 16u + 987654321u);
        write_le32(hdr_raw, 500000u + 135792468u);
        auto enc_hdr = block_encrypt(hdr_raw, kHeaderCipher);
        enc_hdr.resize(64u, 0u);
        assert(!touhou::tha1::is_valid_content_archive(enc_hdr.data(), enc_hdr.size(), 15));
    }

    return 0;
}
