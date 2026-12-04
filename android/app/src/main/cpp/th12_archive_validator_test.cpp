#include "th12_archive_validator.hpp"

#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <string>
#include <utility>
#include <vector>

namespace {

using u8 = std::uint8_t;
using u32 = std::uint32_t;
using i32 = std::int32_t;
using i64 = std::int64_t;

struct CryptParams {
    u8 key;
    u8 step;
    u32 block;
    u32 limit;
};

void put_u16(std::vector<u8>& out, std::size_t at, std::uint16_t v) {
    out[at] = static_cast<u8>(v & 0xffu);
    out[at + 1u] = static_cast<u8>((v >> 8) & 0xffu);
}

void put_u32(std::vector<u8>& out, std::size_t at, u32 v) {
    for (int i = 0; i < 4; ++i) out[at + static_cast<std::size_t>(i)] = static_cast<u8>((v >> (8 * i)) & 0xffu);
}

void append_u32(std::vector<u8>& out, u32 v) {
    for (int i = 0; i < 4; ++i) out.push_back(static_cast<u8>((v >> (8 * i)) & 0xffu));
}

void resource_encrypt(const u8* in, u8* out, u32 size, CryptParams p) {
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
                out[cursor + linear] = static_cast<u8>(in[cursor + static_cast<u32>(pos)] ^ p.key);
                p.key = static_cast<u8>(p.key + p.step);
                ++linear;
            }
        }
        cursor += block;
        remaining -= static_cast<i64>(block);
        limit -= static_cast<i64>(block);
    }
    if (cursor < size) std::memcpy(out + cursor, in + cursor, size - cursor);
}

std::vector<u8> lzss_literals(const std::vector<u8>& in) {
    std::vector<u8> out;
    u8 byte = 0u;
    u8 mask = 0x80u;
    auto bit = [&](bool v) {
        if (v) byte |= mask;
        mask >>= 1;
        if (mask == 0u) {
            out.push_back(byte);
            byte = 0u;
            mask = 0x80u;
        }
    };
    for (u8 c : in) {
        bit(true);
        for (int b = 7; b >= 0; --b) bit(((c >> b) & 1u) != 0u);
    }
    bit(false);
    for (int b = 0; b < 13; ++b) bit(false);
    if (mask != 0x80u) out.push_back(byte);
    return out;
}

std::vector<u8> build_tha1(const std::vector<std::pair<std::string, std::vector<u8>>>& files) {
    constexpr CryptParams ciphers[8]{
        {0x1bu, 0x73u, 0x40u, 0x3800u}, {0x51u, 0x9eu, 0x40u, 0x4000u},
        {0xc1u, 0x15u, 0x400u, 0x2c00u}, {0x03u, 0x91u, 0x80u, 0x6400u},
        {0xabu, 0xdcu, 0x80u, 0x6e00u}, {0x12u, 0x43u, 0x200u, 0x3c00u},
        {0x35u, 0x79u, 0x400u, 0x3c00u}, {0x99u, 0x7du, 0x80u, 0x2800u},
    };
    std::vector<u8> out(16u, 0u);
    std::vector<u8> table;
    for (const auto& [name, content] : files) {
        const u32 at = static_cast<u32>(out.size());
        u8 sum = 0u;
        for (char ch : name) sum = static_cast<u8>(sum + static_cast<u8>(ch));
        const auto compressed = lzss_literals(content);
        const auto& stored = compressed.size() < content.size() ? compressed : content;
        std::vector<u8> encoded(stored.size());
        resource_encrypt(stored.data(), encoded.data(), static_cast<u32>(stored.size()), ciphers[sum & 7u]);
        out.insert(out.end(), encoded.begin(), encoded.end());

        table.insert(table.end(), name.begin(), name.end());
        const std::size_t pad = 4u - (name.size() % 4u);
        table.insert(table.end(), pad, 0u);
        append_u32(table, at);
        append_u32(table, static_cast<u32>(content.size()));
        append_u32(table, 0u);
    }
    table.insert(table.end(), 16u, 0u);
    const auto packed_plain = lzss_literals(table);
    std::vector<u8> packed(packed_plain.size());
    resource_encrypt(packed_plain.data(), packed.data(), static_cast<u32>(packed.size()),
                     {0x3eu, 0x9bu, 0x80u, static_cast<u32>(packed.size())});
    out.insert(out.end(), packed.begin(), packed.end());

    std::vector<u8> header{'T', 'H', 'A', '1'};
    append_u32(header, static_cast<u32>(table.size()) + 123456789u);
    append_u32(header, static_cast<u32>(packed.size()) + 987654321u);
    append_u32(header, static_cast<u32>(files.size()) + 135792468u);
    resource_encrypt(header.data(), out.data(), 16u, {0x1bu, 0x37u, 16u, 16u});
    return out;
}

