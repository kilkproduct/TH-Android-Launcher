// The arithmetic the TH06 analog patch depends on, checked against the engine's own
// button table.
//
// This exists because the patch is a configure-time text substitution in a CMake file,
// which no host test can call. What *can* be pinned is the numeric claim it makes: that
// walking along a direction vector at the game's own speed gives the same velocity the
// eight buttons give. That claim is where the first version of the patch was wrong.
//
// TH06 stores a per-axis speed and sets both axes for a diagonal:
//
//     orthogonalMovementSpeed = S
//     diagonalMovementSpeed   = S / sqrt(2)      (Player.cpp:115)
//
// and the button ladder sets each axis independently. So a diagonal is
// (S/sqrt2, S/sqrt2), whose magnitude is S -- both are S. A patch that multiplies each
// axis of a unit vector by diagonalMovementSpeed therefore produces (0.5S, 0.5S) at 45
// degrees: a magnitude of S/sqrt2, seventy per cent speed, in every diagonal. That is
// the mistake these tests exist to catch.

#include <cmath>
#include <cstdio>

namespace {

int g_failures = 0;

constexpr float kOrthogonalSpeed = 4.0f; // A representative walk speed.

void check(bool condition, const char *what)
{
    if (!condition)
    {
        std::fprintf(stderr, "FAIL: %s\n", what);
        ++g_failures;
    }
}

float Length(float x, float y) { return std::sqrt(x * x + y * y); }

// What the engine's own button ladder produces, for each of its eight directions.
struct Velocity
{
    float x;
    float y;
};

// The engine, by the rules in Player::HandlePlayerInputs.
Velocity EngineButtons(float dirX, float dirY, float speed)
{
    // Only the eight unit-ish combinations the buttons can express.
    const float diagonal = speed / std::sqrt(2.0f);
    if (dirX != 0.0f && dirY != 0.0f)
    {
        return {dirX * diagonal, dirY * diagonal};
    }
    return {dirX * speed, dirY * speed};
}

// What the analog patch produces: a unit vector times one scalar.
Velocity Analog(float unitX, float unitY, float magnitude)
{
    return {unitX * magnitude, unitY * magnitude};
}

// The eight directions, as unit vectors.
constexpr float kS = 0.70710678f;
const Velocity kDirections[8] = {
    {1.0f, 0.0f},  {-1.0f, 0.0f}, {0.0f, 1.0f},  {0.0f, -1.0f},
    {kS, kS},      {kS, -kS},     {-kS, kS},     {-kS, -kS},
};

// The eight directions carry the same speed as the buttons.
void matchesTheButtonTable()
{
    // The scalar the patch must use. The diagonal speed is already divided by sqrt(2),
    // so using it here would divide twice and lose thirty per cent of the player's
    // speed in every diagonal.
    const float patchScalar = kOrthogonalSpeed;

    for (const Velocity &direction : kDirections)
    {
        const Velocity engine = EngineButtons(
            direction.x == 0.0f ? 0.0f : (direction.x > 0.0f ? 1.0f : -1.0f),
            direction.y == 0.0f ? 0.0f : (direction.y > 0.0f ? 1.0f : -1.0f), kOrthogonalSpeed);

        const float analogMagnitude = Length(direction.x, direction.y) * patchScalar;
        const Velocity analog = Analog(direction.x, direction.y, analogMagnitude);

        const float engineSpeed = Length(engine.x, engine.y);
        const float analogSpeed = Length(analog.x, analog.y);

        char message[160];
        std::snprintf(message, sizeof(message),
                      "the analog walk is as fast as the buttons at (%.2f, %.2f): %.4f vs %.4f",
                      static_cast<double>(direction.x), static_cast<double>(direction.y),
                      static_cast<double>(analogSpeed), static_cast<double>(engineSpeed));
        check(std::fabs(analogSpeed - engineSpeed) < 1e-4f, message);
    }
}

// Half a stick is half speed, in every direction.
void halfStickIsHalfSpeed()
{
    for (const Velocity &direction : kDirections)
    {
        const Velocity full = Analog(direction.x, direction.y, Length(direction.x, direction.y) * kOrthogonalSpeed);
        const Velocity half =
            Analog(direction.x, direction.y, Length(direction.x, direction.y) * kOrthogonalSpeed * 0.5f);
        char message[160];
        std::snprintf(message, sizeof(message), "half a stick is half speed at (%.2f, %.2f)",
                      static_cast<double>(direction.x), static_cast<double>(direction.y));
        check(std::fabs(Length(half.x, half.y) - Length(full.x, full.y) * 0.5f) < 1e-4f, message);
    }
}

// The wrong scalar is detectably wrong, so this test would have caught the bug.
void theDiagonalScalarIsWrong()
{
    // At 45 degrees, the first version of the patch used diagonalMovementSpeed here.
    const float diagonalScalar = kOrthogonalSpeed / std::sqrt(2.0f);
    const float wrong = Length(kS * diagonalScalar, kS * diagonalScalar);

    check(std::fabs(wrong - kOrthogonalSpeed) > 0.2f,
          "using the diagonal speed as the scalar is a visible slowdown, so the check above bites");
    check(wrong < kOrthogonalSpeed * 0.75f, "it is roughly seventy per cent speed, not a rounding difference");
}

// A direction at any angle keeps the same magnitude, which is the point of the channel.
void everyAngleCarriesTheSameSpeed()
{
    for (int degrees = 0; degrees < 360; degrees += 7)
    {
        const float radians = static_cast<float>(degrees) * 3.14159265358979323846f / 180.0f;
        const float unitX = std::cos(radians);
        const float unitY = std::sin(radians);
        const Velocity velocity = Analog(unitX, unitY, kOrthogonalSpeed);
        char message[160];
        std::snprintf(message, sizeof(message), "full speed at %d degrees", degrees);
        check(std::fabs(Length(velocity.x, velocity.y) - kOrthogonalSpeed) < 1e-4f, message);
    }
}

} // namespace

int main()
{
    matchesTheButtonTable();
    halfStickIsHalfSpeed();
    theDiagonalScalarIsWrong();
    everyAngleCarriesTheSameSpeed();

    if (g_failures != 0)
    {
        std::fprintf(stderr, "%d check(s) failed\n", g_failures);
        return 1;
    }
    std::printf("th06_analog_speed: all checks passed\n");
    return 0;
}
