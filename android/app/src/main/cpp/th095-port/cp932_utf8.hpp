// CP932 (Windows-31J) -> UTF-8 for the TH09.5 Android port.
//
// bionic has no iconv at all (NDK clang19: "use of undeclared identifier
// 'iconv_open'"), but the TH08 backend's TextOutA path hands every
// Japanese string to ConvertCp932ToUtf8 before SDL_ttf renders it.
// This is a self-contained replacement covering exactly that need:
// single-byte ASCII, single-byte half-width katakana, and the double-byte
// CP932 rows (including the NEC/IBM vendor extensions) via a generated
// mapping table.
//
// Semantics match the original iconv-based implementation: on empty input
// an empty string is returned; on any truncated or undefined byte
// sequence the raw input bytes are returned unchanged (the original fell
// back to the raw string when iconv reported failure).

#ifndef TH095_PORT_CP932_UTF8_HPP
#define TH095_PORT_CP932_UTF8_HPP

#include <stddef.h>
#include <string>

std::string Cp932ToUtf8(const char *text, size_t length);

#endif  // TH095_PORT_CP932_UTF8_HPP
