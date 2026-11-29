#pragma once
// SDL_Renderer-based presentation for the TH06 gameplay engine. Owns no game
// rules: it draws the immutable simulation state handed to it each frame.

#include "sim.hpp"

#include <SDL3/SDL.h>
#include <SDL3_ttf/SDL_ttf.h>

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace th06::host {

// Logical presentation size (matches TH06's native window).
inline constexpr int kScreenWidth = 640;
inline constexpr int kScreenHeight = 480;
// Playfield placement inside the logical screen.
inline constexpr float kFieldLeft = 128.0f;
inline constexpr float kFieldTop = 16.0f;
// Pause button sits in the gap above the playfield, clear of the HUD column.
inline constexpr float kPauseButtonX = 22.0f;
inline constexpr float kPauseButtonY = 10.0f;

struct TouchControls {
    bool shot = false;
    bool focus = false;
    bool bomb = false;
    bool stickActive = false;
    float stickX = 0.0f;  // -1..1
    float stickY = 0.0f;  // -1..1
};

struct RenderState {
    const sim::Game* game = nullptr;
    std::uint64_t frame = 0U;
    std::string dataError;  // non-empty selects the fail-closed error screen
    std::string fingerprint;
    std::uint64_t totalEntries = 0U;
    std::vector<std::string> stageEntryNames;
    TouchControls touch;
    bool showTouchControls = true;
};

class Renderer {
public:
    bool init(SDL_Window* window);
    void shutdown();
    void draw(const RenderState& state);
    // Exposed so input translation can map window pixels to logical space.
    SDL_Renderer* nativeRenderer() const { return renderer_; }

private:
    void drawStars(std::uint64_t frame, int count, std::uint8_t brightness);
    void drawCircle(float x, float y, float radius, SDL_FColor color);
    void drawDiamond(float x, float y, float radius, SDL_FColor color);
    void drawTriangleShip(float x, float y, SDL_FColor color);
    void drawRect(float x, float y, float w, float h, SDL_FColor color);
    void drawText(const std::string& text, float x, float y, SDL_FColor color,
                  bool centered, TTF_Font* font);
    void drawField(const RenderState& state);
    void drawHud(const RenderState& state);
    void drawTouchControls(const TouchControls& touch);
    void drawTitle(const RenderState& state);
    void drawDedicatedScreen(const RenderState& state);
    TTF_Font* titleFont() const { return fontLarge_; }
    TTF_Font* bodyFont() const { return fontSmall_; }

    SDL_Renderer* renderer_ = nullptr;
    bool ttfInitialized_ = false;
    TTF_Font* fontSmall_ = nullptr;
    TTF_Font* fontLarge_ = nullptr;
    TTF_TextEngine* textEngine_ = nullptr;
    std::unordered_map<std::string, TTF_Text*> textCache_;
};

}  // namespace th06::host
