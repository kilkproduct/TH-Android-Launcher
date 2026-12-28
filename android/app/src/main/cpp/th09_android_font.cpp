#include "FontDevice.hpp"
#include "Assets.hpp"
#include "th09_android_paths.hpp"
#include "MessageResource.hpp"
#include "ShotResource.hpp"
#include "ImageResample.hpp"

#include <SDL3_ttf/SDL_ttf.h>
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <set>

namespace th09::sdl {

struct FontDevice::Impl {
    struct Glyph {
        i32 advance = 0, width = 0, height = 0;
        std::vector<u8> coverage;
    };
    std::map<i32, TTF_Font*> faces;
    std::map<std::pair<i32, u16>, Glyph> glyphs;
    // Total coverage bytes retained in `glyphs`. The cache is process-lifetime
    // and heights accumulate over a session, so it is cleared wholesale once
    // it grows past a fixed budget (see glyph()).
    std::size_t glyph_bytes = 0;
    std::vector<u8> encoding;
    std::vector<u8> blend;
    std::string font_path;
    bool ready = false;

    ~Impl() {
        for (auto& f : faces) {
            TTF_CloseFont(f.second);
        }
        if (ready) {
            TTF_Quit();
        }
    }

    u16 next(const u8*& p, const u8* end) {
        u32 code = *p++;
        if ((code >= 0x81 && code <= 0x9f) || (code >= 0xe0 && code <= 0xfc)) {
            if (p == end) {
                return 0x30fb;
            }
            code = (code << 8) | *p++;
        }
        const u32 idx = code * 2u;
        if (idx + 1u < encoding.size()) {
            const u16 mapped = u16(encoding[idx]) | (u16(encoding[idx + 1u]) << 8);
            if (mapped != 0) {
                return mapped;
            }
        }
        return code < 0x80u ? u16(code) : u16(0x30fb);
    }

    const Glyph* glyph(i32 height, u16 code) {
        const auto key = std::make_pair(height, code);
        const auto known = glyphs.find(key);
        if (known != glyphs.end()) {
            return &known->second;
        }
        // Bound the cache: retained coverage otherwise grows with every new
        // (height, codepoint) pair drawn for the whole session. Clearing is
        // safe here — std::map nodes are stable across inserts, no caller
        // holds a Glyph* across a glyph() call (draw() uses it within one
        // iteration, prewarm discards it), and misses simply re-render.
        if (glyph_bytes > 16u * 1024u * 1024u) {
            glyphs.clear();
            glyph_bytes = 0;
        }
        auto& font = faces[height];
        if (!font) {
            font = TTF_OpenFont(font_path.c_str(), float(height));
            if (!font) {
                return nullptr;
            }
            TTF_SetFontKerning(font, false);
            TTF_SetFontHinting(font, TTF_HINTING_NORMAL);
        }
        if (!TTF_FontHasGlyph(font, code)) {
            code = TTF_FontHasGlyph(font, 0x30fb) ? u16(0x30fb) : u16('?');
        }
        int left = 0, right = 0, bottom = 0, top = 0, advance = 0;
        if (!TTF_GetGlyphMetrics(font, code, &left, &right, &bottom, &top, &advance)) {
            return nullptr;
        }
        auto* image = TTF_RenderGlyph_Blended(font, code, {255, 255, 255, 255});
        if (!image) {
            return nullptr;
        }
        auto* rgba = SDL_ConvertSurface(image, SDL_PIXELFORMAT_RGBA32);
        SDL_DestroySurface(image);
        if (!rgba) {
            return nullptr;
        }
        Glyph g;
        g.advance = advance;
        g.width = rgba->w;
        g.height = rgba->h;
        g.coverage.resize(size_t(g.width) * size_t(g.height));
        const auto* pixels = static_cast<const u8*>(rgba->pixels);
        for (i32 y = 0; y < g.height; ++y) {
            for (i32 x = 0; x < g.width; ++x) {
                g.coverage[size_t(y) * size_t(g.width) + size_t(x)] =
                    u8((u32(pixels[y * rgba->pitch + x * 4 + 3]) * 15u + 127u) / 255u);
            }
        }
        SDL_DestroySurface(rgba);
        glyph_bytes += g.coverage.size();
        return &glyphs.emplace(key, std::move(g)).first->second;
    }

