#include "th12_archive_validator.hpp"

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>

namespace th12_validation {
namespace {

using u8 = std::uint8_t;
using u16 = std::uint16_t;
using u32 = std::uint32_t;
using u64 = std::uint64_t;
using i32 = std::int32_t;
using i64 = std::int64_t;

struct CryptParams {
    u8 key;
    u8 step;
    u32 block;
    u32 limit;
};

u16 read_u16_le(const u8* p) noexcept {
    return static_cast<u16>(static_cast<u16>(p[0]) | (static_cast<u16>(p[1]) << 8));
}

u32 read_u32_le(const u8* p) noexcept {
    return static_cast<u32>(p[0]) |
           (static_cast<u32>(p[1]) << 8) |
           (static_cast<u32>(p[2]) << 16) |
           (static_cast<u32>(p[3]) << 24);
}

void resource_decrypt(const u8* in, u8* out, u32 size, CryptParams p) noexcept {
    if (p.block == 0u) return;
    const u32 rem = size % p.block;
    const u32 untouched = (rem < p.block / 4u ? rem : 0u) + (size & 1u);
    i64 remaining = static_cast<i64>(size) - static_cast<i64>(untouched);
    i64 limit = static_cast<i64>(p.limit);
    u32 cursor = 0u;
    while (remaining > 0 && limit > 0) {
        const u32 block = std::min<u32>(p.block, static_cast<u32>(remaining));
        u32 linear = 0u;
        for (i32 parity = 1; parity <= 2; ++parity) {
            for (i32 pos = static_cast<i32>(block) - parity; pos >= 0; pos -= 2) {
                out[cursor + static_cast<u32>(pos)] = static_cast<u8>(in[cursor + linear] ^ p.key);
                p.key = static_cast<u8>(p.key + p.step);
                ++linear;
            }
        }
        cursor += block;
        remaining -= static_cast<i64>(block);
        limit -= static_cast<i64>(block);
    }
    if (cursor < size) {
        std::memcpy(out + cursor, in + cursor, size - cursor);
    }
}

bool lzss_decode(const u8* input, u32 size, u8* output, u32 capacity, u32& written) noexcept {
    u8 dictionary[8192]{};
    u32 cursor = 0u;
    u32 head = 1u;
    u8 mask = 0x80u;
    u8 byte = 0u;
    written = 0u;

    auto read_bit = [&]() noexcept -> u32 {
        if (mask == 0x80u) {
            byte = cursor < size ? input[cursor++] : 0u;
        }
        const u32 bit = (byte & mask) != 0u ? 1u : 0u;
        mask >>= 1;
        if (mask == 0u) mask = 0x80u;
        return bit;
    };

    auto read_bits = [&](u32 n) noexcept -> u32 {
        u32 value = 0u;
        while (n-- > 0u) {
            value = (value << 1) | read_bit();
        }
        return value;
    };

    auto emit = [&](u8 v) noexcept {
        output[written++] = v;
        dictionary[head] = v;
        head = (head + 1u) & 8191u;
    };

    for (;;) {
        if (read_bit() != 0u) {
            if (written == capacity) return false;
            emit(static_cast<u8>(read_bits(8u)));
        } else {
            const u32 offset = read_bits(13u);
            if (offset == 0u) return true;
            const u32 length = read_bits(4u) + 3u;
            if (length > capacity - written) return false;
            for (u32 i = 0u; i < length; ++i) {
                emit(dictionary[(offset + i) & 8191u]);
            }
        }
    }
}

std::string to_lower_ascii(std::string s) {
    for (char& ch : s) {
        ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
    }
    return s;
}

bool ends_with(const std::string& s, const char* suffix) {
    const std::size_t n = std::strlen(suffix);
    return s.size() >= n && s.compare(s.size() - n, n, suffix) == 0;
}

bool starts_with(const std::string& s, const char* prefix) {
    const std::size_t n = std::strlen(prefix);
    return s.size() >= n && s.compare(0, n, prefix) == 0;
}

struct PeImage {
    const std::vector<u8>& bytes;
    u32 image_base = 0u;
    struct Section {
        u32 va;
        u32 vsize;
        u32 raw;
        u32 rsize;
    };
    std::vector<Section> sections;

