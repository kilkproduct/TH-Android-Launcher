#include "th18_renderer.hpp"

#include <SDL3/SDL.h>

#include <algorithm>
#include <cmath>
#include <cstdio>

namespace touhou::th18 {
namespace {

constexpr float kVirtualW = 1280.0f;
constexpr float kVirtualH = 960.0f;

// Playfield screen rectangle inside 1280x960 frame (2x scale of 384x448 -> 768x896)
constexpr float kFieldScreenX = 64.0f;
constexpr float kFieldScreenY = 32.0f;
constexpr float kFieldScale = 2.0f;
constexpr float kFieldScreenW = kPlayfieldWidth * kFieldScale;   // 768
constexpr float kFieldScreenH = kPlayfieldHeight * kFieldScale;  // 896
constexpr float kHudX = kFieldScreenX + kFieldScreenW + 32.0f;   // 864
constexpr float kHudW = kVirtualW - kHudX - 32.0f;               // 384

constexpr float kTwoPi = 6.28318530717958647692f;

constexpr std::uint32_t kBulletColors[7] = {
    0xFF4D6DFFu, // crimson
    0xFF9F43FFu, // amber
    0xFFE66DFFu, // gold
    0x55EFC4FFu, // jade
    0x48DBFBFFu, // cyan
    0x5F8CFFFFu, // azure
    0xD980FAFFu, // violet
};

void unpack_rgba(std::uint32_t c, float& r, float& g, float& b, float& a) noexcept {
    r = static_cast<float>((c >> 24u) & 0xFFu) / 255.0f;
    g = static_cast<float>((c >> 16u) & 0xFFu) / 255.0f;
    b = static_cast<float>((c >> 8u) & 0xFFu) / 255.0f;
    a = static_cast<float>(c & 0xFFu) / 255.0f;
}

GLuint compile_shader(GLenum type, const char* src) {
    GLuint sh = glCreateShader(type);
    glShaderSource(sh, 1, &src, nullptr);
    glCompileShader(sh);
    GLint ok = 0;
    glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        glDeleteShader(sh);
        return 0;
    }
    return sh;
}

GLuint upload_rgba_texture(int w, int h, const std::uint8_t* rgba) {
    if (w <= 0 || h <= 0 || rgba == nullptr) return 0;
    GLuint tex = 0;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    return tex;
}

} // namespace

Renderer::~Renderer() {
    shutdown();
}

bool Renderer::compile_shaders() {
    const char* vs_src = R"GLSL(#version 300 es
precision mediump float;
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aUv;
layout(location = 2) in vec4 aCol;
uniform mat4 uProj;
out vec2 vUv;
out vec4 vCol;
void main() {
    vUv = aUv;
    vCol = aCol;
    gl_Position = uProj * vec4(aPos, 0.0, 1.0);
}
)GLSL";

    const char* fs_src = R"GLSL(#version 300 es
precision mediump float;
in vec2 vUv;
in vec4 vCol;
uniform sampler2D uTex;
out vec4 fragColor;
void main() {
    fragColor = texture(uTex, vUv) * vCol;
}
)GLSL";

    GLuint vs = compile_shader(GL_VERTEX_SHADER, vs_src);
    GLuint fs = compile_shader(GL_FRAGMENT_SHADER, fs_src);
    if (!vs || !fs) {
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        return false;
    }
    program_ = glCreateProgram();
    glAttachShader(program_, vs);
    glAttachShader(program_, fs);
    glLinkProgram(program_);
    glDeleteShader(vs);
    glDeleteShader(fs);

    GLint linked = 0;
    glGetProgramiv(program_, GL_LINK_STATUS, &linked);
    if (!linked) {
        glDeleteProgram(program_);
        program_ = 0;
        return false;
    }
    loc_proj_ = glGetUniformLocation(program_, "uProj");
    loc_tex_ = glGetUniformLocation(program_, "uTex");
    return true;
}

void Renderer::load_fonts(const std::string& data_dir) {
    const std::string candidates[] = {
        data_dir + "/msgothic.ttc",
        data_dir + "/msgothic.ttf",
        data_dir + "/MPLUS1p-Regular.ttf",
        "/system/fonts/NotoSansCJK-Regular.ttc",
        "/system/fonts/Roboto-Regular.ttf",
    };
    for (const auto& path : candidates) {
        TTF_Font* f_small = TTF_OpenFont(path.c_str(), 18.0f);
        if (f_small != nullptr) {
            font_small_ = f_small;
            font_medium_ = TTF_OpenFont(path.c_str(), 26.0f);
            font_large_ = TTF_OpenFont(path.c_str(), 40.0f);
            break;
        }
    }
}

void Renderer::load_anm_textures(AssetPack& assets) {
    auto try_upload = [&](const char* anm_name, UploadedSheet& dst) {
        std::vector<AnmSheet> sheets;
        if (!assets.load_anm(anm_name, sheets)) return;
        for (const auto& s : sheets) {
            if (!s.texture.rgba.empty() && s.texture.width > 0 && s.texture.height > 0) {
                dst.texture = upload_rgba_texture(s.texture.width, s.texture.height, s.texture.rgba.data());
                dst.w = s.texture.width;
                dst.h = s.texture.height;
                break;
            }
        }
    };
    try_upload("title.anm", title_sheet_);
    try_upload("pl00.anm", player_sheets_[0]);
    try_upload("pl01.anm", player_sheets_[1]);
    try_upload("pl02.anm", player_sheets_[2]);
    try_upload("pl03.anm", player_sheets_[3]);
}

