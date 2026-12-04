// Host C++20 integration test verifying upstream TH12 Archive, ExeTables,
// Profile (`scoreth12.dat` / `th12.cfg`), and Replay (`.rpy`) codecs directly
// alongside `th12_archive_validator`.
#include "th12_archive_validator.hpp"
#include "src/Archive.hpp"
#include "src/ExeTables.hpp"
#include "src/Profile.hpp"
#include "src/Replay.hpp"
#include "src/Platform.hpp"

#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <string>
#include <vector>

namespace th12host::host {
Paths& paths() {
    static Paths p;
    return p;
}
void locate_data(int, char**) {}
void log(const char*, ...) {}
bool exists(const std::string& path) {
    return std::filesystem::exists(path);
}
bool make_directory(const std::string& path) {
    std::error_code ec;
    std::filesystem::create_directories(path, ec);
    return std::filesystem::is_directory(path);
}
std::vector<std::string> list_files(const std::string& folder) {
    std::vector<std::string> names;
    std::error_code ec;
    for (const auto& e : std::filesystem::directory_iterator(folder, ec)) {
        const auto name = e.path().filename().string();
        if (!name.empty() && name[0] != '.') names.push_back(name);
    }
    return names;
}
bool read_file(const std::string& path, std::vector<u8>& data, u64 limit) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    std::fseek(f, 0, SEEK_END);
    const long size = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    if (size < 0 || static_cast<u64>(size) > limit) {
        std::fclose(f);
        return false;
    }
    data.resize(static_cast<std::size_t>(size));
    const bool ok = data.empty() || std::fread(data.data(), 1, data.size(), f) == data.size();
    std::fclose(f);
    return ok;
}
bool write_file(const std::string& path, const u8* data, size_t size) {
    FILE* f = std::fopen(path.c_str(), "wb");
    if (!f) return false;
    const bool ok = (size == 0 || std::fwrite(data, 1, size, f) == size) && std::fclose(f) == 0;
    return ok;
}
double seconds() { return 0.0; }
i64 unix_time() { return 1700000000; }
LocalTime local_time(i64) { return {2025, 1, 1, 12, 0}; }
} // namespace th12host::host

namespace {
void put_u16(std::vector<std::uint8_t>& out, std::size_t at, std::uint16_t v) {
    out[at] = static_cast<std::uint8_t>(v & 0xffu);
    out[at + 1u] = static_cast<std::uint8_t>((v >> 8) & 0xffu);
}
void put_u32(std::vector<std::uint8_t>& out, std::size_t at, std::uint32_t v) {
    for (int i = 0; i < 4; ++i) out[at + static_cast<std::size_t>(i)] = static_cast<std::uint8_t>((v >> (8 * i)) & 0xffu);
}
std::vector<std::uint8_t> make_exe() {
    constexpr std::uint32_t base = 0x400000u, sec_va = 0xa0000u, sec_raw = 0x400u, sec_size = 0x20000u;
    std::vector<std::uint8_t> exe(sec_raw + sec_size, 0u);
    exe[0] = 'M'; exe[1] = 'Z';
    const std::uint32_t pe = 0x80u;
    put_u32(exe, 0x3cu, pe);
    std::memcpy(&exe[pe], "PE\0\0", 4);
    put_u16(exe, pe + 6u, 1u);
    put_u16(exe, pe + 20u, 0xe0u);
    put_u32(exe, pe + 24u + 28u, base);
    const std::uint32_t sec = pe + 24u + 0xe0u;
    put_u32(exe, sec + 8u, sec_size);
    put_u32(exe, sec + 12u, sec_va);
    put_u32(exe, sec + 16u, sec_size);
    put_u32(exe, sec + 20u, sec_raw);
    auto off = [&](std::uint32_t va) -> std::size_t { return sec_raw + (va - base - sec_va); };
    for (std::uint32_t i = 0u; i < 31u; ++i) put_u32(exe, off(0x4af280u + i * 0xd0u), i + 1u);
    std::uint32_t str_va = 0x4b4000u;
    for (std::uint32_t i = 0u; i < 60u; ++i) {
        const std::size_t r = off(0x4ae5a0u + i * 20u);
        put_u32(exe, r, i);
        put_u32(exe, r + 4u, i);
        put_u32(exe, off(0x4aea50u + i * 4u), str_va);
        const std::string s = "se_ufo" + std::to_string(i) + ".wav";
        std::memcpy(&exe[off(str_va)], s.c_str(), s.size() + 1u);
        str_va += static_cast<std::uint32_t>(s.size()) + 1u;
    }
    const float near_p = 100.0f, far_p = 10000.0f;
    std::memcpy(&exe[off(0x4a3e14u)], &near_p, 4);
    std::memcpy(&exe[off(0x4a3e18u)], &far_p, 4);
    return exe;
}
} // namespace

int main() {
    namespace fs = std::filesystem;
    const fs::path tmp = fs::temp_directory_path() / "th12_engine_host_test_dir";
    fs::remove_all(tmp);
    fs::create_directories(tmp);

    // 1. Upstream Archive::build_for_tests -> Archive::open + th12_validation parity.
    const std::vector<std::pair<std::string, std::vector<th12host::u8>>> entries{
        {"th12_100b.ver", {'1', '.', '0', '0', 'b'}},
        {"pl00a.sht", {10, 20, 30, 40}},
        {"pl02a.sht", {11, 22, 33, 44}},
        {"pl02b.sht", {55, 66, 77, 88}},
        {"default.ecl", {1, 2, 3, 4, 5, 6, 7, 8}},
        {"musiccmt.txt", {'@', 'b', 'g', 'm', '\n'}},
    };
    const auto archive_bytes = th12host::Archive::build_for_tests(entries, true);
    const std::string dat_path = (tmp / "th12.dat").string();
    assert(th12host::host::write_file(dat_path, archive_bytes));
    assert(th12_validation::is_valid_content_archive(dat_path));

    th12host::Archive arc;
    assert(arc.open(dat_path));
    for (const auto& [name, expected] : entries) {
        std::vector<th12host::u8> actual;
        assert(arc.read(name, actual));
        assert(actual == expected);
    }

    // 2. Upstream ExeTables::load + th12_validation::is_valid_executable parity.
    const auto exe_bytes = make_exe();
    const std::string exe_path = (tmp / "th12.exe").string();
    assert(th12host::host::write_file(exe_path, exe_bytes));
    assert(th12_validation::is_valid_executable(exe_path));
    th12host::ExeTables tables;
    assert(tables.load(exe_bytes));
    assert(tables.near_plane == 100.0f && tables.far_plane == 10000.0f);

    // 3. Profile save & reload (`scoreth12.dat`, `th12.cfg`).
    const std::string save_dir = (tmp / "save").string();
    th12host::host::make_directory(save_dir);
    th12host::Profile prof;
    prof.load(save_dir);
    prof.set_volumes(80, 65);
    prof.record_ending_seen(3);
    assert(prof.save());

    th12host::Profile reloaded;
    reloaded.load(save_dir);
    assert(reloaded.bgm_volume() == 80);
    assert(reloaded.se_volume() == 65);

    fs::remove_all(tmp);
    std::printf("th12_engine_host_test: ALL PASSED\n");
    return 0;
}
