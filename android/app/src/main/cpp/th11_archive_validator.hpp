#pragma once

#include <cstddef>
#include <cstdint>

namespace th11::importcheck {

// Validates a Touhou 11 (Subterranean Animism, v1.00a) THA1 content archive
// (`th11.dat`).
//
// Format verified directly against `th11-upstream/game/Archive.cpp`,
// `th11-upstream/game/ResourceCrypt.cpp`, `th11-upstream/game/Lzss.cpp`, and
// `th11-upstream/game/GameSessionResources.cpp`:
//  - 16-byte header decrypted with key=(0x1b, 0x37, block=16, limit=16):
//      magic == "THA1" (0x31414854)
//      unpacked_index_len = hdr[1] - 123456789 (0x075bcd15)
//      packed_index_len   = hdr[2] - 987654321 (0x3ade68b1)
//      entry_count        = hdr[3] - 135792468 (0x08180754)
//  - Footer table at [file_size - packed_index_len .. file_size) decrypted with
//    key=(0x3e, 0x9b, block=128, limit=packed_index_len) and LZSS-decompressed
//    (13-bit ring offset, 4-bit length + 3, 8192-byte window) into 4-byte-aligned
//    NUL-terminated entry names followed by (offset, size, reserved).
//  - Rejects other Touhou THA1 archives (`th10_*.ver`, `th12_*.ver`, `th095_*.ver`)
//    and checks for core TH11 entries (`thbgm.fmt`, startup ANM, and TH11
//    partner shot types `pl00a.sht`..`pl01c.sht` / `default.ecl` / `th11_*.ver`).
bool is_valid_tha1_content(const std::uint8_t* bytes, std::size_t length) noexcept;

// Validates a Touhou 11 streaming PCM music archive (`thbgm.dat`) header:
// little-endian "ZWAV" (0x5641575a) magic with payload beyond the 16-byte header.
bool is_valid_bgm_header(
    const std::uint8_t* header,
    std::size_t header_length,
    std::uint64_t total_file_size) noexcept;

} // namespace th11::importcheck