bool Renderer::init(const std::string& data_dir, AssetPack& assets) {
    shutdown();
    if (!compile_shaders()) {
        return false;
    }
    glGenVertexArrays(1, &vao_);
    glGenBuffers(1, &vbo_);
    glBindVertexArray(vao_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_);
    glBufferData(GL_ARRAY_BUFFER, 0, nullptr, GL_STREAM_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, sizeof(Vertex), reinterpret_cast<void*>(0));
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, sizeof(Vertex), reinterpret_cast<void*>(8));
    glEnableVertexAttribArray(2);
    glVertexAttribPointer(2, 4, GL_FLOAT, GL_FALSE, sizeof(Vertex), reinterpret_cast<void*>(16));
    glBindVertexArray(0);

    const std::uint8_t white[4] = {255, 255, 255, 255};
    white_tex_ = upload_rgba_texture(1, 1, white);
    vertices_.reserve(4096);

    load_fonts(data_dir);
    load_anm_textures(assets);
    return true;
}

void Renderer::shutdown() {
    for (auto& kv : text_cache_) {
        if (kv.second.texture) glDeleteTextures(1, &kv.second.texture);
    }
    text_cache_.clear();
    if (title_sheet_.texture) {
        glDeleteTextures(1, &title_sheet_.texture);
        title_sheet_ = {};
    }
    for (auto& ps : player_sheets_) {
        if (ps.texture) {
            glDeleteTextures(1, &ps.texture);
            ps = {};
        }
    }
    if (white_tex_) {
        glDeleteTextures(1, &white_tex_);
        white_tex_ = 0;
    }
    if (vbo_) {
        glDeleteBuffers(1, &vbo_);
        vbo_ = 0;
    }
    if (vao_) {
        glDeleteVertexArrays(1, &vao_);
        vao_ = 0;
    }
    if (program_) {
        glDeleteProgram(program_);
        program_ = 0;
    }
    if (font_small_) { TTF_CloseFont(font_small_); font_small_ = nullptr; }
    if (font_medium_) { TTF_CloseFont(font_medium_); font_medium_ = nullptr; }
    if (font_large_) { TTF_CloseFont(font_large_); font_large_ = nullptr; }
}

void Renderer::flush_batch(GLuint texture, bool additive) {
    if (vertices_.empty()) return;
    glUseProgram(program_);
    const float proj[16] = {
        2.0f / kVirtualW, 0.0f,              0.0f, 0.0f,
        0.0f,             -2.0f / kVirtualH, 0.0f, 0.0f,
        0.0f,             0.0f,              1.0f, 0.0f,
        -1.0f,            1.0f,              0.0f, 1.0f,
    };
    glUniformMatrix4fv(loc_proj_, 1, GL_FALSE, proj);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, texture ? texture : white_tex_);
    glUniform1i(loc_tex_, 0);

    glEnable(GL_BLEND);
    if (additive) {
        glBlendFunc(GL_SRC_ALPHA, GL_ONE);
    } else {
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    }

    glBindVertexArray(vao_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_);
    glBufferData(
        GL_ARRAY_BUFFER,
        static_cast<GLsizeiptr>(vertices_.size() * sizeof(Vertex)),
        vertices_.data(),
        GL_STREAM_DRAW);
    glDrawArrays(GL_TRIANGLES, 0, static_cast<GLsizei>(vertices_.size()));
    glBindVertexArray(0);
    vertices_.clear();
}

void Renderer::push_quad(
    float x, float y, float w, float h,
    float u0, float v0, float u1, float v1,
    float r, float g, float b, float a,
    GLuint texture, bool additive) {
    const GLuint target_tex = texture ? texture : white_tex_;
    if (!vertices_.empty() && (target_tex != active_tex_ || additive != active_additive_)) {
        flush_batch(active_tex_, active_additive_);
    }
    active_tex_ = target_tex;
    active_additive_ = additive;

    const Vertex vtx[6] = {
        {x,     y,     u0, v0, r, g, b, a},
        {x + w, y,     u1, v0, r, g, b, a},
        {x + w, y + h, u1, v1, r, g, b, a},
        {x,     y,     u0, v0, r, g, b, a},
        {x + w, y + h, u1, v1, r, g, b, a},
        {x,     y + h, u0, v1, r, g, b, a},
    };
    vertices_.insert(vertices_.end(), vtx, vtx + 6);
}

void Renderer::draw_rect(float x, float y, float w, float h, std::uint32_t rgba, bool additive) {
    float r, g, b, a;
    unpack_rgba(rgba, r, g, b, a);
    push_quad(x, y, w, h, 0.0f, 0.0f, 1.0f, 1.0f, r, g, b, a, white_tex_, additive);
}

void Renderer::draw_circle(float cx, float cy, float radius, std::uint32_t rgba, int segments, bool additive) {
    if (radius <= 0.0f || segments < 3) return;
    if (!vertices_.empty() && (white_tex_ != active_tex_ || additive != active_additive_)) {
        flush_batch(active_tex_, active_additive_);
    }
    active_tex_ = white_tex_;
    active_additive_ = additive;

    float r, g, b, a;
    unpack_rgba(rgba, r, g, b, a);
    for (int i = 0; i < segments; ++i) {
        const float a0 = kTwoPi * static_cast<float>(i) / static_cast<float>(segments);
        const float a1 = kTwoPi * static_cast<float>(i + 1) / static_cast<float>(segments);
        vertices_.push_back({cx, cy, 0.5f, 0.5f, r, g, b, a});
        vertices_.push_back({cx + std::cos(a0) * radius, cy + std::sin(a0) * radius, 0.5f, 0.5f, r, g, b, a});
        vertices_.push_back({cx + std::cos(a1) * radius, cy + std::sin(a1) * radius, 0.5f, 0.5f, r, g, b, a});
    }
}

