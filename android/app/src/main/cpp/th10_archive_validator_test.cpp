#include "th10_archive_validator.hpp"

#include <algorithm>
#include <cassert>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace {

void write_le32(std::vector<std::uint8_t>& out, std::uint32_t value) {
    out.push_back(static_cast<std::uint8_t>(value & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 8u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 16u) & 0xffu));
    out.push_back(static_cast<std::uint8_t>((value >> 24u) & 0xffu));
}

// Mirrors th10::transform_resource(..., encrypt=true) to build synthetic fixtures.
std::vector<std::uint8_t> block_encrypt(
    const std::vector<std::uint8_t>& src,
    std::uint8_t key,
    std::uint8_t step,
    std::size_t block,
    std::size_t limit) {
    std::vector<std::uint8_t> out = src;
    const std::size_t length = src.size();
    const std::size_t remainder = length % block;
    const std::size_t skip = (length & 1u) + ((remainder < (block / 4u)) ? remainder : 0u);
    std::size_t remaining = (length > skip) ? (length - skip) : 0u;
    std::size_t offset = 0u;

    while (remaining > 0u && limit > 0u) {
        std::size_t cur_block = std::min(block, remaining);
        std::size_t sequential = offset;
        for (std::size_t lane = 0u; lane < 2u; ++lane) {
            for (std::size_t i = 0u; i < (cur_block - lane + 1u) / 2u; ++i) {
                const std::size_t index = cur_block - 1u - lane - (i * 2u);
                out[sequential] = static_cast<std::uint8_t>(src[offset + index] ^ key);
                key = static_cast<std::uint8_t>(key + step);
                ++sequential;
            }
        }
        offset += cur_block;
        remaining -= cur_block;
        limit = (limit > cur_block) ? (limit - cur_block) : 0u;
    }
    return out;
}

class BitWriter {
public:
    void write_bit(std::uint32_t bit) {
        if (bit != 0u) {
            cur_ = static_cast<std::uint8_t>(cur_ | mask_);
        }
        mask_ >>= 1u;
        if (mask_ == 0u) {
            out_.push_back(cur_);
            cur_ = 0u;
            mask_ = 0x80u;
        }
    }

    void write_bits(std::uint32_t value, std::uint32_t count) {
        while (count-- > 0u) {
            write_bit((value >> count) & 1u);
        }
    }

    std::vector<std::uint8_t> finish(bool flush_partial = true) {
        if (flush_partial && mask_ != 0x80u) {
            out_.push_back(cur_);
            cur_ = 0u;
            mask_ = 0x80u;
        }
        return out_;
    }

private:
    std::vector<std::uint8_t> out_;
    std::uint8_t cur_ = 0u;
    std::uint8_t mask_ = 0x80u;
};

std::vector<std::uint8_t> encode_lzss_literals(
    const std::vector<std::uint8_t>& raw,
    bool flush_partial = true,
    std::uint32_t trailing_zero_bits = 14u) {
    BitWriter writer;
    for (std::uint8_t byte : raw) {
        writer.write_bit(1u);
        writer.write_bits(byte, 8u);
    }
    // End-of-stream marker: flag 0 + 13-bit offset 0 (ZUN 0x4359b0 omits partial
    // final byte; thtk appends 4 extra zero bits and flushes).
    writer.write_bits(0u, trailing_zero_bits);
    return writer.finish(flush_partial);
}

struct SyntheticEntry {
    std::string name;
    std::vector<std::uint8_t> payload;
};

std::vector<std::uint8_t> build_synthetic_tha1(
    const std::vector<SyntheticEntry>& entries,
    bool flush_partial = true,
    std::uint32_t trailing_zero_bits = 14u) {
    std::vector<std::uint8_t> body(16u, 0u);
    std::vector<std::uint8_t> index;

    for (const auto& entry : entries) {
        const auto offset = static_cast<std::uint32_t>(body.size());
        body.insert(body.end(), entry.payload.begin(), entry.payload.end());

        for (char c : entry.name) {
            index.push_back(static_cast<std::uint8_t>(c));
        }
        const std::size_t padded = (entry.name.size() + 4u) & ~std::size_t(3u);
        index.resize(index.size() + (padded - entry.name.size()), 0u);
        write_le32(index, offset);
        write_le32(index, static_cast<std::uint32_t>(entry.payload.size()));
        write_le32(index, 0u);
    }

    const std::vector<std::uint8_t> lzss =
        encode_lzss_literals(index, flush_partial, trailing_zero_bits);
    const std::vector<std::uint8_t> encrypted_index =
        block_encrypt(lzss, 0x3eu, 0x9bu, 128u, lzss.size());

    std::vector<std::uint8_t> plain_header;
    write_le32(plain_header, 0x31414854u); // "THA1"
    write_le32(plain_header, static_cast<std::uint32_t>(index.size()) + 0x075bcd15u);
    write_le32(plain_header, static_cast<std::uint32_t>(encrypted_index.size()) + 0x3ade68b1u);
    write_le32(plain_header, static_cast<std::uint32_t>(entries.size()) - 0xf7e7f8acu);

    const std::vector<std::uint8_t> encrypted_header =
        block_encrypt(plain_header, 0x1bu, 0x37u, 16u, 16u);
    std::memcpy(body.data(), encrypted_header.data(), 16u);
    body.insert(body.end(), encrypted_index.begin(), encrypted_index.end());
    return body;
}

} // namespace

