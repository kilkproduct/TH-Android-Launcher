#include "th06_android_touch.hpp"

#include <atomic>

namespace {

// Set by the JVM the first time a finger lands on the board. Written on the UI
// thread, read on the SDL thread; it is a one-way flag, so a relaxed atomic is all
// that is needed and no stronger ordering between the two would mean anything.
std::atomic<bool> g_touchSeen{false};

} // namespace

extern "C" void th06_android_touch_note_input() { g_touchSeen.store(true, std::memory_order_relaxed); }

extern "C" bool th06_android_touch_has_input() { return g_touchSeen.load(std::memory_order_relaxed); }