    bool parse() {
        if (bytes.size() < 0x100u || bytes[0] != 'M' || bytes[1] != 'Z') return false;
        const u32 pe = read_u32_le(&bytes[0x3cu]);
        if (pe > bytes.size() || bytes.size() - pe < 0xf8u) return false;
        if (std::memcmp(&bytes[pe], "PE\0\0", 4) != 0) return false;
        const u32 count = read_u16_le(&bytes[pe + 6u]);
        const u32 optional = read_u16_le(&bytes[pe + 20u]);
        image_base = read_u32_le(&bytes[pe + 24u + 28u]);
        const u64 table_u64 = static_cast<u64>(pe) + 24u + optional;
        const u64 table_end = table_u64 + static_cast<u64>(count) * 40u;
        if (table_end > bytes.size()) return false;
        sections.reserve(count);
        for (u32 i = 0u; i < count; ++i) {
            const u8* s = &bytes[static_cast<std::size_t>(table_u64) + i * 40u];
            sections.push_back({
                read_u32_le(s + 12u),
                read_u32_le(s + 8u),
                read_u32_le(s + 20u),
                read_u32_le(s + 16u),
            });
        }
        return true;
    }

    const u8* at(u32 va, u32 length) const noexcept {
        if (va < image_base) return nullptr;
        const u32 rva = va - image_base;
        for (const auto& s : sections) {
            if (rva < s.va) continue;
            const u32 delta = rva - s.va;
            const u32 span = std::max(s.vsize, s.rsize);
            if (length > span || delta > span - length) continue;
            if (length > s.rsize || delta > s.rsize - length) return nullptr;
            const u64 offset = static_cast<u64>(s.raw) + delta;
            if (offset > bytes.size() || length > bytes.size() - offset) return nullptr;
            return &bytes[static_cast<std::size_t>(offset)];
        }
        return nullptr;
    }
};

} // namespace

bool is_valid_content_archive_bytes(const std::vector<u8>& bytes) {
    if (bytes.size() < 32u || bytes.size() > 0xffffffffu) return false;
    const u32 total_size = static_cast<u32>(bytes.size());

    u8 header[16]{};
    resource_decrypt(bytes.data(), header, 16u, {0x1bu, 0x37u, 16u, 16u});
    if (std::memcmp(header, "THA1", 4) != 0) return false;

    const u32 unpacked = read_u32_le(header + 4u) - 123456789u;
    const u32 packed = read_u32_le(header + 8u) - 987654321u;
    const u32 count = read_u32_le(header + 12u) - 135792468u;
    if (count == 0u || count > 100000u || packed == 0u || packed > total_size - 16u ||
        unpacked > 64u * 1024u * 1024u || unpacked < count * 16u) {
        return false;
    }

    const u32 table_at = total_size - packed;
    std::vector<u8> decoded(packed);
    std::vector<u8> table(unpacked);
    resource_decrypt(bytes.data() + table_at, decoded.data(), packed, {0x3eu, 0x9bu, 0x80u, packed});

    u32 written = 0u;
    if (!lzss_decode(decoded.data(), packed, table.data(), unpacked, written) || written != unpacked) {
        return false;
    }

    u32 cursor = 0u;
    u32 prev_offset = 0u;
    bool has_prev = false;
    bool has_th12_ver = false;
    bool has_other_ver = false;
    bool has_pl02a = false;
    bool has_pl02b = false;
    bool has_default_ecl = false;
    bool has_pl00a = false;
    bool has_title_v = false;
    bool has_sig_anm = false;

    for (u32 i = 0u; i < count; ++i) {
        const u32 begin = cursor;
        while (cursor < unpacked && table[cursor] != 0u) ++cursor;
        if (cursor == unpacked || cursor == begin || cursor - begin > 1024u) return false;

        const std::string name = to_lower_ascii(
            std::string(reinterpret_cast<const char*>(table.data() + begin), cursor - begin));

        cursor = begin + ((cursor - begin + 4u) & ~3u);
        if (cursor > unpacked || unpacked - cursor < 12u) return false;

        const u32 offset = read_u32_le(table.data() + cursor);
        const u32 size = read_u32_le(table.data() + cursor + 4u);
        cursor += 12u;

        if (offset < 16u || offset > table_at || size > 64u * 1024u * 1024u) return false;
        if (has_prev && offset < prev_offset) return false;
        prev_offset = offset;
        has_prev = true;

        if (ends_with(name, ".ver")) {
            if (starts_with(name, "th12")) {
                has_th12_ver = true;
            } else if (starts_with(name, "th")) {
                has_other_ver = true;
            }
        }
        if (name == "pl02a.sht") has_pl02a = true;
        if (name == "pl02b.sht") has_pl02b = true;
        if (name == "default.ecl") has_default_ecl = true;
        if (name == "pl00a.sht") has_pl00a = true;
        if (name == "title_v.anm") has_title_v = true;
        if (name == "sig.anm") has_sig_anm = true;
    }

    if (has_other_ver) return false;
    return has_th12_ver ||
           (has_pl02a && has_pl02b) ||
           (has_default_ecl && has_pl00a && (has_title_v || has_sig_anm));
}

bool is_valid_content_archive(const std::string& path) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    if (std::fseek(f, 0, SEEK_END) != 0) {
        std::fclose(f);
        return false;
    }
    const long length = std::ftell(f);
    if (length < 32 || static_cast<u64>(length) > 0xffffffffu) {
        std::fclose(f);
        return false;
    }
    const u32 total_size = static_cast<u32>(length);

