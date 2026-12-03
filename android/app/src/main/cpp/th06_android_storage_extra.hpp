#pragma once

// Additions the Android storage adapter exposes beyond the fork's own
// FileSystem.hpp. Kept in a separate header so the pinned upstream header stays
// untouched, and included by the configure-time engine patches that need to
// resolve a bare relative path.
#include <string>

namespace FileSystem
{
// Absolute path of a read-only game file inside the imported data root, matched
// against the on-disk spelling the same way OpenPath matches. Empty when no data
// root is configured.
std::string ResolveDataPath(const char *filepath);
} // namespace FileSystem

// The first fatal message the engine produced this launch, or an empty string.
//
// Every unrecoverable startup failure ends in GameErrorContext::Fatal, which
// upstream only writes to log.txt before main() returns and the activity closes.
// Recording the message is what lets the launcher tell the player what went wrong
// instead of leaving them with a window that vanished.
extern "C" void th06_android_record_fatal(const char *message);

// That message, read by the JNI bridge after the engine returns.
extern "C" const char *th06_android_fatal_message(void);

// Non-zero while TH06's in-game pause or retry menu is active on screen.
extern "C" int th06_android_in_pause_menu(void);