int main() {
    // 1. Valid synthetic TH10 THA1 archive with required startup entries.
    const std::vector<std::uint8_t> valid = build_synthetic_tha1({
        {"sig.anm", {1, 2, 3, 4}},
        {"front.anm", {5, 6, 7, 8}},
        {"thbgm.fmt", {9, 10, 11, 12}},
        {"stage01.std", {13, 14, 15, 16}},
    });
    assert(th10::importcheck::is_valid_tha1_content(valid.data(), valid.size()));

    // 1b. ZUN's 0x4359b0 encoder emits ONLY complete bytes, relying on EOF zero bits
    // to finish the trailing 14-bit zero terminator (regression test for real/Moriya Shrine th10.dat).
    const std::vector<std::uint8_t> zun_unflushed = build_synthetic_tha1(
        {
            {"th10_100a.ver", {}},
            {"sig.anm", {1, 2, 3, 4}},
            {"front.anm", {5, 6, 7, 8}},
            {"title.anm", {9, 10}},
            {"thbgm.fmt", {11, 12, 13, 14}},
            {"stage01.std", {15, 16, 17, 18}},
            {"stage01.ecl", {19, 20}},
        },
        /*flush_partial=*/false,
        /*trailing_zero_bits=*/14u);
    assert(th10::importcheck::is_valid_tha1_content(zun_unflushed.data(), zun_unflushed.size()));

    // 1c. thtk/thdat-packed TH10 archive (18-bit zero terminator + flushed partial byte).
    const std::vector<std::uint8_t> thtk_packed = build_synthetic_tha1(
        {
            {"th10_100a.ver", {}},
            {"bgm/thbgm.fmt", {1, 2}},
            {"title.anm", {3, 4}},
            {"pl00.anm", {5, 6}},
        },
        /*flush_partial=*/true,
        /*trailing_zero_bits=*/18u);
    assert(th10::importcheck::is_valid_tha1_content(thtk_packed.data(), thtk_packed.size()));

    // 2. Rejects THA1 archive missing TH10 sentinel entries (e.g. another game).
    const std::vector<std::uint8_t> wrong_game = build_synthetic_tha1({
        {"thbgm.fmt", {1, 2, 3}},
        {"other.anm", {4, 5, 6}},
    });
    assert(!th10::importcheck::is_valid_tha1_content(wrong_game.data(), wrong_game.size()));

    // 2b. Rejects another THA1 Touhou title (e.g. TH11 or TH12 renamed to th10.dat).
    const std::vector<std::uint8_t> th11_archive = build_synthetic_tha1({
        {"th11_100a.ver", {}},
        {"sig.anm", {1, 2}},
        {"front.anm", {3, 4}},
        {"thbgm.fmt", {5, 6}},
        {"stage01.std", {7, 8}},
    });
    assert(!th10::importcheck::is_valid_tha1_content(th11_archive.data(), th11_archive.size()));

    const std::vector<std::uint8_t> th095_archive = build_synthetic_tha1({
        {"th095_102a.ver", {}},
        {"sig.anm", {1, 2}},
        {"thbgm.fmt", {5, 6}},
        {"stage01.std", {7, 8}},
    });
    assert(!th10::importcheck::is_valid_tha1_content(th095_archive.data(), th095_archive.size()));

    // 3. Rejects truncated archive.
    assert(!th10::importcheck::is_valid_tha1_content(valid.data(), 16u));
    assert(!th10::importcheck::is_valid_tha1_content(valid.data(), valid.size() - 4u));

    // 4. Rejects corrupted header magic.
    std::vector<std::uint8_t> bad_magic = valid;
    bad_magic[0] ^= 0xffu;
    assert(!th10::importcheck::is_valid_tha1_content(bad_magic.data(), bad_magic.size()));

    // 5. Rejects empty / null / PBGZ (TH08/TH09) inputs.
    assert(!th10::importcheck::is_valid_tha1_content(nullptr, 0u));
    const std::uint8_t pbgz[32] = {'P', 'B', 'G', 'Z'};
    assert(!th10::importcheck::is_valid_tha1_content(pbgz, sizeof(pbgz)));

    // 6. BGM ZWAV header validation.
    std::uint8_t zwav[16]{};
    zwav[0] = 'Z';
    zwav[1] = 'W';
    zwav[2] = 'A';
    zwav[3] = 'V';
    assert(th10::importcheck::is_valid_bgm_header(zwav, sizeof(zwav), 1024u));
    assert(!th10::importcheck::is_valid_bgm_header(zwav, sizeof(zwav), 16u));
    assert(!th10::importcheck::is_valid_bgm_header(zwav, 12u, 1024u));
    zwav[0] = 'R';
    assert(!th10::importcheck::is_valid_bgm_header(zwav, sizeof(zwav), 1024u));

    return 0;
}
