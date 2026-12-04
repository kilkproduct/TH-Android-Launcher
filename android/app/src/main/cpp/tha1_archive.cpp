#include "tha1_archive.hpp"

#include <algorithm>
#include <array>
#include <cctype>
#include <cstdio>
#include <cstring>
#include <sys/types.h>

namespace touhou::tha1 {
namespace {

constexpr std::uint32_t kTha1Magic = 0x31414854u; // "THA1" LE
constexpr std::uint32_t kCapacityBias = 123456789u;
constexpr std::uint32_t kPackedLenBias = 987654321u;
constexpr std::uint32_t kCountBias = 135792468u;

constexpr std::size_t kMaxEntryCount = 100000u;
constexpr std::size_t kMaxUnpackedIndexBytes = 64u * 1024u * 1024u;
constexpr std::size_t kMaxPackedIndexBytes = 16u * 1024u * 1024u;
constexpr std::size_t kMaxEntryBytes = 64u * 1024u * 1024u;
constexpr std::size_t kLzssDictSize = 8192u;
constexpr std::uint32_t kZwavMagic = 0x5641575au; // "ZWAV" LE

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

std::uint32_t read_le32(const std::uint8_t* p) noexcept {
    return static_cast<std::uint32_t>(p[0]) |
           (static_cast<std::uint32_t>(p[1]) << 8u) |
           (static_cast<std::uint32_t>(p[2]) << 16u) |
           (static_cast<std::uint32_t>(p[3]) << 24u);
}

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
            dst.resize(written);
            return true;
        }
    }
}

std::string to_lower_basename(const std::string& path) {
    std::size_t pos = path.find_last_of("/\\");
    std::string out = (pos == std::string::npos) ? path : path.substr(pos + 1u);
    for (char& ch : out) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    }
    return out;
}

bool ends_with(const std::string& text, const char* suffix) {
    const std::size_t slen = std::strlen(suffix);
    return text.size() >= slen && text.compare(text.size() - slen, slen, suffix) == 0;
}

bool starts_with(const std::string& text, const char* prefix) {
    const std::size_t plen = std::strlen(prefix);
    return text.size() >= plen && text.compare(0u, plen, prefix) == 0;
}

struct ParsedHeader {
    std::uint32_t unpacked_len = 0;
    std::uint32_t packed_len = 0;
    std::uint32_t entry_count = 0;
    std::uint64_t directory_offset = 0;
};

bool parse_header(const std::uint8_t header16[16], std::uint64_t total_size, ParsedHeader& out) {
    if (total_size < 16u) {
        return false;
    }
    const auto hdr = block_decrypt(header16, 16u, kHeaderCipher);
    if (read_le32(hdr.data()) != kTha1Magic) {
        return false;
    }
    out.unpacked_len = read_le32(hdr.data() + 4u) - kCapacityBias;
    out.packed_len = read_le32(hdr.data() + 8u) - kPackedLenBias;
    out.entry_count = read_le32(hdr.data() + 12u) - kCountBias;
    if (out.entry_count == 0u || out.entry_count > kMaxEntryCount) {
        return false;
    }
    if (out.packed_len == 0u || out.packed_len > kMaxPackedIndexBytes ||
        out.packed_len > total_size - 16u) {
        return false;
    }
    if (out.unpacked_len == 0u || out.unpacked_len > kMaxUnpackedIndexBytes ||
        out.unpacked_len < out.entry_count * 16u) {
        return false;
    }
    out.directory_offset = total_size - out.packed_len;
    return true;
}

bool parse_directory(
    const std::uint8_t* packed_bytes,
    const ParsedHeader& hdr,
    std::vector<Entry>& entries) {
    const CipherKey dir_cipher{0x3eu, 0x9bu, 128u, hdr.packed_len};
    const auto decrypted = block_decrypt(packed_bytes, hdr.packed_len, dir_cipher);
    std::vector<std::uint8_t> table;
    if (!decompress_lzss(decrypted.data(), decrypted.size(), table, hdr.unpacked_len) ||
        table.size() != hdr.unpacked_len) {
        return false;
    }

    entries.clear();
    entries.reserve(hdr.entry_count);
    std::size_t cursor = 0u;
    for (std::uint32_t i = 0u; i < hdr.entry_count; ++i) {
        const std::size_t begin = cursor;
        while (cursor < table.size() && table[cursor] != 0u) {
            ++cursor;
        }
        if (cursor == table.size() || cursor == begin || cursor - begin > 1024u) {
            return false;
        }
        Entry e;
        e.name.assign(reinterpret_cast<const char*>(table.data() + begin), cursor - begin);
        cursor = begin + ((cursor - begin + 4u) & ~std::size_t(3u));
        if (cursor > table.size() || table.size() - cursor < 12u) {
            return false;
        }
        e.offset = read_le32(table.data() + cursor);
        e.size = read_le32(table.data() + cursor + 4u);
        e.reserved = read_le32(table.data() + cursor + 8u);
        cursor += 12u;

        if (e.offset < 16u || e.offset > hdr.directory_offset || e.size > kMaxEntryBytes) {
            return false;
        }
        if (!entries.empty()) {
            if (e.offset < entries.back().offset) {
                return false;
            }
            entries.back().compressed = e.offset - entries.back().offset;
        }
        entries.push_back(std::move(e));
    }
    if (entries.empty()) {
        return false;
    }
    entries.back().compressed = static_cast<std::uint32_t>(hdr.directory_offset - entries.back().offset);
    return true;
}