void Renderer::draw_ring(float cx, float cy, float r_inner, float r_outer, std::uint32_t rgba, int segments, bool additive) {
    if (r_outer <= r_inner || segments < 3) return;
    if (!vertices_.empty() && (white_tex_ != active_tex_ || additive != active_additive_)) {
        flush_batch(active_tex_, active_additive_);
    }
    active_tex_ = white_tex_;
    active_additive_ = additive;

    float r, g, b, a;
    unpack_rgba(rgba, r, g, b, a);
    for (int i = 0; i < segments; ++i) {
        const float a0 = kTwoPi * static_cast<float>(i) / static_cast<float>(segments);
        const float a1 = kTwoPi * static_cast<float>(i + 1) / static_cast<float>(segments);
        const float c0 = std::cos(a0), s0 = std::sin(a0);
        const float c1 = std::cos(a1), s1 = std::sin(a1);
        const Vertex p0{cx + c0 * r_inner, cy + s0 * r_inner, 0.5f, 0.5f, r, g, b, a};
        const Vertex p1{cx + c0 * r_outer, cy + s0 * r_outer, 0.5f, 0.5f, r, g, b, a};
        const Vertex p2{cx + c1 * r_outer, cy + s1 * r_outer, 0.5f, 0.5f, r, g, b, a};
        const Vertex p3{cx + c1 * r_inner, cy + s1 * r_inner, 0.5f, 0.5f, r, g, b, a};
        vertices_.push_back(p0);
        vertices_.push_back(p1);
        vertices_.push_back(p2);
        vertices_.push_back(p0);
        vertices_.push_back(p2);
        vertices_.push_back(p3);
    }
}

void Renderer::evict_old_text() {
    if (text_cache_.size() <= 96u) return;
    for (auto it = text_cache_.begin(); it != text_cache_.end();) {
        if (frame_counter_ - it->second.last_used_frame > 180u) {
            if (it->second.texture) glDeleteTextures(1, &it->second.texture);
            it = text_cache_.erase(it);
        } else {
            ++it;
        }
    }
}

void Renderer::draw_text(
    const std::string& text,
    float x, float y,
    int size_bucket,
    std::uint32_t rgba,
    bool centered) {
    if (text.empty()) return;
    TTF_Font* font = (size_bucket >= 2) ? font_large_ : ((size_bucket == 1) ? font_medium_ : font_small_);
    if (font == nullptr) font = font_small_;
    if (font == nullptr) return;

    const std::string key = std::to_string(size_bucket) + ":" + text;
    auto it = text_cache_.find(key);
    if (it == text_cache_.end()) {
        SDL_Color white = {255, 255, 255, 255};
        SDL_Surface* surf = TTF_RenderText_Blended(font, text.c_str(), text.size(), white);
        if (surf == nullptr) return;
        SDL_Surface* conv = SDL_ConvertSurface(surf, SDL_PIXELFORMAT_RGBA32);
        SDL_DestroySurface(surf);
        if (conv == nullptr) return;

        TextCacheEntry entry;
        entry.w = conv->w;
        entry.h = conv->h;
        entry.texture = upload_rgba_texture(conv->w, conv->h, static_cast<const std::uint8_t*>(conv->pixels));
        entry.last_used_frame = frame_counter_;
        SDL_DestroySurface(conv);
        it = text_cache_.emplace(key, entry).first;
    } else {
        it->second.last_used_frame = frame_counter_;
    }

    float r, g, b, a;
    unpack_rgba(rgba, r, g, b, a);
    const float draw_x = centered ? (x - static_cast<float>(it->second.w) * 0.5f) : x;
    push_quad(
        draw_x, y,
        static_cast<float>(it->second.w), static_cast<float>(it->second.h),
        0.0f, 0.0f, 1.0f, 1.0f,
        r, g, b, a,
        it->second.texture, false);
}

