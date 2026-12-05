#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace th12_validation {

// Validates a Touhou 12: Undefined Fantastic Object (v1.00b) `th12.dat` THA1
// content archive (header decryption, LZSS index decompression, TH12 archive
// sentinels, and cross-title `.ver` rejection).
bool is_valid_content_archive(const std::string& path);

// Validates a Touhou 12: Undefined Fantastic Object (v1.00b) `th12.exe`
// Windows PE executable (MZ/PE headers, 31-entry bullet visual table at
// 0x4af280, 60-entry sound table at 0x4ae5a0 + 0x4aea50, and camera near/far
// planes at 0x4a3e14 — matching upstream `th12host::ExeTables::load`).
bool is_valid_executable(const std::string& path);
bool is_valid_executable_bytes(const std::vector<std::uint8_t>& bytes);

// Validates an optional Touhou 12 `thbgm.dat` streaming BGM archive (`ZWAV`
// signature and non-empty payload).
bool is_valid_bgm_archive(const std::string& path);

// Test helper: validates an in-memory THA1 archive buffer.
bool is_valid_content_archive_bytes(const std::vector<std::uint8_t>& bytes);

} // namespace th12_validation
