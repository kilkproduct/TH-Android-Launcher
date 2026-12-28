# Native Android build of Touhou 19 (Unfinished Dream of All Living Ghost) from
# Ritosa2333/eagler-touhou (MIT), compiled as a 64-bit ARM64 C++17 SDL3 + GLES3
# shared library (`libth19.so`).
#
# All upstream sources live in the pinned sparse checkout at
# `android/app/src/main/cpp/eagler-upstream/ports/th19/` (fetched by
# `scripts/fetch-eagler-upstream.sh`). Android-specific staging patches are
# applied into `${CMAKE_CURRENT_BINARY_DIR}/th19_stage/` without mutating the
# checkout.

set(TH19_EAGLER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/eagler-upstream")
set(TH19_UPSTREAM_DIR "${TH19_EAGLER_DIR}/ports/th19")
set(TH19_COMMON_INCLUDE_DIR "${TH19_EAGLER_DIR}/common/include")
set(TH19_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th19_stage")
set(TH19_STAGE_INCLUDE_DIR "${TH19_STAGE_DIR}/include")
set(TH19_STAGE_PORTABLE_DIR "${TH19_STAGE_DIR}/portable/sdl")
set(TH19_STAGE_SDL_DIR "${TH19_STAGE_DIR}/web/cpp/sdl")

if(NOT EXISTS "${TH19_UPSTREAM_DIR}/web/cpp/sdl/Application.cpp")
    message(FATAL_ERROR
        "TH19 upstream sources not found at ${TH19_UPSTREAM_DIR}. "
        "Run scripts/fetch-eagler-upstream.sh before configuring CMake.")
endif()

file(MAKE_DIRECTORY
    "${TH19_STAGE_INCLUDE_DIR}"
    "${TH19_STAGE_INCLUDE_DIR}/eagler/input"
    "${TH19_STAGE_PORTABLE_DIR}"
    "${TH19_STAGE_SDL_DIR}"
)

# Native Android `<emscripten.h>` shim providing monotonic timing and no-op JS
# logging/callback macros.
file(WRITE "${TH19_STAGE_INCLUDE_DIR}/emscripten.h" [=[
#pragma once
#include <SDL3/SDL.h>

#ifdef __cplusplus
extern "C" {
#endif

static inline double emscripten_get_now(void) {
    return (double)SDL_GetTicksNS() / 1000000.0;
}

typedef void (*em_arg_callback_func)(void*);
static inline void emscripten_set_main_loop_arg(em_arg_callback_func func, void* arg, int fps, int simulate_infinite_loop) {
    (void)func; (void)arg; (void)fps; (void)simulate_infinite_loop;
}
static inline void emscripten_cancel_main_loop(void) {}

#ifndef EM_ASM
#define EM_ASM(...) ((void)0)
#endif
#ifndef EM_ASM_INT
#define EM_ASM_INT(...) (0)
#endif
#ifndef EM_JS
#define EM_JS(ret, name, params, ...) static inline ret name params { return (ret)0; }
#endif

#ifdef __cplusplus
}
#endif
]=])

# Native stub for `eagler/input/BrowserGamepad.hpp` (SDL3 gamepads are wired
# natively through SDL events / TouchBoard).
file(WRITE "${TH19_STAGE_INCLUDE_DIR}/eagler/input/BrowserGamepad.hpp" [=[
#pragma once
namespace eagler::input {
inline int BrowserGamepadState() { return -1; }
template <class T>
inline void ApplyGamepadVirtualKeys(T&, int) {}
}
]=])

function(th19_patch_replace VAR MATCH REPLACEMENT LABEL)
    string(FIND "${${VAR}}" "${MATCH}" _pos)
    if(_pos EQUAL -1)
        message(FATAL_ERROR "th19 Android staging patch failed: missing anchor (${LABEL})")
    endif()
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _out "${${VAR}}")
    set(${VAR} "${_out}" PARENT_SCOPE)
endfunction()

# ---------------------------------------------------------------------------
# 1. Stage `portable/sdl/Renderer.cpp`:
#    - Remove Emscripten EM_JS clip_control / export_name annotations
#    - Use fullscreen landscape window + aspect-preserving commit() blit
#    - Use per-batch glBufferData on Android (avoids mobile GPU stalls)
#    - Cast 32-bit VBO offsets via uintptr_t for 64-bit ARM64
# ---------------------------------------------------------------------------
file(COPY "${TH19_UPSTREAM_DIR}/portable/sdl/Renderer.cpp" DESTINATION "${TH19_STAGE_PORTABLE_DIR}")
file(READ "${TH19_STAGE_PORTABLE_DIR}/Renderer.cpp" TH19_RENDERER_CPP)

th19_patch_replace(TH19_RENDERER_CPP
    "#include <emscripten.h>"
    "#include <cstdint>"
    "Renderer.cpp emscripten include"
)

th19_patch_replace(TH19_RENDERER_CPP
[=[EM_JS(int, touhou_clip_control, (), {
  const e=GL.currentContext.GLctx.getExtension('EXT_clip_control');
  if(e)e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return !!e;
});]=]
    "static int touhou_clip_control() { return 0; }"
    "Renderer.cpp touhou_clip_control"
)

th19_patch_replace(TH19_RENDERER_CPP
[=[ window=SDL_CreateWindow("Touhou",windowW,windowH,SDL_WINDOW_OPENGL);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowSize(window,windowW,windowH);]=]
[=[ window=SDL_CreateWindow("Touhou 19",windowW,windowH,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN|SDL_WINDOW_RESIZABLE);if(!window){failure=SDL_GetError();return false;}]=]
    "Renderer.cpp fullscreen landscape window"
)

th19_patch_replace(TH19_RENDERER_CPP
    "#ifdef __EMSCRIPTEN__\n // Replace the backing store"
    "#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)\n // Replace the backing store"
    "Renderer.cpp mobile per-batch buffer replacement"
)

th19_patch_replace(TH19_RENDERER_CPP
    "const u32 base=upload(vertices,GL_ARRAY_BUFFER,data,size,1048576);\n#ifdef __EMSCRIPTEN__"
    "const u32 base=upload(vertices,GL_ARRAY_BUFFER,data,size,1048576);\n#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)"
    "Renderer.cpp mobile VAO caching"
)

th19_patch_replace(TH19_RENDERER_CPP
    "if(instance){u32 b=upload(instances,GL_ARRAY_BUFFER,instance,instanceSize,65536);\n#ifdef __EMSCRIPTEN__"
    "if(instance){u32 b=upload(instances,GL_ARRAY_BUFFER,instance,instanceSize,65536);\n#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)"
    "Renderer.cpp mobile instance VAO caching"
)

th19_patch_replace(TH19_RENDERER_CPP
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))"
    "Renderer.cpp base cast"
)
th19_patch_replace(TH19_RENDERER_CPP
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    "Renderer.cpp base+offset cast"
)
th19_patch_replace(TH19_RENDERER_CPP
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    "Renderer.cpp base+uv cast"
)
th19_patch_replace(TH19_RENDERER_CPP
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    "Renderer.cpp instance matrix cast"
)
th19_patch_replace(TH19_RENDERER_CPP
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    "Renderer.cpp instance color cast"
)
th19_patch_replace(TH19_RENDERER_CPP
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    "Renderer.cpp index offset cast"
)