std::vector<u8> build_synthetic_th12_exe() {
    // One PE section mapped at image_base 0x400000, RVA 0xa0000..0xc0000 -> file offset 0x400.
    constexpr u32 base = 0x400000u;
    constexpr u32 sec_va = 0xa0000u;
    constexpr u32 sec_raw = 0x400u;
    constexpr u32 sec_size = 0x20000u;
    std::vector<u8> exe(sec_raw + sec_size, 0u);
    exe[0] = 'M';
    exe[1] = 'Z';
    const u32 pe = 0x80u;
    put_u32(exe, 0x3cu, pe);
    std::memcpy(&exe[pe], "PE\0\0", 4);
    put_u16(exe, pe + 6u, 1u);      // 1 section
    put_u16(exe, pe + 20u, 0xe0u);  // optional header size
    put_u32(exe, pe + 24u + 28u, base);

    const u32 sec = pe + 24u + 0xe0u;
    put_u32(exe, sec + 8u, sec_size);   // VirtualSize
    put_u32(exe, sec + 12u, sec_va);    // VirtualAddress
    put_u32(exe, sec + 16u, sec_size);  // SizeOfRawData
    put_u32(exe, sec + 20u, sec_raw);   // PointerToRawData

    auto va_off = [&](u32 va) -> std::size_t {
        return static_cast<std::size_t>(sec_raw + (va - base - sec_va));
    };

    // Bullet visual table: 31 rows of 0xd0 at 0x4af280.
    for (u32 i = 0u; i < 31u; ++i) {
        put_u32(exe, va_off(0x4af280u + i * 0xd0u), i + 10u);
    }

    // Sound table: 60 records of 20 bytes at 0x4ae5a0 + pointer table at 0x4aea50.
    u32 str_va = 0x4b4000u;
    for (u32 i = 0u; i < 60u; ++i) {
        const std::size_t r = va_off(0x4ae5a0u + i * 20u);
        put_u32(exe, r, i);      // unique id
        put_u32(exe, r + 4u, i); // name_index
        put_u32(exe, va_off(0x4aea50u + i * 4u), str_va);
        const std::string s = "se_test" + std::to_string(i) + ".wav";
        std::memcpy(&exe[va_off(str_va)], s.c_str(), s.size() + 1u);
        str_va += static_cast<u32>(s.size()) + 1u;
    }

    // Camera near/far planes at 0x4a3e14.
    const float near_p = 100.0f;
    const float far_p = 10000.0f;
    std::memcpy(&exe[va_off(0x4a3e14u)], &near_p, 4);
    std::memcpy(&exe[va_off(0x4a3e18u)], &far_p, 4);
    return exe;
}

void write_file(const std::filesystem::path& p, const std::vector<u8>& data) {
    FILE* f = std::fopen(p.string().c_str(), "wb");
    assert(f != nullptr);
    assert(std::fwrite(data.data(), 1, data.size(), f) == data.size());
    std::fclose(f);
}

} // namespace

int main() {
    namespace fs = std::filesystem;
    const fs::path tmp = fs::temp_directory_path() / "th12_validator_test_dir";
    fs::remove_all(tmp);
    fs::create_directories(tmp);

    // 1. Valid TH12 archive with th12_100b.ver + pl02a/b.sht.
    const auto valid_dat = build_tha1({
        {"th12_100b.ver", {'1', '.', '0', '0', 'b'}},
        {"pl02a.sht", {1, 2, 3, 4}},
        {"pl02b.sht", {5, 6, 7, 8}},
    });
    assert(th12_validation::is_valid_content_archive_bytes(valid_dat));
    write_file(tmp / "th12.dat", valid_dat);
    assert(th12_validation::is_valid_content_archive((tmp / "th12.dat").string()));

    // 2. Reject TH11 archive (has th11_100a.ver).
    const auto th11_dat = build_tha1({
        {"th11_100a.ver", {'1'}},
        {"default.ecl", {1, 2}},
        {"pl00a.sht", {3, 4}},
    });
    assert(!th12_validation::is_valid_content_archive_bytes(th11_dat));

    // 3. Reject generic THA1 without TH12 sentinels.
    const auto generic_dat = build_tha1({{"hello.txt", {'h', 'i'}}});
    assert(!th12_validation::is_valid_content_archive_bytes(generic_dat));

    // 4. Valid synthetic TH12 1.00b executable.
    auto valid_exe = build_synthetic_th12_exe();
    assert(th12_validation::is_valid_executable_bytes(valid_exe));
    write_file(tmp / "th12.exe", valid_exe);
    assert(th12_validation::is_valid_executable((tmp / "th12.exe").string()));

    // 5. Reject broken sound table / wrong exe.
    auto bad_exe = valid_exe;
    bad_exe[0] = 'X';
    assert(!th12_validation::is_valid_executable_bytes(bad_exe));

    // 6. Valid and invalid thbgm.dat.
    std::vector<u8> good_bgm(32u, 0u);
    std::memcpy(good_bgm.data(), "ZWAV", 4);
    write_file(tmp / "thbgm.dat", good_bgm);
    assert(th12_validation::is_valid_bgm_archive((tmp / "thbgm.dat").string()));

    std::vector<u8> bad_bgm(32u, 0u);
    std::memcpy(bad_bgm.data(), "RIFF", 4);
    write_file(tmp / "bad_bgm.dat", bad_bgm);
    assert(!th12_validation::is_valid_bgm_archive((tmp / "bad_bgm.dat").string()));

    fs::remove_all(tmp);
    std::printf("th12_archive_validator_test: ALL PASSED\n");
    return 0;
}
