#include "pbgz_validator.hpp"

#include <algorithm>
#include <array>
#include <cctype>
#include <cstring>
#include <limits>
#include <string>
#include <vector>

namespace th08::importcheck {
namespace {

constexpr std::uint32_t kCountBias = 123456u;
constexpr std::uint32_t kTableOffBias = 345678u;
constexpr std::uint32_t kTableSizeBias = 567891u;

constexpr std::size_t kMaxEntryCount = 100000u;
constexpr std::size_t kMaxTableBytes = 64u * 1024u * 1024u;
constexpr std::size_t kMaxCompressedTableBytes = 16u * 1024u * 1024u;
constexpr std::size_t kLzssDictSize = 0x2000u;

constexpr std::uint32_t kT8pkVersion = 1u;
constexpr std::uint32_t kT8pkKindContent = 1u;
constexpr std::uint32_t kT8pkKindBgm = 2u;

constexpr std::uint32_t kZwavMagic = 0x5641575au; // "ZWAV" LE
constexpr std::uint32_t kTh08BgmVersion = 1u;
constexpr std::uint32_t kTh08BgmFormat = 0x800u;

struct CipherKey {
    std::uint8_t key;
    std::uint8_t step;
    std::size_t block;
    std::size_t limit;
};

constexpr CipherKey kHeaderKey{0x1bu, 0x37u, 0x0cu, 0x400u};
constexpr CipherKey kTableKey{0x3eu, 0x9bu, 0x80u, 0x400u};

std::uint32_t read_le32(const std::uint8_t* p) noexcept {
    return static_cast<std::uint32_t>(p[0]) |
           (static_cast<std::uint32_t>(p[1]) << 8u) |
           (static_cast<std::uint32_t>(p[2]) << 16u) |
           (static_cast<std::uint32_t>(p[3]) << 24u);
}

std::uint64_t read_le64(const std::uint8_t* p) noexcept {
    const std::uint64_t lo = static_cast<std::uint64_t>(read_le32(p));
    const std::uint64_t hi = static_cast<std::uint64_t>(read_le32(p + 4));
    return lo | (hi << 32u);
}

std::vector<std::uint8_t> block_decrypt(
    const std::uint8_t* src,
    std::size_t len,
    const CipherKey& k) {
    std::vector<std::uint8_t> out(src, src + len);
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
                out[d] = static_cast<std::uint8_t>(src[s] ^ key);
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

class BitReader {
public:
    BitReader(const std::uint8_t* data, std::size_t len) noexcept
        : data_(data), len_(len) {}

    bool past_end() const noexcept { return pos_ > len_; }

    std::uint32_t read_bit() noexcept {
        if (mask_ == 0x80u) {
            cur_ = (pos_ < len_) ? data_[pos_] : 0u;
            ++pos_;
        }
        const std::uint32_t bit = ((cur_ & mask_) != 0u) ? 1u : 0u;
        mask_ >>= 1u;
        if (mask_ == 0u) {
            mask_ = 0x80u;
        }
        return bit;
    }

    std::uint32_t read_bits(std::uint32_t count) noexcept {
        std::uint32_t acc = 0u;
        for (std::uint32_t i = 0u; i < count; ++i) {
            acc = (acc << 1u) | read_bit();
        }
        return acc;
    }

private:
    const std::uint8_t* data_;
    std::size_t len_;
    std::size_t pos_ = 0u;
    std::uint8_t mask_ = 0x80u;
    std::uint8_t cur_ = 0u;
};

bool lzss_decompress_bounded(
    const std::uint8_t* input,
    std::size_t input_len,
    std::size_t max_output,
    std::vector<std::uint8_t>& out) {
    std::array<std::uint8_t, kLzssDictSize> ring{};
    std::size_t rp = 1u;
    out.clear();
    out.reserve(std::min(max_output, input_len * 4u));

    BitReader bits(input, input_len);
    while (true) {
        if (bits.past_end()) {
            break;
        }
        if (bits.read_bit() != 0u) {
            if (out.size() >= max_output) {
                return false;
            }
            const auto c = static_cast<std::uint8_t>(bits.read_bits(8u));
            out.push_back(c);
            ring[rp] = c;
            rp = (rp + 1u) & (kLzssDictSize - 1u);
        } else {
            const std::size_t offset = static_cast<std::size_t>(bits.read_bits(13u));
            if (offset == 0u) {
                break;
            }
            const std::size_t run = static_cast<std::size_t>(bits.read_bits(4u)) + 3u;
            if (run > max_output - out.size()) {
                return false;
            }
            for (std::size_t i = 0u; i < run; ++i) {
                const std::uint8_t c = ring[(offset + i) & (kLzssDictSize - 1u)];
                out.push_back(c);
                ring[rp] = c;
                rp = (rp + 1u) & (kLzssDictSize - 1u);
            }
        }
    }
    return true;
}

bool equals_ascii_ci(const std::uint8_t* p, std::size_t len, const char* expected) noexcept {
    const std::size_t expected_len = std::strlen(expected);
    if (len != expected_len) {
        return false;
    }
    for (std::size_t i = 0u; i < len; ++i) {
        const auto a = static_cast<unsigned char>(p[i]);
        const auto b = static_cast<unsigned char>(expected[i]);
        if (std::tolower(a) != std::tolower(b)) {
            return false;
        }
    }
    return true;
}

} // namespace

bool is_valid_pbgz_content(const std::uint8_t* bytes, std::size_t length) noexcept {
    try {
        if (bytes == nullptr || length < 16u) {
            return false;
        }
        if (bytes[0] != 'P' || bytes[1] != 'B' || bytes[2] != 'G' || bytes[3] != 'Z') {
            return false;
        }

        const std::vector<std::uint8_t> hdr = block_decrypt(bytes + 4u, 12u, kHeaderKey);
        const std::int32_t signed_count =
            static_cast<std::int32_t>(read_le32(hdr.data()) - kCountBias);
        const std::uint32_t table_off_u32 = read_le32(hdr.data() + 4u) - kTableOffBias;
        const std::uint32_t table_size_u32 = read_le32(hdr.data() + 8u) - kTableSizeBias;

        if (signed_count <= 0) {
            return false;
        }
        const auto count = static_cast<std::size_t>(signed_count);
        const auto table_off = static_cast<std::size_t>(table_off_u32);
        const auto table_size = static_cast<std::size_t>(table_size_u32);

        if (count > kMaxEntryCount || table_off < 16u || table_off >= length) {
            return false;
        }
        if (table_size == 0u || table_size > kMaxTableBytes) {
            return false;
        }
        const std::size_t compressed_table_len = length - table_off;
        if (compressed_table_len == 0u || compressed_table_len > kMaxCompressedTableBytes) {
            return false;
        }

        const std::vector<std::uint8_t> decrypted_table =
            block_decrypt(bytes + table_off, compressed_table_len, kTableKey);

        std::vector<std::uint8_t> table;
        const std::size_t max_out = std::min(kMaxTableBytes, table_size + 64u);
        if (!lzss_decompress_bounded(
                decrypted_table.data(), decrypted_table.size(), max_out, table)) {
            return false;
        }

        std::size_t pos = 0u;
        bool has_version_marker = false;
        bool has_bgm_fmt = false;
        std::size_t prev_offset = 16u;

        for (std::size_t i = 0u; i < count; ++i) {
            if (pos >= table.size()) {
                return false;
            }
            const std::size_t name_start = pos;
            while (pos < table.size() && table[pos] != 0u) {
                ++pos;
            }
            if (pos >= table.size()) {
                return false;
            }
            const std::size_t name_len = pos - name_start;
            if (name_len == 0u || name_len > 260u) {
                return false;
            }
            ++pos; // NUL terminator

            if (table.size() - pos < 12u) {
                return false;
            }
            const auto entry_offset = static_cast<std::size_t>(read_le32(table.data() + pos));
            // decompressed size at +4 and reserved dword at +8
            pos += 12u;

            if (entry_offset < prev_offset || entry_offset > table_off) {
                return false;
            }
            prev_offset = entry_offset;

            if (equals_ascii_ci(table.data() + name_start, name_len, "th08_0100d.ver")) {
                has_version_marker = true;
            } else if (equals_ascii_ci(table.data() + name_start, name_len, "thbgm.fmt")) {
                has_bgm_fmt = true;
            }
        }

        return has_version_marker && has_bgm_fmt;
    } catch (...) {
        return false;
    }
}

bool is_valid_t8pk_archive(
    const std::uint8_t* bytes,
    std::size_t length,
    std::uint32_t expected_kind) noexcept {
    if (bytes == nullptr || length < 32u) {
        return false;
    }
    if (bytes[0] != 'T' || bytes[1] != '8' || bytes[2] != 'P' || bytes[3] != 'K') {
        return false;
    }
    const std::uint32_t version = read_le32(bytes + 4u);
    const std::uint32_t kind = read_le32(bytes + 8u);
    const std::uint32_t manifest_len = read_le32(bytes + 12u);
    const std::uint64_t manifest_off = read_le64(bytes + 16u);

    if (version != kT8pkVersion || kind != expected_kind) {
        return false;
    }
    if (manifest_len == 0u || manifest_off < 32u) {
        return false;
    }
    const auto file_len = static_cast<std::uint64_t>(length);
    if (manifest_off > file_len ||
        static_cast<std::uint64_t>(manifest_len) > file_len - manifest_off) {
        return false;
    }
    return true;
}

bool is_valid_content_archive(const std::uint8_t* bytes, std::size_t length) noexcept {
    if (bytes == nullptr || length < 16u) {
        return false;
    }
    if (bytes[0] == 'P' && bytes[1] == 'B' && bytes[2] == 'G' && bytes[3] == 'Z') {
        return is_valid_pbgz_content(bytes, length);
    }
    if (bytes[0] == 'T' && bytes[1] == '8' && bytes[2] == 'P' && bytes[3] == 'K') {
        return is_valid_t8pk_archive(bytes, length, kT8pkKindContent);
    }
    return false;
}

bool is_valid_bgm_header(
    const std::uint8_t* header,
    std::size_t header_length,
    std::uint64_t total_file_size) noexcept {
    if (header == nullptr || header_length < 16u || total_file_size < 16u) {
        return false;
    }
    if (header[0] == 'T' && header[1] == '8' && header[2] == 'P' && header[3] == 'K') {
        if (header_length < 32u || total_file_size < 32u) {
            return false;
        }
        const std::uint32_t version = read_le32(header + 4u);
        const std::uint32_t kind = read_le32(header + 8u);
        const std::uint32_t manifest_len = read_le32(header + 12u);
        const std::uint64_t manifest_off = read_le64(header + 16u);
        if (version != kT8pkVersion || kind != kT8pkKindBgm) {
            return false;
        }
        if (manifest_len == 0u || manifest_off < 32u) {
            return false;
        }
        return manifest_off <= total_file_size &&
               static_cast<std::uint64_t>(manifest_len) <= total_file_size - manifest_off;
    }
    return read_le32(header) == kZwavMagic &&
           read_le32(header + 4u) == kTh08BgmVersion &&
           read_le32(header + 8u) == kTh08BgmFormat;
}

bool is_valid_bgm_archive(const std::uint8_t* bytes, std::size_t length) noexcept {
    return is_valid_bgm_header(bytes, length, static_cast<std::uint64_t>(length));
}

} // namespace th08::importcheck
