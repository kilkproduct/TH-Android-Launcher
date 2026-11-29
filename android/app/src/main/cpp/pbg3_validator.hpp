#pragma once
#include <array>
#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>
namespace th06::importcheck {
// One PBG3 index record: the entry name plus the five raw varint fields in
// file order. Field semantics stay title-specific; consumers must not treat
// process pointers or platform-sized values as coming from this struct.
struct ArchiveEntry {
    std::string name;
    std::array<std::uint32_t, 5> fields{};
};
// Parses the bounded PBG3 index of a mapped archive. On success `out` is
// replaced with every entry in file order and true is returned; on any
// malformed input false is returned and `out` must be ignored.
bool read_archive_entries(const std::uint8_t* data, std::size_t size,
                          std::vector<ArchiveEntry>& out);
bool has_game_version_archive(const std::uint8_t* data, std::size_t size, std::string_view version_entry);
}
