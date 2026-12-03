#include "pbgz_validator.hpp"

#include <algorithm>
#include <cassert>
#include <cstddef>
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

void append_le32(std::vector<std::uint8_t>& out, std::uint32_t v) {
    out.push_back(static_cast<std::uint8_t>(v & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 8u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 16u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((v >> 24u) & 0xffu));
}

void append_le64(std::vector<std::uint8_t>& out, std::uint64_t v) {
    append_le32(out, static_cast<std::uint32_t>(v & 0xffffffffu));
    append_le32(out, static_cast<std::uint32_t>(v >> 32u));
}

std::vector<std::uint8_t> block_encrypt(
    const std::vector<std::uint8_t>& src,
    const CipherKey& k) {
    const std::size_t len = src.size();
    std::vector<std::uint8_t> out = src;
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
                out[s] = static_cast<std::uint8_t>(src[d] ^ key);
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

std::vector<std::uint8_t> lzss_encode_literals(const std::vector<std::uint8_t>& plain) {
    std::vector<std::uint8_t> out;
    std::uint8_t cur = 0u;
    std::uint8_t mask = 0x80u;
    auto push_bits = [&](std::uint32_t value, std::uint32_t count) {
        for (std::uint32_t i = count; i > 0u; --i) {
            if (((value >> (i - 1u)) & 1u) != 0u) {
                cur = static_cast<std::uint8_t>(cur | mask);
            }
            mask >>= 1u;
            if (mask == 0u) {
                out.push_back(cur);
                cur = 0u;
                mask = 0x80u;
            }
        }
    };
    for (std::uint8_t b : plain) {
        push_bits(1u, 1u);
        push_bits(b, 8u);
    }
    push_bits(0u, 1u);
    push_bits(0u, 13u);
    if (mask != 0x80u) {
        out.push_back(cur);
    }
    return out;
}

struct SyntheticEntry {
    std::string name;
    std::vector<std::uint8_t> payload;
};

std::vector<std::uint8_t> build_synthetic_pbgz(const std::vector<SyntheticEntry>& entries) {
    std::vector<std::uint8_t> file(16u, 0u);
    file[0] = 'P';
    file[1] = 'B';
    file[2] = 'G';
    file[3] = 'Z';

    std::vector<std::uint8_t> table_plain;
    for (const auto& e : entries) {
        const auto offset = static_cast<std::uint32_t>(file.size());
        file.insert(file.end(), e.payload.begin(), e.payload.end());
        table_plain.insert(table_plain.end(), e.name.begin(), e.name.end());
        table_plain.push_back(0u);
        append_le32(table_plain, offset);
        append_le32(table_plain, static_cast<std::uint32_t>(e.payload.size()));
        append_le32(table_plain, 0u);
    }

    const auto table_off = static_cast<std::uint32_t>(file.size());
    const std::vector<std::uint8_t> table_lzss = lzss_encode_literals(table_plain);
    const std::vector<std::uint8_t> table_enc = block_encrypt(table_lzss, kTableKey);
    file.insert(file.end(), table_enc.begin(), table_enc.end());

    std::vector<std::uint8_t> hdr_plain;
    append_le32(hdr_plain, static_cast<std::uint32_t>(entries.size()) + 123456u);
    append_le32(hdr_plain, table_off + 345678u);
    append_le32(hdr_plain, static_cast<std::uint32_t>(table_plain.size()) + 567891u);
    const std::vector<std::uint8_t> hdr_enc = block_encrypt(hdr_plain, kHeaderKey);
    std::copy(hdr_enc.begin(), hdr_enc.end(), file.begin() + 4);
    return file;
}

std::vector<std::uint8_t> build_synthetic_t8pk(
    std::uint32_t kind,
    std::uint32_t version = 1u,
    std::uint64_t manifest_off = 40u,
    std::uint32_t manifest_len = 16u,
    std::size_t total_len = 64u) {
    std::vector<std::uint8_t> out;
    out.push_back('T');
    out.push_back('8');
    out.push_back('P');
    out.push_back('K');
    append_le32(out, version);
    append_le32(out, kind);
    append_le32(out, manifest_len);
    append_le64(out, manifest_off);
    append_le64(out, 0x1122334455667788ull);
    if (out.size() < total_len) {
        out.resize(total_len, 0u);
    }
    return out;
}

std::vector<std::uint8_t> build_zwav(std::uint32_t version, std::uint32_t format) {
    std::vector<std::uint8_t> out;
    append_le32(out, 0x5641575au);
    append_le32(out, version);
    append_le32(out, format);
    append_le32(out, 0u);
    return out;
}

} // namespace

int main() {
    using th08::importcheck::is_valid_bgm_archive;
    using th08::importcheck::is_valid_content_archive;
    using th08::importcheck::is_valid_pbgz_content;
    using th08::importcheck::is_valid_t8pk_archive;

    // 1. Valid synthetic PBGZ with required TH08 startup markers (case-insensitive).
    const std::vector<std::uint8_t> valid_pbgz = build_synthetic_pbgz({
        {"TH08_0100D.VER", {1u, 2u, 3u, 4u}},
        {"thbgm.fmt", {0u, 0u, 0u, 0u}},
        {"ascii.anm", {9u, 8u}},
    });
    assert(is_valid_pbgz_content(valid_pbgz.data(), valid_pbgz.size()));
    assert(is_valid_content_archive(valid_pbgz.data(), valid_pbgz.size()));

    // 2. Reject missing version marker or missing thbgm.fmt.
    const std::vector<std::uint8_t> missing_ver = build_synthetic_pbgz({
        {"thbgm.fmt", {0u}},
        {"ascii.anm", {1u}},
    });
    assert(!is_valid_pbgz_content(missing_ver.data(), missing_ver.size()));

    const std::vector<std::uint8_t> missing_fmt = build_synthetic_pbgz({
        {"th08_0100d.ver", {0u}},
        {"ascii.anm", {1u}},
    });
    assert(!is_valid_pbgz_content(missing_fmt.data(), missing_fmt.size()));

    // 3. Reject wrong magic (e.g. TH06 PBG3 or TH07 PBG4) and truncated inputs.
    const std::uint8_t pbg4[16] = {'P', 'B', 'G', '4', 0};
    assert(!is_valid_content_archive(pbg4, sizeof(pbg4)));
    assert(!is_valid_content_archive(valid_pbgz.data(), 12u));
    assert(!is_valid_content_archive(nullptr, 0u));

    // 4. Reject corrupted PBGZ table.
    std::vector<std::uint8_t> corrupted = valid_pbgz;
    corrupted.back() ^= 0xffu;
    corrupted[corrupted.size() - 2u] ^= 0xffu;
    assert(!is_valid_pbgz_content(corrupted.data(), corrupted.size()));

    // 5. Valid & invalid T8PK content (`th08.pak`) and BGM (`thbgm.pak`).
    const std::vector<std::uint8_t> content_pak = build_synthetic_t8pk(1u);
    const std::vector<std::uint8_t> bgm_pak = build_synthetic_t8pk(2u);
    assert(is_valid_t8pk_archive(content_pak.data(), content_pak.size(), 1u));
    assert(is_valid_content_archive(content_pak.data(), content_pak.size()));
    assert(!is_valid_bgm_archive(content_pak.data(), content_pak.size()));

    assert(is_valid_t8pk_archive(bgm_pak.data(), bgm_pak.size(), 2u));
    assert(is_valid_bgm_archive(bgm_pak.data(), bgm_pak.size()));
    assert(!is_valid_content_archive(bgm_pak.data(), bgm_pak.size()));

    const std::vector<std::uint8_t> bad_ver_pak = build_synthetic_t8pk(1u, 2u);
    assert(!is_valid_content_archive(bad_ver_pak.data(), bad_ver_pak.size()));

    const std::vector<std::uint8_t> oob_pak = build_synthetic_t8pk(1u, 1u, 60u, 16u, 64u);
    assert(!is_valid_content_archive(oob_pak.data(), oob_pak.size()));

    // 6. TH08 raw BGM header (ZWAV v1, format 0x800) vs TH07 (0x700).
    const std::vector<std::uint8_t> th08_bgm = build_zwav(1u, 0x800u);
    const std::vector<std::uint8_t> th07_bgm = build_zwav(1u, 0x700u);
    assert(is_valid_bgm_archive(th08_bgm.data(), th08_bgm.size()));
    assert(th08::importcheck::is_valid_bgm_header(th08_bgm.data(), th08_bgm.size(), 450000000ull));
    assert(th08::importcheck::is_valid_bgm_header(bgm_pak.data(), 32u, bgm_pak.size()));
    assert(!th08::importcheck::is_valid_bgm_header(bgm_pak.data(), 32u, 48u));
    assert(!is_valid_bgm_archive(th07_bgm.data(), th07_bgm.size()));
    assert(!is_valid_bgm_archive(th08_bgm.data(), 12u));

    return 0;
}