void Renderer::render_title(const GameSim& sim, const AssetPack& assets) {
    // Deep rainbow-twilight backdrop
    draw_rect(0, 0, kVirtualW, kVirtualH, 0x0B1024FFu);
    const float t = static_cast<float>(sim.global_frame()) * 0.015f;
    // Prismatic rainbow crescent glow
    for (int i = 0; i < 6; ++i) {
        const float r_out = 260.0f + static_cast<float>(i) * 26.0f + std::sin(t + static_cast<float>(i)) * 8.0f;
        draw_ring(920.0f, 250.0f, r_out - 14.0f, r_out, (kBulletColors[i] & 0xFFFFFF00u) | 0x33u, 40, true);
    }
    if (title_sheet_.texture != 0) {
        push_quad(760.0f, 120.0f, 420.0f, 420.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 0.25f, title_sheet_.texture, true);
    }

    draw_text("TOUHOU 18", 96.0f, 92.0f, 2, 0x66F0D8FFu);
    draw_text("Unconnected Marketeers", 96.0f, 146.0f, 2, 0xFFF2D6FFu);
    draw_text("Clean-Room Native Android Engine  ·  THA1 Asset Runtime", 96.0f, 206.0f, 0, 0xA8B8D8FFu);

    const char* items[6] = {
        "Game Start",
        "Extra Start",
        "Practice Start",
        "Ability Card Collection",
        "Music Room",
        "Quit",
    };
    for (int i = 0; i < 6; ++i) {
        const bool sel = (sim.menu_cursor() == i);
        const float y = 310.0f + static_cast<float>(i) * 66.0f;
        if (sel) {
            draw_rect(82.0f, y - 6.0f, 460.0f, 48.0f, 0x264B6EFFu);
            draw_rect(82.0f, y - 6.0f, 8.0f, 48.0f, 0x66F0D8FFu);
        }
        draw_text(items[i], 108.0f, y, 1, sel ? 0xFFFFFFFFu : 0x99AAC8FFu);
    }

    char info[192];
    std::snprintf(
        info, sizeof(info),
        "Archive: th18.dat (%zu entries%s%s)  ·  BGM tracks: %zu",
        assets.archive_entry_count(),
        assets.version_marker().empty() ? "" : ", ",
        assets.version_marker().c_str(),
        assets.tracks().size());
    draw_text(info, 96.0f, 880.0f, 0, 0x7A8EA8FFu);
    draw_text("Z / Shot: Confirm   X / Bomb: Back   C / Card: Active Ability", 96.0f, 912.0f, 0, 0x8AA0BCFFu);
}

void Renderer::render_difficulty(const GameSim& sim) {
    draw_rect(0, 0, kVirtualW, kVirtualH, 0x0C1226FFu);
    draw_text("Select Difficulty", kVirtualW * 0.5f, 120.0f, 2, 0xFFF2D6FFu, true);
    const std::uint32_t cols[4] = {0x66EE99FFu, 0x55CCFFFFu, 0xFF9966FFu, 0xE077FFFFu};
    const char* descs[4] = {
        "Gentle patterns for exploring the market",
        "Standard Gensokyo bullet-hell balance",
        "Dense waves and fierce boss spell cards",
        "Relentless prismatic danmaku chaos",
    };
    for (int i = 0; i < 4; ++i) {
        const bool sel = (sim.menu_cursor() == i);
        const float y = 260.0f + static_cast<float>(i) * 124.0f;
        draw_rect(260.0f, y, 760.0f, 98.0f, sel ? 0x22385BFFu : 0x131D36FFu);
        if (sel) draw_rect(260.0f, y, 10.0f, 98.0f, cols[i]);
        draw_text(GameSim::difficulty_name(static_cast<Difficulty>(i)), 296.0f, y + 14.0f, 1, cols[i]);
        draw_text(descs[i], 296.0f, y + 54.0f, 0, 0xB8C6DCFFu);
    }
}

void Renderer::render_character(const GameSim& sim) {
    draw_rect(0, 0, kVirtualW, kVirtualH, 0x0D1128FFu);
    draw_text("Select Heroine", kVirtualW * 0.5f, 110.0f, 2, 0xFFF2D6FFu, true);
    const std::uint32_t cols[4] = {0xFF5D6CFFu, 0xFFD866FFu, 0x80D4FFFFu, 0x70F0A8FFu};
    const char* starters[4] = {
        "Starter Card: Yin-Yang Orb (Homing barrage)",
        "Starter Card: Mini-Hakkero (Piercing starlight)",
        "Starter Card: Silver Knife (Wide blade fan)",
        "Starter Card: Keystone (Local bullet cancel)",
    };
    for (int i = 0; i < 4; ++i) {
        const bool sel = (sim.menu_cursor() == i);
        const float y = 240.0f + static_cast<float>(i) * 136.0f;
        draw_rect(220.0f, y, 840.0f, 112.0f, sel ? 0x243A5EFFu : 0x131D36FFu);
        if (sel) draw_rect(220.0f, y, 10.0f, 112.0f, cols[i]);
        draw_circle(278.0f, y + 56.0f, 24.0f, cols[i], 20, true);
        draw_text(GameSim::character_name(static_cast<CharacterId>(i)), 326.0f, y + 18.0f, 1, 0xFFFFFFFFu);
        draw_text(starters[i], 326.0f, y + 60.0f, 0, 0xB8C6DCFFu);
    }
}