th19_patch_replace(TH19_RENDERER_CPP
[=[bool Renderer::commit(){if(!pending)return false;auto s=resolve(owner,pending);auto& g=surface(pending);pending=0;bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);glBlitFramebuffer(0,0,s.width,s.height,0,windowH,windowW,0,GL_COLOR_BUFFER_BIT,GL_NEAREST);SDL_GL_SwapWindow(window);stats.presentations++;return true;}]=]
[=[bool Renderer::commit(){if(!pending)return false;auto s=resolve(owner,pending);auto& g=surface(pending);pending=0;int dw=windowW,dh=windowH;if(window)SDL_GetWindowSizeInPixels(window,&dw,&dh);if(dw<=0)dw=windowW;if(dh<=0)dh=windowH;int dstW=dw,dstH=(int)((long long)dw*s.height/s.width);if(dstH>dh){dstH=dh;dstW=(int)((long long)dh*s.width/s.height);}int ox=(dw-dstW)/2,oy=(dh-dstH)/2;bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);glColorMask(true,true,true,true);drawState.pipeline.colorMask=15;glClearColor(0.f,0.f,0.f,1.f);glClear(GL_COLOR_BUFFER_BIT);bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);glBlitFramebuffer(0,0,s.width,s.height,ox,oy+dstH,ox+dstW,oy,GL_COLOR_BUFFER_BIT,GL_LINEAR);SDL_GL_SwapWindow(window);stats.presentations++;return true;}]=]
    "Renderer.cpp aspect-preserving fullscreen EGL commit"
)

th19_patch_replace(TH19_RENDERER_CPP
[=[__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}]=]
[=[void sdl_canvas(const char* selector){(void)selector;}
void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}]=]
    "Renderer.cpp emscripten exports"
)

file(WRITE "${TH19_STAGE_PORTABLE_DIR}/Renderer.cpp" "${TH19_RENDERER_CPP}")

