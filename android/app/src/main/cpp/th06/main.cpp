// TH06 native gameplay engine: SDL application callbacks, input translation
// and fixed-step timing. Game rules live in sim.cpp; presentation in
// renderer.cpp; imported-data validation in data.cpp.
//
// Launch contract: the Kotlin activity passes exactly six absolute archive
// paths (roles CM, ED, IN, MD, ST, TL) through SDLActivity.getArguments(),
// so argv[1..6] are the files to re-validate before any gameplay starts.
#include <SDL3/SDL.h>
#define SDL_MAIN_USE_CALLBACKS
#include <SDL3/SDL_main.h>

#include "data.hpp"
#include "renderer.hpp"
#include "sim.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <string>

namespace {

using th06::data::LoadResult;
using th06::host::RenderState;
using th06::host::Renderer;
using th06::host::TouchControls;

constexpr Uint64 kStepNs = 16666667ULL;  // 60 Hz
constexpr float kStickRadius = 48.0f;
constexpr std::size_t kMaxFingers = 4U;

enum FingerRole {
    kRoleNone = 0,
    kRoleMenu = 1,
    kRoleMove = 2,
    kRoleShot = 3,
    kRoleFocus = 4,
    kRoleBomb = 5,
    kRolePause = 6,
};

struct Finger {
    SDL_FingerID id = 0;
    int role = kRoleNone;
    float originX = 0.0f;
    float originY = 0.0f;
    float stickDX = 0.0f;
    float stickDY = 0.0f;
};

SDL_Window* g_window = nullptr;
Renderer g_renderer;
th06::sim::Game g_game(1U);
RenderState g_state;
std::array<std::string, th06::data::kArchiveCount> g_archivePaths{};
std::array<Finger, kMaxFingers> g_fingers{};
bool g_background = false;
bool g_menuTouchHeld = false;
Uint64 g_previousTicks = 0U;
Uint64 g_accumulatorNs = 0U;

// Keyboard state.
bool g_keyLeft = false;
bool g_keyRight = false;
bool g_keyUp = false;
bool g_keyDown = false;
bool g_keyShot = false;
bool g_keyFocus = false;
bool g_keyBomb = false;
bool g_keyConfirm = false;
bool g_keyBack = false;

// Gamepad state (first connected pad).
SDL_Gamepad* g_gamepad = nullptr;
bool g_padSouth = false;
bool g_padEast = false;
bool g_padWest = false;
bool g_padStart = false;
float g_padX = 0.0f;
float g_padY = 0.0f;

struct ButtonGeometry {
    float x;
    float y;
    float radius;
};

// Logical-screen touch layout (mirrors the renderer's control overlay).
constexpr ButtonGeometry kShotButton{578.0f, 430.0f, 46.0f};
constexpr ButtonGeometry kFocusButton{578.0f, 340.0f, 34.0f};
constexpr ButtonGeometry kBombButton{578.0f, 258.0f, 34.0f};
constexpr ButtonGeometry kPauseButton{th06::host::kPauseButtonX, th06::host::kPauseButtonY, 22.0f};

bool insideButton(const ButtonGeometry& button, float x, float y) {
    const float dx = x - button.x;
    const float dy = y - button.y;
    return dx * dx + dy * dy <= button.radius * button.radius;
}

bool windowToLogical(float normalizedX, float normalizedY, float& logicalX, float& logicalY) {
    if (g_window == nullptr || g_renderer.nativeRenderer() == nullptr) return false;
    int width = 0;
    int height = 0;
    SDL_GetWindowSize(g_window, &width, &height);
    const float windowX = normalizedX * static_cast<float>(width);
    const float windowY = normalizedY * static_cast<float>(height);
    return SDL_RenderCoordinatesFromWindow(g_renderer.nativeRenderer(), windowX, windowY,
                                           &logicalX, &logicalY);
}

void clearFinger(Finger& finger) {
    finger.role = kRoleNone;
    finger.id = 0;
    finger.stickDX = 0.0f;
    finger.stickDY = 0.0f;
}

void refreshTouchControls() {
    TouchControls touch;
    for (const Finger& finger : g_fingers) {
        switch (finger.role) {
            case kRoleMove:
                touch.stickActive = true;
                touch.stickX = finger.stickDX;
                touch.stickY = finger.stickDY;
                break;
            case kRoleShot:
                touch.shot = true;
                break;
            case kRoleFocus:
                touch.focus = true;
                break;
            case kRoleBomb:
                touch.bomb = true;
                break;
            default:
                break;
        }
    }
    g_state.touch = touch;
}

Finger* findFinger(SDL_FingerID id) {
    for (Finger& finger : g_fingers) {
        if (finger.role != kRoleNone && finger.id == id) return &finger;
    }
    return nullptr;
}

Finger* allocateFinger(SDL_FingerID id) {
    for (Finger& finger : g_fingers) {
        if (finger.role == kRoleNone) {
            finger.id = id;
            return &finger;
        }
    }
    return nullptr;
}

void handleFingerDown(const SDL_TouchFingerEvent& event) {
    float x = 0.0f;
    float y = 0.0f;
    if (!windowToLogical(event.x, event.y, x, y)) return;
    Finger* finger = findFinger(event.fingerID);
    if (finger == nullptr) finger = allocateFinger(event.fingerID);
    if (finger == nullptr) return;
    if (g_game.phase() != th06::sim::Phase::Playing) {
        finger->role = kRoleMenu;  // any touch confirms on menu-style screens
        g_menuTouchHeld = true;
        return;
    }
    if (insideButton(kPauseButton, x, y)) {
        finger->role = kRolePause;
    } else if (insideButton(kShotButton, x, y)) {
        finger->role = kRoleShot;
    } else if (insideButton(kFocusButton, x, y)) {
        finger->role = kRoleFocus;
    } else if (insideButton(kBombButton, x, y)) {
        finger->role = kRoleBomb;
    } else {
        finger->role = kRoleMove;
        finger->originX = x;
        finger->originY = y;
        finger->stickDX = 0.0f;
        finger->stickDY = 0.0f;
    }
    refreshTouchControls();
}

void handleFingerMotion(const SDL_TouchFingerEvent& event) {
    Finger* finger = findFinger(event.fingerID);
    if (finger == nullptr || finger->role != kRoleMove) return;
    float x = 0.0f;
    float y = 0.0f;
    if (!windowToLogical(event.x, event.y, x, y)) return;
    finger->stickDX = std::clamp((x - finger->originX) / kStickRadius, -1.0f, 1.0f);
    finger->stickDY = std::clamp((y - finger->originY) / kStickRadius, -1.0f, 1.0f);
    refreshTouchControls();
}

void handleFingerUp(const SDL_TouchFingerEvent& event) {
    Finger* finger = findFinger(event.fingerID);
    if (finger == nullptr) return;
    clearFinger(*finger);
    bool anyFinger = false;
    for (const Finger& candidate : g_fingers) {
        if (candidate.role != kRoleNone) anyFinger = true;
    }
    if (!anyFinger) g_menuTouchHeld = false;
    refreshTouchControls();
}

th06::sim::Input buildInput() {
    th06::sim::Input input;
    float moveX = 0.0f;
    float moveY = 0.0f;
    if (g_keyLeft) moveX -= 1.0f;
    if (g_keyRight) moveX += 1.0f;
    if (g_keyUp) moveY -= 1.0f;
    if (g_keyDown) moveY += 1.0f;
    moveX += g_padX;
    moveY += g_padY;
    input.moveX = std::clamp(moveX + g_state.touch.stickX, -1.0f, 1.0f);
    input.moveY = std::clamp(moveY + g_state.touch.stickY, -1.0f, 1.0f);
    input.shot = g_keyShot || g_state.touch.shot || g_padSouth;
    input.focus = g_keyFocus || g_state.touch.focus || g_padWest;
    input.bomb = g_keyBomb || g_state.touch.bomb || g_padEast;
    input.confirm = g_keyConfirm || g_padSouth || g_menuTouchHeld;
    input.back = g_keyBack || g_padStart;
    return input;
}

bool handleKeyDown(const SDL_KeyboardEvent& key) {
    if (key.repeat) return true;
    switch (key.key) {
        case SDLK_LEFT:
        case SDLK_A:
            g_keyLeft = true;
            break;
        case SDLK_RIGHT:
        case SDLK_D:
            g_keyRight = true;
            break;
        case SDLK_UP:
        case SDLK_W:
            g_keyUp = true;
            break;
        case SDLK_DOWN:
        case SDLK_S:
            g_keyDown = true;
            break;
        case SDLK_Z:
        case SDLK_J:
            g_keyShot = true;
            break;
        case SDLK_X:
        case SDLK_K:
            g_keyBomb = true;
            break;
        case SDLK_LSHIFT:
        case SDLK_L:
            g_keyFocus = true;
            break;
        case SDLK_RETURN:
        case SDLK_SPACE:
            g_keyConfirm = true;
            break;
        case SDLK_ESCAPE:
        case SDLK_AC_BACK:
            g_keyBack = true;
            if (g_game.phase() == th06::sim::Phase::Title ||
                !g_state.dataError.empty()) {
                return false;  // leave the engine and return to the launcher
            }
            break;
        default:
            break;
    }
    return true;
}

void handleKeyUp(const SDL_KeyboardEvent& key) {
    switch (key.key) {
        case SDLK_LEFT:
        case SDLK_A:
            g_keyLeft = false;
            break;
        case SDLK_RIGHT:
        case SDLK_D:
            g_keyRight = false;
            break;
        case SDLK_UP:
        case SDLK_W:
            g_keyUp = false;
            break;
        case SDLK_DOWN:
        case SDLK_S:
            g_keyDown = false;
            break;
        case SDLK_Z:
        case SDLK_J:
            g_keyShot = false;
            break;
        case SDLK_X:
        case SDLK_K:
            g_keyBomb = false;
            break;
        case SDLK_LSHIFT:
        case SDLK_L:
            g_keyFocus = false;
            break;
        case SDLK_RETURN:
        case SDLK_SPACE:
            g_keyConfirm = false;
            break;
        case SDLK_ESCAPE:
        case SDLK_AC_BACK:
            g_keyBack = false;
            break;
        default:
            break;
    }
}

void openGamepad() {
    if (g_gamepad != nullptr) return;
    int count = 0;
    SDL_JoystickID* ids = SDL_GetGamepads(&count);
    if (ids == nullptr) return;
    for (int i = 0; i < count; ++i) {
        if (SDL_IsGamepad(ids[i])) {
            g_gamepad = SDL_OpenGamepad(ids[i]);
            if (g_gamepad != nullptr) break;
        }
    }
    SDL_free(ids);
}

void pollGamepad() {
    if (g_gamepad == nullptr) {
        openGamepad();
        if (g_gamepad == nullptr) return;
    }
    auto axis = [&](SDL_GamepadAxis which) {
        const Sint16 value = SDL_GetGamepadAxis(g_gamepad, which);
        constexpr Sint16 kDeadzone = 8000;
        if (value > kDeadzone || value < -kDeadzone) {
            return static_cast<float>(value) / 32767.0f;
        }
        return 0.0f;
    };
    g_padX = axis(SDL_GAMEPAD_AXIS_LEFTX);
    g_padY = axis(SDL_GAMEPAD_AXIS_LEFTY);
    g_padSouth = SDL_GetGamepadButton(g_gamepad, SDL_GAMEPAD_BUTTON_SOUTH);
    g_padEast = SDL_GetGamepadButton(g_gamepad, SDL_GAMEPAD_BUTTON_EAST);
    g_padWest = SDL_GetGamepadButton(g_gamepad, SDL_GAMEPAD_BUTTON_WEST);
    g_padStart = SDL_GetGamepadButton(g_gamepad, SDL_GAMEPAD_BUTTON_START);
    if (SDL_GetGamepadButton(g_gamepad, SDL_GAMEPAD_BUTTON_DPAD_LEFT)) g_padX = -1.0f;
    if (SDL_GetGamepadButton(g_gamepad, SDL_GAMEPAD_BUTTON_DPAD_RIGHT)) g_padX = 1.0f;
    if (SDL_GetGamepadButton(g_gamepad, SDL_GAMEPAD_BUTTON_DPAD_UP)) g_padY = -1.0f;
    if (SDL_GetGamepadButton(g_gamepad, SDL_GAMEPAD_BUTTON_DPAD_DOWN)) g_padY = 1.0f;
}

void resetTiming() {
    g_previousTicks = SDL_GetTicksNS();
    g_accumulatorNs = 0U;
}

}  // namespace