void Renderer::render_gameplay(const GameSim& sim) {
    // Outer frame background
    draw_rect(0, 0, kVirtualW, kVirtualH, 0x090D1CFFu);
    // Playfield backdrop tinted per stage
    const std::uint32_t stage_bg[6] = {
        0x101F2EFFu, 0x102826FFu, 0x1E162AFFu, 0x20192EFFu, 0x111B36FFu, 0x1A1030FFu
    };
    const std::uint32_t bg = stage_bg[(sim.stage() - 1) % 6];
    draw_rect(kFieldScreenX, kFieldScreenY, kFieldScreenW, kFieldScreenH, bg);

    // Subtle scrolling grid / starlight in playfield
    const float scroll = static_cast<float>(sim.stage_frame() % 64) * 2.0f;
    for (int y = -1; y < 15; ++y) {
        const float sy = kFieldScreenY + static_cast<float>(y) * 64.0f + scroll;
        if (sy >= kFieldScreenY && sy <= kFieldScreenY + kFieldScreenH) {
            draw_rect(kFieldScreenX, sy, kFieldScreenW, 1.5f, 0xFFFFFF16u);
        }
    }
    // Point-of-Collection subtle line
    draw_rect(kFieldScreenX, kFieldScreenY + kPocLineY * kFieldScale, kFieldScreenW, 1.5f, 0x66EEFF2Eu);

    auto fx = [](float x) { return kFieldScreenX + x * kFieldScale; };
    auto fy = [](float y) { return kFieldScreenY + y * kFieldScale; };

    // Drop items
    for (const auto& d : sim.items()) {
        std::uint32_t col = 0xFFE066FFu;
        float sz = 12.0f;
        switch (d.kind) {
            case DropKind::Power: col = 0xFF5555FFu; break;
            case DropKind::Point: col = 0x55A8FFFFu; break;
            case DropKind::Funds: col = 0x55FF99FFu; sz = 13.0f; break;
            case DropKind::LifePiece: col = 0xFF77CCFFu; sz = 16.0f; break;
            case DropKind::BombPiece: col = 0x77FFAAFFu; sz = 16.0f; break;
        }
        draw_rect(fx(d.x) - sz * 0.5f, fy(d.y) - sz * 0.5f, sz, sz, col);
    }

    // Player shots
    for (const auto& s : sim.shots()) {
        const std::uint32_t c = kBulletColors[(s.color_id * 2u) % 7u];
        draw_rect(fx(s.x) - 4.0f, fy(s.y) - 12.0f, 8.0f, 24.0f, c, true);
    }

    // Enemies
    for (const auto& e : sim.enemies()) {
        const float ex = fx(e.x), ey = fy(e.y);
        const std::uint32_t ec = kBulletColors[(e.kind + 2u) % 7u];
        draw_circle(ex, ey, e.radius * kFieldScale, ec, 14, true);
        draw_circle(ex, ey, e.radius * kFieldScale * 0.55f, 0xFFFFFFFFu, 12, false);
    }

    // Boss + magic circle + radial HP ring
    const auto& boss = sim.boss();
    if (boss.active) {
        const float bx = fx(boss.x), by = fy(boss.y);
        const float hp_frac = std::max(0.0f, std::min(1.0f, boss.hp / std::max(1.0f, boss.max_hp)));
        draw_ring(bx, by, 58.0f, 66.0f, 0xFFFFFF38u, 32, true);
        draw_ring(bx, by, 44.0f, 44.0f + 10.0f * hp_frac, 0xFF66AAFFu, 28, true);
        draw_circle(bx, by, 28.0f, 0xFF99EEFFu, 20, true);
        draw_circle(bx, by, 14.0f, 0xFFFFFFFFu, 16, false);

        // Top boss HP bar
        draw_rect(kFieldScreenX + 20.0f, kFieldScreenY + 14.0f, kFieldScreenW - 40.0f, 10.0f, 0x222238CCu);
        draw_rect(
            kFieldScreenX + 20.0f, kFieldScreenY + 14.0f,
            (kFieldScreenW - 40.0f) * hp_frac, 10.0f,
            (boss.phase % 2 == 1) ? 0xFF5599FFu : 0x66F0D8FFu);
        draw_text(boss.name, kFieldScreenX + 22.0f, kFieldScreenY + 30.0f, 0, 0xFFF2D6FFu);
        if ((boss.phase % 2) == 1) {
            draw_text(boss.spell_name, kFieldScreenX + 22.0f, kFieldScreenY + 54.0f, 0, 0xFF99CCFFu);
        }
    }

    // Player + Bomb aura + Dragon Pipe barrier + Focus hitbox
    const auto& pl = sim.player();
    const float px = fx(pl.x), py = fy(pl.y);
    if (pl.bomb_frames > 0) {
        const float br = 70.0f + static_cast<float>(150 - pl.bomb_frames) * 2.5f;
        draw_ring(px, py, std::max(10.0f, br - 16.0f), br, 0x66EEFFAAu, 32, true);
    }
    if (pl.barrier_ready) {
        draw_ring(px, py, 24.0f, 28.0f, 0xFF99CC99u, 20, true);
    }
    const bool blink = (pl.invuln_frames > 0) && ((pl.invuln_frames / 4) % 2 == 0);
    if (!blink) {
        const std::uint32_t pcols[4] = {0xFF5566FFu, 0xFFE066FFu, 0x80CCFFFFu, 0x66EE99FFu};
        const std::uint32_t pcol = pcols[static_cast<std::size_t>(sim.character()) % 4u];
        draw_circle(px, py, 16.0f, pcol, 16, false);
        draw_circle(px + pl.tilt * 6.0f, py - 4.0f, 9.0f, 0xFFFFFFFFu, 12, false);
    }
    if (pl.focused) {
        draw_ring(px, py, 22.0f, 26.0f, 0xFFFFFF88u, 20, true);
        draw_circle(px, py, 6.0f, 0xFF3355FFu, 12, false);
        draw_circle(px, py, 3.0f, 0xFFFFFFFFu, 10, false);
    }

    // Enemy bullets (drawn above player so patterns are always crisp and readable!)
    for (const auto& b : sim.bullets()) {
        const float bx = fx(b.x), by = fy(b.y);
        const float br = b.radius * kFieldScale;
        const std::uint32_t c = kBulletColors[b.color_id % 7u];
        if (b.shape == 3) {
            draw_rect(bx - br * 1.1f, by - br * 1.4f, br * 2.2f, br * 2.8f, c, true);
            draw_rect(bx - br * 0.55f, by - br * 0.7f, br * 1.1f, br * 1.4f, 0xFFFFFFFFu, false);
        } else {
            draw_circle(bx, by, br * 1.35f, c, 12, true);
            draw_circle(bx, by, br * 0.75f, 0xFFFFFFFFu, 10, false);
        }
    }

    // Particles
    for (const auto& p : sim.particles()) {
        const float alpha = static_cast<float>(p.life) / static_cast<float>(std::max(1, p.max_life));
        const std::uint32_t col = (p.rgba & 0xFFFFFF00u) | static_cast<std::uint32_t>(alpha * 255.0f);
        draw_circle(fx(p.x), fy(p.y), p.size * alpha, col, 8, true);
    }

    // Stage/spell banner
    if (sim.stage_banner_frames() > 0 && !sim.status_banner().empty()) {
        draw_rect(kFieldScreenX + 48.0f, kFieldScreenY + 180.0f, kFieldScreenW - 96.0f, 54.0f, 0x0A1228CCu);
        draw_text(sim.status_banner(), kFieldScreenX + kFieldScreenW * 0.5f, kFieldScreenY + 194.0f, 1, 0xFFF2D6FFu, true);
    }

    // Playfield border
    draw_rect(kFieldScreenX - 2.0f, kFieldScreenY - 2.0f, kFieldScreenW + 4.0f, 2.0f, 0x66F0D888u);
    draw_rect(kFieldScreenX - 2.0f, kFieldScreenY + kFieldScreenH, kFieldScreenW + 4.0f, 2.0f, 0x66F0D888u);
    draw_rect(kFieldScreenX - 2.0f, kFieldScreenY, 2.0f, kFieldScreenH, 0x66F0D888u);
    draw_rect(kFieldScreenX + kFieldScreenW, kFieldScreenY, 2.0f, kFieldScreenH, 0x66F0D888u);

    render_hud(sim);
}

