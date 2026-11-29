#include "renderer.hpp"

#include <algorithm>
#include <cmath>
#include <cstdio>

namespace th06::host {
namespace {

constexpr float kPi = 3.14159265358979323846f;

SDL_FColor colorFromRgb(std::uint32_t rgb) {
    return SDL_FColor{
        static_cast<float>((rgb >> 16U) & 0xFFU) / 255.0f,
        static_cast<float>((rgb >> 8U) & 0xFFU) / 255.0f,
        static_cast<float>(rgb & 0xFFU) / 255.0f,
        1.0f,
    };
}

// Eight readable bullet hues shared by simulation color indices.
SDL_FColor bulletColor(std::uint8_t index) {
    static constexpr std::uint32_t kPalette[8] = {
        0xF04050U, 0xF09030U, 0xF0D040U, 0x40D060U,
        0x40C8F0U, 0x4070F0U, 0xA050F0U, 0xF0F0F0U,
    };
    return colorFromRgb(kPalette[index % 8U]);
}

SDL_FColor rgba(float r, float g, float b, float a) { return SDL_FColor{r, g, b, a}; }

std::uint32_t starPosition(std::uint32_t index, std::uint32_t salt) {
    return (index * 73856093U) ^ (salt * 19349663U);
}

}  // namespace

bool Renderer::init(SDL_Window* window) {
    renderer_ = SDL_CreateRenderer(window, nullptr);
    if (renderer_ == nullptr) {
        SDL_Log("TH06 renderer creation failed: %s", SDL_GetError());
        return false;
    }
    if (!SDL_SetRenderDrawBlendMode(renderer_, SDL_BLENDMODE_BLEND)) {
        SDL_Log("TH06 blend mode setup failed: %s", SDL_GetError());
    }
    if (!SDL_SetRenderLogicalPresentation(renderer_, kScreenWidth, kScreenHeight,
                                          SDL_LOGICAL_PRESENTATION_LETTERBOX)) {
        SDL_Log("TH06 logical presentation failed: %s", SDL_GetError());
        return false;
    }
    if (!TTF_Init()) {
        SDL_Log("TH06 text engine init failed: %s", SDL_GetError());
        return true;  // shapes-only fallback; gameplay stays usable
    }
    ttfInitialized_ = true;
    static const char* kFontCandidates[] = {
        "/system/fonts/Roboto-Regular.ttf",
        "/system/fonts/Roboto.ttf",
        "/system/fonts/DroidSans.ttf",
    };
    for (const char* path : kFontCandidates) {
        fontSmall_ = TTF_OpenFont(path, 15.0f);
        if (fontSmall_ != nullptr) {
            fontLarge_ = TTF_OpenFont(path, 30.0f);
            break;
        }
    }
    if (fontSmall_ == nullptr) {
        SDL_Log("TH06 system font unavailable: %s", SDL_GetError());
        return true;
    }
    textEngine_ = TTF_CreateRendererTextEngine(renderer_);
    if (textEngine_ == nullptr) {
        SDL_Log("TH06 text engine creation failed: %s", SDL_GetError());
    }
    return true;
}

void Renderer::shutdown() {
    for (auto& entry : textCache_) {
        if (entry.second != nullptr) TTF_DestroyText(entry.second);
    }
    textCache_.clear();
    if (textEngine_ != nullptr) {
        TTF_DestroyRendererTextEngine(textEngine_);
        textEngine_ = nullptr;
    }
    if (fontLarge_ != nullptr) {
        TTF_CloseFont(fontLarge_);
        fontLarge_ = nullptr;
    }
    if (fontSmall_ != nullptr) {
        TTF_CloseFont(fontSmall_);
        fontSmall_ = nullptr;
    }
    if (renderer_ != nullptr) {
        SDL_DestroyRenderer(renderer_);
        renderer_ = nullptr;
    }
    if (ttfInitialized_) {
        TTF_Quit();
        ttfInitialized_ = false;
    }
}

void Renderer::drawCircle(float x, float y, float radius, SDL_FColor color) {
    constexpr int kSegments = 14;
    std::vector<SDL_Vertex> vertices;
    vertices.reserve(static_cast<std::size_t>(kSegments) * 3U);
    SDL_Vertex center{{x, y}, color, {0.0f, 0.0f}};
    for (int i = 0; i < kSegments; ++i) {
        const float a0 = static_cast<float>(i) * (2.0f * kPi / static_cast<float>(kSegments));
        const float a1 = static_cast<float>(i + 1) * (2.0f * kPi / static_cast<float>(kSegments));
        SDL_Vertex p0{{x + std::cos(a0) * radius, y + std::sin(a0) * radius}, color, {0.0f, 0.0f}};
        SDL_Vertex p1{{x + std::cos(a1) * radius, y + std::sin(a1) * radius}, color, {0.0f, 0.0f}};
        vertices.push_back(center);
        vertices.push_back(p0);
        vertices.push_back(p1);
    }
    SDL_RenderGeometry(renderer_, nullptr, vertices.data(),
                       static_cast<int>(vertices.size()), nullptr, 0);
}

void Renderer::drawDiamond(float x, float y, float radius, SDL_FColor color) {
    const SDL_Vertex vertices[4] = {
        {{x, y - radius}, color, {0.0f, 0.0f}},
        {{x + radius, y}, color, {0.0f, 0.0f}},
        {{x, y + radius}, color, {0.0f, 0.0f}},
        {{x - radius, y}, color, {0.0f, 0.0f}},
    };
    const int indices[6] = {0, 1, 2, 0, 2, 3};
    SDL_RenderGeometry(renderer_, nullptr, vertices, 4, indices, 6);
}

void Renderer::drawTriangleShip(float x, float y, SDL_FColor color) {
    const SDL_Vertex vertices[3] = {
        {{x, y - 12.0f}, color, {0.0f, 0.0f}},
        {{x + 9.0f, y + 8.0f}, color, {0.0f, 0.0f}},
        {{x - 9.0f, y + 8.0f}, color, {0.0f, 0.0f}},
    };
    SDL_RenderGeometry(renderer_, nullptr, vertices, 3, nullptr, 0);
}

void Renderer::drawRect(float x, float y, float w, float h, SDL_FColor color) {
    SDL_SetRenderDrawColorFloat(renderer_, color.r, color.g, color.b, color.a);
    const SDL_FRect rect{x, y, w, h};
    SDL_RenderFillRect(renderer_, &rect);
}

void Renderer::drawText(const std::string& text, float x, float y, SDL_FColor color,
                        bool centered, TTF_Font* font) {
    if (textEngine_ == nullptr || font == nullptr || text.empty()) return;
    TTF_Text* rendered = nullptr;
    auto found = textCache_.find(text);
    if (found != textCache_.end()) {
        rendered = found->second;
    } else {
        if (textCache_.size() > 256U) {
            for (auto& entry : textCache_) {
                if (entry.second != nullptr) TTF_DestroyText(entry.second);
            }
            textCache_.clear();
        }
        rendered = TTF_CreateText(textEngine_, font, text.c_str(), text.size());
        textCache_[text] = rendered;
    }
    if (rendered == nullptr) return;
    TTF_SetTextColor(rendered, static_cast<std::uint8_t>(std::clamp(color.r, 0.0f, 1.0f) * 255.0f),
                     static_cast<std::uint8_t>(std::clamp(color.g, 0.0f, 1.0f) * 255.0f),
                     static_cast<std::uint8_t>(std::clamp(color.b, 0.0f, 1.0f) * 255.0f),
                     static_cast<std::uint8_t>(std::clamp(color.a, 0.0f, 1.0f) * 255.0f));
    float drawX = x;
    if (centered) {
        int width = 0;
        int height = 0;
        TTF_GetTextSize(rendered, &width, &height);
        drawX = x - static_cast<float>(width) * 0.5f;
    }
    TTF_DrawRendererText(rendered, drawX, y);
}

void Renderer::drawStars(std::uint64_t frame, int count, std::uint8_t brightness) {
    for (int i = 0; i < count; ++i) {
        const auto index = static_cast<std::uint32_t>(i);
        const float speed = 0.3f + static_cast<float>(index % 3U) * 0.25f;
        const float x = static_cast<float>(starPosition(index, 17U) % static_cast<std::uint32_t>(kScreenWidth));
        const float travel = static_cast<float>(frame) * speed;
        const float span = static_cast<float>(kScreenHeight);
        float y = static_cast<float>(starPosition(index, 91U) % static_cast<std::uint32_t>(kScreenHeight));
        y = std::fmod(y + travel, span);
        const float shade = static_cast<float>(brightness) / 255.0f;
        drawRect(x, y, 1.5f, 1.5f, rgba(shade, shade, shade, 0.9f));
    }
}

void Renderer::drawField(const RenderState& state) {
    const sim::Game& game = *state.game;
    drawRect(0.0f, 0.0f, static_cast<float>(kScreenWidth), static_cast<float>(kScreenHeight),
             rgba(0.03f, 0.03f, 0.05f, 1.0f));
    drawStars(state.frame, 48, 90U);
    // Playfield panel.
    drawRect(kFieldLeft, kFieldTop, static_cast<float>(sim::kFieldWidth),
             static_cast<float>(sim::kFieldHeight), rgba(0.05f, 0.05f, 0.09f, 1.0f));
    drawRect(kFieldLeft - 1.0f, kFieldTop - 1.0f, static_cast<float>(sim::kFieldWidth) + 2.0f,
             1.0f, rgba(0.25f, 0.25f, 0.35f, 1.0f));
    drawRect(kFieldLeft - 1.0f, kFieldTop + static_cast<float>(sim::kFieldHeight),
             static_cast<float>(sim::kFieldWidth) + 2.0f, 1.0f, rgba(0.25f, 0.25f, 0.35f, 1.0f));
    drawRect(kFieldLeft - 1.0f, kFieldTop, 1.0f, static_cast<float>(sim::kFieldHeight),
             rgba(0.25f, 0.25f, 0.35f, 1.0f));
    drawRect(kFieldLeft + static_cast<float>(sim::kFieldWidth), kFieldTop, 1.0f,
             static_cast<float>(sim::kFieldHeight), rgba(0.25f, 0.25f, 0.35f, 1.0f));

    const float ox = kFieldLeft;
    const float oy = kFieldTop;

    for (const auto& item : game.items()) {
        if (item.kind == 1U) {
            drawCircle(ox + item.pos.x, oy + item.pos.y, 6.0f, rgba(0.95f, 0.45f, 0.85f, 1.0f));
        } else {
            drawCircle(ox + item.pos.x, oy + item.pos.y, 5.0f, rgba(0.35f, 0.65f, 0.95f, 1.0f));
        }
    }

    for (const auto& enemy : game.enemies()) {
        const float x = ox + enemy.pos.x;
        const float y = oy + enemy.pos.y;
        if (enemy.kind == sim::EnemyKind::Popcorn) {
            drawDiamond(x, y, 9.0f, rgba(0.85f, 0.25f, 0.30f, 1.0f));
        } else if (enemy.kind == sim::EnemyKind::MiniBoss) {
            drawDiamond(x, y, 18.0f, rgba(0.70f, 0.35f, 0.90f, 1.0f));
            drawCircle(x, y, 7.0f, rgba(0.95f, 0.95f, 1.0f, 1.0f));
        } else {
            drawCircle(x, y, enemy.radius, rgba(0.80f, 0.20f, 0.25f, 1.0f));
            drawCircle(x, y, enemy.radius * 0.55f, rgba(0.98f, 0.90f, 0.90f, 1.0f));
            drawCircle(x, y, enemy.radius * 0.25f, rgba(0.85f, 0.15f, 0.20f, 1.0f));
        }
    }

    for (const auto& bullet : game.playerBullets()) {
        drawRect(ox + bullet.pos.x - 1.5f, oy + bullet.pos.y - 6.0f, 3.0f, 12.0f,
                 rgba(1.0f, 0.95f, 0.55f, 1.0f));
    }

    for (const auto& bullet : game.enemyBullets()) {
        drawCircle(ox + bullet.pos.x, oy + bullet.pos.y, bullet.radius,
                   bulletColor(bullet.color));
        drawCircle(ox + bullet.pos.x, oy + bullet.pos.y, bullet.radius * 0.45f,
                   rgba(1.0f, 1.0f, 1.0f, 0.9f));
    }

    const sim::Vec2 player = game.playerPosition();
    drawTriangleShip(ox + player.x, oy + player.y, rgba(0.95f, 0.95f, 0.98f, 1.0f));
    if (game.playerInvulnerable() && (state.frame / 4ULL) % 2ULL == 0ULL) {
        drawTriangleShip(ox + player.x, oy + player.y, rgba(0.95f, 0.35f, 0.40f, 1.0f));
    }
    if (state.touch.focus) {
        drawCircle(ox + player.x, oy + player.y, 3.0f, rgba(1.0f, 1.0f, 1.0f, 1.0f));
        drawCircle(ox + player.x, oy + player.y, 6.0f, rgba(1.0f, 0.30f, 0.30f, 1.0f));
    }

    if (game.bombFlashFrames() > 0) {
        const float alpha = static_cast<float>(game.bombFlashFrames()) / 30.0f * 0.45f;
        drawRect(ox, oy, static_cast<float>(sim::kFieldWidth),
                 static_cast<float>(sim::kFieldHeight), rgba(1.0f, 1.0f, 1.0f, alpha));
    }
}

void Renderer::drawHud(const RenderState& state) {
    const sim::Game& game = *state.game;
    const SDL_FColor primary = rgba(0.92f, 0.93f, 0.96f, 1.0f);
    const SDL_FColor muted = rgba(0.60f, 0.62f, 0.70f, 1.0f);

    char buffer[96];
    std::snprintf(buffer, sizeof(buffer), "SCORE %010u", game.score());
    drawText(buffer, 6.0f, 36.0f, primary, false, bodyFont());
    std::snprintf(buffer, sizeof(buffer), "GRAZE %u", game.graze());
    drawText(buffer, 6.0f, 54.0f, muted, false, bodyFont());

    std::snprintf(buffer, sizeof(buffer), "LIFE %d", game.lives());
    drawText(buffer, 6.0f, 84.0f, primary, false, bodyFont());
    std::snprintf(buffer, sizeof(buffer), "BOMB %d", game.bombs());
    drawText(buffer, 6.0f, 102.0f, primary, false, bodyFont());
    std::snprintf(buffer, sizeof(buffer), "POWER %d/4", game.power());
    drawText(buffer, 6.0f, 120.0f, primary, false, bodyFont());

    // Boss bar lives in the strip above the field, to the right of the pause
    // button, so it never covers the playfield, the HUD column or the stage
    // banner.
    const float fieldWidth = static_cast<float>(sim::kFieldWidth);
    const float barLeft = kFieldLeft;
    const float barWidth = fieldWidth - 40.0f;
    const float barTop = 6.0f;
    if (game.bossActive()) {
        const float fraction = game.bossPhaseMaxHp() > 0.0f
                                   ? std::clamp(game.bossPhaseHp() / game.bossPhaseMaxHp(), 0.0f, 1.0f)
                                   : 0.0f;
        drawRect(barLeft, barTop, barWidth, 8.0f, rgba(0.15f, 0.15f, 0.18f, 0.85f));
        drawRect(barLeft, barTop, barWidth * fraction, 8.0f, rgba(0.90f, 0.25f, 0.30f, 1.0f));
        std::snprintf(buffer, sizeof(buffer), "SPELL %d/%d", game.bossPhase(), 3);
        drawText(buffer, barLeft + barWidth + 8.0f, barTop - 2.0f, primary, false, bodyFont());
    }
    // Stage label sits at the top-left of the field, under the bar strip.
    std::snprintf(buffer, sizeof(buffer), "STAGE %d", std::max(1, game.stage()));
    drawText(buffer, kFieldLeft + 6.0f, kFieldTop + 4.0f, muted, false, bodyFont());

    if (game.stageIntroFrames() > 0) {
        const float alpha = static_cast<float>(game.stageIntroFrames()) / 120.0f;
        std::snprintf(buffer, sizeof(buffer), "STAGE %d", game.stage());
        drawText(buffer, kFieldLeft + static_cast<float>(sim::kFieldWidth) * 0.5f,
                 kFieldTop + 150.0f, rgba(1.0f, 1.0f, 1.0f, alpha), true, titleFont());
    }
}

void Renderer::drawTouchControls(const TouchControls& touch) {
    const SDL_FColor base = rgba(1.0f, 1.0f, 1.0f, 0.18f);
    const SDL_FColor active = rgba(0.55f, 0.75f, 1.0f, 0.55f);
    // Right-hand action cluster.
    drawCircle(578.0f, 430.0f, 46.0f, touch.shot ? active : base);
    drawText("SHOT", 578.0f, 424.0f, rgba(1.0f, 1.0f, 1.0f, 0.85f), true, bodyFont());
    drawCircle(578.0f, 340.0f, 34.0f, touch.focus ? active : base);
    drawText("FOCUS", 578.0f, 335.0f, rgba(1.0f, 1.0f, 1.0f, 0.85f), true, bodyFont());
    drawCircle(578.0f, 258.0f, 34.0f, touch.bomb ? active : base);
    drawText("BOMB", 578.0f, 253.0f, rgba(1.0f, 1.0f, 1.0f, 0.85f), true, bodyFont());
    // Sits in the gap above the field so it never covers score/lives readouts.
    drawCircle(kPauseButtonX, kPauseButtonY, 22.0f, base);
    drawRect(kPauseButtonX - 7.0f, kPauseButtonY - 8.0f, 5.0f, 16.0f, rgba(1.0f, 1.0f, 1.0f, 0.85f));
    drawRect(kPauseButtonX + 2.0f, kPauseButtonY - 8.0f, 5.0f, 16.0f, rgba(1.0f, 1.0f, 1.0f, 0.85f));
    // Left-hand movement stick.
    const float originX = 96.0f;
    const float originY = 396.0f;
    drawCircle(originX, originY, 52.0f, base);
    drawCircle(originX + touch.stickX * 34.0f, originY + touch.stickY * 34.0f, 22.0f,
               touch.stickActive ? active : base);
}

void Renderer::drawTitle(const RenderState& state) {
    drawRect(0.0f, 0.0f, static_cast<float>(kScreenWidth), static_cast<float>(kScreenHeight),
             rgba(0.02f, 0.02f, 0.04f, 1.0f));
    drawStars(state.frame, 70, 120U);
    drawText("TOUHOU 6", static_cast<float>(kScreenWidth) * 0.5f, 96.0f,
             rgba(0.95f, 0.35f, 0.35f, 1.0f), true, titleFont());
    drawText("EMBODIMENT OF SCARLET DEVIL", static_cast<float>(kScreenWidth) * 0.5f, 138.0f,
             rgba(0.92f, 0.93f, 0.96f, 1.0f), true, bodyFont());
    drawText("Native gameplay engine - imported data validated",
             static_cast<float>(kScreenWidth) * 0.5f, 166.0f, rgba(0.55f, 0.57f, 0.65f, 1.0f),
             true, bodyFont());
    const bool blink = (state.frame / 30ULL) % 2ULL == 0ULL;
    if (blink) {
        drawText("TAP OR PRESS ENTER TO START", static_cast<float>(kScreenWidth) * 0.5f, 260.0f,
                 rgba(1.0f, 1.0f, 1.0f, 1.0f), true, bodyFont());
    }
    drawText("Move: touch left / arrows   Shot: Z   Focus: Shift   Bomb: X",
             static_cast<float>(kScreenWidth) * 0.5f, 300.0f, rgba(0.55f, 0.57f, 0.65f, 1.0f),
             true, bodyFont());
    // Imported-data readout: left column, above the footer line.
    const SDL_FColor info = rgba(0.52f, 0.54f, 0.62f, 1.0f);
    char buffer[128];
    std::snprintf(buffer, sizeof(buffer), "Import summary");
    drawText(buffer, 16.0f, 352.0f, rgba(0.72f, 0.74f, 0.82f, 1.0f), false, bodyFont());
    std::snprintf(buffer, sizeof(buffer), "%llu entries in 6 archives",
                  static_cast<unsigned long long>(state.totalEntries));
    drawText(buffer, 16.0f, 374.0f, info, false, bodyFont());
    std::snprintf(buffer, sizeof(buffer), "Fingerprint %s", state.fingerprint.c_str());
    drawText(buffer, 16.0f, 392.0f, info, false, bodyFont());
    std::size_t shown = 0;
    for (const std::string& name : state.stageEntryNames) {
        if (shown >= 3U) break;
        std::snprintf(buffer, sizeof(buffer), "ST: %s", name.c_str());
        drawText(buffer, 16.0f, 410.0f + static_cast<float>(shown) * 16.0f, info, false, bodyFont());
        ++shown;
    }
    drawText("Back returns to the launcher", static_cast<float>(kScreenWidth) * 0.5f, 462.0f,
             rgba(0.40f, 0.42f, 0.50f, 1.0f), true, bodyFont());
}

void Renderer::drawDedicatedScreen(const RenderState& state) {
    const sim::Game& game = *state.game;
    drawRect(0.0f, 0.0f, static_cast<float>(kScreenWidth), static_cast<float>(kScreenHeight),
             rgba(0.02f, 0.02f, 0.04f, 1.0f));
    drawStars(state.frame, 50, 90U);
    const float centerX = static_cast<float>(kScreenWidth) * 0.5f;
    char buffer[128];
    switch (game.phase()) {
        case sim::Phase::Ending:
            drawText("ENDING", centerX, 160.0f, rgba(0.95f, 0.35f, 0.35f, 1.0f), true, titleFont());
            drawText("The Scarlet Devil has fallen.", centerX, 210.0f,
                     rgba(0.92f, 0.93f, 0.96f, 1.0f), true, bodyFont());
            break;
        case sim::Phase::Results:
            drawText("RESULT", centerX, 120.0f, rgba(0.92f, 0.93f, 0.96f, 1.0f), true, titleFont());
            std::snprintf(buffer, sizeof(buffer), "FINAL SCORE  %010u", game.score());
            drawText(buffer, centerX, 180.0f, rgba(0.95f, 0.90f, 0.45f, 1.0f), true, bodyFont());
            std::snprintf(buffer, sizeof(buffer), "GRAZE  %u", game.graze());
            drawText(buffer, centerX, 214.0f, rgba(0.75f, 0.77f, 0.85f, 1.0f), true, bodyFont());
            if ((state.frame / 30ULL) % 2ULL == 0ULL) {
                drawText("TAP OR PRESS ENTER", centerX, 300.0f, rgba(1.0f, 1.0f, 1.0f, 1.0f),
                         true, bodyFont());
            }
            break;
        case sim::Phase::GameOver:
            drawField(state);
            drawRect(kFieldLeft, kFieldTop, static_cast<float>(sim::kFieldWidth),
                     static_cast<float>(sim::kFieldHeight), rgba(0.0f, 0.0f, 0.0f, 0.55f));
            drawText("GAME OVER", centerX, 200.0f, rgba(0.95f, 0.35f, 0.35f, 1.0f), true,
                     titleFont());
            drawText("TAP OR PRESS ENTER", centerX, 250.0f, rgba(1.0f, 1.0f, 1.0f, 1.0f), true,
                     bodyFont());
            drawHud(state);
            break;
        case sim::Phase::StageClear:
            drawField(state);
            drawRect(kFieldLeft, kFieldTop, static_cast<float>(sim::kFieldWidth),
                     static_cast<float>(sim::kFieldHeight), rgba(0.0f, 0.0f, 0.0f, 0.45f));
            drawText("STAGE CLEAR", centerX, 200.0f, rgba(0.95f, 0.90f, 0.45f, 1.0f), true,
                     titleFont());
            drawText("TAP OR PRESS ENTER", centerX, 250.0f, rgba(1.0f, 1.0f, 1.0f, 1.0f), true,
                     bodyFont());
            drawHud(state);
            break;
        case sim::Phase::Paused:
            drawField(state);
            drawHud(state);
            drawRect(kFieldLeft, kFieldTop, static_cast<float>(sim::kFieldWidth),
                     static_cast<float>(sim::kFieldHeight), rgba(0.0f, 0.0f, 0.0f, 0.60f));
            drawText("PAUSED", centerX, 200.0f, rgba(1.0f, 1.0f, 1.0f, 1.0f), true, titleFont());
            drawText("TAP OR PRESS ESC TO RESUME", centerX, 250.0f,
                     rgba(0.75f, 0.77f, 0.85f, 1.0f), true, bodyFont());
            break;
        default:
            break;
    }
}

void Renderer::draw(const RenderState& state) {
    if (renderer_ == nullptr) return;
    if (!state.dataError.empty()) {
        drawRect(0.0f, 0.0f, static_cast<float>(kScreenWidth), static_cast<float>(kScreenHeight),
                 rgba(0.05f, 0.01f, 0.01f, 1.0f));
        drawText("TH06 DATA ERROR", static_cast<float>(kScreenWidth) * 0.5f, 160.0f,
                 rgba(0.95f, 0.35f, 0.35f, 1.0f), true, titleFont());
        drawText(state.dataError, static_cast<float>(kScreenWidth) * 0.5f, 220.0f,
                 rgba(0.92f, 0.93f, 0.96f, 1.0f), true, bodyFont());
        drawText("Re-import valid game data from the launcher.",
                 static_cast<float>(kScreenWidth) * 0.5f, 256.0f, rgba(0.60f, 0.62f, 0.70f, 1.0f),
                 true, bodyFont());
        drawText("Back returns to the launcher",
                 static_cast<float>(kScreenWidth) * 0.5f, 440.0f, rgba(0.45f, 0.47f, 0.55f, 1.0f),
                 true, bodyFont());
        SDL_RenderPresent(renderer_);
        return;
    }
    if (state.game == nullptr) {
        SDL_RenderPresent(renderer_);
        return;
    }
    switch (state.game->phase()) {
        case sim::Phase::Title:
            drawTitle(state);
            break;
        case sim::Phase::Playing:
            drawField(state);
            drawHud(state);
            if (state.showTouchControls) drawTouchControls(state.touch);
            break;
        case sim::Phase::Ending:
        case sim::Phase::Results:
        case sim::Phase::GameOver:
        case sim::Phase::StageClear:
        case sim::Phase::Paused:
            drawDedicatedScreen(state);
            break;
        default:
            break;
    }
    SDL_RenderPresent(renderer_);
}

}  // namespace th06::host