extern "C" SDL_AppResult SDL_AppInit(void** appstate, int argc, char* argv[]) {
    (void)appstate;
    if (argc == 1 + static_cast<int>(th06::data::kArchiveCount)) {
        for (std::size_t i = 0; i < th06::data::kArchiveCount; ++i) {
            g_archivePaths[i] = argv[1 + i];
        }
        const LoadResult loaded = th06::data::load(g_archivePaths);
        if (loaded.ok) {
            char fingerprint[32];
            std::snprintf(fingerprint, sizeof(fingerprint), "%016llX",
                          static_cast<unsigned long long>(loaded.data.fingerprint));
            g_state.fingerprint = fingerprint;
            g_state.totalEntries = loaded.data.totalEntries;
            g_state.stageEntryNames = loaded.data.stageEntryNames;
            SDL_Log("TH06 data loaded: %zu entries across %zu archives, fingerprint %s",
                    loaded.data.totalEntries, th06::data::kArchiveCount, fingerprint);
        } else {
            char message[160];
            std::snprintf(message, sizeof(message), "%s (archive %zu/6)",
                          th06::data::error_message(loaded.error),
                          loaded.archiveIndex + 1U);
            g_state.dataError = message;
            SDL_Log("TH06 data error: %s", message);
        }
    } else {
        g_state.dataError = "The launcher did not provide the six required archives.";
        SDL_Log("TH06 data error: %s", g_state.dataError.c_str());
    }

    if (!SDL_Init(SDL_INIT_VIDEO | SDL_INIT_GAMEPAD)) {
        SDL_Log("TH06 SDL init failed: %s", SDL_GetError());
        return SDL_APP_FAILURE;
    }
    g_window = SDL_CreateWindow("TH06", th06::host::kScreenWidth, th06::host::kScreenHeight,
                                SDL_WINDOW_FULLSCREEN);
    if (g_window == nullptr) {
        SDL_Log("TH06 window creation failed: %s", SDL_GetError());
        return SDL_APP_FAILURE;
    }
    if (!g_renderer.init(g_window)) {
        return SDL_APP_FAILURE;
    }
    resetTiming();
    return SDL_APP_CONTINUE;
}