# ---------------------------------------------------------------------------
# 2. Stage `web/cpp/sdl/Application.cpp`:
#    - Redirect `/th19.dat`, `/msgothic.ttc`, `/save/...`, and `thpatch` overlays
#      to Android app storage via environment variables
#    - Stream BGM directly from unmodified retail `thbgm.dat` via `thbgm.fmt`
#      (44-byte RIFF/WAVE in-memory buffer -> miniaudio decoder)
#    - Wire Android analog stick, AC_BACK -> ESC pause, audio lifecycle suspend,
#      and pause/gameplay state queries
#    - Guard Emscripten-only JS pointer probe exports under `#ifdef __EMSCRIPTEN__`
# ---------------------------------------------------------------------------
file(COPY "${TH19_UPSTREAM_DIR}/web/cpp/sdl/Application.cpp" DESTINATION "${TH19_STAGE_SDL_DIR}")
file(READ "${TH19_STAGE_SDL_DIR}/Application.cpp" TH19_APP_CPP)

th19_patch_replace(TH19_APP_CPP
    "#include <emscripten.h>"
[=[#include <emscripten.h>
#include <atomic>
#include <cstdlib>
#include <cstring>
#include <cstdio>

namespace {
static std::atomic<float> g_android_stick_x{0.0f};
static std::atomic<float> g_android_stick_y{0.0f};
static std::atomic<bool> g_android_audio_suspended{false};

static std::string th19_android_save_path(const char* filename) {
    const char* dir = std::getenv("TH19_SAVE_DIR");
    if (!dir || !*dir) return std::string("/save/") + filename;
    std::string out(dir);
    if (!out.empty() && out.back() != '/') out.push_back('/');
    out += filename;
    return out;
}

struct Th19BgmFmtEntry {
    char name[17];
    uint32_t start;
    uint32_t intro;
    uint32_t total;
    uint16_t channels;
    uint32_t sample_rate;
    uint16_t bits;
};
static bool g_th19_bgm_fmt_loaded = false;
static std::vector<Th19BgmFmtEntry> g_th19_bgm_fmt;
}
]=]
    "Application.cpp Android helpers"
)

