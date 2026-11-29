#pragma once

#include <string_view>

namespace th07::android_filesystem {

// Upstream archives store slash-separated names, but callers may pass paths
// produced from Windows-style resource names. Match either separator.
inline std::string_view archive_entry_name(std::string_view path) noexcept {
    const std::size_t separator = path.find_last_of("/\\");
    return separator == std::string_view::npos ? path : path.substr(separator + 1U);
}

} // namespace th07::android_filesystem
