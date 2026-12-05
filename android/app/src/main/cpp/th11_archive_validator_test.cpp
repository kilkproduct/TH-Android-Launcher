#include "th11_archive_validator.hpp"

#include <cassert>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace {

void append_le32(std::vector<std::uint8_t>& out, std::uint32_t value) {
    out.push_back(static_cast<std::uint8_t>(value & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 8u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 16u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 24u) & 0xffu));
}

std::vector<std::uint8_t> block_encrypt(
    const std::vector<std::uint8_t>& src,
    std::uint8_t initial_key,
    std::uint8_t step,
    std::size_t block_size,
    std::size_t limit_bytes) {
    std::vector<std::uint8_t> out = src;
    const std::size_t length = src.size();
    const std::size_t remainder = length % block_size;
    const std::size_t odd_tail = length & 1u;
    const std::size_t short_tail = (remainder < (block_size / 4u)) ? remainder : 0u;
    const std::size_t skip = odd_tail + short_tail;
    std::size_t remaining = (length > skip) ? (length - skip) : 0u;
    std::size_t limit = limit_bytes;
    std::size_t block = block_size;
    std::uint8_t key = initial_key;
    std::size_t offset = 0u;

    while (remaining > 0u && limit > 0u) {
        if (block > remaining) {
            block = remaining;
        }
        std::size_t sequential = offset;
        for (std::size_t lane = 0u; lane < 2u; ++lane) {
            for (std::size_t step_idx = 0u; step_idx < (block - lane + 1u) / 2u; ++step_idx) {
                const std::size_t index = block - 1u - lane - (step_idx * 2u);
                out[sequential] = static_cast<std::uint8_t>(src[offset + index] ^ key);
                key = static_cast<std::uint8_t>(key + step);
                ++sequential;
            }
        }
        offset += block;
        remaining -= block;
        limit = (limit > block) ? (limit - block) : 0u;
    }
    return out;
}

std::vector<std::uint8_t> encode_lzss_literals(
    const std::vector<std::uint8_t>& src,
    bool flush_partial_eof = true) {
    std::vector<std::uint8_t> out;
    std::uint8_t cur = 0u;
    int bits = 0;
    auto push_bit = [&](std::uint32_t b) {
        cur = static_cast<std::uint8_t>((cur << 1u) | (b & 1u));
        if (++bits == 8) {
            out.push_back(cur);
            cur = 0u;
            bits = 0;
        }
    };
    auto push_bits = [&](std::uint32_t value, int count) {
        for (int i = count - 1; i >= 0; --i) {
            push_bit((value >> static_cast<unsigned>(i)) & 1u);
        }
    };
    for (std::uint8_t b : src) {
        push_bit(1u);
        push_bits(b, 8);
    }
    // 14-bit zero terminator (flag=0 + offset=0).
    push_bits(0u, 14);
    if (flush_partial_eof && bits > 0) {
        cur = static_cast<std::uint8_t>(cur << static_cast<unsigned>(8 - bits));
        out.push_back(cur);
    }
    return out;
}

std::vector<std::uint8_t> build_synthetic_tha1(
    const std::vector<std::string>& names,
    bool flush_partial_eof = true) {
    std::vector<std::uint8_t> payload;
    std::vector<std::uint8_t> index;
    std::uint32_t current_offset = 16u;
    for (const std::string& name : names) {
        for (char c : name) {
            index.push_back(static_cast<std::uint8_t>(c));
        }
        index.push_back(0u);
        while ((index.size() & 3u) != 0u) {
            index.push_back(0u);
        }
        append_le32(index, current_offset);
        append_le32(index, 4u);
        append_le32(index, 0u);
        for (int i = 0; i < 4; ++i) {
            payload.push_back(static_cast<std::uint8_t>(0x41 + i));
        }
        current_offset += 4u;
    }

    const std::vector<std::uint8_t> compressed = encode_lzss_literals(index, flush_partial_eof);
    const std::vector<std::uint8_t> encrypted_table =
        block_encrypt(compressed, 0x3eu, 0x9bu, 128u, compressed.size());

    std::vector<std::uint8_t> plain_header;
    append_le32(plain_header, 0x31414854u); // "THA1"
    append_le32(plain_header, static_cast<std::uint32_t>(index.size()) + 123456789u);
    append_le32(plain_header, static_cast<std::uint32_t>(encrypted_table.size()) + 987654321u);
    append_le32(plain_header, static_cast<std::uint32_t>(names.size()) + 135792468u);

    std::vector<std::uint8_t> archive = block_encrypt(plain_header, 0x1bu, 0x37u, 16u, 16u);
    archive.insert(archive.end(), payload.begin(), payload.end());
    archive.insert(archive.end(), encrypted_table.begin(), encrypted_table.end());
    return archive;
}

} // namespace

