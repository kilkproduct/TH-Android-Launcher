#ifndef TOUHOU_ANDROID_PBGZ_VALIDATOR_HPP
#define TOUHOU_ANDROID_PBGZ_VALIDATOR_HPP

#include <cstddef>
#include <cstdint>

namespace th08::importcheck {

// Validates a TH08 PBGZ archive (`th08.dat`): decrypts the biased header and
// file table, runs bounded LZSS decompression, checks entry bounds, and
// confirms required startup entries (`th08_0100d.ver` and `thbgm.fmt`).
bool is_valid_pbgz_content(const std::uint8_t* bytes, std::size_t length) noexcept;

// Validates a T8PK repacked archive header (`th08.pak` with kind 1, or
// `thbgm.pak` with kind 2) with bounds-checked manifest placement.
bool is_valid_t8pk_archive(
    const std::uint8_t* bytes,
    std::size_t length,
    std::uint32_t expected_kind) noexcept;

// Validates either a PBGZ `th08.dat` or a T8PK content `th08.pak`.
bool is_valid_content_archive(const std::uint8_t* bytes, std::size_t length) noexcept;

// Validates a TH08 BGM archive: either raw `thbgm.dat` (ZWAV v1, format 0x800)
// or repacked T8PK BGM (`thbgm.pak`, kind 2).
bool is_valid_bgm_archive(const std::uint8_t* bytes, std::size_t length) noexcept;

// Validates a TH08 BGM archive from its leading header bytes and total file size
// (avoids mapping a 400+ MiB `thbgm.dat` just to check its header).
bool is_valid_bgm_header(
    const std::uint8_t* header,
    std::size_t header_length,
    std::uint64_t total_file_size) noexcept;

} // namespace th08::importcheck

#endif