    u8 raw_header[16]{};
    u8 header[16]{};
    if (std::fseek(f, 0, SEEK_SET) != 0 || std::fread(raw_header, 1, 16, f) != 16) {
        std::fclose(f);
        return false;
    }
    resource_decrypt(raw_header, header, 16u, {0x1bu, 0x37u, 16u, 16u});
    if (std::memcmp(header, "THA1", 4) != 0) {
        std::fclose(f);
        return false;
    }

    const u32 unpacked = read_u32_le(header + 4u) - 123456789u;
    const u32 packed = read_u32_le(header + 8u) - 987654321u;
    const u32 count = read_u32_le(header + 12u) - 135792468u;
    if (count == 0u || count > 100000u || packed == 0u || packed > total_size - 16u ||
        unpacked > 64u * 1024u * 1024u || unpacked < count * 16u) {
        std::fclose(f);
        return false;
    }

    const u32 table_at = total_size - packed;
    std::vector<u8> encoded(packed);
    if (std::fseek(f, static_cast<long>(table_at), SEEK_SET) != 0 ||
        std::fread(encoded.data(), 1, packed, f) != packed) {
        std::fclose(f);
        return false;
    }
    std::fclose(f);

    std::vector<u8> decoded(packed);
    std::vector<u8> table(unpacked);
    resource_decrypt(encoded.data(), decoded.data(), packed, {0x3eu, 0x9bu, 0x80u, packed});
    u32 written = 0u;
    if (!lzss_decode(decoded.data(), packed, table.data(), unpacked, written) || written != unpacked) {
        return false;
    }

    u32 cursor = 0u;
    u32 prev_offset = 0u;
    bool has_prev = false;
    bool has_th12_ver = false;
    bool has_other_ver = false;
    bool has_pl02a = false;
    bool has_pl02b = false;
    bool has_default_ecl = false;
    bool has_pl00a = false;
    bool has_title_v = false;
    bool has_sig_anm = false;

    for (u32 i = 0u; i < count; ++i) {
        const u32 begin = cursor;
        while (cursor < unpacked && table[cursor] != 0u) ++cursor;
        if (cursor == unpacked || cursor == begin || cursor - begin > 1024u) return false;

        const std::string name = to_lower_ascii(
            std::string(reinterpret_cast<const char*>(table.data() + begin), cursor - begin));

        cursor = begin + ((cursor - begin + 4u) & ~3u);
        if (cursor > unpacked || unpacked - cursor < 12u) return false;

        const u32 offset = read_u32_le(table.data() + cursor);
        const u32 size = read_u32_le(table.data() + cursor + 4u);
        cursor += 12u;

        if (offset < 16u || offset > table_at || size > 64u * 1024u * 1024u) return false;
        if (has_prev && offset < prev_offset) return false;
        prev_offset = offset;
        has_prev = true;

        if (ends_with(name, ".ver")) {
            if (starts_with(name, "th12")) {
                has_th12_ver = true;
            } else if (starts_with(name, "th")) {
                has_other_ver = true;
            }
        }
        if (name == "pl02a.sht") has_pl02a = true;
        if (name == "pl02b.sht") has_pl02b = true;
        if (name == "default.ecl") has_default_ecl = true;
        if (name == "pl00a.sht") has_pl00a = true;
        if (name == "title_v.anm") has_title_v = true;
        if (name == "sig.anm") has_sig_anm = true;
    }