th19_patch_replace(TH19_APP_CPP
[=[        snprintf(path, sizeof path, "%s.ogg", base);
        if (ma_decoder_init_file(path, &cfg, &v->decoder) != MA_SUCCESS) {
            EM_ASM({console.warn('[th19-audio] ogg decode failed: '+UTF8ToString($0));}, path);
            snprintf(path, sizeof path, "%s.wav", base);
            if (ma_decoder_init_file(path, &cfg, &v->decoder) != MA_SUCCESS) { EM_ASM({console.error('[th19-audio] wav decode also failed: '+UTF8ToString($0));}, path); return false; }
        } else { EM_ASM({console.log('[th19-audio] ogg decode OK: '+UTF8ToString($0));}, path); }
        v->decoded = true;
        ma_data_source_set_loop_point_in_pcm_frames(&v->decoder, intro / align, total / align);]=]
[=[        bool opened_bgm = false;
        const char* bgm_path = std::getenv("TH19_BGM_PATH");
        if (bgm_path && *bgm_path) {
            if (!g_th19_bgm_fmt_loaded) {
                g_th19_bgm_fmt_loaded = true;
                std::vector<u8> fmt_bytes;
                if (read_asset("/thbgm.fmt", fmt_bytes)) {
                    auto rd16 = [&](size_t o) -> uint16_t { return uint16_t(fmt_bytes[o]) | (uint16_t(fmt_bytes[o + 1]) << 8); };
                    auto rd32 = [&](size_t o) -> uint32_t {
                        return uint32_t(fmt_bytes[o]) | (uint32_t(fmt_bytes[o + 1]) << 8) |
                               (uint32_t(fmt_bytes[o + 2]) << 16) | (uint32_t(fmt_bytes[o + 3]) << 24);
                    };
                    for (size_t off = 0; off + 52 <= fmt_bytes.size(); off += 52) {
                        if (fmt_bytes[off] == 0) break;
                        Th19BgmFmtEntry e{};
                        std::memcpy(e.name, fmt_bytes.data() + off, 16);
                        e.name[16] = '\0';
                        e.start = rd32(off + 16);
                        e.intro = rd32(off + 24);
                        e.total = rd32(off + 28);
                        e.channels = rd16(off + 34);
                        e.sample_rate = rd32(off + 36);
                        e.bits = rd16(off + 46);
                        if (e.channels == 0) e.channels = 2;
                        if (e.sample_rate == 0) e.sample_rate = 44100;
                        if (e.bits == 0) e.bits = 16;
                        if (e.total > 0) g_th19_bgm_fmt.push_back(e);
                    }
                }
            }
            const char* slash = std::strrchr(base, '/');
            std::string stem = slash ? std::string(slash + 1) : std::string(base);
            std::string wav_name = stem + ".wav";
            for (const auto& e : g_th19_bgm_fmt) {
                if (wav_name == e.name) {
                    FILE* bf = std::fopen(bgm_path, "rb");
                    if (bf) {
                        if (std::fseek(bf, (long)e.start, SEEK_SET) == 0 && e.total <= 96u * 1024u * 1024u) {
                            v->data.resize(44 + e.total);
                            auto w16 = [&](size_t o, uint16_t val) { v->data[o] = u8(val & 0xFF); v->data[o + 1] = u8((val >> 8) & 0xFF); };
                            auto w32 = [&](size_t o, uint32_t val) {
                                v->data[o] = u8(val & 0xFF); v->data[o + 1] = u8((val >> 8) & 0xFF);
                                v->data[o + 2] = u8((val >> 16) & 0xFF); v->data[o + 3] = u8((val >> 24) & 0xFF);
                            };
                            uint16_t ba = uint16_t(e.channels * (e.bits / 8));
                            std::memcpy(v->data.data(), "RIFF", 4); w32(4, 36 + e.total);
                            std::memcpy(v->data.data() + 8, "WAVEfmt ", 8); w32(16, 16); w16(20, 1);
                            w16(22, e.channels); w32(24, e.sample_rate); w32(28, e.sample_rate * ba);
                            w16(32, ba); w16(34, e.bits);
                            std::memcpy(v->data.data() + 36, "data", 4); w32(40, e.total);
                            if (std::fread(v->data.data() + 44, 1, e.total, bf) == e.total &&
                                ma_decoder_init_memory(v->data.data(), v->data.size(), &cfg, &v->decoder) == MA_SUCCESS) {
                                intro = e.intro;
                                total = e.total;
                                align = ba ? ba : 4u;
                                opened_bgm = true;
                            } else {
                                v->data.clear();
                            }
                        }
                        std::fclose(bf);
                    }
                    break;
                }
            }
        }
        if (!opened_bgm) {
            snprintf(path, sizeof path, "%s.ogg", base);
            if (ma_decoder_init_file(path, &cfg, &v->decoder) != MA_SUCCESS) {
                snprintf(path, sizeof path, "%s.wav", base);
                if (ma_decoder_init_file(path, &cfg, &v->decoder) != MA_SUCCESS) return false;
            }
        }
        v->decoded = true;
        if (align > 0 && total > intro) {
            ma_data_source_set_loop_point_in_pcm_frames(&v->decoder, intro / align, total / align);
        }]=]
    "Application.cpp direct retail thbgm.dat WAV playback"
)

th19_patch_replace(TH19_APP_CPP
[=[bool read_asset(const char* name, std::vector<u8>& out) {
    if (read_file(name, out)) return true;
    if (!g_dat_open) {
        if (!read_file("/th19.dat", g_dat_bytes)) return false;
        if (!g_dat.open(g_dat_bytes.data(), u32(g_dat_bytes.size()))) return false;
        g_dat_open = true;
    }
    // 归档条目名不带前导斜杠
    return g_dat.read(name[0] == '/' ? name + 1 : name, out, true);
}]=]
[=[bool read_asset(const char* name, std::vector<u8>& out) {
    if (!name) return false;
    const char* rel = (name[0] == '/') ? (name + 1) : name;
    bool loaded = false;
    if (std::strcmp(rel, "msgothic.ttc") == 0 || std::strcmp(rel, "msgothic.ttf") == 0) {
        const char* font_env = std::getenv("TH_FONT_PATH");
        if (font_env && *font_env && read_file(font_env, out)) loaded = true;
    }
    const char* overlay_dir = std::getenv("TH19_OVERLAY_DIR");
    if (!loaded && overlay_dir && *overlay_dir) {
        std::string overlay_path = std::string(overlay_dir) + "/" + rel;
        if (read_file(overlay_path.c_str(), out)) loaded = true;
    }
    const char* data_dir = std::getenv("TH19_DATA_DIR");
    if (!loaded && data_dir && *data_dir) {
        std::string patch_path = std::string(data_dir) + "/thpatch/" + rel;
        if (read_file(patch_path.c_str(), out)) loaded = true;
        if (!loaded) {
            std::string loose_path = std::string(data_dir) + "/" + rel;
            if (read_file(loose_path.c_str(), out)) loaded = true;
        }
    }
    if (!loaded && read_file(name, out)) loaded = true;
    if (!loaded) {
        if (!g_dat_open) {
            const char* dat_env = std::getenv("TH19_DAT_PATH");
            const char* dat_path = (dat_env && *dat_env) ? dat_env : "/th19.dat";
            if (!read_file(dat_path, g_dat_bytes)) return false;
            if (!g_dat.open(g_dat_bytes.data(), u32(g_dat_bytes.size()))) return false;
            g_dat_open = true;
        }
        loaded = g_dat.read(rel, out, true);
    }
    if (loaded) th19_android_apply_jdiff(rel, out);
    return loaded;
}]=]
    "Application.cpp Android read_asset paths"
)

