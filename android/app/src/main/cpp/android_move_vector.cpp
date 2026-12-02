#include "android_move_vector.hpp"

#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace {

// Set by the JVM the first time a finger lands on the board. Written on the UI thread,
// read on the SDL thread; it is a one-way flag, so a relaxed atomic is all that is needed
// and no stronger ordering between the two would mean anything.
std::atomic<bool> g_touchSeen{false};

// The direction, as two floats packed into one 64-bit word.
//
// One atomic, not two: the board writes x and y from the UI thread and the engine reads
// them from the SDL thread, and separate atomics would let a reader catch a new x beside
// an old y -- a direction neither side ever asked for, which at the edge of the stick is
// a visible twitch. Packing costs one store and buys a reader a pair that was really
// written together.
std::atomic<std::uint64_t> g_directionBits{0};
std::atomic<bool> g_hasDirection{false};

std::uint64_t Pack(float x, float y)
{
    static_assert(sizeof(float) == sizeof(std::uint32_t), "IEEE-754 single precision is assumed");
    std::uint32_t xBits = 0;
    std::uint32_t yBits = 0;
    std::memcpy(&xBits, &x, sizeof(xBits));
    std::memcpy(&yBits, &y, sizeof(yBits));
    return (static_cast<std::uint64_t>(xBits) << 32) | yBits;
}

void Unpack(std::uint64_t packed, float *x, float *y)
{
    const std::uint32_t xBits = static_cast<std::uint32_t>(packed >> 32);
    const std::uint32_t yBits = static_cast<std::uint32_t>(packed & 0xFFFFFFFFu);
    std::memcpy(x, &xBits, sizeof(*x));
    std::memcpy(y, &yBits, sizeof(*y));
}

} // namespace

extern "C" bool android_move_vector_touched() { return g_touchSeen.load(std::memory_order_relaxed); }

extern "C" void android_move_vector_note_touch()
{
    g_touchSeen.store(true, std::memory_order_relaxed);

    // A direction left over from the previous session would walk the player before they
    // touched anything on this one.
    g_hasDirection.store(false, std::memory_order_relaxed);
}

extern "C" void android_move_vector_set(float x, float y)
{
    // A non-finite component would reach the player's position and stay there: the
    // position is written every frame from this vector, so a NaN makes the ship
    // unfindable rather than merely misplaced. Refuse it as a stop.
    if (!std::isfinite(x) || !std::isfinite(y))
    {
        g_hasDirection.store(false, std::memory_order_relaxed);
        return;
    }

    const float magnitude = std::sqrt(x * x + y * y);
    if (!(magnitude > 0.0f))
    {
        // Also catches the denormal range, where dividing by the length would produce
        // infinities rather than a direction.
        g_hasDirection.store(false, std::memory_order_relaxed);
        return;
    }

    if (magnitude > 1.0f)
    {
        x /= magnitude;
        y /= magnitude;
    }

    g_directionBits.store(Pack(x, y), std::memory_order_relaxed);
    g_hasDirection.store(true, std::memory_order_relaxed);
}

extern "C" bool android_move_vector_get(float *out)
{
    if (out == nullptr)
    {
        return false;
    }
    if (!g_hasDirection.load(std::memory_order_relaxed))
    {
        out[0] = 0.0f;
        out[1] = 0.0f;
        return false;
    }
    // Read the pair once: a second store between these two would hand the caller an x
    // and a y from different moments.
    const std::uint64_t packed = g_directionBits.load(std::memory_order_relaxed);
    if (!g_hasDirection.load(std::memory_order_relaxed))
    {
        out[0] = 0.0f;
        out[1] = 0.0f;
        return false;
    }
    Unpack(packed, &out[0], &out[1]);
    return true;
}

extern "C" void android_move_vector_clear() { g_hasDirection.store(false, std::memory_order_relaxed); }