int main() {
    using namespace th11::importcheck;

    // 1. Valid synthetic TH11 archive with full TH11 markers.
    const auto valid = build_synthetic_tha1({
        "th11_100a.ver",
        "thbgm.fmt",
        "front.anm",
        "title.anm",
        "title_v.anm",
        "pl00a.sht",
        "default.ecl",
        "stage01.std",
    });
    assert(is_valid_tha1_content(valid.data(), valid.size()));

    // 2. Valid TH11 archive with ZUN-style unflushed final EOF byte.
    const auto valid_unflushed = build_synthetic_tha1({
        "th11_100a.ver",
        "thbgm.fmt",
        "front.anm",
        "pl00a.sht",
    }, /*flush_partial_eof=*/false);
    assert(is_valid_tha1_content(valid_unflushed.data(), valid_unflushed.size()));

    // 3. Valid patched TH11 archive without .ver file (sentinel pl00a.sht / default.ecl).
    const auto valid_no_ver = build_synthetic_tha1({
        "thbgm.fmt",
        "front.anm",
        "pl00a.sht",
        "default.ecl",
    });
    assert(is_valid_tha1_content(valid_no_ver.data(), valid_no_ver.size()));

    // 4. Reject TH10 archive (has th10_100a.ver).
    const auto th10_archive = build_synthetic_tha1({
        "th10_100a.ver",
        "thbgm.fmt",
        "front.anm",
        "sig.anm",
        "stage01.std",
    });
    assert(!is_valid_tha1_content(th10_archive.data(), th10_archive.size()));

    // 5. Reject TH12 archive (has th12_100b.ver).
    const auto th12_archive = build_synthetic_tha1({
        "th12_100b.ver",
        "thbgm.fmt",
        "front.anm",
        "pl00a.sht",
    });
    assert(!is_valid_tha1_content(th12_archive.data(), th12_archive.size()));

    // 6. Reject generic THA1 archive lacking TH11 sentinels and .ver marker.
    const auto generic_tha1 = build_synthetic_tha1({
        "thbgm.fmt",
        "front.anm",
        "stage01.std",
    });
    assert(!is_valid_tha1_content(generic_tha1.data(), generic_tha1.size()));

    // 7. Reject truncated, empty, or wrong-magic payloads (e.g., PBGZ).
    assert(!is_valid_tha1_content(nullptr, 0));
    assert(!is_valid_tha1_content(valid.data(), 16));
    assert(!is_valid_tha1_content(valid.data(), valid.size() - 5));
    const std::uint8_t pbgz[32]{'P', 'B', 'G', 'Z', 1, 2, 3, 4};
    assert(!is_valid_tha1_content(pbgz, sizeof(pbgz)));

    // 8. ZWAV BGM header checks.
    const std::uint8_t zwav[16]{'Z', 'W', 'A', 'V', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    assert(is_valid_bgm_header(zwav, sizeof(zwav), 1024));
    assert(!is_valid_bgm_header(zwav, sizeof(zwav), 16));
    assert(!is_valid_bgm_header(zwav, 12, 1024));
    assert(!is_valid_bgm_header(pbgz, 16, 1024));

    return 0;
}