th19_patch_replace(TH19_APP_CPP
    "#include \"GlobalRank.hpp\""
    [=[#include "GlobalRank.hpp"
extern "C" void th19_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& out);]=]
    "Application.cpp jdiff decl"
)

th19_patch_replace(TH19_APP_CPP
    "std::string notice_progress_path(){char p[72];std::snprintf(p,sizeof p,\"/save/th19-notices-%08x.bin\",g_native_score_fingerprint);return p;}"
    "std::string notice_progress_path(){char p[72];std::snprintf(p,sizeof p,\"th19-notices-%08x.bin\",g_native_score_fingerprint);return th19_android_save_path(p);}"
    "Application.cpp Android notice_progress_path"
)

th19_patch_replace(TH19_APP_CPP
    "std::string web_progress_path(){char p[64];std::snprintf(p,sizeof p,\"/save/th19-progress-%08x.bin\",g_native_score_fingerprint);return p;}"
    "std::string web_progress_path(){char p[64];std::snprintf(p,sizeof p,\"th19-progress-%08x.bin\",g_native_score_fingerprint);return th19_android_save_path(p);}"
    "Application.cpp Android web_progress_path"
)

th19_patch_replace(TH19_APP_CPP
    "for(const char*path:{\"/save/scoreth19.dat\",\"/save/scoreth19bak.dat\"}){"
    "const std::string sp1=th19_android_save_path(\"scoreth19.dat\"),sp2=th19_android_save_path(\"scoreth19bak.dat\");for(const char*path:{sp1.c_str(),sp2.c_str()}){"
    "Application.cpp Android scoreth19 paths"
)

th19_patch_replace(TH19_APP_CPP
    "if(g_native_score_loaded||!read_file(\"/save/th19-character-clear.bin\",b)||b.size()!=19)return;"
    "if(g_native_score_loaded||!read_file(th19_android_save_path(\"th19-character-clear.bin\").c_str(),b)||b.size()!=19)return;"
    "Application.cpp Android load_web_clears path"
)

th19_patch_replace(TH19_APP_CPP
    "if(read_file(\"/save/th19-character-clear.bin\",b)&&b.size()==19){std::copy(b.begin(),b.end(),g_character_clear);loaded=true;}"
    "if(read_file(th19_android_save_path(\"th19-character-clear.bin\").c_str(),b)&&b.size()==19){std::copy(b.begin(),b.end(),g_character_clear);loaded=true;}"
    "Application.cpp Android enter_ending_clear read path"
)

th19_patch_replace(TH19_APP_CPP
    "save_notice_progress();save_web_progress();FILE*f=fopen(\"/save/th19-character-clear.bin\",\"wb\");if(f){fwrite(g_character_clear,1,19,f);fclose(f);}}"
    "save_notice_progress();save_web_progress();FILE*f=fopen(th19_android_save_path(\"th19-character-clear.bin\").c_str(),\"wb\");if(f){fwrite(g_character_clear,1,19,f);fclose(f);}}"
    "Application.cpp Android enter_ending_clear write path"
)

