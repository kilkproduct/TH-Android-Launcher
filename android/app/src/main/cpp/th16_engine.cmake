# Native Android C++17 build of Touhou 16: Hidden Star in Four Seasons (v1.00a) -> libth16.so
#
# Reuses Ritosa2333/eagler-touhou/ports/th16 (MIT License) from the pinned
# sparse checkout `eagler-upstream`, linked against the shared SDL3, SDL3_ttf,
# and GLES3/EGL stack already built by th07_engine.cmake.
#
# Isolated into its own Android process (`:th16`) via `Th16GameActivity`.

set(TH16_EAGLER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/eagler-upstream")
set(TH16_UPSTREAM_DIR "${TH16_EAGLER_DIR}/ports/th16")
if(NOT EXISTS "${TH16_UPSTREAM_DIR}/web/cpp/sdl/Application.cpp")
    message(FATAL_ERROR
        "TH16 upstream sources missing at ${TH16_UPSTREAM_DIR}. "
        "Run: scripts/fetch-eagler-upstream.sh")
endif()

set(TH16_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th16_patched")
set(TH16_STAGE_GAME_DIR "${TH16_STAGE_DIR}/web/cpp/game")
set(TH16_STAGE_SDL_DIR "${TH16_STAGE_DIR}/web/cpp/sdl")
set(TH16_STAGE_PORTABLE_DIR "${TH16_STAGE_DIR}/portable/sdl")
set(TH16_STAGE_INPUT_DIR "${TH16_STAGE_DIR}/portable/input")
set(TH16_STAGE_INCLUDE_DIR "${TH16_STAGE_DIR}/include")

file(REMOVE_RECURSE "${TH16_STAGE_DIR}")
file(MAKE_DIRECTORY
    "${TH16_STAGE_GAME_DIR}"
    "${TH16_STAGE_SDL_DIR}"
    "${TH16_STAGE_PORTABLE_DIR}"
    "${TH16_STAGE_INPUT_DIR}"
    "${TH16_STAGE_INCLUDE_DIR}/eagler/input"
)

file(COPY "${TH16_UPSTREAM_DIR}/web/cpp/game/" DESTINATION "${TH16_STAGE_GAME_DIR}")
file(COPY "${TH16_UPSTREAM_DIR}/web/cpp/sdl/" DESTINATION "${TH16_STAGE_SDL_DIR}")
file(COPY "${TH16_UPSTREAM_DIR}/portable/sdl/" DESTINATION "${TH16_STAGE_PORTABLE_DIR}")
file(COPY "${TH16_UPSTREAM_DIR}/portable/input/" DESTINATION "${TH16_STAGE_INPUT_DIR}")

# Native stub for BrowserGamepad.hpp so TH16 uses SDL3's native SDL_Gamepad directly.
file(WRITE "${TH16_STAGE_INCLUDE_DIR}/eagler/input/BrowserGamepad.hpp" [=[#pragma once
#include <cstdint>
namespace eagler::input {
inline int BrowserGamepadState(int = 0) { return -1; }
inline void ApplyGamepadScanKeys(std::uint8_t*, int) {}
} // namespace eagler::input
]=])

function(th16_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "th16_engine.cmake: patch anchor not found (${LABEL})")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# 1. Patch portable/sdl/Renderer.cpp for native Android SDL3 + GLES3 + EGL.
file(READ "${TH16_STAGE_PORTABLE_DIR}/Renderer.cpp" TH16_RENDERER_CPP)
th16_patch_replace(TH16_RENDERER_CPP
    "#include <emscripten.h>"
    [=[#ifdef __EMSCRIPTEN__
#include <emscripten.h>
#endif
#include <EGL/egl.h>
#include <cstdint>]=]
    "Renderer.cpp emscripten include"
)
th16_patch_replace(TH16_RENDERER_CPP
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
th16_patch_replace(TH16_RENDERER_CPP
    [=[ window=SDL_CreateWindow(version==8?"Touhou 08":"Touhou 10",640,480,SDL_WINDOW_OPENGL);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowSize(window,640,480);]=]
    [=[ SDL_SetHint(SDL_HINT_ORIENTATIONS,"LandscapeLeft LandscapeRight");
 window=SDL_CreateWindow("Touhou 16",640,480,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowFullscreen(window,true);
 SDL_ShowWindow(window);
 SDL_SyncWindow(window);]=]
    "Renderer.cpp fullscreen landscape window"
)
th16_patch_replace(TH16_RENDERER_CPP
    [=[#ifdef __EMSCRIPTEN__
 // Replace the backing store for each submitted batch.]=]
    [=[#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)
 // Replace the backing store for each submitted batch.]=]
    "Renderer.cpp mobile per-batch buffer replacement"
)
th16_patch_replace(TH16_RENDERER_CPP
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
th16_patch_replace(TH16_RENDERER_CPP
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))"
    "Renderer.cpp base cast"
)
th16_patch_replace(TH16_RENDERER_CPP
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    "Renderer.cpp base+offset cast"
)
th16_patch_replace(TH16_RENDERER_CPP
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    "Renderer.cpp base+uv cast"
)
th16_patch_replace(TH16_RENDERER_CPP
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    "Renderer.cpp instance matrix cast"
)
th16_patch_replace(TH16_RENDERER_CPP
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    "Renderer.cpp instance color cast"
)
th16_patch_replace(TH16_RENDERER_CPP
    "reinterpret_cast<void*>(b+68+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+68+i*16))"
    "Renderer.cpp instance extra cast"
)
th16_patch_replace(TH16_RENDERER_CPP
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    "Renderer.cpp index offset cast"
)
th16_patch_replace(TH16_RENDERER_CPP
    [=[bool Renderer::commit(bool repeat){u32 id=pending;if(!id){if(!repeat||!presented||!surfaces.count(presented))return false;id=presented;}auto s=resolve(owner,id);auto& g=surface(id);pending=0;presented=id;bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);int width=640,height=480;SDL_GetWindowSizeInPixels(window,&width,&height);glBlitFramebuffer(0,0,s.width*s.renderScale,s.height*s.renderScale,0,flip_present_y?0:height,width,flip_present_y?height:0,GL_COLOR_BUFFER_BIT,GL_NEAREST);SDL_GL_SwapWindow(window);stats.presentations++;return true;}]=]
    [=[bool Renderer::commit(bool repeat){
 u32 id=pending;
 if(!id){if(!repeat||!presented||!surfaces.count(presented))return false;id=presented;}
 auto s=resolve(owner,id);
 auto& g=surface(id);
 pending=0;presented=id;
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
 const int srcW=int(s.width*s.renderScale),srcH=int(s.height*s.renderScale);
 int dstW=width,dstH=height,dstX=0,dstY=0;
 if(width*3>height*4){dstW=(height*4)/3;dstX=(width-dstW)/2;}
 else{dstH=(width*3)/4;dstY=(height-dstH)/2;}
 bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);
 glBlitFramebuffer(0,0,srcW,srcH,dstX,flip_present_y?dstY:(dstY+dstH),dstX+dstW,flip_present_y?(dstY+dstH):dstY,GL_COLOR_BUFFER_BIT,GL_LINEAR);
 SDL_GL_SwapWindow(window);
 stats.presentations++;
 return true;
}]=]
    "Renderer.cpp aspect-preserving fullscreen EGL commit"
)
th16_patch_replace(TH16_RENDERER_CPP
    [=[__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}]=]
    [=[#ifdef __EMSCRIPTEN__
__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}
#endif]=]
    "Renderer.cpp emscripten exports"
)
file(WRITE "${TH16_STAGE_PORTABLE_DIR}/Renderer.cpp" "${TH16_RENDERER_CPP}")

# 2. Patch GraphicsDevice.cpp: remove Emscripten keyboard hint and desktop resize.
file(READ "${TH16_STAGE_SDL_DIR}/GraphicsDevice.cpp" TH16_GFX_CPP)
th16_patch_replace(TH16_GFX_CPP
    "    SDL_SetHint(SDL_HINT_EMSCRIPTEN_KEYBOARD_ELEMENT, \"#canvas\");"
    "    // Android fullscreen host keeps native SDL keyboard/touch routing."
    "GraphicsDevice.cpp keyboard hint"
)
th16_patch_replace(TH16_GFX_CPP
    [=[    if (render_scale_ != 1) {
        SDL_SetWindowSize(SDL_GL_GetCurrentWindow(), kLogicalWidth * render_scale_, kLogicalHeight * render_scale_);
    }]=]
    "    // Android fullscreen window size is owned by SurfaceView."
    "GraphicsDevice.cpp window resize"
)
file(WRITE "${TH16_STAGE_SDL_DIR}/GraphicsDevice.cpp" "${TH16_GFX_CPP}")

# 3. Patch FontPainter.cpp: resolve fonts & cp932.bin from Android private dirs.
file(READ "${TH16_STAGE_SDL_DIR}/FontPainter.cpp" TH16_FONT_CPP)
th16_patch_replace(TH16_FONT_CPP
    "#include <cstring>"
    "#include <cstdlib>\n#include <cstring>"
    "FontPainter.cpp cstdlib include"
)
th16_patch_replace(TH16_FONT_CPP
    [=[    static std::string find(const char* name) {
        const std::string candidates[] = {std::string("/") + name, std::string("/fonts/") + name};
        for (const std::string& path : candidates) {
            if (SDL_IOStream* io = SDL_IOFromFile(path.c_str(), "rb")) {
                SDL_CloseIO(io);
                return path;
            }
        }
        return {};
    }]=]
    [=[    static std::string find(const char* name) {
        std::vector<std::string> candidates;
        if (const char* dir = std::getenv("TH16_DATA_DIR"); dir && *dir) {
            candidates.push_back(std::string(dir) + "/" + name);
            candidates.push_back(std::string(dir) + "/thpatch/" + name);
        }
        if (std::strcmp(name, "msgothic.ttc") == 0) {
            if (const char* p = std::getenv("TH_FONT_PATH"); p && *p) candidates.push_back(p);
            candidates.push_back("/system/fonts/NotoSansCJK-Regular.ttc");
            candidates.push_back("/system/fonts/DroidSansFallback.ttf");
            candidates.push_back("/system/fonts/Roboto-Regular.ttf");
        }
        candidates.push_back(std::string("/") + name);
        candidates.push_back(std::string("/fonts/") + name);
        for (const std::string& path : candidates) {
            if (SDL_IOStream* io = SDL_IOFromFile(path.c_str(), "rb")) {
                SDL_CloseIO(io);
                return path;
            }
        }
        return {};
    }]=]
    "FontPainter.cpp Android font lookup"
)
th16_patch_replace(TH16_FONT_CPP
    "if (void* locale = SDL_LoadFile(\"/thcrap/th16/runtime-language.txt\", &locale_size)) {"
    [=[const char* locale_env = std::getenv("TH16_LOCALE_PATH");
        if (void* locale = SDL_LoadFile(locale_env && *locale_env ? locale_env : "/thcrap/th16/runtime-language.txt", &locale_size)) {]=]
    "FontPainter.cpp Android locale path"
)
th16_patch_replace(TH16_FONT_CPP
    "if (void* bytes = SDL_LoadFile(\"/fonts/cp932.bin\", &size)) {"
    [=[const char* cp932_env = std::getenv("TH16_CP932_PATH");
        if (void* bytes = SDL_LoadFile(cp932_env && *cp932_env ? cp932_env : "/fonts/cp932.bin", &size)) {]=]
    "FontPainter.cpp Android cp932 path"
)
file(WRITE "${TH16_STAGE_SDL_DIR}/FontPainter.cpp" "${TH16_FONT_CPP}")

# 4. Patch Archive.hpp: check optional <dataDir>/thpatch/<name> overlay first.
file(READ "${TH16_STAGE_GAME_DIR}/Archive.hpp" TH16_ARCHIVE_HPP)
th16_patch_replace(TH16_ARCHIVE_HPP
    "#include \"ResourceCrypt.hpp\""
    [=[#include "ResourceCrypt.hpp"
extern "C" bool th16_android_read_overlay(const char* name, std::vector<std::uint8_t>& output);
extern "C" void th16_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& output);]=]
    "Archive.hpp overlay decl"
)
th16_patch_replace(TH16_ARCHIVE_HPP
    [=[    bool read(const char* name, std::vector<u8>& output) {
        const i32 index = find(name);
        if (index < 0) { error = std::string("missing entry: ") + name; return false; }
        return read(u32(index), output);
    }]=]
    [=[    bool read(const char* name, std::vector<u8>& output) {
        if (th16_android_read_overlay(name, output)) return true;
        const i32 index = find(name);
        if (index < 0) { error = std::string("missing entry: ") + name; return false; }
        if (!read(u32(index), output)) return false;
        th16_android_apply_jdiff(name, output);
        return true;
    }]=]
    "Archive.hpp thpatch overlay hook + jdiff apply"
)
file(WRITE "${TH16_STAGE_GAME_DIR}/Archive.hpp" "${TH16_ARCHIVE_HPP}")

# 5. Patch Application.cpp: AC_BACK -> Pause, Android 360-degree analog touch
#    steering, and save_directory redirect from TH16_SAVE_DIR.
file(READ "${TH16_STAGE_SDL_DIR}/Application.cpp" TH16_APP_CPP)
th16_patch_replace(TH16_APP_CPP
    "#include <cstring>"
    [=[#include <cstdlib>
#include <cstring>
extern "C" bool th16_android_get_stick(float* out_x, float* out_y);]=]
    "Application.cpp Android stick hook decl"
)
th16_patch_replace(TH16_APP_CPP
    "            if (di >= 0) keys[di] = 0x80;"
    [=[            if (di >= 0) keys[di] = 0x80;
            if (i == int(SDL_SCANCODE_AC_BACK)) keys[0x01] = 0x80;]=]
    "Application.cpp AC_BACK pause key"
)
th16_patch_replace(TH16_APP_CPP
    [=[    std::memcpy(session.keyboard_state, keys, sizeof(keys));
    session.host_input = held | keyboard_input_bits(keys);
    session.host_touch = target;]=]
    [=[    float sx = 0.0f, sy = 0.0f;
    if (target.mode == PlayerTouch::None && state.ready &&
        ((other_input | held | session.injected_input) & movement_keys) == 0 &&
        th16_android_get_stick(&sx, &sy)) {
        const bool focus = ((other_input | held) & InputState::kSlow) != 0;
        const float max_speed = focus ? state.slow : state.fast;
        const float tx = std::clamp(state.x + sx * max_speed, state.min_x, state.max_x);
        const float ty = std::clamp(state.y + sy * max_speed, state.min_y, state.max_y);
        target = {PlayerTouch::Limited, i32(tx * 128.f), i32(ty * 128.f)};
    }
    std::memcpy(session.keyboard_state, keys, sizeof(keys));
    session.host_input = held | keyboard_input_bits(keys);
    session.host_touch = target;]=]
    "Application.cpp Android 360 analog steering"
)
th16_patch_replace(TH16_APP_CPP
    "    session.score_path = session.replay_directory() + \"/scoreth16.dat\";"
    [=[    if (const char* save_env = std::getenv("TH16_SAVE_DIR"); save_env && *save_env) {
        session.save_directory = save_env;
    }
    session.score_path = session.replay_directory() + "/scoreth16.dat";]=]
    "Application.cpp Android save_directory"
)
file(WRITE "${TH16_STAGE_SDL_DIR}/Application.cpp" "${TH16_APP_CPP}")

file(GLOB TH16_GAME_SOURCES CONFIGURE_DEPENDS "${TH16_STAGE_GAME_DIR}/*.cpp")
file(GLOB TH16_SDL_SOURCES CONFIGURE_DEPENDS "${TH16_STAGE_SDL_DIR}/*.cpp")
list(REMOVE_ITEM TH16_SDL_SOURCES
    "${TH16_STAGE_SDL_DIR}/BrowserRuntime.cpp"
    "${TH16_STAGE_SDL_DIR}/ThpracUi.cpp"
)

add_library(th16 SHARED
    ${TH16_GAME_SOURCES}
    ${TH16_SDL_SOURCES}
    "${TH16_STAGE_PORTABLE_DIR}/Renderer.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th16_android_main.cpp"
)

target_include_directories(th16 PRIVATE
    "${TH16_STAGE_INCLUDE_DIR}"
    "${TH16_STAGE_DIR}/web/cpp"
    "${TH16_STAGE_SDL_DIR}"
    "${TH16_STAGE_GAME_DIR}"
    "${TH16_STAGE_PORTABLE_DIR}"
    "${TH16_STAGE_INPUT_DIR}"
    "${TH16_EAGLER_DIR}/common/include"
    "${CMAKE_CURRENT_SOURCE_DIR}"
)

target_compile_features(th16 PRIVATE cxx_std_17)
target_compile_definitions(th16 PRIVATE
    TH_SDL3=1
    TH_NATIVE_PLATFORM=1
    TH16_HAS_SDL=1
    TH16_HAS_TTF=1
    TH_ENABLE_THPRAC=0
    TH16_DEVELOPMENT_HARNESS=0
)
target_compile_options(th16 PRIVATE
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

target_link_libraries(th16 PRIVATE
    SDL3::SDL3
    SDL3_ttf::SDL3_ttf
    GLESv3
    EGL
    log
    android
    m
)
target_link_options(th16 PRIVATE -Wl,-z,max-page-size=16384)
