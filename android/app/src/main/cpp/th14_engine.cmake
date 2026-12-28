# Native Android C++17 build of Touhou 14: Double Dealing Character (v1.00b) -> libth14.so
#
# Reuses Ritosa2333/eagler-touhou/ports/th14/runtimes/th12 (MIT License) from the
# pinned sparse checkout `eagler-upstream`, linked against the shared SDL3,
# SDL3_ttf, and GLES3/EGL stack already built by th07_engine.cmake.
#
# Isolated into its own Android process (`:th14`) via `Th14GameActivity`.

set(TH14_EAGLER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/eagler-upstream")
set(TH14_UPSTREAM_DIR "${TH14_EAGLER_DIR}/ports/th14/runtimes/th12")
if(NOT EXISTS "${TH14_UPSTREAM_DIR}/th12_web/cpp/sdl/Application.cpp")
    message(FATAL_ERROR
        "TH14 upstream sources missing at ${TH14_UPSTREAM_DIR}. "
        "Run: scripts/fetch-eagler-upstream.sh")
endif()

set(TH14_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th14_patched")
set(TH14_STAGE_GAME_DIR "${TH14_STAGE_DIR}/th12_web/cpp/game")
set(TH14_STAGE_SDL_DIR "${TH14_STAGE_DIR}/th12_web/cpp/sdl")
set(TH14_STAGE_PORTABLE_DIR "${TH14_STAGE_DIR}/portable/sdl")
set(TH14_STAGE_INPUT_DIR "${TH14_STAGE_DIR}/portable/input")
set(TH14_STAGE_INCLUDE_DIR "${TH14_STAGE_DIR}/include")

file(REMOVE_RECURSE "${TH14_STAGE_DIR}")
file(MAKE_DIRECTORY
    "${TH14_STAGE_GAME_DIR}"
    "${TH14_STAGE_SDL_DIR}"
    "${TH14_STAGE_PORTABLE_DIR}"
    "${TH14_STAGE_INPUT_DIR}"
    "${TH14_STAGE_INCLUDE_DIR}/eagler/input"
    "${TH14_STAGE_INCLUDE_DIR}/emscripten"
)

file(COPY "${TH14_UPSTREAM_DIR}/th12_web/cpp/game/" DESTINATION "${TH14_STAGE_GAME_DIR}")
file(COPY "${TH14_UPSTREAM_DIR}/th12_web/cpp/sdl/" DESTINATION "${TH14_STAGE_SDL_DIR}")
file(COPY "${TH14_UPSTREAM_DIR}/portable/sdl/" DESTINATION "${TH14_STAGE_PORTABLE_DIR}")
file(COPY "${TH14_UPSTREAM_DIR}/portable/input/" DESTINATION "${TH14_STAGE_INPUT_DIR}")

# Native stubs so TH14 uses SDL3's native joystick/gamepad and native C++ host loop
# without Emscripten/WebAssembly browser runtime dependencies.
file(WRITE "${TH14_STAGE_INCLUDE_DIR}/eagler/input/BrowserGamepad.hpp" [=[#pragma once
#include <array>
#include <cstdint>
namespace eagler::input {
inline int BrowserGamepadState(int = 0) { return -1; }
inline void ApplyGamepadVirtualKeys(bool*, int) {}
inline void ApplyGamepadScanKeys(std::array<std::uint8_t, 256>&, int) {}
} // namespace eagler::input
]=])

file(WRITE "${TH14_STAGE_INCLUDE_DIR}/emscripten.h" [=[#pragma once
#include <SDL3/SDL.h>
#include <cstddef>
#include <cstdint>
#ifndef EMSCRIPTEN_KEEPALIVE
#define EMSCRIPTEN_KEEPALIVE
#endif
#ifndef EM_BOOL
#define EM_BOOL int
#endif
#ifndef EM_TRUE
#define EM_TRUE 1
#endif
#ifndef EM_FALSE
#define EM_FALSE 0
#endif
inline double emscripten_get_now() {
    return static_cast<double>(SDL_GetTicksNS()) / 1000000.0;
}
]=])

file(WRITE "${TH14_STAGE_INCLUDE_DIR}/emscripten/heap.h" [=[#pragma once
#include <cstddef>
inline std::size_t emscripten_get_heap_size() { return 0; }
]=])

file(WRITE "${TH14_STAGE_INCLUDE_DIR}/emscripten/eventloop.h" [=[#pragma once
inline void emscripten_runtime_keepalive_push() {}
inline void emscripten_runtime_keepalive_pop() {}
]=])

file(WRITE "${TH14_STAGE_INCLUDE_DIR}/emscripten/html5.h" [=[#pragma once
#include <emscripten.h>
using em_raf_callback_func = EM_BOOL (*)(double time, void* userData);
extern "C" int th14_android_request_frames(em_raf_callback_func cb, void* user_data);
inline void emscripten_request_animation_frame_loop(em_raf_callback_func cb, void* user_data) {
    th14_android_request_frames(cb, user_data);
}
]=])

# Native Th14AsyncCallbacks.hpp: route async work & animation frames straight into
# the Android SDL_main loop without Emscripten EM_JS bridges.
file(WRITE "${TH14_STAGE_PORTABLE_DIR}/Th14AsyncCallbacks.hpp" [=[#pragma once
#include <emscripten.h>
#include <cstdint>
using Th14AsyncWork = void (*)(void*);
using Th14AsyncFrame = EM_BOOL (*)(double, void*);
extern "C" void th14_android_schedule(Th14AsyncWork callback, void* data, int delay);
extern "C" int th14_android_request_frames(Th14AsyncFrame callback, void* data);
inline void th14_async_schedule(Th14AsyncWork callback, void* data, int delay) {
    th14_android_schedule(callback, data, delay);
}
inline int th14_async_request_frames(Th14AsyncFrame callback, void* data) {
    return th14_android_request_frames(callback, data);
}
]=])

function(th14_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "th14_engine.cmake: patch anchor not found (${LABEL})")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# 1. Patch portable/sdl/Renderer.cpp for native Android SDL3 + GLES3 + EGL.
file(READ "${TH14_STAGE_PORTABLE_DIR}/Renderer.cpp" TH14_RENDERER_CPP)
th14_patch_replace(TH14_RENDERER_CPP
    "#include <emscripten.h>"
    [=[#ifdef __EMSCRIPTEN__
#include <emscripten.h>
#endif
#include <EGL/egl.h>
#include <cstdint>]=]
    "Renderer.cpp emscripten include"
)
th14_patch_replace(TH14_RENDERER_CPP
    [=[EM_JS(int, touhou_clip_control, (), {
  const e=GL.currentContext.GLctx.getExtension('EXT_clip_control');
  if(e)e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return !!e;
});]=]
    [=[#ifdef __EMSCRIPTEN__
EM_JS(int, touhou_clip_control, (), {
  const e=GL.currentContext.GLctx.getExtension('EXT_clip_control');
  if(e)e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return !!e;
});
#else
static int touhou_clip_control(){return 0;}
#endif]=]
    "Renderer.cpp touhou_clip_control"
)
th14_patch_replace(TH14_RENDERER_CPP
    [=[ window=SDL_CreateWindow(version==8?"Touhou 08":"Touhou 10",640,480,SDL_WINDOW_OPENGL);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowSize(window,640,480);]=]
    [=[ SDL_SetHint(SDL_HINT_ORIENTATIONS,"LandscapeLeft LandscapeRight");
 window=SDL_CreateWindow("Touhou 14",640,480,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowFullscreen(window,true);
 SDL_ShowWindow(window);
 SDL_SyncWindow(window);]=]
    "Renderer.cpp fullscreen landscape window"
)
th14_patch_replace(TH14_RENDERER_CPP
    [=[#ifdef __EMSCRIPTEN__
 // Replace the backing store for each submitted batch.]=]
    [=[#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)
 // Replace the backing store for each submitted batch.]=]
    "Renderer.cpp mobile per-batch buffer replacement"
)
th14_patch_replace(TH14_RENDERER_CPP
    [=[#ifdef __EMSCRIPTEN__
 if(setup){
#else
 {
#endif]=]
    [=[#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)
 if(setup){
#else
 {
#endif]=]
    "Renderer.cpp mobile VAO layout caching"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(flagBase)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(flagBase))"
    "Renderer.cpp flagBase cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(base+84)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+84))"
    "Renderer.cpp base+84 cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(base+56)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+56))"
    "Renderer.cpp base+56 cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(base+72)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+72))"
    "Renderer.cpp base+72 cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(base+(clippedGeometry?28:0))"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+(clippedGeometry?28:0)))"
    "Renderer.cpp base+pos cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(base+52)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+52))"
    "Renderer.cpp base+52 cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    "Renderer.cpp base+offset cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    "Renderer.cpp base+uv cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    "Renderer.cpp instance matrix cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(b+68+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+68+i*16))"
    "Renderer.cpp instance extra cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    "Renderer.cpp instance color cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(b+132)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+132))"
    "Renderer.cpp instance 132 cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    "Renderer.cpp index offset cast"
)
th14_patch_replace(TH14_RENDERER_CPP
    [=[bool Renderer::commit(){if(!pending)return false;
#ifdef TH14_WEBGPU_BACKEND
 if(webGpu){const auto id=pending;pending=0;webGpu->present(id);++stats.presentations;return true;}
#endif
auto s=resolve(owner,pending);auto& g=surface(pending);pending=0;bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);
#if defined(PORT_TITLE) && PORT_TITLE == 14
glBlitFramebuffer(0,0,s.width,s.height,0,s.height,s.width,0,GL_COLOR_BUFFER_BIT,GL_NEAREST);
#else
glBlitFramebuffer(0,0,s.width,s.height,0,480,640,0,GL_COLOR_BUFFER_BIT,GL_NEAREST);
#endif
#if defined(__EMSCRIPTEN__) && defined(PORT_TITLE) && PORT_TITLE == 14
fence_browser_frame();
#ifdef TH14_ASYNC_GLES_STARTUP
finish_linking_program();
#endif
#else
SDL_GL_SwapWindow(window);
#endif
// SDL's browser GLES swap has no buffer swap: it sleeps through Asyncify.
// TH14 uses an implicitly presented WebGL canvas, so returning to its RAF
// host after the blit is enough. Sleeping here can miss the next refresh.
stats.presentations++;return true;}]=]
    [=[bool Renderer::commit(){
 if(!pending)return false;
 auto s=resolve(owner,pending);
 auto& g=surface(pending);
 pending=0;
 int width=0,height=0;
 EGLDisplay edpy=eglGetCurrentDisplay();
 EGLSurface esurf=eglGetCurrentSurface(EGL_DRAW);
 if(edpy!=EGL_NO_DISPLAY&&esurf!=EGL_NO_SURFACE){
  EGLint ew=0,eh=0;
  if(eglQuerySurface(edpy,esurf,EGL_WIDTH,&ew)&&eglQuerySurface(edpy,esurf,EGL_HEIGHT,&eh)&&ew>0&&eh>0){width=int(ew);height=int(eh);}
 }
 if(width<=0||height<=0)SDL_GetWindowSizeInPixels(window,&width,&height);
 if(width<=0||height<=0){width=1280;height=720;}
 bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);
 glDisable(GL_SCISSOR_TEST);
 glColorMask(GL_TRUE,GL_TRUE,GL_TRUE,GL_TRUE);
 glViewport(0,0,width,height);
 glClearColor(0.0f,0.0f,0.0f,1.0f);
 glClear(GL_COLOR_BUFFER_BIT);
 drawState.has_viewport=false;
 drawState.pipeline.colorMask=15;
 int dstW=width,dstH=height,dstX=0,dstY=0;
 if(width*3>height*4){dstW=(height*4)/3;dstX=(width-dstW)/2;}
 else{dstH=(width*3)/4;dstY=(height-dstH)/2;}
 bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);
 glBlitFramebuffer(0,0,int(s.width),int(s.height),dstX,dstY+dstH,dstX+dstW,dstY,GL_COLOR_BUFFER_BIT,GL_LINEAR);
 SDL_GL_SwapWindow(window);
 stats.presentations++;
 return true;
}]=]
    "Renderer.cpp aspect-preserving fullscreen EGL commit"
)
th14_patch_replace(TH14_RENDERER_CPP
    [=[__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}]=]
    [=[#ifdef __EMSCRIPTEN__
__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}
#endif]=]
    "Renderer.cpp emscripten exports"
)
file(WRITE "${TH14_STAGE_PORTABLE_DIR}/Renderer.cpp" "${TH14_RENDERER_CPP}")

# 1b. Guard 32-bit wasm32 struct layout assertions in the 5 headers that
#     upstream did not yet wrap in `#if UINTPTR_MAX == UINT32_MAX` (AnmVm.hpp
#     already uses this exact guard for 64-bit targets).
file(READ "${TH14_STAGE_GAME_DIR}/EclContext.hpp" TH14_ECL_CTX_HPP)
th14_patch_replace(TH14_ECL_CTX_HPP
[=[static_assert(offsetof(EclContext,owner)==0x1014);
#if PORT_TITLE == 16
static_assert(sizeof(EclContext)==0x1024+8*52+4);
#else
static_assert(sizeof(EclContext)==0x1024);
#endif]=]
[=[#if UINTPTR_MAX == UINT32_MAX
static_assert(offsetof(EclContext,owner)==0x1014);
#if PORT_TITLE == 16
static_assert(sizeof(EclContext)==0x1024+8*52+4);
#else
static_assert(sizeof(EclContext)==0x1024);
#endif
#endif]=]
    "EclContext.hpp 64-bit guard"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/EclContext.hpp" "${TH14_ECL_CTX_HPP}")

file(READ "${TH14_STAGE_GAME_DIR}/EclOwner.hpp" TH14_ECL_OWNER_HPP)
th14_patch_replace(TH14_ECL_OWNER_HPP
[=[static_assert(offsetof(EclOwner,program)==8+sizeof(EclContext));
static_assert(offsetof(EclOwner,threads)==12+sizeof(EclContext));]=]
[=[#if UINTPTR_MAX == UINT32_MAX
static_assert(offsetof(EclOwner,program)==8+sizeof(EclContext));
static_assert(offsetof(EclOwner,threads)==12+sizeof(EclContext));
#endif]=]
    "EclOwner.hpp 64-bit guard"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/EclOwner.hpp" "${TH14_ECL_OWNER_HPP}")

file(READ "${TH14_STAGE_GAME_DIR}/EnemyState.hpp" TH14_ENEMY_STATE_HPP)
th14_patch_replace(TH14_ENEMY_STATE_HPP
    "static_assert(offsetof(Enemy,state)==sizeof(EclOwner));"
    "#if UINTPTR_MAX == UINT32_MAX\nstatic_assert(offsetof(Enemy,state)==sizeof(EclOwner));"
    "EnemyState.hpp 64-bit guard begin"
)
th14_patch_replace(TH14_ENEMY_STATE_HPP
    "struct EnemyEnvironment {"
    "#endif\nstruct EnemyEnvironment {"
    "EnemyState.hpp 64-bit guard end"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/EnemyState.hpp" "${TH14_ENEMY_STATE_HPP}")

file(READ "${TH14_STAGE_GAME_DIR}/ItemManager.hpp" TH14_ITEM_MGR_HPP)
th14_patch_replace(TH14_ITEM_MGR_HPP
[=[#if PORT_TITLE != 14 && PORT_TITLE != 16
static_assert(sizeof(ItemState)==0x478+kAnmVmExtensionBytes);
#endif
static_assert(offsetof(ItemState,state)==0x464+kAnmVmExtensionBytes);]=]
[=[#if UINTPTR_MAX == UINT32_MAX
#if PORT_TITLE != 14 && PORT_TITLE != 16
static_assert(sizeof(ItemState)==0x478+kAnmVmExtensionBytes);
#endif
static_assert(offsetof(ItemState,state)==0x464+kAnmVmExtensionBytes);
#endif]=]
    "ItemManager.hpp 64-bit guard"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/ItemManager.hpp" "${TH14_ITEM_MGR_HPP}")

file(READ "${TH14_STAGE_GAME_DIR}/ScorePopups.hpp" TH14_SCORE_POPUPS_HPP)
th14_patch_replace(TH14_SCORE_POPUPS_HPP
    "static_assert(sizeof(ScorePopup)==(kPortTitle==14?0x48:0x40));"
    "#if UINTPTR_MAX == UINT32_MAX\nstatic_assert(sizeof(ScorePopup)==(kPortTitle==14?0x48:0x40));\n#endif"
    "ScorePopups.hpp 64-bit guard"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/ScorePopups.hpp" "${TH14_SCORE_POPUPS_HPP}")

# 2. Patch Localization.cpp: resolve thpatch overlay from TH14_THPATCH_DIR.
file(READ "${TH14_STAGE_GAME_DIR}/Localization.cpp" TH14_LOC_CPP)
th14_patch_replace(TH14_LOC_CPP
    "#include <cstring>"
    "#include <cstdlib>\n#include <cstring>\n#include <string>"
    "Localization.cpp cstdlib include"
)
th14_patch_replace(TH14_LOC_CPP
    [=[const char* Root() noexcept { return PORT_TITLE==14?"/thcrap/th14/":"/thcrap/th11/"; }]=]
    [=[const char* Root() noexcept {
    static std::string root = []() {
        if (const char* env = std::getenv("TH14_THPATCH_DIR"); env && *env) {
            std::string s(env);
            if (!s.empty() && s.back() != '/') s.push_back('/');
            return s;
        }
        return std::string("/thcrap/th14/");
    }();
    return root.c_str();
}]=]
    "Localization.cpp Android Root()"
)
th14_patch_replace(TH14_LOC_CPP
    [=[    enabled=SDL_GetPathInfo("/thcrap/th14/localization/options.json",nullptr);]=]
    [=[    const std::string probe = std::string(Root()) + "localization/options.json";
    enabled = SDL_GetPathInfo(probe.c_str(), nullptr);]=]
    "Localization.cpp Android Initialize()"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/Localization.cpp" "${TH14_LOC_CPP}")

# 2b. Patch GameResources.cpp: apply THPatch dialogue .jdiff after load
#     (both the loose-overlay override and the archive fallback).
file(READ "${TH14_STAGE_GAME_DIR}/GameResources.cpp" TH14_GAMERES_CPP)
th14_patch_replace(TH14_GAMERES_CPP
    "#include \"GameResources.hpp\""
    [=[#include "GameResources.hpp"
extern "C" void th14_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& data);]=]
    "GameResources.cpp jdiff decl"
)
th14_patch_replace(TH14_GAMERES_CPP
    [=[            data.assign(begin, begin + length);
            SDL_free(bytes);
            return true;]=]
    [=[            data.assign(begin, begin + length);
            SDL_free(bytes);
            th14_android_apply_jdiff(name.c_str(), data);
            return true;]=]
    "GameResources.cpp jdiff apply (overlay)"
)
th14_patch_replace(TH14_GAMERES_CPP
    [=[    if (!archive.read(found->second, data)) return fail("resource decode failed");
    return true;]=]
    [=[    if (!archive.read(found->second, data)) return fail("resource decode failed");
    th14_android_apply_jdiff(name.c_str(), data);
    return true;]=]
    "GameResources.cpp jdiff apply (archive)"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/GameResources.cpp" "${TH14_GAMERES_CPP}")

# 3. Patch FontDevice.cpp: resolve cp932.bin and fonts from Android private dirs.
file(READ "${TH14_STAGE_SDL_DIR}/FontDevice.cpp" TH14_FONT_CPP)
th14_patch_replace(TH14_FONT_CPP
    "#include <cstring>"
    "#include <cstdlib>\n#include <cstring>"
    "FontDevice.cpp cstdlib include"
)
th14_patch_replace(TH14_FONT_CPP
    [=[    void* codes=SDL_LoadFile("/fonts/cp932.bin",&length);]=]
    [=[    const char* cp932_env = std::getenv("TH14_CP932_PATH");
    void* codes=SDL_LoadFile(cp932_env && *cp932_env ? cp932_env : "/fonts/cp932.bin",&length);]=]
    "FontDevice.cpp Android cp932 path"
)
th14_patch_replace(TH14_FONT_CPP
    [=[    const char* primary=translation?"/unifont.otf":"/msgothic.ttc";
    const char* secondary=translation?"/msgothic.ttc":"/unifont.otf";
    for(size_t i=0;i<localized.size();++i){
        localized[i]=TTF_OpenFont(primary,heights[i]);
        fallback[i]=TTF_OpenFont(secondary,heights[i]);
        if(!localized[i]||!fallback[i]||!TTF_AddFallbackFont(localized[i],fallback[i])){
            error="Unable to load TH14 MS Gothic and Unifont";return false;
        }
    }]=]
    [=[    const char* font_env = std::getenv("TH_FONT_PATH");
    const char* primary = (font_env && *font_env) ? font_env : "/system/fonts/NotoSansCJK-Regular.ttc";
    for(size_t i=0;i<localized.size();++i){
        localized[i]=TTF_OpenFont(primary,heights[i]);
        if(!localized[i]){
            error=std::string("Unable to load TH14 font: ")+primary;return false;
        }
        fallback[i]=nullptr;
    }]=]
    "FontDevice.cpp Android single primary font"
)
file(WRITE "${TH14_STAGE_SDL_DIR}/FontDevice.cpp" "${TH14_FONT_CPP}")

# 4. Patch AudioDevice.cpp + Th14MusicStream.hpp to stream raw PCM straight from retail thbgm.dat.
file(READ "${TH14_STAGE_SDL_DIR}/AudioDevice.cpp" TH14_AUDIO_CPP)
th14_patch_replace(TH14_AUDIO_CPP
    "#include <algorithm>"
    [=[#include <algorithm>
#include <cstdio>
#include <cstdlib>]=]
    "AudioDevice.cpp cstdio/cstdlib include"
)
th14_patch_replace(TH14_AUDIO_CPP
    "float volume(i32 db){return std::pow(10.f,float(db)/2000.f);}"
    [=[float volume(i32 db){return std::pow(10.f,float(db)/2000.f);}
bool read_th14_bgm_wav(const u8* format,std::vector<u8>& wave){
    const char* bgm_path=std::getenv("TH14_BGM_PATH");
    if(!bgm_path||!*bgm_path||!format)return false;
    const u32 offset=word(format+16),total=word(format+28),rate=word(format+36);
    const u16 channels=short_word(format+34),align=short_word(format+44),bits=short_word(format+46);
    if(!total||!align||!rate||!channels||total>128u*1024u*1024u)return false;
    std::FILE* f=std::fopen(bgm_path,"rb");
    if(!f)return false;
    if(std::fseek(f,static_cast<long>(offset),SEEK_SET)!=0){std::fclose(f);return false;}
    wave.resize(44u+total);
    const bool ok=std::fread(wave.data()+44u,1u,total,f)==total;
    std::fclose(f);
    if(!ok){wave.clear();return false;}
    auto* w=wave.data();
    const auto put32=[&](u32 off,u32 v){std::memcpy(w+off,&v,4);};
    const auto put16=[&](u32 off,u16 v){std::memcpy(w+off,&v,2);};
    std::memcpy(w,"RIFF",4);put32(4,36u+total);std::memcpy(w+8,"WAVEfmt ",8);
    put32(16,16);put16(20,1);put16(22,channels);put32(24,rate);put32(28,rate*align);
    put16(32,align);put16(34,bits);std::memcpy(w+36,"data",4);put32(40,total);
    return true;
}]=]
    "AudioDevice.cpp retail thbgm.dat WAV view helper"
)
th14_patch_replace(TH14_AUDIO_CPP
    [=[        std::string stem=request.file;const auto dot=stem.find_last_of('.');if(dot!=std::string::npos)stem.erase(dot);
        auto path=std::string("/music/")+stem+".ogg";
        ma_decoder decoder{};const auto config=ma_decoder_config_init(ma_format_s16,channels,rate);
        if(open_th14_music(path,config,decoder)!=MA_SUCCESS){error="Unable to preload "+path;return Result::Failed;}
        auto pcm=std::make_shared<Impl::MusicPcm>();pcm->filename=request.file;pcm->format=format;pcm->wave.resize(44+bytes);
        ma_uint64 length=0,read=0;const bool ok=ma_decoder_get_length_in_pcm_frames(&decoder,&length)==MA_SUCCESS&&length==total/align&&
            ma_decoder_read_pcm_frames(&decoder,pcm->wave.data()+44,bytes/align,&read)==MA_SUCCESS&&read==bytes/align;
        ma_decoder_uninit(&decoder);
        if(!ok){error="Initial music PCM length differs from original: "+path;return Result::Failed;}
        // A 44-byte WAV view lets the existing streaming/Continue decoder
        // read the decoded s16 PCM without keeping a second payload copy.
        auto* w=pcm->wave.data();const auto put32=[&](u32 offset,u32 value){std::memcpy(w+offset,&value,4);};
        const auto put16=[&](u32 offset,u16 value){std::memcpy(w+offset,&value,2);};
        std::memcpy(w,"RIFF",4);put32(4,36+bytes);std::memcpy(w+8,"WAVEfmt ",8);put32(16,16);put16(20,1);put16(22,u16(channels));
        put32(24,rate);put32(28,rate*align);put16(32,u16(align));put16(34,u16(bits));std::memcpy(w+36,"data",4);put32(40,bytes);
        a.preloaded_music[slot]=std::move(pcm);return Result::Done;]=]
    [=[        auto pcm=std::make_shared<Impl::MusicPcm>();pcm->filename=request.file;pcm->format=format;
        if(!read_th14_bgm_wav(format,pcm->wave)){
            return Result::Done;
        }
        a.preloaded_music[slot]=std::move(pcm);return Result::Done;]=]
    "AudioDevice.cpp preload from thbgm.dat"
)
th14_patch_replace(TH14_AUDIO_CPP
    [=[#if PORT_TITLE == 14
    next->cached_pcm=std::move(cached_music);
    const auto decoded=next->cached_pcm?ma_decoder_init_memory(next->cached_pcm->wave.data(),next->cached_pcm->wave.size(),&config,&next->decoder):open_th14_music(path,config,next->decoder);
    if(decoded!=MA_SUCCESS){error="Unable to decode "+path;return false;}next->decoded=true;
    if(next->cached_pcm)++a.preload_cache_hits;]=]
    [=[#if PORT_TITLE == 14
    next->cached_pcm=std::move(cached_music);
    if(!next->cached_pcm){
        auto pcm=std::make_shared<Impl::MusicPcm>();
        pcm->filename=filename;pcm->format=format;
        if(read_th14_bgm_wav(format,pcm->wave))next->cached_pcm=std::move(pcm);
    }
    if(!next->cached_pcm){
        a.track=track;a.music_paused=false;a.fade=a.fade_total=0;a.music_fade={};
        return true;
    }
    const auto decoded=ma_decoder_init_memory(next->cached_pcm->wave.data(),next->cached_pcm->wave.size(),&config,&next->decoder);
    if(decoded!=MA_SUCCESS){error="Unable to decode TH14 BGM track";return false;}next->decoded=true;
    ++a.preload_cache_hits;]=]
    "AudioDevice.cpp stream directly from thbgm.dat"
)
file(WRITE "${TH14_STAGE_SDL_DIR}/AudioDevice.cpp" "${TH14_AUDIO_CPP}")

# 5. Patch Application.cpp for native Android paths, EM_JS replacement, AC_BACK,
#    and disabling duplicate raw SDL finger forwarding (Th14TouchBoard handles touch).
file(READ "${TH14_STAGE_SDL_DIR}/Application.cpp" TH14_APP_CPP)
th14_patch_replace(TH14_APP_CPP
    [=[EM_JS(int, th11_browser_keyboard, (), { return typeof Module["resetBrowserKeyboard"] === "function"; });
#if PORT_TITLE == 14
// Browser has no Windows boot-time clock. Preserve native integer wrapping
// using this environment's actual monotonic millisecond input.
EM_JS(unsigned, th14_clock_ticks, (), { return performance.now() >>> 0; });]=]
    [=[static int th11_browser_keyboard() { return 0; }
#if PORT_TITLE == 14
static unsigned th14_clock_ticks() { return static_cast<unsigned>(SDL_GetTicks()); }]=]
    "Application.cpp replace browser keyboard and clock EM_JS"
)
th14_patch_replace(TH14_APP_CPP
    [=[EM_JS(void, th11_reset_browser_keyboard, (), { Module["resetBrowserKeyboard"]?.(); });
EM_JS(void, th11_browser_frame, (int ok,double milliseconds,unsigned ticks), { Module["onGameFrame"]?.(ok,milliseconds,ticks); });]=]
    [=[static void th11_reset_browser_keyboard() {}
static void th11_browser_frame(int, double, unsigned) {}]=]
    "Application.cpp replace reset/frame EM_JS"
)
th14_patch_replace(TH14_APP_CPP
    [=[#if PORT_TITLE == 14
constexpr const char* score_path="/save/scoreth14.dat";
constexpr const char* config_path="/save/th14.cfg";
constexpr const char* replay_prefix="th14";]=]
    [=[#if PORT_TITLE == 14
static std::string android_save_dir() {
    const char* env = std::getenv("TH14_SAVE_DIR");
    return (env && *env) ? std::string(env) : std::string("/save");
}
static const char* android_score_path() {
    static std::string p = android_save_dir() + "/scoreth14.dat";
    return p.c_str();
}
static const char* android_config_path() {
    static std::string p = android_save_dir() + "/th14.cfg";
    return p.c_str();
}
static std::string android_replay_dir() {
    return android_save_dir() + "/replay";
}
#define score_path (android_score_path())
#define config_path (android_config_path())
constexpr const char* replay_prefix="th14";]=]
    "Application.cpp Android save/config paths"
)
th14_patch_replace(TH14_APP_CPP
    [=[        const bool touch=session.recording.uses_touch();char path[80];std::snprintf(path,sizeof(path),"/save/replay/%s_%.2u.%s",replay_prefix,slot,touch?"rpyx":"rpy");
        if(!write_file(path,data))return false;
        std::snprintf(path,sizeof(path),"/save/replay/%s_%.2u.%s",replay_prefix,slot,touch?"rpy":"rpyx");std::remove(path);return true;]=]
    [=[        const bool touch=session.recording.uses_touch();
        char name_buf[64];std::snprintf(name_buf,sizeof(name_buf),"/%s_%.2u.%s",replay_prefix,slot,touch?"rpyx":"rpy");
        const std::string path=android_replay_dir()+name_buf;
        if(!write_file(path.c_str(),data))return false;
        std::snprintf(name_buf,sizeof(name_buf),"/%s_%.2u.%s",replay_prefix,slot,touch?"rpy":"rpyx");
        std::remove((android_replay_dir()+name_buf).c_str());return true;]=]
    "Application.cpp Android replay save path"
)
th14_patch_replace(TH14_APP_CPP
    [=[        SDL_IOStream* io=SDL_IOFromFile("/th11.dat","rb");
        if(!io){error="Unable to open /th11.dat";return false;}]=]
    [=[        const char* dat_env=std::getenv("TH14_DAT_PATH");
        const char* dat_path=(dat_env&&*dat_env)?dat_env:"/th14.dat";
        SDL_IOStream* io=SDL_IOFromFile(dat_path,"rb");
        if(!io){error=std::string("Unable to open ")+dat_path;return false;}]=]
    "Application.cpp Android th14.dat path"
)
th14_patch_replace(TH14_APP_CPP
    [=[        mkdir("/save",0777);mkdir("/save/replay",0777);]=]
    [=[        mkdir(android_save_dir().c_str(),0700);mkdir(android_replay_dir().c_str(),0700);]=]
    "Application.cpp Android save mkdir"
)
th14_patch_replace(TH14_APP_CPP
    [=[        for(u32 slot=0;slot<25;++slot){char path[80];std::snprintf(path,sizeof(path),"/save/replay/%s_%.2u.rpy",replay_prefix,slot+1);load(slot,path);load(slot,std::string(path)+"x");}
        if(session.title&&session.title->screen==TitleScreen::Replays){std::vector<std::string> names;auto* dir=opendir("/save/replay");if(dir){while(auto* e=readdir(dir)){const std::string n=e->d_name;if(n.size()>=15&&n.rfind(std::string(replay_prefix)+"_ud",0)==0&&(n.substr(11)==".rpy"||n.substr(11)==".rpyx"))names.push_back(n);}closedir(dir);}
            std::sort(names.begin(),names.end());for(u32 i=0;i<names.size()&&i<50;++i)load(25+i,"/save/replay/"+names[i]);}]=]
    [=[        const std::string rdir=android_replay_dir();
        for(u32 slot=0;slot<25;++slot){char name_buf[64];std::snprintf(name_buf,sizeof(name_buf),"/%s_%.2u.rpy",replay_prefix,slot+1);const std::string p=rdir+name_buf;load(slot,p);load(slot,p+"x");}
        if(session.title&&session.title->screen==TitleScreen::Replays){std::vector<std::string> names;auto* dir=opendir(rdir.c_str());if(dir){while(auto* e=readdir(dir)){const std::string n=e->d_name;if(n.size()>=15&&n.rfind(std::string(replay_prefix)+"_ud",0)==0&&(n.substr(11)==".rpy"||n.substr(11)==".rpyx"))names.push_back(n);}closedir(dir);}
            std::sort(names.begin(),names.end());for(u32 i=0;i<names.size()&&i<50;++i)load(25+i,rdir+"/"+names[i]);}]=]
    "Application.cpp Android replay scan dir"
)
th14_patch_replace(TH14_APP_CPP
    [=[        if(event.type==SDL_EVENT_FINGER_CANCELED){cancel_touch();continue;}
        if(event.type==SDL_EVENT_FINGER_DOWN||event.type==SDL_EVENT_FINGER_MOTION||event.type==SDL_EVENT_FINGER_UP)
            touch_event(event.type==SDL_EVENT_FINGER_DOWN?0:event.type==SDL_EVENT_FINGER_MOTION?1:2,
                        int(event.tfinger.fingerID),event.tfinger.x,event.tfinger.y);]=]
    "        // Android Th14TouchBoard handles touch gestures and analog stick routing."
    "Application.cpp disable duplicate raw SDL finger events"
)
th14_patch_replace(TH14_APP_CPP
    [=[    const int mappedPad = eagler::input::BrowserGamepadState();]=]
    [=[    if (physical && physical[SDL_SCANCODE_AC_BACK]) { scans[1] = 128; keys[27] = true; }
    const int mappedPad = eagler::input::BrowserGamepadState();]=]
    "Application.cpp AC_BACK pause key"
)
th14_patch_replace(TH14_APP_CPP
    [=[__attribute__((export_name("sdl_touch"))) void sdl_touch(unsigned type,int id,float x,float y){th11_touch(type,id,x,y);}
__attribute__((export_name("sdl_touch_cancel"))) void sdl_touch_cancel(){th11_touch_cancel();}
__attribute__((export_name("sdl_touch_options"))) void sdl_touch_options(unsigned on,unsigned free,float speed){using namespace th11::sdl;gestures.enabled=on!=0;gestures.unlimited=free!=0;gestures.sensitivity=std::isfinite(speed)?std::clamp(speed,1.f,3.f):1;if(!on)gestures.cancel();}
__attribute__((export_name("sdl_touch_gestures"))) void sdl_touch_gestures(unsigned two,unsigned taps){using namespace th11::sdl;gestures.two_finger=two!=0;gestures.double_tap=taps!=0;}
__attribute__((export_name("sdl_touch_mode"))) void sdl_touch_mode(unsigned mode){using namespace th11::sdl;if(gestures.set_mode(mode<=3?int(mode):0))if(app.session.battle)app.session.battle->player_input.movement.touch_mode=0;}
__attribute__((export_name("sdl_touch_controls"))) void sdl_touch_controls(unsigned shoot,unsigned slow,unsigned bomb,unsigned escape,float x,float y){using namespace th11::sdl;gestures.controls(shoot!=0,slow!=0,bomb,escape,x,y);}
__attribute__((export_name("sdl_loop_pause"))) void sdl_loop_pause(unsigned on){th11_loop_pause(on);}
__attribute__((export_name("sdl_music_resource_changed"))) void sdl_music_resource_changed(){}]=]
    [=[int th14_android_is_in_pause_menu() {
    using namespace th11::sdl;
    return (app.session.state.phase == th11::GameSessionPhase::stage &&
            app.session.pause_menu != nullptr) ? 1 : 0;
}
int th14_android_is_in_gameplay() {
    using namespace th11::sdl;
    const auto s = touch_state();
    return ((s.context == 1 || s.context == 2) && s.ready) ? 1 : 0;
}
// The title's Quit row finishes the session and nothing in the browser host
// reacts to that: there is nowhere for a page to go. An Android host does have
// somewhere to go, so it asks this and leaves the loop.
int th14_android_session_finished() {
    using namespace th11::sdl;
    if (app.session.state.phase != th11::GameSessionPhase::finished) return 0;
    // Only the title's quit finishes an interactive session; a demo, or the
    // ending, returns to the title instead.
    return (app.session.title && app.session.title->screen == th11::TitleScreen::Exit) ? 1 : 0;
}]=]
    "Application.cpp Android state query hooks and drop wasm export_name"
)
th14_patch_replace(TH14_APP_CPP
    "        const bool backpressured=limit&&can_coalesce&&app.graphics.backend.browser_draw_backpressured();"
    "        const bool backpressured=false;"
    "Application.cpp browser_draw_backpressured native stub"
)
file(WRITE "${TH14_STAGE_SDL_DIR}/Application.cpp" "${TH14_APP_CPP}")

# 6. Patch GraphicsDevice.cpp: remove Emscripten keyboard hint and desktop resize.
file(READ "${TH14_STAGE_SDL_DIR}/GraphicsDevice.cpp" TH14_GFX_CPP)
th14_patch_replace(TH14_GFX_CPP
    "    SDL_SetHint(SDL_HINT_EMSCRIPTEN_KEYBOARD_ELEMENT,\"#canvas\");"
    "    // Android fullscreen host keeps native SDL keyboard/touch routing."
    "GraphicsDevice.cpp keyboard hint"
)
th14_patch_replace(TH14_GFX_CPP
    "    if(width!=640||height!=480)SDL_SetWindowSize(backend.native_window(),int(width),int(height));"
    "    // Android fullscreen window size is owned by SurfaceView."
    "GraphicsDevice.cpp window resize"
)
file(WRITE "${TH14_STAGE_SDL_DIR}/GraphicsDevice.cpp" "${TH14_GFX_CPP}")

# ------------------------------------------------ 64-bit pointers in a 32-bit port
# This title's runtime was written for the browser, where a pointer is 32 bits, and it
# still stores pointers in 32-bit fields (`u32(uintptr_t(x))`) and resumes through them.
# Compiled for arm64 that truncates the value and the dereference faults at an address
# like 0xef9ea978 -- the bottom half of a pointer into the loaded th14.dat buffer, below
# every mapping in the process. Two device reports show exactly that. The sibling ports
# for TH13, TH16 and TH19 have no such sites left; these are this runtime's own.
#
# Each one that carries a pointer and is read back is widened here (the port's layout
# assertions are already 32-bit-only, see AnmVm.hpp), and ECL return addresses -- which
# cannot be widened, because the stack is a byte image of the VM -- get a side table.

file(READ "${TH14_STAGE_GAME_DIR}/AnmVm.hpp" TH14_ANMVM_HPP)
th14_patch_replace(TH14_ANMVM_HPP
    [=[#pragma once
#include "AnmResource.hpp"]=]
    [=[#pragma once
#include <cstdint>
#include "AnmResource.hpp"]=]
    "AnmVm.hpp include cstdint"
)
th14_patch_replace(TH14_ANMVM_HPP
    [=[    u32 reserved_418;]=]
    [=[    std::uintptr_t reserved_418;]=]
    "AnmVm.hpp reserved_418 carries a pointer"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/AnmVm.hpp" "${TH14_ANMVM_HPP}")

file(READ "${TH14_STAGE_GAME_DIR}/BombController.cpp" TH14_BOMB_CPP)
th14_patch_replace(TH14_BOMB_CPP
    [=[vm->reserved_418=u32(reinterpret_cast<uintptr_t>(this));]=]
    [=[vm->reserved_418=reinterpret_cast<uintptr_t>(this);]=]
    "BombController.cpp keeps the owner pointer whole"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/BombController.cpp" "${TH14_BOMB_CPP}")

file(READ "${TH14_STAGE_GAME_DIR}/ScreenDeformation.cpp" TH14_DEFORMATION_CPP)
th14_patch_replace(TH14_DEFORMATION_CPP
    [=[control->reserved_418=u32(reinterpret_cast<uintptr_t>(this));]=]
    [=[control->reserved_418=reinterpret_cast<uintptr_t>(this);]=]
    "ScreenDeformation.cpp control owner pointer"
)
th14_patch_replace(TH14_DEFORMATION_CPP
    [=[vm->reserved_418=u32(reinterpret_cast<uintptr_t>(this));]=]
    [=[vm->reserved_418=reinterpret_cast<uintptr_t>(this);]=]
    "ScreenDeformation.cpp strip owner pointer"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/ScreenDeformation.cpp" "${TH14_DEFORMATION_CPP}")

file(READ "${TH14_STAGE_GAME_DIR}/EclOwner.cpp" TH14_ECL_OWNER_CPP)
th14_patch_replace(TH14_ECL_OWNER_CPP
    [=[#include "EclOwner.hpp"]=]
    [=[#include "EclOwner.hpp"
#include "th14_port_returns.hpp"]=]
    "EclOwner.cpp include the return table"
)
th14_patch_replace(TH14_ECL_OWNER_CPP
    [=[target.stack.push(EclValueType::Untyped,u32(reinterpret_cast<uintptr_t>(source.instruction)));]=]
    [=[target.stack.push(EclValueType::Untyped,u32(reinterpret_cast<uintptr_t>(source.instruction)));th14_port_returns::push(&target,source.instruction);]=]
    "EclOwner.cpp records the real return address"
)
th14_patch_replace(TH14_ECL_OWNER_CPP
    [=[call_subroutine(*context,*active,skipped,services);]=]
    [=[th14_port_returns::reset(context);call_subroutine(*context,*active,skipped,services);]=]
    "EclOwner.cpp starts a spawned thread with an empty table"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/EclOwner.cpp" "${TH14_ECL_OWNER_CPP}")

file(READ "${TH14_STAGE_GAME_DIR}/EclInterpreter.cpp" TH14_ECL_INTERPRETER_CPP)
th14_patch_replace(TH14_ECL_INTERPRETER_CPP
    [=[#include "EclOwner.hpp"]=]
    [=[#include "EclOwner.hpp"
#include "th14_port_returns.hpp"]=]
    "EclInterpreter.cpp include the return table"
)
th14_patch_replace(TH14_ECL_INTERPRETER_CPP
    [=[case Op::Return:{stack.leave_frame();if(!stack.top){instruction=nullptr;return -1;}u32 b;if(stack.pop_raw(b))instruction=reinterpret_cast<const EclInstruction*>(uintptr_t(b));if(stack.pop_raw(b))time=float_bits(b);if(!instruction)return -1;break;}]=]
    [=[case Op::Return:{stack.leave_frame();if(!stack.top){instruction=nullptr;return -1;}u32 b;if(stack.pop_raw(b)){const void* restored=th14_port_returns::pop(this,b);instruction=restored?static_cast<const EclInstruction*>(restored):reinterpret_cast<const EclInstruction*>(uintptr_t(b));}if(stack.pop_raw(b))time=float_bits(b);if(!instruction)return -1;break;}]=]
    "EclInterpreter.cpp returns through the recorded address"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/EclInterpreter.cpp" "${TH14_ECL_INTERPRETER_CPP}")

file(READ "${TH14_STAGE_GAME_DIR}/EnemyTh14Emitter.hpp" TH14_EMITTER_HPP)
th14_patch_replace(TH14_EMITTER_HPP
    [=[#pragma once
#include "Types.hpp"]=]
    [=[#pragma once
#include <cstdint>
#include "Types.hpp"]=]
    "EnemyTh14Emitter.hpp include cstdint"
)
th14_patch_replace(TH14_EMITTER_HPP
    [=[    u32 script;]=]
    [=[    std::uintptr_t script;]=]
    "EnemyTh14Emitter.hpp script carries a pointer"
)
th14_patch_replace(TH14_EMITTER_HPP
    [=[static_assert(sizeof(Th14BulletTransform)==0x2c);]=]
    [=[#if UINTPTR_MAX == UINT32_MAX
static_assert(sizeof(Th14BulletTransform)==0x2c);
#endif]=]
    "EnemyTh14Emitter.hpp transform layout is 32-bit only"
)
th14_patch_replace(TH14_EMITTER_HPP
    [=[static_assert(sizeof(Th14BulletEmitter)==0x380);]=]
    [=[#if UINTPTR_MAX == UINT32_MAX
static_assert(sizeof(Th14BulletEmitter)==0x380);
#endif]=]
    "EnemyTh14Emitter.hpp emitter layout is 32-bit only"
)
th14_patch_replace(TH14_EMITTER_HPP
    [=[static_assert(offsetof(Th14BulletEmitter,count)==0x364);]=]
    [=[#if UINTPTR_MAX == UINT32_MAX
static_assert(offsetof(Th14BulletEmitter,count)==0x364);
#endif]=]
    "EnemyTh14Emitter.hpp emitter count offset is 32-bit only"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/EnemyTh14Emitter.hpp" "${TH14_EMITTER_HPP}")

file(READ "${TH14_STAGE_GAME_DIR}/EnemyTh14Emitter.cpp" TH14_EMITTER_CPP)
th14_patch_replace(TH14_EMITTER_CPP
    [=[emitter.transforms[at].script=u32(reinterpret_cast<uintptr_t>(name));]=]
    [=[emitter.transforms[at].script=reinterpret_cast<uintptr_t>(name);]=]
    "EnemyTh14Emitter.cpp keeps the script pointer whole"
)
file(WRITE "${TH14_STAGE_GAME_DIR}/EnemyTh14Emitter.cpp" "${TH14_EMITTER_CPP}")

file(WRITE "${TH14_STAGE_INCLUDE_DIR}/th14_port_returns.hpp" [=[#pragma once
// Real ECL return addresses, kept beside the 32-bit stack cell that carries their low half.
//
// The ECL stack is a byte image of a 32-bit VM, so a subroutine's return address lives in
// one four-byte cell there. On a 64-bit build that cell holds only the bottom half of a
// pointer into the loaded th14.dat buffer, and `Op::Return` then resumes at an address
// around 0xef9ea978 -- below every mapping the process owns, which is the SIGSEGV the
// device reported twice. The cell is left exactly as it was (scripts read the stack), and
// the whole pointer is recorded here instead: pushed by call_subroutine, popped by
// Op::Return, and matched on the low half of the address so an entry left behind by a
// cancelled thread can never be handed to a different context.
#include <cstdint>
namespace th14_port_returns {
struct Entry { const void* context; const void* instruction; };
inline Entry entries[512];
inline int count = 0;
// Called when a context is handed out again, so an entry left behind by a cancelled thread
// cannot be matched by whoever reuses the same address.
inline void reset(const void* context) {
    int kept = 0;
    for (int index = 0; index < count; ++index)
        if (entries[index].context != context) entries[kept++] = entries[index];
    count = kept;
}
inline void push(const void* context, const void* instruction) {
    if (count >= 512) return;
    entries[count].context = context;
    entries[count].instruction = instruction;
    ++count;
}
inline const void* pop(const void* context, std::uint32_t low) {
    for (int index = count - 1; index >= 0; --index) {
        if (entries[index].context != context) continue;
        if (std::uint32_t(reinterpret_cast<std::uintptr_t>(entries[index].instruction)) != low) continue;
        const void* found = entries[index].instruction;
        for (int move = index; move + 1 < count; ++move) entries[move] = entries[move + 1];
        --count;
        return found;
    }
    return nullptr;
}
} // namespace th14_port_returns
]=])

file(GLOB TH14_GAME_SOURCES CONFIGURE_DEPENDS "${TH14_STAGE_GAME_DIR}/*.cpp")
file(GLOB TH14_SDL_SOURCES CONFIGURE_DEPENDS "${TH14_STAGE_SDL_DIR}/*.cpp")
list(REMOVE_ITEM TH14_SDL_SOURCES
    "${TH14_STAGE_SDL_DIR}/PracticeUiTh14.cpp"
)

add_library(th14 SHARED
    ${TH14_GAME_SOURCES}
    ${TH14_SDL_SOURCES}
    "${TH14_STAGE_PORTABLE_DIR}/Renderer.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th14_android_main.cpp"
)

target_include_directories(th14 PRIVATE
    "${TH14_STAGE_INCLUDE_DIR}"
    "${TH14_STAGE_DIR}/th12_web/cpp"
    "${TH14_STAGE_SDL_DIR}"
    "${TH14_STAGE_GAME_DIR}"
    "${TH14_STAGE_PORTABLE_DIR}"
    "${TH14_STAGE_INPUT_DIR}"
    "${TH14_EAGLER_DIR}/common/include"
    "${CMAKE_CURRENT_SOURCE_DIR}"
)

target_compile_features(th14 PRIVATE cxx_std_17)
target_compile_definitions(th14 PRIVATE
    PORT_TITLE=14
    TH_SDL3=1
    TH_NATIVE_PLATFORM=1
    TH_ENABLE_THCRAP=1
    TH11_DEVELOPMENT_HARNESS=0
)
target_compile_options(th14 PRIVATE
    -O2
    -ffp-contract=off
    -fno-strict-aliasing
    -fno-exceptions
    -fno-rtti
    -Wno-attributes
    -Wno-missing-field-initializers
    -Wno-unused-parameter
    -Wno-unused-variable
    -Wno-unused-function
    -Wno-sign-compare
)

target_link_libraries(th14 PRIVATE
    SDL3::SDL3
    SDL3_ttf::SDL3_ttf
    GLESv3
    EGL
    log
    android
    m
)
target_link_options(th14 PRIVATE -Wl,-z,max-page-size=16384)