th19_patch_replace(TH19_APP_CPP
[=[    if(sample.motion){
        float dx=sample.x-g_p1_x,dy=sample.y-g_p1_y;
        if(sample.motion==1){const auto s=touch_state();const float speed=sample.keys[16]?s.slow:s.fast,length=std::hypot(dx,dy);if(length>speed&&length>0){dx*=speed/length;dy*=speed/length;}}
        g_touch_motion_x=dx;g_touch_motion_y=dy;g_touch_unlimited=true;
    }else if(!g_touch_input.active()){g_touch_motion_x=g_touch_motion_y=0;g_touch_unlimited=false;}]=]
[=[    if (physical[SDL_SCANCODE_AC_BACK]) g_touch_keys[SDL_SCANCODE_ESCAPE] = true;
    const float sx = g_android_stick_x.load(std::memory_order_relaxed);
    const float sy = g_android_stick_y.load(std::memory_order_relaxed);
    const float smag = std::hypot(sx, sy);
    if (smag > 0.08f) {
        const auto s = touch_state();
        if (s.ready) {
            const bool slow = physical[SDL_SCANCODE_LSHIFT] || g_injected_keys[SDL_SCANCODE_LSHIFT];
            const float speed = slow ? s.slow : s.fast;
            const float clamped = smag > 1.0f ? 1.0f : smag;
            g_touch_motion_x = (sx / smag) * speed * clamped;
            g_touch_motion_y = (sy / smag) * speed * clamped;
            g_touch_unlimited = true;
        } else {
            g_touch_motion_x = g_touch_motion_y = 0;
            g_touch_unlimited = false;
        }
    } else if(sample.motion){
        float dx=sample.x-g_p1_x,dy=sample.y-g_p1_y;
        if(sample.motion==1){const auto s=touch_state();const float speed=sample.keys[16]?s.slow:s.fast,length=std::hypot(dx,dy);if(length>speed&&length>0){dx*=speed/length;dy*=speed/length;}}
        g_touch_motion_x=dx;g_touch_motion_y=dy;g_touch_unlimited=true;
    }else if(!g_touch_input.active()){g_touch_motion_x=g_touch_motion_y=0;g_touch_unlimited=false;}]=]
    "Application.cpp Android analog stick and AC_BACK pause"
)

th19_patch_replace(TH19_APP_CPP
[=[            if (!cpuLeft && g_touch_unlimited && g_player_damage[0].controllable()) {
                g_p1_x += g_touch_motion_x; g_p1_y += g_touch_motion_y;
            }
            g_touch_motion_x = g_touch_motion_y = 0.0f;
            if (moveLeft)  g_p1_x -= spd;
            if (moveRight) g_p1_x += spd;
            if (moveUp)    g_p1_y -= spd;
            if (moveDown)    g_p1_y += spd;
            // 左右移动方向动画：左→脚本-35、右→脚本-33、否则前向-36（pl00.anm 反编译）
            const i32 ndir = moveLeft ? -1 : (moveRight ? 1 : 0);]=]
[=[            const float appliedTouchX = (!cpuLeft && g_touch_unlimited && g_player_damage[0].controllable()) ? g_touch_motion_x : 0.0f;
            if (!cpuLeft && g_touch_unlimited && g_player_damage[0].controllable()) {
                g_p1_x += g_touch_motion_x; g_p1_y += g_touch_motion_y;
            }
            g_touch_motion_x = g_touch_motion_y = 0.0f;
            if (moveLeft)  g_p1_x -= spd;
            if (moveRight) g_p1_x += spd;
            if (moveUp)    g_p1_y -= spd;
            if (moveDown)    g_p1_y += spd;
            // 左右移动方向动画：左→脚本-35、右→脚本-33、否则前向-36（pl00.anm 反编译）
            const i32 ndir = moveLeft ? -1 : (moveRight ? 1 : (appliedTouchX < -0.15f ? -1 : (appliedTouchX > 0.15f ? 1 : 0)));]=]
    "Application.cpp analog stick player tilt animation"
)

# Guard Wasm-only 32-bit pointer probe exports and expose clean Android entry hooks.
th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_record_begin\"))) void th19_record_begin(){"
    "#ifdef __EMSCRIPTEN__\n__attribute__((export_name(\"th19_record_begin\"))) void th19_record_begin(){"
    "Application.cpp begin wasm probe guard 1"
)

th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_game_open\"))) u32 th19_game_open(u32 seed) {"
    "#endif\nu32 th19_game_open(u32 seed) {"
    "Application.cpp end wasm probe guard 1"
)

th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_loop_start\"))) void th19_loop_start() {"
    "void th19_loop_start() {"
    "Application.cpp th19_loop_start"
)
th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_loop_stop\"))) void th19_loop_stop() {"
    "void th19_loop_stop() {"
    "Application.cpp th19_loop_stop"
)
th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_loop_pause\"))) void th19_loop_pause(u32 paused) {"
    "void th19_loop_pause(u32 paused) {"
    "Application.cpp th19_loop_pause"
)
th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_key\"))) void th19_key(u32 code, u32 down) {"
    "void th19_key(u32 code, u32 down) {"
    "Application.cpp th19_key"
)
th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_played_frames\"))) u32 th19_played_frames()"
    "u32 th19_played_frames()"
    "Application.cpp th19_played_frames"
)
th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_exit_requested\"))) u32 th19_exit_requested()"
    "u32 th19_exit_requested()"
    "Application.cpp th19_exit_requested"
)

