#pragma once

#include <string>

namespace th09::android {

// Sets the app-private data directory (`<filesDir>/games/th09`), the shared
// save directory (`Android/media/.../saves/th09`), and the shared languages
// directory (`Android/media/.../languages/th09`) before SDL_main starts.
void set_paths(const std::string& data_dir, const std::string& save_dir,
               const std::string& overlay_dir);

std::string data_dir();
std::string save_dir();
std::string overlay_dir();

std::string data_path(const char* relative);
std::string save_path(const char* relative);
std::string overlay_path(const char* relative);

// Persists a human-readable startup/runtime error to `<saveDir>/last_error.txt`
// so MainActivity can surface it cleanly if the isolated `:th09` process exits.
void record_error(const std::string& message);
void clear_error();

} // namespace th09::android
