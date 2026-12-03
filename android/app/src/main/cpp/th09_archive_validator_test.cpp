#include "th09_archive_validator.hpp"

#include <algorithm>
#include <cassert>
#include <cstdint>
#include <string>
#include <vector>

namespace {

struct CipherKey {
    std::uint8_t key;
    std::uint8_t step;
    std::size_t block;
    std::size_t limit;
};

constexpr CipherKey kHeaderKey{0x1bu, 0x37u, 0x0cu, 0x400u};
constexpr CipherKey kTableKey{0x3eu, 0x9bu, 0x80u, 0x400u};

void append_le32(std::vector<std::uint8_t>& out, std::uint32_t value) {
    out.push_back(static_cast<std::uint8_t>(value & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 8u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 16u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 24u) & 0xffu));
}

std::vector<std::uint8_t> block_encrypt(
    const std::vector<std::uint8_t>& plain,
    const CipherKey& k) {
    const std::size_t len = plain.size();
    std::vector<std::uint8_t> out = plain;
    const std::size_t rem = len % k.block;
    const std::size_t tail = ((rem < (k.block / 4u)) ? rem : 0u) + (len & 1u);
    std::size_t left = (len > tail) ? (len - tail) : 0u;
    std::size_t budget = k.limit;
    std::uint8_t key = k.key;
    std::size_t pos = 0u;

    while (left > 0u && budget > 0u) {
        const std::size_t b = std::min(left, k.block);
        std::size_t s = pos;
        for (std::size_t half = 0u; half < 2u; ++half) {
            std::size_t d = pos + b - 1u - half;
            const std::size_t n = (half == 0u) ? ((b + 1u) / 2u) : (b / 2u);
            for (std::size_t i = 0u; i < n; ++i) {
                out[s] = static_cast<std::uint8_t>(plain[d] ^ key);
                key = static_cast<std::uint8_t>(key + k.step);
                ++s;
                if (d >= 2u) {
                    d -= 2u;
                }
            }
        }
        pos += b;
        left -= b;
        budget = (budget > k.block) ? (budget - k.block) : 0u;
    }
    return out;
}

std::vector<std::uint8_t> lzss_encode_literals(const std::vector<std::uint8_t>& raw) {
    std::vector<std::uint8_t> out;
    std::uint8_t cur = 0u;
    std::uint8_t mask = 0x80u;
    auto push_bit = [&](std::uint32_t bit) {
        if (bit != 0u) {
            cur |= mask;
        }
        mask >>= 1u;
        if (mask == 0u) {
            out.push_back(cur);
            cur = 0u;
            mask = 0x80u;
        }
    };
    for (std::uint8_t byte : raw) {
        push_bit(1u);
        for (int shift = 7; shift >= 0; --shift) {
            push_bit((byte >> shift) & 1u);
        }
    }
    // Terminator: 0 bit followed by 13 zero bits.
    for (int i = 0; i < 14; ++i) {
        push_bit(0u);
    }
    if (mask != 0x80u) {
        out.push_back(cur);
    }
    return out;
}

std::vector<std::uint8_t> build_synthetic_pbgz(const std::vector<std::string>& names) {
    std::vector<std::uint8_t> payload(64u, 0x5au);
    const std::uint32_t table_off = 16u + static_cast<std::uint32_t>(payload.size());

    std::vector<std::uint8_t> raw_table;
    std::uint32_t offset = 16u;
    for (const auto& name : names) {
        raw_table.insert(raw_table.end(), name.begin(), name.end());
        raw_table.push_back(0u);
        append_le32(raw_table, offset);
        append_le32(raw_table, 4u);
        append_le32(raw_table, 0u);
        offset += 4u;
    }

    const std::vector<std::uint8_t> compressed = lzss_encode_literals(raw_table);
    const std::vector<std::uint8_t> enc_table = block_encrypt(compressed, kTableKey);

    std::vector<std::uint8_t> hdr_plain;
    append_le32(hdr_plain, static_cast<std::uint32_t>(names.size()) + 123456u);
    append_le32(hdr_plain, table_off + 345678u);
    append_le32(hdr_plain, static_cast<std::uint32_t>(raw_table.size()) + 567891u);
    const std::vector<std::uint8_t> enc_hdr = block_encrypt(hdr_plain, kHeaderKey);

    std::vector<std::uint8_t> archive{'P', 'B', 'G', 'Z'};
    archive.insert(archive.end(), enc_hdr.begin(), enc_hdr.end());
    archive.insert(archive.end(), payload.begin(), payload.end());
    archive.insert(archive.end(), enc_table.begin(), enc_table.end());
    return archive;
}

} // namespace

int main() {
    // Valid synthetic TH09 archive with thbgm.fmt and title01.anm.
    const auto valid_th09 = build_synthetic_pbgz({"thbgm.fmt", "title01.anm", "ascii.anm"});
    assert(th09::importcheck::is_valid_pbgz_content(valid_th09.data(), valid_th09.size()));

    // Valid synthetic TH09 archive matched via pl15.sht (16th PoFV character).
    const auto valid_th09_pl15 = build_synthetic_pbgz({"thbgm.fmt", "pl15.sht"});
    assert(th09::importcheck::is_valid_pbgz_content(valid_th09_pl15.data(), valid_th09_pl15.size()));

    // Rejects a TH08 archive (contains th08_0100d.ver, lacks TH09 markers).
    const auto th08_archive = build_synthetic_pbgz({"th08_0100d.ver", "thbgm.fmt"});
    assert(!th09::importcheck::is_valid_pbgz_content(th08_archive.data(), th08_archive.size()));

    // Rejects a corrupt/truncated archive or wrong magic.
    assert(!th09::importcheck::is_valid_pbgz_content(valid_th09.data(), 12u));
    auto bad_magic = valid_th09;
    bad_magic[0] = 'X';
    assert(!th09::importcheck::is_valid_pbgz_content(bad_magic.data(), bad_magic.size()));

    // Valid synthetic ZWAV header for thbgm.dat.
    const std::uint8_t valid_zwav[16]{'Z', 'W', 'A', 'V', 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    assert(th09::importcheck::is_valid_bgm_header(valid_zwav, sizeof(valid_zwav), 1024u));
    assert(!th09::importcheck::is_valid_bgm_header(valid_zwav, sizeof(valid_zwav), 16u));

    const std::uint8_t bad_zwav[16]{'R', 'I', 'F', 'F', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    assert(!th09::importcheck::is_valid_bgm_header(bad_zwav, sizeof(bad_zwav), 1024u));
    return 0;
}