th19_patch_replace(TH19_APP_CPP
    "__attribute__((export_name(\"th19_touch_side\"))) void th19_touch_side(u32 side)"
    "#ifdef __EMSCRIPTEN__\n__attribute__((export_name(\"th19_touch_side\"))) void th19_touch_side(u32 side)"
    "Application.cpp begin wasm probe guard 2"
)

th19_patch_replace(TH19_APP_CPP
[=[__attribute__((export_name("th19_game_close"))) void th19_game_close() {
    th19_loop_stop();
    if (g_audio.music) { ma_sound_stop(&g_audio.music->sound); g_audio.music.reset(); }
}
__attribute__((export_name("th19_error"))) const char* th19_error() {
    return gfx.error();
}]=]
[=[#endif
void th19_game_close() {
    th19_loop_stop();
    if (g_audio.music) { ma_sound_stop(&g_audio.music->sound); g_audio.music.reset(); }
}
const char* th19_error() {
    return gfx.error();
}
void th19_android_step() {
    loop(nullptr);
    if (!g_android_audio_suspended.load(std::memory_order_relaxed)) {
        g_audio.pump();
    }
}
void th19_android_set_stick(float x, float y) {
    g_android_stick_x.store(x, std::memory_order_relaxed);
    g_android_stick_y.store(y, std::memory_order_relaxed);
}
int th19_android_is_in_pause_menu() {
    return g_paused ? 1 : 0;
}
int th19_android_is_in_gameplay() {
    return touch_state(0).ready ? 1 : 0;
}
void th19_android_set_audio_suspended(int suspended) {
    bool s = suspended != 0;
    g_android_audio_suspended.store(s, std::memory_order_relaxed);
    if (g_audio.stream) {
        if (s) SDL_PauseAudioStreamDevice(g_audio.stream);
        else SDL_ResumeAudioStreamDevice(g_audio.stream);
    }
}]=]
    "Application.cpp end wasm probe guard 2 and Android hooks"
)

th19_patch_replace(TH19_APP_CPP
    "#include \"GraphicsDevice.hpp\""
    "#include \"GraphicsDevice.hpp\"\n#include \"th19_render_config.hpp\""
    "Application.cpp render-config include"
)
th19_patch_replace(TH19_APP_CPP
    "        std::vector<u8> pixels(1280*960*4);\n        g_title_wave_capture=gfx.create_raw(1280,960,pixels.data());"
    "        int capW = 1280, capH = 960; th19_render::dims(capW, capH);\n        std::vector<u8> pixels(capW * capH * 4);\n        g_title_wave_capture = gfx.create_raw(capW, capH, pixels.data());"
    "Application.cpp title-wave capture render size"
)
th19_patch_replace(TH19_APP_CPP
    "        if(!g_world_capture.handle){std::vector<u8> pixels(1280*960*4);g_world_capture=gfx.create_raw(1280,960,pixels.data());}"
    "        if(!g_world_capture.handle){int capW = 1280, capH = 960; th19_render::dims(capW, capH); std::vector<u8> pixels(capW * capH * 4); g_world_capture = gfx.create_raw(capW, capH, pixels.data());}"
    "Application.cpp world-capture render size"
)

# Bound the font texture cache: upstream never evicts g_font_cache, so every
# distinct dialogue line / spell name ever shown keeps its CPU pixels and GPU
# texture for the whole session. Evicting at frame start (render()) is safe:
# the previous frame was presented and flush_draw() consumed its commands, so
# no draw command still references these handles.
th19_patch_replace(TH19_APP_CPP
    "    if(!g_skip_present)gfx.clear(0xff000000);\n    g_draw.clear();"
    "    if(!g_skip_present)gfx.clear(0xff000000);\n    if(g_font_cache.size()>256){for(auto&kv:g_font_cache)if(kv.second.tex.handle)gfx.destroy(kv.second.tex.handle);g_font_cache.clear();}\n    g_draw.clear();"
    "Application.cpp bound font texture cache"
)

file(WRITE "${TH19_STAGE_SDL_DIR}/Application.cpp" "${TH19_APP_CPP}")

# ---------------------------------------------------------------------------
# 3. Stage `web/cpp/sdl/GraphicsDevice.cpp` (Issue #18): the SCREEN/DEPTH
#    framebuffer, the game's design-space viewport, and capture_screen() all
#    follow the render size published by th19_android_main.cpp through
#    TH19_RENDER_W / TH19_RENDER_H (see th19_render_config.hpp).
# ---------------------------------------------------------------------------
file(COPY "${TH19_UPSTREAM_DIR}/web/cpp/sdl/GraphicsDevice.cpp" DESTINATION "${TH19_STAGE_SDL_DIR}")
file(READ "${TH19_STAGE_SDL_DIR}/GraphicsDevice.cpp" TH19_GD_CPP)

