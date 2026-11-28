#ifndef TOUHOU_ANDROID_PBG4_VALIDATOR_HPP
#define TOUHOU_ANDROID_PBG4_VALIDATOR_HPP
#include <cstddef>
#include <cstdint>
namespace th07::importcheck {
// Checks the PBG4 structure and safely decompresses only the small version marker.
bool has_supported_game_version(const std::uint8_t* bytes, std::size_t length) noexcept;
}
#endif
