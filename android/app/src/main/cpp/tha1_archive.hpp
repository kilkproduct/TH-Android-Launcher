#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace touhou::tha1 {

// Shared THA1 archive validator and runtime reader for Touhou 13–20.
//
// Archive layout verified against `thtk` (`thdat95.c`) and the upstream engines:
//  - 16-byte header decrypted with key=(0x1b, 0x37, block=16, limit=16):
//      magic == "THA1" (0x31414854)
//      unpacked_index_len = hdr[1] - 123456789
//      packed_index_len   = hdr[2] - 987654321
//      entry_count        = hdr[3] - 135792468
//  - Footer directory at [size - packed_index_len .. size) decrypted with
//    key=(0x3e, 0x9b, block=128, limit=packed_index_len) and LZSS-decoded
//    (13-bit dictionary offset, 4-bit length + 3, 8192-byte window).
//  - Per-entry decryption uses the 8-row cipher table selected by `sum(name) & 7`:
//      TH13       -> archive_crypt_th13
//      TH14..TH20 -> archive_crypt_th14

struct Entry {
    std::string name;
    std::uint32_t offset = 0;
    std::uint32_t size = 0;
    std::uint32_t compressed = 0;
    std::uint32_t reserved = 0;
};

// Validates a THA1 archive for a specific Touhou game number (13, 14, 15, 16, 17, 19, 20).
// Rejects truncated/corrupted archives, non-THA1 files, and archives belonging to a
// different Touhou title (`th<other>_*.ver`).
bool is_valid_content_archive(
    const std::uint8_t* bytes,
    std::size_t length,
    int game_number) noexcept;

// Validates a streaming PCM `thbgm.dat` header ("ZWAV" magic + payload past 16-byte header).
bool is_valid_bgm_header(
    const std::uint8_t* header,
    std::size_t header_length,
    std::uint64_t total_file_size) noexcept;

// Streaming runtime THA1 reader backed by an open file handle (never loads the entire
// `.dat` archive into RAM, safe for 150+ MiB archives on Android).
class ArchiveReader {
public:
    ArchiveReader() = default;
    ~ArchiveReader();

    ArchiveReader(const ArchiveReader&) = delete;
    ArchiveReader& operator=(const ArchiveReader&) = delete;

    bool open(const std::string& path, int game_number);
    void close();
    bool is_open() const noexcept { return file_ != nullptr; }

    // Looks up by exact or case-insensitive basename and decrypts/decompresses into `out`.
    bool read_entry(const std::string& name, std::vector<std::uint8_t>& out);

    const std::vector<Entry>& entries() const noexcept { return entries_; }

private:
    void* file_ = nullptr; // std::FILE*
    std::uint64_t file_size_ = 0;
    int game_number_ = 14;
    std::vector<Entry> entries_;
    std::unordered_map<std::string, std::size_t> by_lower_name_;
};

} // namespace touhou::tha1