th19_patch_replace(TH19_GD_CPP
    "#include \"GraphicsDevice.hpp\""
    "#include \"GraphicsDevice.hpp\"\n#include \"th19_render_config.hpp\""
    "GraphicsDevice.cpp render-config include"
)
th19_patch_replace(TH19_GD_CPP
    "constexpr u32 SCREEN = 1, DEPTH = 2;"
    "constexpr u32 SCREEN = 1, DEPTH = 2;\n// Issue #18: render-size snapshot, set once in initialize() from the\n// GPU-mode preset (TH19_RENDER_W/H) so viewport and capture agree.\nint g_render_w = 1280, g_render_h = 960;"
    "GraphicsDevice.cpp render-size statics"
)
th19_patch_replace(TH19_GD_CPP
    "bool GraphicsDevice::initialize() {\n    for (u32 id : {SCREEN, DEPTH}) {\n        auto& t = impl_->textures[id];\n        t.width = 1280; t.height = 960;\n        if (id == SCREEN) t.pixels.resize(1280 * 960 * 4);\n    }"
    "bool GraphicsDevice::initialize() {\n    th19_render::dims(g_render_w, g_render_h);\n    for (u32 id : {SCREEN, DEPTH}) {\n        auto& t = impl_->textures[id];\n        t.width = u32(g_render_w); t.height = u32(g_render_h);\n        if (id == SCREEN) t.pixels.resize(g_render_w * g_render_h * 4);\n    }"
    "GraphicsDevice.cpp initialize render size"
)
th19_patch_replace(TH19_GD_CPP
    "void GraphicsDevice::viewport(const Viewport& v) {\n    backend.viewport({ v.x, v.y, v.width, v.height, v.near_depth, v.far_depth });\n}"
    "void GraphicsDevice::viewport(const Viewport& v) {\n    // Issue #18: the game issues its viewport in 1280x960 design coordinates;\n    // scale it to the actual render size so NDC maps onto the whole framebuffer.\n    const float sx = float(g_render_w) / 1280.0f, sy = float(g_render_h) / 960.0f;\n    backend.viewport({ u32(v.x * sx + 0.5f), u32(v.y * sy + 0.5f),\n                       u32(v.width * sx + 0.5f), u32(v.height * sy + 0.5f),\n                       v.near_depth, v.far_depth });\n}"
    "GraphicsDevice.cpp viewport scaling"
)
th19_patch_replace(TH19_GD_CPP
    "    const i32 rect[]{0,0,1280,960}, point[]{0,0};"
    "    const i32 rect[]{0,0,g_render_w,g_render_h}, point[]{0,0};"
    "GraphicsDevice.cpp capture rect"
)

file(WRITE "${TH19_STAGE_SDL_DIR}/GraphicsDevice.cpp" "${TH19_GD_CPP}")

# ---------------------------------------------------------------------------
# 4. Build `libth19.so`
# ---------------------------------------------------------------------------
file(GLOB TH19_GAME_SOURCES CONFIGURE_DEPENDS
    "${TH19_UPSTREAM_DIR}/web/cpp/game/*.cpp"
)

add_library(th19 SHARED
    "${CMAKE_CURRENT_SOURCE_DIR}/th19_android_main.cpp"
    "${TH19_STAGE_PORTABLE_DIR}/Renderer.cpp"
    "${TH19_STAGE_SDL_DIR}/Application.cpp"
    "${TH19_STAGE_SDL_DIR}/GraphicsDevice.cpp"
    ${TH19_GAME_SOURCES}
)

target_compile_features(th19 PRIVATE cxx_std_17)

target_include_directories(th19 PRIVATE
    "${TH19_STAGE_INCLUDE_DIR}"
    "${TH19_COMMON_INCLUDE_DIR}"
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${TH19_UPSTREAM_DIR}/portable/sdl"
    "${TH19_UPSTREAM_DIR}/portable/input"
    "${TH19_UPSTREAM_DIR}/web/cpp/sdl"
    "${TH19_UPSTREAM_DIR}/web/cpp/game"
)

target_compile_definitions(th19 PRIVATE
    __ANDROID__=1
)

target_compile_options(th19 PRIVATE
    -O2
    -Wno-unused-parameter
    -Wno-unused-variable
    -Wno-unused-function
    -Wno-sign-compare
    -Wno-missing-field-initializers
    -Wno-narrowing
    -Wno-unknown-pragmas
)

target_link_libraries(th19 PRIVATE
    SDL3::SDL3
    GLESv3
    EGL
    android
    log
    m
)

target_link_options(th19 PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)