extern "C" SDL_AppResult SDL_AppIterate(void* appstate) {
    (void)appstate;
    if (g_background) {
        resetTiming();
        return SDL_APP_CONTINUE;
    }
    pollGamepad();

    const Uint64 now = SDL_GetTicksNS();
    g_accumulatorNs += now - g_previousTicks;
    g_previousTicks = now;
    constexpr Uint64 kMaxAccumulator = kStepNs * 5U;
    if (g_accumulatorNs > kMaxAccumulator) g_accumulatorNs = kMaxAccumulator;
    int steps = 0;
    while (g_accumulatorNs >= kStepNs && steps < 5) {
        g_game.step(buildInput());
        g_accumulatorNs -= kStepNs;
        ++steps;
    }
    if (steps == 5) g_accumulatorNs = 0U;

    ++g_state.frame;
    g_state.game = &g_game;
    g_state.showTouchControls = g_game.phase() == th06::sim::Phase::Playing;
    g_renderer.draw(g_state);
    return SDL_APP_CONTINUE;
}

extern "C" SDL_AppResult SDL_AppEvent(void* appstate, SDL_Event* event) {
    (void)appstate;
    switch (event->type) {
        case SDL_EVENT_QUIT:
        case SDL_EVENT_WINDOW_CLOSE_REQUESTED:
            return SDL_APP_SUCCESS;
        case SDL_EVENT_KEY_DOWN:
            if (!handleKeyDown(event->key)) return SDL_APP_SUCCESS;
            break;
        case SDL_EVENT_KEY_UP:
            handleKeyUp(event->key);
            break;
        case SDL_EVENT_FINGER_DOWN:
            handleFingerDown(event->tfinger);
            break;
        case SDL_EVENT_FINGER_MOTION:
            handleFingerMotion(event->tfinger);
            break;
        case SDL_EVENT_FINGER_UP:
        case SDL_EVENT_FINGER_CANCELED:
            handleFingerUp(event->tfinger);
            break;
        case SDL_EVENT_WILL_ENTER_BACKGROUND:
        case SDL_EVENT_DID_ENTER_BACKGROUND:
            g_background = true;
            break;
        case SDL_EVENT_WILL_ENTER_FOREGROUND:
        case SDL_EVENT_DID_ENTER_FOREGROUND:
            g_background = false;
            resetTiming();
            break;
        default:
            break;
    }
    return SDL_APP_CONTINUE;
}

extern "C" void SDL_AppQuit(void* appstate, SDL_AppResult result) {
    (void)appstate;
    (void)result;
    if (g_gamepad != nullptr) {
        SDL_CloseGamepad(g_gamepad);
        g_gamepad = nullptr;
    }
    g_renderer.shutdown();
    if (g_window != nullptr) {
        SDL_DestroyWindow(g_window);
        g_window = nullptr;
    }
    SDL_Quit();
}