    bool draw(TextureImage& image, i32 x, i32 y, i32 height, u32 color, const char* text) {
        const auto* p = reinterpret_cast<const u8*>(text);
        const auto* end = p + std::strlen(text);
        const u32 red = color & 255u;
        const u32 green = (color >> 8) & 255u;
        const u32 blue = (color >> 16) & 255u;
        while (p < end) {
            const auto* g = glyph(height, next(p, end));
            if (!g) {
                return false;
            }
            for (i32 iy = 0; iy < g->height; ++iy) {
                const i32 dy = y + iy;
                if (dy < 0 || dy >= i32(image.height)) {
                    continue;
                }
                for (i32 ix = 0; ix < g->width; ++ix) {
                    const i32 dx = x + ix;
                    const u32 a = g->coverage[size_t(iy) * size_t(g->width) + size_t(ix)];
                    if (dx < 0 || dx >= i32(image.width) || !a) {
                        continue;
                    }
                    u8* out = image.pixels.data() + size_t(dy) * image.pitch + size_t(dx) * 2u;
                    const u16 before = u16(out[0]) | (u16(out[1]) << 8);
                    const u32 base = a * 8192u;
                    const u16 v = (u16(blend[base + ((before >> 10) & 31u) * 256u + red]) << 10) |
                                  (u16(blend[base + ((before >> 5) & 31u) * 256u + green]) << 5) |
                                  blend[base + (before & 31u) * 256u + blue];
                    out[0] = u8(v);
                    out[1] = u8(v >> 8);
                }
            }
            x += g->advance;
        }
        return true;
    }
};

FontDevice::FontDevice(GraphicsDevice& g) : impl(std::make_unique<Impl>()), graphics(g) {}
FontDevice::~FontDevice() = default;

bool FontDevice::initialize() {
    auto& f = *impl;
    if (!TTF_Init()) {
        error = SDL_GetError();
        return false;
    }
    f.ready = true;

    // Locate the installed font in `<dataDir>/msgothic.ttc` (user-supplied or
    // bundled M PLUS 1p written by Th09GameActivity before startup).
    f.font_path = th09::android::data_path("msgothic.ttc");
    {
        auto* probe_io = SDL_IOFromFile(f.font_path.c_str(), "rb");
        if (!probe_io) {
            error = "Missing Japanese font (" + f.font_path + ")";
            return false;
        }
        SDL_CloseIO(probe_io);
    }

    // Generate the exact 128 KiB 4-bit-coverage RGB555 alpha blend table in memory.
    f.blend.resize(131072u);
    for (u32 a = 0; a < 16u; ++a) {
        for (u32 prev = 0; prev < 32u; ++prev) {
            const u32 bg = (prev * 255u + 15u) / 31u;
            for (u32 fg = 0; fg < 256u; ++fg) {
                const u32 blended = (bg * (15u - a) + fg * a + 7u) / 15u;
                f.blend[a * 8192u + prev * 256u + fg] = u8((blended * 31u + 127u) / 255u);
            }
        }
    }

    // Load the deterministic CP932 -> UTF-16LE table generated by Th09Cp932Table.kt
    // from Android's ICU MS932 charset. If absent, fall back cleanly to ASCII identity.
    const std::string cp932_path = th09::android::data_path("cp932.bin");
    if (!read_file(cp932_path.c_str(), f.encoding) || f.encoding.size() != 131072u) {
        f.encoding.assign(131072u, 0u);
        for (u32 c = 0; c < 0x80u; ++c) {
            f.encoding[c * 2u] = u8(c);
            f.encoding[c * 2u + 1u] = 0u;
        }
    }
    return true;
}

void FontDevice::prewarm(const char* text, i32 height) {
    if (!impl->ready || !text || height < 1 || height > 128) {
        return;
    }
    const auto* p = reinterpret_cast<const u8*>(text);
    const auto* end = p + std::strlen(text);
    while (p < end) {
        impl->glyph(height, impl->next(p, end));
    }
}

void FontDevice::prewarm_game(ResourceReader& resources) {
    std::set<u16> codepoints;
    const auto collect = [&](const char* text) {
        if (!text) return;
        const auto* p = reinterpret_cast<const u8*>(text);
        const auto* end = p + std::strlen(text);
        while (p < end) {
            const auto code = impl->next(p, end);
            if (code) {
                codepoints.insert(code);
            }
        }
    };
    {
        using namespace th09;
#include "TitleData.inc"
        for (const auto* t : title_help) collect(t);
        for (const auto* t : options_help) collect(t);
        for (const auto* t : key_help) collect(t);
        for (const auto* t : locked_music_help) collect(t);
        collect(locked_music_name);
    }
    for (i32 character = 0; character < 16; ++character) {
        const auto* profile = character_resources(character);
        for (const char* filename : {profile->story_messages, profile->versus_messages}) {
            std::vector<u8> bytes;
            MessageResource messages;
            if (!resources.read(filename, bytes) ||
                !messages.load(bytes.data(), u32(bytes.size()))) {
                continue;
            }
            for (const auto& entry : messages.entries) {
                MessageInstruction ins;
                u32 at = entry.offset;
                if (!at) continue;
                while (messages.instruction(at, ins) && ins.opcode) {
                    if (ins.opcode == 3 || ins.opcode == 16) {
                        std::string text;
                        if (MessageResource::decode_text(ins, ins.opcode == 3 ? 4 : 0, text)) {
                            collect(text.c_str());
                        }
                    }
                    at += 4 + ins.size;
                }
            }
        }
        std::vector<u8> bytes;
        ShotResource shot;
        if (resources.read(profile->shots, bytes) && shot.load(bytes.data(), u32(bytes.size()))) {
            for (const auto& name : shot.spell_names) {
                collect(name.c_str());
            }
        }
    }
    std::vector<u8> comments;
    if (resources.read("musiccmt.txt", comments)) {
        comments.push_back(0);
        collect(reinterpret_cast<const char*>(comments.data()));
    }
    for (i32 ending = 0; ending < 15; ++ending) {
        char name[24];
        if (ending < 14) {
            std::snprintf(name, sizeof(name), "end%02d.end", ending);
        } else {
            std::snprintf(name, sizeof(name), "endstaff.end");
        }
        std::vector<u8> bytes;
        if (!resources.read(name, bytes)) continue;
        std::string line;
        for (const u8 byte : bytes) {
            if (byte == 0 || byte == 10 || byte == 13) {
                if (!line.empty() && line[0] != '@') collect(line.c_str());
                line.clear();
            } else {
                line += char(byte);
            }
        }
        if (!line.empty()) collect(line.c_str());
    }
    for (const auto height : {16, 30, 48}) {
        for (const auto code : codepoints) {
            impl->glyph(height, code);
        }
    }
}

bool FontDevice::text(AnmVm& vm, const char* text, u32 color, u32 outline) {
    if (!vm.loadedSprite || !text || !impl->ready) {
        return false;
    }
    const auto& s = *vm.loadedSprite;
    auto* target = graphics.pixels(s.texture);
    if (!target) {
        return false;
    }
    const i32 fw = vm.fontWidth ? vm.fontWidth : 15;
    const i32 fh = vm.fontHeight ? vm.fontHeight : 15;
    const bool large = fw > 8;
    const i32 height = large ? i32(float(fw) * s.scaleFactor.x) : 8;
    const i32 destination_height = large ? i32(float(fh) * s.scaleFactor.y) : 8;
    const i32 x = i32(s.startPixelInclusive.x);
    const i32 y = i32(s.startPixelInclusive.y);
    const i32 width = i32(s.width);
    if (height <= 0 || height > 64 || width <= 0 || width > 1024 || destination_height <= 0) {
        return false;
    }

    TextureImage scratch;
    scratch.width = 1024;
    scratch.height = u32(std::max(128, height * 2 + 6));
    scratch.pitch = 2048;
    scratch.format = PixelFormat::Argb1555;
    scratch.pixels.resize(size_t(scratch.pitch) * scratch.height);
    const i32 area_width = large ? width * 2 : 1024;
    const i32 area = area_width * (height * 2 + 6);
    if (size_t(area) * 2u > scratch.pixels.size()) {
        return false;
    }
    for (i32 n = 0; n < area; ++n) {
        scratch.pixels[size_t(n) * 2u + 1u] = 0x80u;
    }

    const i32 center = x * 2 + 2;
    const i32 shift = outline == 0xffffffffu ? 1 : 2;
    for (const auto& offset : {
             Vec2{float(shift), 0},
             Vec2{-float(shift), 0},
             Vec2{0, -float(shift)},
             Vec2{0, float(shift)},
             Vec2{0, 0},
         }) {
        const bool main = offset.x == 0 && offset.y == 0;
        if (!impl->draw(scratch, center + i32(offset.x), 2 + i32(offset.y), height * 2,
                        main ? color : 0u, text)) {
            error = "Japanese glyph rendering failed";
            return false;
        }
    }

    for (i32 n = 0; n < area; ++n) {
        u8* p = scratch.pixels.data() + size_t(n) * 2u;
        u16 v = (u16(p[0]) | (u16(p[1]) << 8)) ^ 0x8000u;
        if (!(v & 0x8000u)) {
            v = 0;
        } else if (outline == 0xffffffffu) {
            i32 r = (v >> 10) & 31;
            i32 g = (v >> 5) & 31;
            i32 b = v & 31;
            const auto shade = [&](i32 c) { return c - (c * n / area) / 4; };
            if (r >= b) r = shade(r);
            else b = shade(b);
            g = shade(g);
            v = u16(0x8000 | (r << 10) | (g << 5) | b);
        }
        p[0] = u8(v);
        p[1] = u8(v >> 8);
    }

    const i32 source_width = std::min(1024, width * 2 + (large ? 2 : 0));
    const i32 source_height = height * 2 + (large ? 2 : 0);
    if (!ImageResample::triangle(*target, {0, y, width, y + destination_height},
                                 scratch, {0, 0, source_width, source_height})) {
        error = "Japanese text texture bounds";
        return false;
    }
    graphics.changed(s.texture);
    vm.visible = true;
    return true;
}

} // namespace th09::sdl
