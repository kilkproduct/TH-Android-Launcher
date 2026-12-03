#ifndef TOUHOU_ANDROID_TH09_ARCHIVE_VALIDATOR_HPP
#define TOUHOU_ANDROID_TH09_ARCHIVE_VALIDATOR_HPP

#include <cstddef>
#include <cstdint>

namespace th09::importcheck {

// Validates a TH09 PBGZ archive (`th09.dat`): decrypts the biased header and
// file table, runs bounded LZSS decompression, checks entry offsets, and
// confirms required TH09 startup entries (`thbgm.fmt` plus a TH09-specific
// entry such as `title01.anm` or `pl15.sht`, distinguishing it from `th08.dat`).
bool is_valid_pbgz_content(const std::uint8_t* bytes, std::size_t length) noexcept;

// Validates a TH09 retail BGM archive (`thbgm.dat`) from its leading header
// bytes and total file size (`ZWAV` magic, non-empty payload).
bool is_valid_bgm_header(
    const std::uint8_t* header,
    std::size_t header_length,
    std::uint64_t total_file_size) noexcept;

} // namespace th09::importcheck

#endif
