#ifndef TOUHOU_ANDROID_TH10_ARCHIVE_VALIDATOR_HPP
#define TOUHOU_ANDROID_TH10_ARCHIVE_VALIDATOR_HPP

#include <cstddef>
#include <cstdint>

namespace th10::importcheck {

// Validates a TH10 THA1 archive (`th10.dat`): decrypts the 16-byte header,
// verifies the `THA1` magic and biased index lengths/count, decrypts and
// bounded-LZSS-decompresses the trailing entry table, checks monotonic
// in-bounds entry offsets, and confirms required TH10 startup entries
// (`thbgm.fmt` plus core TH10 startup/stage resources such as `sig.anm` /
// `front.anm` and `stage01.std` / `st01logo.anm`).
bool is_valid_tha1_content(const std::uint8_t* bytes, std::size_t length) noexcept;

// Validates a TH10 retail BGM archive (`thbgm.dat`) from its leading header
// bytes and total file size (`ZWAV` magic, non-empty payload).
bool is_valid_bgm_header(
    const std::uint8_t* header,
    std::size_t header_length,
    std::uint64_t total_file_size) noexcept;

} // namespace th10::importcheck

#endif
