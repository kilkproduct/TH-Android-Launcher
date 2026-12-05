#pragma once

#include "th18_assets.hpp"
#include "th18_sim.hpp"

#include <GLES3/gl3.h>
#include <SDL3_ttf/SDL_ttf.h>

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace touhou::th18 {

// Batched OpenGL ES 3.0 2D renderer for Touhou 18 (1280x960 virtual frame).
class Renderer {
public:
    Renderer() = default;
    ~Renderer();

    Renderer(const Renderer&) = delete;
    Renderer& operator=(const Renderer&) = delete;

    bool init(const std::string& data_dir, AssetPack& assets);
    void shutdown();

    void render(const GameSim& sim, const AssetPack& assets, int drawable_w, int drawable_h);

private:
    struct Vertex {
        float x;
        float y;
        float u;
        float v;
        float r;
        float g;
        float b;
        float a;
    };

    struct TextCacheEntry {
        GLuint texture = 0;
        int w = 0;
        int h = 0;
        std::uint64_t last_used_frame = 0;
    };

    struct UploadedSheet {
        GLuint texture = 0;
        int w = 0;
        int h = 0;
    };

    bool compile_shaders();
    void load_fonts(const std::string& data_dir);
    void load_anm_textures(AssetPack& assets);
    void flush_batch(GLuint texture, bool additive);
    void push_quad(
        float x, float y, float w, float h,
        float u0, float v0, float u1, float v1,
        float r, float g, float b, float a,
        GLuint texture, bool additive);
    void draw_rect(float x, float y, float w, float h, std::uint32_t rgba, bool additive = false);
    void draw_circle(float cx, float cy, float radius, std::uint32_t rgba, int segments = 16, bool additive = false);
    void draw_ring(float cx, float cy, float r_inner, float r_outer, std::uint32_t rgba, int segments = 24, bool additive = false);
    void draw_text(const std::string& text, float x, float y, int size_bucket, std::uint32_t rgba, bool centered = false);
    void evict_old_text();

    void render_title(const GameSim& sim, const AssetPack& assets);
    void render_difficulty(const GameSim& sim);
    void render_character(const GameSim& sim);
    void render_gameplay(const GameSim& sim);
    void render_hud(const GameSim& sim);
    void render_card_market(const GameSim& sim);
    void render_pause_overlay(const GameSim& sim);
    void render_gameover_overlay(const GameSim& sim);
    void render_ending(const GameSim& sim);
    void render_music_room(const GameSim& sim, const AssetPack& assets);
    void render_card_collection(const GameSim& sim);

    GLuint program_ = 0;
    GLuint vao_ = 0;
    GLuint vbo_ = 0;
    GLuint white_tex_ = 0;
    GLint loc_proj_ = -1;
    GLint loc_tex_ = -1;

    std::vector<Vertex> vertices_;
    GLuint active_tex_ = 0;
    bool active_additive_ = false;

    TTF_Font* font_small_ = nullptr;
    TTF_Font* font_medium_ = nullptr;
    TTF_Font* font_large_ = nullptr;
    std::unordered_map<std::string, TextCacheEntry> text_cache_;
    std::uint64_t frame_counter_ = 0;

    // Optional real THTX textures uploaded from user's `th18.dat`
    UploadedSheet title_sheet_{};
    UploadedSheet player_sheets_[4]{};
};

} // namespace touhou::th18