void Renderer::render_hud(const GameSim& sim) {
    draw_rect(kHudX, 32.0f, kHudW, 896.0f, 0x111830FFu);
    char buf[128];

    draw_text("TOUHOU 18", kHudX + 22.0f, 48.0f, 1, 0x66F0D8FFu);
    draw_text(GameSim::difficulty_name(sim.difficulty()), kHudX + 22.0f, 82.0f, 0, 0xFFE080FFu);

    std::snprintf(buf, sizeof(buf), "HiScore  %010llu", static_cast<unsigned long long>(sim.high_score()));
    draw_text(buf, kHudX + 22.0f, 132.0f, 0, 0xB8C6DCFFu);
    std::snprintf(buf, sizeof(buf), "Score    %010llu", static_cast<unsigned long long>(sim.score()));
    draw_text(buf, kHudX + 22.0f, 162.0f, 0, 0xFFFFFFFFu);

    std::snprintf(buf, sizeof(buf), "Lives    %d", sim.player().lives);
    draw_text(buf, kHudX + 22.0f, 214.0f, 1, 0xFF77AAFFu);
    std::snprintf(buf, sizeof(buf), "Bombs    %d", sim.player().bombs);
    draw_text(buf, kHudX + 22.0f, 252.0f, 1, 0x77FFAAFFu);
    std::snprintf(buf, sizeof(buf), "Power    %d.%02d / 4.00", sim.player().power / 100, sim.player().power % 100);
    draw_text(buf, kHudX + 22.0f, 304.0f, 0, 0xFF9966FFu);
    std::snprintf(buf, sizeof(buf), "Graze    %d", sim.graze());
    draw_text(buf, kHudX + 22.0f, 336.0f, 0, 0xA8C8FFFFu);
    std::snprintf(buf, sizeof(buf), "Funds    %d G", sim.funds());
    draw_text(buf, kHudX + 22.0f, 368.0f, 1, 0x66FF99FFu);

    // Active Ability Card + Cooldown Bar
    draw_text("Active Ability Card (C)", kHudX + 22.0f, 434.0f, 0, 0x99B4D8FFu);
    const auto& catalog = GameSim::card_catalog();
    if (sim.active_card_id() >= 0 && sim.active_card_id() < static_cast<int>(catalog.size())) {
        const auto& card = catalog[static_cast<std::size_t>(sim.active_card_id())];
        draw_rect(kHudX + 22.0f, 464.0f, kHudW - 44.0f, 76.0f, 0x1A2646FFu);
        draw_text(card.name, kHudX + 34.0f, 474.0f, 0, card.accent_rgba);
        const float ready_frac = (sim.active_card_max_cooldown() > 0)
            ? (1.0f - static_cast<float>(sim.active_card_cooldown()) / static_cast<float>(sim.active_card_max_cooldown()))
            : 1.0f;
        draw_rect(kHudX + 34.0f, 512.0f, kHudW - 68.0f, 12.0f, 0x0C1324FFu);
        draw_rect(kHudX + 34.0f, 512.0f, (kHudW - 68.0f) * ready_frac, 12.0f,
                  sim.active_card_cooldown() == 0 ? 0x66FF99FFu : 0x5599FFFFu);
    }

    // Owned Ability Cards list
    draw_text("Equipped Cards", kHudX + 22.0f, 570.0f, 0, 0x99B4D8FFu);
    int row = 0;
    for (const auto cid : sim.owned_cards()) {
        if (row >= 8 || cid >= catalog.size()) break;
        draw_text(catalog[cid].name, kHudX + 28.0f, 602.0f + static_cast<float>(row) * 28.0f, 0, catalog[cid].accent_rgba);
        row++;
    }

    std::snprintf(buf, sizeof(buf), "Stage %d / %d", sim.stage(), kMaxStages);
    draw_text(sim.is_extra_stage() ? "Extra Stage" : buf, kHudX + 22.0f, 882.0f, 0, 0xFFE6A0FFu);
}