    if (has_other_ver) return false;
    return has_th12_ver ||
           (has_pl02a && has_pl02b) ||
           (has_default_ecl && has_pl00a && (has_title_v || has_sig_anm));
}

bool is_valid_executable_bytes(const std::vector<u8>& bytes) {
    PeImage image{bytes, 0u, {}};
    if (!image.parse()) return false;

    // 31 bullet visual rows of 0xd0 bytes at VA 0x4af280.
    const u8* rows = image.at(0x4af280u, 31u * 0xd0u);
    if (!rows) return false;
    for (u32 i = 0u; i < 31u; ++i) {
        const i32 script = static_cast<i32>(read_u32_le(rows + i * 0xd0u));
        if (script < 0 || script > 4096) return false;
    }

    // 60 sound records of 20 bytes at VA 0x4ae5a0 + name pointer table at 0x4aea50.
    std::vector<i32> sound_ids;
    sound_ids.reserve(60u);
    for (u32 i = 0u; i < 60u; ++i) {
        const u8* r = image.at(0x4ae5a0u + i * 20u, 20u);
        if (!r) return false;
        const u32 name_index = read_u32_le(r + 4u);
        if (name_index > 256u) return false;
        const u8* ptr = image.at(0x4aea50u + name_index * 4u, 4u);
        if (!ptr) return false;
        const u32 name_va = read_u32_le(ptr);
        const u8* name = image.at(name_va, 1u);
        if (!name) return false;
        std::string file;
        for (u32 n = 0u; n < 200u; ++n) {
            const u8* c = image.at(name_va + n, 1u);
            if (!c || *c == 0u) break;
            file.push_back(static_cast<char>(*c));
        }
        if (file.size() < 8u || !starts_with(file, "se_") || !ends_with(file, ".wav")) {
            return false;
        }
        sound_ids.push_back(static_cast<i32>(read_u32_le(r)));
    }
    std::sort(sound_ids.begin(), sound_ids.end());
    for (std::size_t i = 1u; i < sound_ids.size(); ++i) {
        if (sound_ids[i] == sound_ids[i - 1u]) return false;
    }

    // Camera near/far planes at VA 0x4a3e14.
    const u8* planes = image.at(0x4a3e14u, 8u);
    if (!planes) return false;
    float near_plane = 0.0f;
    float far_plane = 0.0f;
    std::memcpy(&near_plane, planes, 4);
    std::memcpy(&far_plane, planes + 4, 4);
    if (!(near_plane > 0.0f && far_plane > near_plane && far_plane < 100000.0f)) {
        return false;
    }
    return true;
}

bool is_valid_executable(const std::string& path) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    if (std::fseek(f, 0, SEEK_END) != 0) {
        std::fclose(f);
        return false;
    }
    const long size = std::ftell(f);
    if (size < 0x100 || size > 64l * 1024l * 1024l) {
        std::fclose(f);
        return false;
    }
    if (std::fseek(f, 0, SEEK_SET) != 0) {
        std::fclose(f);
        return false;
    }
    std::vector<u8> bytes(static_cast<std::size_t>(size));
    const bool ok = std::fread(bytes.data(), 1, bytes.size(), f) == bytes.size();
    std::fclose(f);
    return ok && is_valid_executable_bytes(bytes);
}

bool is_valid_bgm_archive(const std::string& path) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    if (std::fseek(f, 0, SEEK_END) != 0) {
        std::fclose(f);
        return false;
    }
    const long size = std::ftell(f);
    if (size <= 16) {
        std::fclose(f);
        return false;
    }
    u8 magic[4]{};
    const bool ok = std::fseek(f, 0, SEEK_SET) == 0 &&
                    std::fread(magic, 1, 4, f) == 4 &&
                    std::memcmp(magic, "ZWAV", 4) == 0;
    std::fclose(f);
    return ok;
}

} // namespace th12_validation
