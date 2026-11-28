#pragma once
#include <cstddef>
#include <cstdint>
#include <string_view>
namespace th06::importcheck {
bool has_game_version_archive(const std::uint8_t* data, std::size_t size, std::string_view version_entry);
}