void Renderer::render_card_market(const GameSim& sim) {
    draw_rect(0, 0, kVirtualW, kVirtualH, 0x0D1228FFu);
    draw_text("ABILITY CARD MARKET", kVirtualW * 0.5f, 72.0f, 2, 0x66F0D8FFu, true);
    char funds_txt[96];
    std::snprintf(funds_txt, sizeof(funds_txt), "Available Funds: %d G  ·  Select a card to purchase", sim.funds());
    draw_text(funds_txt, kVirtualW * 0.5f, 130.0f, 1, 0xFFE677FFu, true);

    const auto& catalog = GameSim::card_catalog();
    const auto& offers = sim.market_offers();
    for (int i = 0; i < 3; ++i) {
        const auto& card = catalog[offers[static_cast<std::size_t>(i)]];
        const bool sel = (sim.market_cursor() == i);
        const bool afford = sim.funds() >= card.price_funds;
        const float cx = 96.0f + static_cast<float>(i) * 376.0f;
        const float cy = 220.0f;
        draw_rect(cx, cy, 336.0f, 440.0f, sel ? 0x223B60FFu : 0x141F3BFFu);
        if (sel) draw_rect(cx, cy, 336.0f, 8.0f, card.accent_rgba);
        draw_circle(cx + 168.0f, cy + 120.0f, 52.0f, card.accent_rgba, 24, true);
        draw_text(card.name, cx + 168.0f, cy + 206.0f, 1, 0xFFFFFFFFu, true);
        draw_text(card.subtitle, cx + 20.0f, cy + 260.0f, 0, 0xB8C8E0FFu);
        char price[64];
        std::snprintf(price, sizeof(price), "Cost: %d G", card.price_funds);
        draw_text(price, cx + 168.0f, cy + 372.0f, 1, afford ? 0x66FF99FFu : 0xFF6666FFu, true);
    }

    const bool skip_sel = (sim.market_cursor() == 3);
    draw_rect(420.0f, 720.0f, 440.0f, 64.0f, skip_sel ? 0x284D6EFFu : 0x16223EFFu);
    draw_text("Proceed to Next Stage", kVirtualW * 0.5f, 738.0f, 1, 0xFFFFFFFFu, true);
    if (!sim.status_banner().empty()) {
        draw_text(sim.status_banner(), kVirtualW * 0.5f, 824.0f, 0, 0xFFE6A0FFu, true);
    }
}

void Renderer::render_pause_overlay(const GameSim& sim) {
    draw_rect(kFieldScreenX, kFieldScreenY, kFieldScreenW, kFieldScreenH, 0x080D1ECCu);
    draw_text("PAUSED", kFieldScreenX + kFieldScreenW * 0.5f, 260.0f, 2, 0xFFF2D6FFu, true);
    const char* opts[3] = {"Resume", "Restart Run", "Return to Title"};
    for (int i = 0; i < 3; ++i) {
        const bool sel = (sim.pause_cursor() == i);
        const float y = 380.0f + static_cast<float>(i) * 76.0f;
        if (sel) draw_rect(kFieldScreenX + 180.0f, y - 8.0f, kFieldScreenW - 360.0f, 52.0f, 0x264B6EFFu);
        draw_text(opts[i], kFieldScreenX + kFieldScreenW * 0.5f, y, 1, sel ? 0xFFFFFFFFu : 0x99AAC8FFu, true);
    }
}

void Renderer::render_gameover_overlay(const GameSim& sim) {
    draw_rect(kFieldScreenX, kFieldScreenY, kFieldScreenW, kFieldScreenH, 0x140812D8u);
    draw_text("GAME OVER", kFieldScreenX + kFieldScreenW * 0.5f, 240.0f, 2, 0xFF6688FFu, true);
    const char* opts[3] = {"Continue (Reset Score)", "Retry from Stage 1", "Return to Title"};
    for (int i = 0; i < 3; ++i) {
        const bool sel = (sim.menu_cursor() == i);
        const float y = 370.0f + static_cast<float>(i) * 76.0f;
        if (sel) draw_rect(kFieldScreenX + 140.0f, y - 8.0f, kFieldScreenW - 280.0f, 52.0f, 0x4A2238FFu);
        draw_text(opts[i], kFieldScreenX + kFieldScreenW * 0.5f, y, 1, sel ? 0xFFFFFFFFu : 0xB899AAFFu, true);
    }
}

void Renderer::render_ending(const GameSim& sim) {
    draw_rect(0, 0, kVirtualW, kVirtualH, 0x0B1328FFu);
    draw_text("ALL STAGES CLEARED!", kVirtualW * 0.5f, 220.0f, 2, 0x66F0D8FFu, true);
    draw_text("The Rainbow Market has settled into Gensokyo's dawn.", kVirtualW * 0.5f, 320.0f, 1, 0xFFF2D6FFu, true);
    char buf[96];
    std::snprintf(buf, sizeof(buf), "Final Score: %llu", static_cast<unsigned long long>(sim.score()));
    draw_text(buf, kVirtualW * 0.5f, 420.0f, 1, 0xFFE077FFu, true);
    draw_text("Press Shot or Back to return to Title", kVirtualW * 0.5f, 560.0f, 0, 0x99B4D8FFu, true);
}

