#pragma once

// Turns a native crash into a message the launcher can show.
//
// Without this, the engine dying on Android is silent: the process is gone before
// onDestroy runs, so the activity never gets to report anything and the player
// sees the app close. See th06_android_crash.cpp.

extern "C" {
/**
 * Installs the crash handlers and points them at [saveRoot], the app's private
 * save directory. Both the crash notes and the in-progress marker live there, so
 * they are already writable and are not visible to other apps.
 */
void th06_android_crash_install(const char* saveRoot);

/**
 * Marks a session as starting. While the marker exists, a crash is attributed to
 * this launch; [message] is the engine's own reason, kept for the crash record.
 */
void th06_android_crash_begin_session(const char* message);

/** Marks the session as ended cleanly, so no crash is inferred. */
void th06_android_crash_end_session();
}
