#pragma once

// The direction the on-screen stick asks a player to walk in.
//
// Both engines move on button combinations -- eight directions, 45 degrees apart -- so
// a stick built out of key presses could only ever give eight. This is the channel that
// carries a real direction instead: the Android board writes it from the UI thread, and
// a configure-time patched copy of each engine's `Player::HandlePlayerInputs` reads it
// on the SDL thread.
//
// It is one header and one translation unit for both engines because the contract must
// not drift between them: the same vector means the same thing in both games, and a fix
// to the clamping here is a fix in both.

extern "C" {

// Copies the direction into [out] (two floats) and returns false when nobody is
// steering, in which case [out] is zeroed.
//
// False is not an error: it means the engine should fall back to its own buttons, which
// is how a physical gamepad and a keyboard still work on the same build.
//
// x is to the right, y is down, and the length is the fraction of the game's own top
// speed to walk at -- from 0 (standing still) to 1 (full speed).
bool android_move_vector_get(float *out);

// Sets the direction. (0, 0) and anything non-finite stop the player.
//
// A length above 1 is clamped to 1, and its heading is kept: the engines multiply their
// own maximum speed by this vector, and nothing on a phone should be able to move faster
// than the game allows.
void android_move_vector_set(float x, float y);

// Nobody is steering. The player stops on the next frame.
void android_move_vector_clear();

// True once the player has touched the screen, for engines that skip an attract demo
// when they see no input. A player reading a menu produces no input at all, and the demo
// would otherwise take the screen away from them.
bool android_move_vector_touched();

// Records that the player has touched the screen. Also drops any direction left over
// from a previous session, so a launch never begins already walking.
void android_move_vector_note_touch();
}
