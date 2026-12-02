// The movement vector the Android board hands the engines.
//
// Both TH06 and TH07 move on eight button combinations, so a thumbstick built out of
// key presses could only ever produce eight directions. This is the channel that carries
// a real one: the board writes a vector, a patched Player::HandlePlayerInputs reads it
// and walks along it at whatever speed the game's own table allows.
//
// These tests are about the contract rather than the arithmetic, because the arithmetic
// lives in the two engine patches: what matters is that the value the board writes is
// the value the engine reads, that a release really stops the player, and that nothing
// here can hand an engine a vector that would break its movement code.

#include "android_move_vector.hpp"

#include <cmath>
#include <cstdio>

namespace {

int g_failures = 0;

void check(bool condition, const char *what)
{
    if (!condition)
    {
        std::fprintf(stderr, "FAIL: %s\n", what);
        ++g_failures;
    }
}

// A direction written by the board and read back by the engine, exactly as the two
// sides see it.
void roundTrips()
{
    android_move_vector_set(0.6f, -0.8f);

    float read[2] = {0.0f, 0.0f};
    check(android_move_vector_get(read), "a direction that was set reads as present");
    check(std::fabs(read[0] - 0.6f) < 1e-6f, "x survives the round trip");
    check(std::fabs(read[1] + 0.8f) < 1e-6f, "y survives the round trip, sign included");
}

void anyDirectionSurvives()
{
    // The point of the channel: 30 degrees is not one of the eight the buttons can say.
    const float radians = 30.0f * 3.14159265358979323846f / 180.0f;
    android_move_vector_set(std::cos(radians), std::sin(radians));

    float read[2] = {0.0f, 0.0f};
    check(android_move_vector_get(read), "a 30 degree direction reads as present");
    check(std::fabs(read[0] - 0.866f) < 1e-3f, "x at 30 degrees");
    check(std::fabs(read[1] - 0.5f) < 1e-3f, "y at 30 degrees");
}

void stopsWithoutADirection()
{
    android_move_vector_set(0.0f, 0.0f);
    float read[2] = {1.0f, 1.0f};
    check(!android_move_vector_get(read), "no direction reads as absent");
    check(read[0] == 0.0f && read[1] == 0.0f, "an absent direction is still zeroed for the caller");

    // The engine patch keys off this: a present-but-zero vector would mean "walk at
    // speed zero along a direction that does not exist".
    android_move_vector_set(1.0f, 1.0f);
    android_move_vector_clear();
    check(!android_move_vector_get(read), "clearing stops the player");
}

void speedIsNeverAboveOne()
{
    // The length is how far the thumb has travelled, and both engines multiply their own
    // maximum speed by it. Above 1 that would be faster than the game's own top speed.
    android_move_vector_set(3.0f, 4.0f);
    float read[2] = {0.0f, 0.0f};
    check(android_move_vector_get(read), "an over-long vector is still a direction");
    const float magnitude = std::sqrt(read[0] * read[0] + read[1] * read[1]);
    check(magnitude <= 1.0001f, "an over-long vector is clamped to unit length");

    // ...and its heading is preserved, so the player still goes where the thumb pointed
    // rather than in whatever direction clamping picked.
    check(std::fabs(read[0] - 0.6f) < 1e-4f, "clamping keeps the x heading");
    check(std::fabs(read[1] - 0.8f) < 1e-4f, "clamping keeps the y heading");
}

void aShortThrowWalksSlowly()
{
    // Halfway out is half speed. This is the other half of the point: the buttons could
    // only say "left", never "a little left".
    android_move_vector_set(0.3f, 0.0f);
    float read[2] = {0.0f, 0.0f};
    check(android_move_vector_get(read), "a short throw is still a direction");
    check(std::fabs(read[0] - 0.3f) < 1e-6f, "a short throw keeps its length");
}

void refusesNonsense()
{
    // NaN here would reach the player's position and never leave it.
    android_move_vector_set(NAN, 0.0f);
    float read[2] = {1.0f, 1.0f};
    check(!android_move_vector_get(read), "a NaN direction is refused");
    check(read[0] == 0.0f && read[1] == 0.0f, "a refused direction zeroes the caller's buffer");

    android_move_vector_set(0.0f, INFINITY);
    check(!android_move_vector_get(read), "an infinite direction is refused");

    // A vector too short to normalise would divide into infinities; it means "released".
    android_move_vector_set(1e-30f, 0.0f);
    check(!android_move_vector_get(read), "a denormal-length direction is treated as a stop");
}

void startingASessionDoesNotWalk()
{
    // note_touch() runs on the first touch of every launch, so it is also a safe place to
    // drop a direction that outlived the previous one. A launch that begins already
    // walking is a launch that lost a life before the player saw the screen.
    android_move_vector_set(1.0f, 0.0f);
    float read[2] = {0.0f, 0.0f};
    check(android_move_vector_get(read), "a direction is set before the session starts");

    android_move_vector_note_touch();
    check(android_move_vector_touched(), "a touch is remembered");
    check(!android_move_vector_get(read), "starting a session clears the direction");
}


void aReadThenClearIsNotReadTwice()
{
    // TH07's patch reads the vector from Touch::GetPlayerDelta and then clears it,
    // because that engine treats what it reads as *distance travelled* and subtracts what
    // it consumed. Handing it the same value on two consecutive frames would read as more
    // finger movement, and the player would accelerate for as long as the stick was held.
    //
    // The board re-sends the vector on every touch event, so clearing it costs nothing:
    // the only frames that lose the stick are the ones between events, and on those the
    // player should not move anyway.
    android_move_vector_set(1.0f, 0.0f);

    float first[2] = {0.0f, 0.0f};
    check(android_move_vector_get(first), "the first read sees the stick");
    android_move_vector_clear();

    float second[2] = {1.0f, 1.0f};
    check(!android_move_vector_get(second), "the second read does not, so the engine cannot double-count it");
    check(second[0] == 0.0f && second[1] == 0.0f, "and it is zeroed rather than left holding the old value");

    // The board's next event puts it back.
    android_move_vector_set(0.0f, -1.0f);
    float third[2] = {0.0f, 0.0f};
    check(android_move_vector_get(third), "a fresh event restores the stick");
    check(std::fabs(third[1] + 1.0f) < 1e-6f, "with the new direction");
}

// The full cycle an engine runs: read, move by it, consume it. Two frames in a row at the
// same stick position must not add up.
void consumingFrameByFrameDoesNotAccumulate()
{
    // The engine's own contract: whatever it is told, it subtracts from the accumulator.
    // A constant 64 pixels a frame consumed each frame stays 64, not 128 then 192.
    android_move_vector_set(1.0f, 0.0f);
    float total = 0.0f;
    for (int frame = 0; frame < 5; ++frame)
    {
        float read[2] = {0.0f, 0.0f};
        if (android_move_vector_get(read))
        {
            total += read[0] * 64.0f;
            android_move_vector_clear();
        }
        // The board's event re-sends the same direction, as it does every frame a finger
        // is still on the glass.
        android_move_vector_set(1.0f, 0.0f);
    }
    check(std::fabs(total - 320.0f) < 1e-3f, "five frames of a held stick is five frames of travel");
    check(total < 321.0f, "not an accumulating sum of a growing speed");
}

} // namespace

int main()
{
    roundTrips();
    anyDirectionSurvives();
    stopsWithoutADirection();
    speedIsNeverAboveOne();
    aShortThrowWalksSlowly();
    refusesNonsense();
    startingASessionDoesNotWalk();
    aReadThenClearIsNotReadTwice();
    consumingFrameByFrameDoesNotAccumulate();

    if (g_failures != 0)
    {
        std::fprintf(stderr, "%d check(s) failed\n", g_failures);
        return 1;
    }
    std::printf("android_move_vector: all checks passed\n");
    return 0;
}