// Extracts Touhou game number from a `th<digits>_*.ver` marker, or returns -1.
int parse_ver_marker_game(const std::string& lower_name) {
    if (!starts_with(lower_name, "th") || !ends_with(lower_name, ".ver")) {
        return -1;
    }
    const std::size_t underscore = lower_name.find('_');
    if (underscore == std::string::npos || underscore <= 2u || underscore > 5u) {
        return -1;
    }
    int value = 0;
    for (std::size_t i = 2u; i < underscore; ++i) {
        const char ch = lower_name[i];
        if (ch < '0' || ch > '9') {
            return -1;
        }
        value = value * 10 + (ch - '0');
    }
    return value;
}

} // namespace

bool is_valid_content_archive(
    const std::uint8_t* bytes,
    std::size_t length,
    int game_number) noexcept {
    if (bytes == nullptr || length < 32u) {
        return false;
    }
    try {
        ParsedHeader hdr;
        if (!parse_header(bytes, static_cast<std::uint64_t>(length), hdr)) {
            return false;
        }
        std::vector<Entry> entries;
        if (!parse_directory(bytes + hdr.directory_offset, hdr, entries)) {
            return false;
        }

        bool has_bgm_fmt = false;
        bool has_any_anm = false;
        bool has_matching_ver = false;
        bool has_stage_or_title = false;
        bool has_th13_astral = false;

        for (const auto& entry : entries) {
            const std::string lower = to_lower_basename(entry.name);
            if (lower == "thbgm.fmt") {
                has_bgm_fmt = true;
            }
            if (ends_with(lower, ".anm")) {
                has_any_anm = true;
            }
            if (lower == "title.anm" || lower == "st01.ecl" || lower == "pl00.anm" ||
                lower == "title00.anm" || lower == "front.anm" || lower == "ascii.anm") {
                has_stage_or_title = true;
            }
            if (lower == "astral.anm") {
                has_th13_astral = true;
            }
            const int ver_game = parse_ver_marker_game(lower);
            if (ver_game > 0) {
                if (ver_game == game_number) {
                    has_matching_ver = true;
                } else {
                    // Reject archives explicitly stamped for another Touhou title.
                    return false;
                }
            }
        }

        if (!has_bgm_fmt || !has_any_anm) {
            return false;
        }
        if (has_matching_ver) {
            return true;
        }
        if (game_number == 13 && has_th13_astral) {
            return true;
        }
        return has_stage_or_title;
    } catch (...) {
        return false;
    }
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

ArchiveReader::~ArchiveReader() {
    close();
}

void ArchiveReader::close() {
    if (file_ != nullptr) {
        std::fclose(static_cast<std::FILE*>(file_));
        file_ = nullptr;
    }
    file_size_ = 0;
    entries_.clear();
    by_lower_name_.clear();
}

bool ArchiveReader::open(const std::string& path, int game_number) {
    close();
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (f == nullptr) {
        return false;
    }
    if (::fseeko(f, 0, SEEK_END) != 0) {
        std::fclose(f);
        return false;
    }
    const off_t end_pos = ::ftello(f);
    if (end_pos < 32 || ::fseeko(f, 0, SEEK_SET) != 0) {
        std::fclose(f);
        return false;
    }
    const auto total_size = static_cast<std::uint64_t>(end_pos);
    std::uint8_t header16[16];
    if (std::fread(header16, 1u, 16u, f) != 16u) {
        std::fclose(f);
        return false;
    }
    ParsedHeader hdr;
    if (!parse_header(header16, total_size, hdr)) {
        std::fclose(f);
        return false;
    }
    std::vector<std::uint8_t> packed(hdr.packed_len);
    if (::fseeko(f, static_cast<off_t>(hdr.directory_offset), SEEK_SET) != 0 ||
        std::fread(packed.data(), 1u, packed.size(), f) != packed.size()) {
        std::fclose(f);
        return false;
    }
    if (!parse_directory(packed.data(), hdr, entries_)) {
        std::fclose(f);
        return false;
    }
    by_lower_name_.reserve(entries_.size() * 2u);
    for (std::size_t i = 0u; i < entries_.size(); ++i) {
        by_lower_name_[to_lower_basename(entries_[i].name)] = i;
    }
    file_ = f;
    file_size_ = total_size;
    game_number_ = game_number;
    return true;
}

bool ArchiveReader::read_entry(const std::string& name, std::vector<std::uint8_t>& out) {
    out.clear();
    if (file_ == nullptr) {
        return false;
    }
    const std::string key = to_lower_basename(name);
    const auto it = by_lower_name_.find(key);
    if (it == by_lower_name_.end()) {
        return false;
    }
    const Entry& e = entries_[it->second];
    if (static_cast<std::uint64_t>(e.offset) > file_size_ ||
        static_cast<std::uint64_t>(e.compressed) > file_size_ - e.offset ||
        e.compressed > e.size || e.size > kMaxEntryBytes) {
        return false;
    }
    std::vector<std::uint8_t> raw(e.compressed);
    std::FILE* f = static_cast<std::FILE*>(file_);
    if (e.compressed > 0u) {
        if (::fseeko(f, static_cast<off_t>(e.offset), SEEK_SET) != 0 ||
            std::fread(raw.data(), 1u, raw.size(), f) != raw.size()) {
            return false;
        }
    }
    std::uint8_t sum = 0u;
    for (char ch : e.name) {
        sum = static_cast<std::uint8_t>(sum + static_cast<std::uint8_t>(static_cast<unsigned char>(ch)));
    }
    const CipherKey* table = (game_number_ == 13) ? kTh13Ciphers : kTh14Ciphers;
    auto decrypted = block_decrypt(raw.data(), raw.size(), table[sum & 7u]);
    if (e.compressed == e.size) {
        out = std::move(decrypted);
        return true;
    }
    if (!decompress_lzss(decrypted.data(), decrypted.size(), out, e.size) || out.size() != e.size) {
        out.clear();
        return false;
    }
    return true;
}

} // namespace touhou::tha1
