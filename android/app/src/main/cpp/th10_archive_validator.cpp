#include "th10_archive_validator.hpp"

#include <algorithm>
#include <array>
#include <cctype>
#include <cstring>
#include <vector>

namespace th10::importcheck {
namespace {

constexpr std::uint32_t kTha1Magic = 0x31414854u; // "THA1" LE
constexpr std::uint32_t kCapacityBias = 0x075bcd15u;
constexpr std::uint32_t kPackedLenBias = 0x3ade68b1u;
constexpr std::uint32_t kCountAddend = 0xf7e7f8acu; // modular -0x08180754

constexpr std::size_t kMaxEntryCount = 100000u;
constexpr std::size_t kMaxUnpackedIndexBytes = 64u * 1024u * 1024u;
constexpr std::size_t kMaxPackedIndexBytes = 16u * 1024u * 1024u;
constexpr std::size_t kLzssDictSize = 8192u;

constexpr std::uint32_t kZwavMagic = 0x5641575au; // "ZWAV" LE

struct CipherKey {
    std::uint8_t key;
    std::uint8_t step;
    std::size_t block;
    std::size_t limit;
};

std::uint32_t read_le32(const std::uint8_t* p) noexcept {
    return static_cast<std::uint32_t>(p[0]) |
           (static_cast<std::uint32_t>(p[1]) << 8u) |
           (static_cast<std::uint32_t>(p[2]) << 16u) |
           (static_cast<std::uint32_t>(p[3]) << 24u);
}

// Mirrors th10::transform_resource(..., encrypt=false) from game/ResourceCodec.cpp.
std::vector<std::uint8_t> block_decrypt(
    const std::uint8_t* src,
    std::size_t length,
    const CipherKey& cipher) {
    std::vector<std::uint8_t> out(src, src + length);
    if (cipher.block == 0u || length == 0u || cipher.limit == 0u) {
        return out;
    }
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
        if (block > remaining) {
            block = remaining;
        }
        std::size_t sequential = offset;
        for (std::size_t lane = 0u; lane < 2u; ++lane) {
            for (std::size_t step_idx = 0u; step_idx < (block - lane + 1u) / 2u; ++step_idx) {
                const std::size_t index = block - 1u - lane - (step_idx * 2u);
                out[offset + index] = static_cast<std::uint8_t>(src[sequential] ^ key);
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

class BitReader {
public:
    BitReader(const std::uint8_t* data, std::size_t len) noexcept
        : data_(data), len_(len) {}

    bool overread() const noexcept { return overread_bits_ > 0u; }

    // Mirrors th10::ResourceBits::bit() in game/ResourceCodec.cpp: supplies
    // implicit zero bits past EOF so ZUN's encoder (0x4359b0), which only
    // flushes complete bytes and relies on EOF zero-fill to finish the
    // trailing 14-bit zero terminator, decodes identically to the real game.
    std::uint32_t read_bit() noexcept {
        if (mask_ == 0x80u) {
            if (pos_ < len_) {
                byte_ = data_[pos_++];
                in_eof_ = false;
            } else {
                byte_ = 0u;
                in_eof_ = true;
            }
        }
        if (in_eof_) {
            ++overread_bits_;
        }
        const std::uint32_t value = ((byte_ & mask_) != 0u) ? 1u : 0u;
        mask_ >>= 1u;
        if (mask_ == 0u) {
            mask_ = 0x80u;
        }
        return value;
    }

    std::uint32_t read_bits(std::uint32_t count) noexcept {
        std::uint32_t value = 0u;
        while (count-- > 0u) {
            value = (value << 1u) | read_bit();
        }
        return value;
    }

private:
    const std::uint8_t* data_;
    std::size_t len_;
    std::size_t pos_ = 0u;
    std::uint32_t mask_ = 0x80u;
    std::uint32_t byte_ = 0u;
    bool in_eof_ = false;
    std::size_t overread_bits_ = 0u;
};

// Mirrors th10::decode_lzss from game/ResourceCodec.cpp with explicit bounds checks.
// Implicit zero bits past EOF are permitted only to complete the 14-bit zero
// end-of-stream terminator (matching ZUN's 0x4359b0 encoder and thtk's th_unlzss).
bool decompress_lzss(
    const std::uint8_t* src,
    std::size_t src_len,
    std::vector<std::uint8_t>& dst,
    std::size_t capacity) {
    dst.assign(capacity, 0u);
    std::array<std::uint8_t, kLzssDictSize> dict{};
    BitReader reader(src, src_len);
    std::size_t written = 0u;
    std::size_t head = 1u;

    for (;;) {
        const std::uint32_t flag = reader.read_bit();
        if (flag != 0u) {
            if (written >= capacity) {
                return false;
            }
            const std::uint32_t byte = reader.read_bits(8u);
            if (reader.overread()) {
                return false;
            }
            const auto value = static_cast<std::uint8_t>(byte);
            dst[written++] = value;
            dict[head] = value;
            head = (head + 1u) & (kLzssDictSize - 1u);
        } else {
            const std::uint32_t offset = reader.read_bits(13u);
            if (offset == 0u) {
                dst.resize(written);
                return true;
            }
            const std::uint32_t count = reader.read_bits(4u) + 3u;
            if (reader.overread() || count > capacity - written) {
                return false;
            }
            for (std::uint32_t i = 0u; i < count; ++i) {
                const std::uint8_t value = dict[(offset + i) & (kLzssDictSize - 1u)];
                dst[written++] = value;
                dict[head] = value;
                head = (head + 1u) & (kLzssDictSize - 1u);
            }
        }
        if (written == capacity) {
            // Matching thtk th_unlzss: once the full declared index size has been
            // decoded, trailing terminator/padding bits cannot contribute more data.
            dst.resize(written);
            return true;
        }
    }
}

const char* basename_of(const char* path) noexcept {
    const char* last = path;
    for (const char* p = path; *p != '\0'; ++p) {
        if (*p == '/' || *p == '\\') {
            last = p + 1;
        }
    }
    return last;
}

bool equals_ignore_case(const char* a, const char* b) noexcept {
    while (*a != '\0' && *b != '\0') {
        const auto ca = static_cast<unsigned char>(*a++);
        const auto cb = static_cast<unsigned char>(*b++);
        if (std::tolower(ca) != std::tolower(cb)) {
            return false;
        }
    }
    return *a == '\0' && *b == '\0';
}

bool ends_with_ignore_case(const char* text, const char* suffix) noexcept {
    const std::size_t text_len = std::strlen(text);
    const std::size_t suffix_len = std::strlen(suffix);
    if (text_len < suffix_len) {
        return false;
    }
    return equals_ignore_case(text + (text_len - suffix_len), suffix);
}

// Checks thXX_*.ver / thXX.ver version markers (same convention as thtk/detect.c).
// Returns: 10 for TH10, another positive game number for a different Touhou game,
// or 0 if the entry is not a thXX*.ver marker.
int parse_touhou_ver_game_id(const char* name) noexcept {
    if (!ends_with_ignore_case(name, ".ver")) {
        return 0;
    }
    const auto c0 = static_cast<unsigned char>(name[0]);
    const auto c1 = static_cast<unsigned char>(name[1]);
    if (std::tolower(c0) != 't' || std::tolower(c1) != 'h') {
        return 0;
    }
    const char* p = name + 2;
    if (!std::isdigit(static_cast<unsigned char>(*p))) {
        return 0;
    }
    int number = 0;
    while (std::isdigit(static_cast<unsigned char>(*p))) {
        if (number > 10000) {
            return 0;
        }
        number = number * 10 + (*p - '0');
        ++p;
    }
    if (*p != '_' && *p != '.') {
        return 0;
    }
    return number;
}

} // namespace

bool is_valid_tha1_content(const std::uint8_t* bytes, std::size_t length) noexcept {
    if (bytes == nullptr || length < 17u) {
        return false;
    }

    const std::vector<std::uint8_t> header = block_decrypt(bytes, 16u, CipherKey{0x1bu, 0x37u, 16u, 16u});
    if (header.size() != 16u) {
        return false;
    }

    const std::uint32_t magic = read_le32(header.data());
    if (magic != kTha1Magic) {
        return false;
    }

    const std::uint32_t capacity = read_le32(header.data() + 4u) - kCapacityBias;
    const std::uint32_t packed_len = read_le32(header.data() + 8u) - kPackedLenBias;
    const std::uint32_t count = read_le32(header.data() + 12u) + kCountAddend;

    if (count == 0u || count > kMaxEntryCount) {
        return false;
    }
    if (capacity < 16u || capacity > kMaxUnpackedIndexBytes) {
        return false;
    }
    if (packed_len == 0u || packed_len > kMaxPackedIndexBytes) {
        return false;
    }
    if (static_cast<std::size_t>(packed_len) > length - 16u) {
        return false;
    }

    const std::size_t table_offset = length - static_cast<std::size_t>(packed_len);
    const std::vector<std::uint8_t> decrypted = block_decrypt(
        bytes + table_offset,
        static_cast<std::size_t>(packed_len),
        CipherKey{0x3eu, 0x9bu, 128u, static_cast<std::size_t>(packed_len)});

    std::vector<std::uint8_t> index;
    if (!decompress_lzss(decrypted.data(), decrypted.size(), index, static_cast<std::size_t>(capacity))) {
        return false;
    }

    bool has_bgm_fmt = false;
    bool has_startup_anm = false;
    bool has_stage_sentinel = false;
    bool has_th10_ver = false;

    std::size_t cursor = 0u;
    std::uint32_t prev_offset = 16u;
    for (std::uint32_t i = 0u; i < count; ++i) {
        if (cursor >= index.size()) {
            return false;
        }
        const std::size_t name_start = cursor;
        while (cursor < index.size() && index[cursor] != 0u) {
            ++cursor;
        }
        if (cursor >= index.size()) {
            return false;
        }
        const std::size_t name_len = cursor - name_start;
        if (name_len == 0u || name_len > 259u) {
            return false;
        }
        const char* raw_name = reinterpret_cast<const char*>(index.data() + name_start);
        const char* name = basename_of(raw_name);
        const std::size_t padded = (name_len + 4u) & ~std::size_t(3u);
        if (padded > index.size() - name_start) {
            return false;
        }
        cursor = name_start + padded;
        if (cursor + 12u > index.size()) {
            return false;
        }

        const std::uint32_t entry_offset = read_le32(index.data() + cursor);
        // entry_size at cursor + 4, reserved at cursor + 8
        cursor += 12u;

        if (entry_offset < prev_offset || static_cast<std::size_t>(entry_offset) > table_offset) {
            return false;
        }
        prev_offset = entry_offset;

        const int ver_game = parse_touhou_ver_game_id(name);
        if (ver_game != 0) {
            if (ver_game != 10) {
                // Explicitly reject another THA1 Touhou title (e.g. TH09.5, TH11, TH12+).
                return false;
            }
            has_th10_ver = true;
        }

        if (equals_ignore_case(name, "thbgm.fmt")) {
            has_bgm_fmt = true;
        }
        if (equals_ignore_case(name, "sig.anm") ||
            equals_ignore_case(name, "front.anm") ||
            equals_ignore_case(name, "title.anm")) {
            has_startup_anm = true;
        }
        if (equals_ignore_case(name, "stage01.std") ||
            equals_ignore_case(name, "stage01.ecl") ||
            equals_ignore_case(name, "st01logo.anm") ||
            equals_ignore_case(name, "stgenm01.anm") ||
            equals_ignore_case(name, "pl00.anm")) {
            has_stage_sentinel = true;
        }
    }

    return has_bgm_fmt && has_startup_anm && (has_stage_sentinel || has_th10_ver);
}

bool is_valid_bgm_header(
    const std::uint8_t* header,
    std::size_t header_length,
    std::uint64_t total_file_size) noexcept {
    if (header == nullptr || header_length < 16u || total_file_size <= 16u) {
        return false;
    }
    return read_le32(header) == kZwavMagic;
}

} // namespace th10::importcheck