void Renderer::render_music_room(const GameSim& sim, const AssetPack& assets) {
    draw_rect(0, 0, kVirtualW, kVirtualH, 0x0A1024FFu);
    draw_text("MUSIC ROOM", 96.0f, 64.0f, 2, 0x66F0D8FFu);
    draw_text("Streaming tracks directly from your imported thbgm.dat", 96.0f, 118.0f, 0, 0x99B4D8FFu);

    const auto& tracks = assets.tracks();
    const int total = std::max<int>(1, static_cast<int>(tracks.size()));
    const int start = std::max(0, sim.music_cursor() - 5);
    const int end = std::min(total, start + 12);
    for (int i = start; i < end; ++i) {
        const bool sel = (i == sim.music_cursor());
        const float y = 180.0f + static_cast<float>(i - start) * 54.0f;
        if (sel) draw_rect(84.0f, y - 6.0f, 820.0f, 44.0f, 0x223E60FFu);
        char line[128];
        if (i < static_cast<int>(tracks.size())) {
            std::snprintf(line, sizeof(line), "%02d. %s (%u Hz)", i + 1, tracks[static_cast<std::size_t>(i)].name.c_str(), tracks[static_cast<std::size_t>(i)].sample_rate);
        } else {
            std::snprintf(line, sizeof(line), "No thbgm.dat tracks loaded");
        }
        draw_text(line, 104.0f, y, 0, sel ? 0xFFFFFFFFu : 0x99AAC8FFu);
    }
    draw_text("Z / Shot: Play Track   X / Bomb: Back to Title", 96.0f, 892.0f, 0, 0x8AA0BCFFu);
}

void Renderer::render_card_collection(const GameSim& sim) {
    draw_rect(0, 0, kVirtualW, kVirtualH, 0x0B1024FFu);
    draw_text("ABILITY CARD COLLECTION", 96.0f, 64.0f, 2, 0xFFE677FFu);
    const auto& catalog = GameSim::card_catalog();
    const std::uint32_t mask = sim.profile().unlocked_cards_mask;
    for (int i = 0; i < 12; ++i) {
        const int col = i % 3;
        const int row = i / 3;
        const float x = 84.0f + static_cast<float>(col) * 380.0f;
        const float y = 152.0f + static_cast<float>(row) * 176.0f;
        const bool unlocked = ((mask & (1u << i)) != 0u);
        const bool sel = (sim.menu_cursor() == i);
        draw_rect(x, y, 352.0f, 152.0f, sel ? 0x243C60FFu : 0x131D36FFu);
        if (unlocked) {
            draw_text(catalog[static_cast<std::size_t>(i)].name, x + 18.0f, y + 16.0f, 0, catalog[static_cast<std::size_t>(i)].accent_rgba);
            draw_text(catalog[static_cast<std::size_t>(i)].subtitle, x + 18.0f, y + 54.0f, 0, 0xB8C6DCFFu);
        } else {
            draw_text("???", x + 18.0f, y + 16.0f, 0, 0x667790FFu);
            draw_text("Purchase in the Card Market to unlock", x + 18.0f, y + 54.0f, 0, 0x667790FFu);
        }
    }
    draw_text("Press Back or Shot to return to Title", 96.0f, 892.0f, 0, 0x8AA0BCFFu);
}

void Renderer::render(const GameSim& sim, const AssetPack& assets, int drawable_w, int drawable_h) {
    frame_counter_++;
    if (drawable_w <= 0 || drawable_h <= 0 || program_ == 0) return;

    // Aspect-preserving letterboxed 4:3 viewport (1280x960)
    glViewport(0, 0, drawable_w, drawable_h);
    glClearColor(0.03f, 0.04f, 0.09f, 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);

    const float target_aspect = kVirtualW / kVirtualH;
    const float screen_aspect = static_cast<float>(drawable_w) / static_cast<float>(drawable_h);
    int vp_w = drawable_w;
    int vp_h = drawable_h;
    int vp_x = 0;
    int vp_y = 0;
    if (screen_aspect > target_aspect) {
        vp_w = static_cast<int>(static_cast<float>(drawable_h) * target_aspect);
        vp_x = (drawable_w - vp_w) / 2;
    } else {
        vp_h = static_cast<int>(static_cast<float>(drawable_w) / target_aspect);
        vp_y = (drawable_h - vp_h) / 2;
    }
    glViewport(vp_x, vp_y, vp_w, vp_h);

    vertices_.clear();
    active_tex_ = white_tex_;
    active_additive_ = false;

    switch (sim.scene()) {
        case Scene::Title: render_title(sim, assets); break;
        case Scene::DifficultySelect: render_difficulty(sim); break;
        case Scene::CharacterSelect: render_character(sim); break;
        case Scene::Playing: render_gameplay(sim); break;
        case Scene::CardMarket: render_card_market(sim); break;
        case Scene::Pause:
            render_gameplay(sim);
            render_pause_overlay(sim);
            break;
        case Scene::GameOver:
            render_gameplay(sim);
            render_gameover_overlay(sim);
            break;
        case Scene::Ending: render_ending(sim); break;
        case Scene::MusicRoom: render_music_room(sim, assets); break;
        case Scene::CardCollection: render_card_collection(sim); break;
    }

    flush_batch(active_tex_, active_additive_);
    evict_old_text();
}

} // namespace touhou::th18
