#pragma once

// The one thing the Android build changes about how the engine reads input.
//
// It is set from the app's Java side and read by a configure-time patched copy of an
// engine source, never by the pinned submodule. Declarations only, so any patched
// translation unit can include this without pulling in SDL.

extern "C" {

// True once the player has touched the screen.
//
// The title screen starts its attract demo after 720 idle frames -- twelve seconds
// with no input at all. The on-screen board delivers input as synthetic key presses,
// so a touch is input and resets that counter; but a player who is reading the menu
// without touching anything looks exactly like an idle desktop, and the demo would
// start while they looked at it. Once they have touched the screen at all the engine
// is theirs: the demo is skipped entirely and the title screen waits for them.
bool th06_android_touch_has_input();

// Records that the player has touched the screen. Called once per session by the JNI
// bridge when the on-screen board sees its first event.
void th06_android_touch_note_input();
}
