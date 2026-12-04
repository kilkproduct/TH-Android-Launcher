# Native Android C++17 build of Touhou 9 (Phantasmagoria of Flower View),
# adapted from Ritosa2333/th09 (MIT License).
#
# Builds libth09.so linked against the shared SDL3 and SDL3_ttf libraries
# already built by sdl3_build.cmake. All upstream patches are applied to
# configure-time copies inside ${CMAKE_CURRENT_BINARY_DIR}/th09_patched
# preserving the exact relative directory tree so the upstream submodule
# stays completely clean and every relative #include resolves consistently.

set(TH09_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th09-upstream")
if(NOT EXISTS "${TH09_UPSTREAM_DIR}/th09_web/cpp/game/GameSession.cpp")
    message(FATAL_ERROR
        "TH09 upstream sources missing at ${TH09_UPSTREAM_DIR}. "
        "Run: git submodule update --init --depth 1 android/app/src/main/cpp/th09-upstream")
endif()

set(TH09_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th09_patched")
set(TH09_STAGE_GAME_DIR "${TH09_STAGE_DIR}/th09_web/cpp/game")
set(TH09_STAGE_SDL_DIR "${TH09_STAGE_DIR}/th09_web/cpp/sdl")
set(TH09_STAGE_PORTABLE_DIR "${TH09_STAGE_DIR}/portable/sdl")
set(TH09_STAGE_INPUT_DIR "${TH09_STAGE_DIR}/portable/input")

file(REMOVE_RECURSE "${TH09_STAGE_DIR}")
file(MAKE_DIRECTORY
    "${TH09_STAGE_GAME_DIR}"
    "${TH09_STAGE_SDL_DIR}"
    "${TH09_STAGE_PORTABLE_DIR}"
    "${TH09_STAGE_INPUT_DIR}"
)

file(COPY "${TH09_UPSTREAM_DIR}/th09_web/cpp/game/" DESTINATION "${TH09_STAGE_GAME_DIR}")
file(COPY "${TH09_UPSTREAM_DIR}/th09_web/cpp/sdl/" DESTINATION "${TH09_STAGE_SDL_DIR}")
file(COPY "${TH09_UPSTREAM_DIR}/portable/sdl/" DESTINATION "${TH09_STAGE_PORTABLE_DIR}")
file(COPY "${TH09_UPSTREAM_DIR}/portable/input/" DESTINATION "${TH09_STAGE_INPUT_DIR}")

# Helper that applies a literal substring replacement and aborts configure
# if the expected upstream pattern did not match (prevents silent no-op patches).
function(th09_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "TH09 configure-time patch failed to match: ${LABEL}")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# ---------------------------------------------------------------------------
# 1. Patch AnmLayout.hpp: guard 32-bit-pointer struct size static_asserts
#    (AnmVmBase and AnmVm are runtime-only VM structs holding raw pointers;
#    their sizeof grows by pointer width on 64-bit arm64-v8a).
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_GAME_DIR}/AnmLayout.hpp" TH09_ANM_LAYOUT_HPP)
th09_patch_replace(TH09_ANM_LAYOUT_HPP
    "static_assert(sizeof(AnmVmBase) == 0x208);"
    "static_assert(sizeof(void*) != 4 || sizeof(AnmVmBase) == 0x208);"
    "AnmLayout.hpp AnmVmBase static_assert"
)
th09_patch_replace(TH09_ANM_LAYOUT_HPP
    "static_assert(sizeof(AnmVm) == 0x2a4);"
    "static_assert(sizeof(void*) != 4 || sizeof(AnmVm) == 0x2a4);"
    "AnmLayout.hpp AnmVm static_assert"
)
file(WRITE "${TH09_STAGE_GAME_DIR}/AnmLayout.hpp" "${TH09_ANM_LAYOUT_HPP}")

# ---------------------------------------------------------------------------
# 2. Patch Renderer.cpp:
#    - Guard Emscripten-only hooks and exports
#    - Use std::uintptr_t for 64-bit GL buffer offsets
#    - Hint landscape orientation, create fullscreen non-resizable window
#      (so SDL3 does not override sensorLandscape with FULL_USER), and remove
#      SDL_SetWindowSize(window, 640, 480)
#    - In Renderer::commit(), query live EGL surface pixel dimensions
#      (fallback SDL_GetWindowSizeInPixels), clear the full default framebuffer
#      to black without corrupting drawState.viewport, and blit the 640x480
#      backbuffer centered with preserved 4:3 aspect ratio filling the screen.
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_PORTABLE_DIR}/Renderer.cpp" TH09_RENDERER_CPP)

th09_patch_replace(TH09_RENDERER_CPP
    "#include <emscripten.h>"
    [=[#ifdef __EMSCRIPTEN__
#include <emscripten.h>
#endif
#include <EGL/egl.h>
#include <cstdint>]=]
    "Renderer.cpp emscripten include"
)

th09_patch_replace(TH09_RENDERER_CPP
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

th09_patch_replace(TH09_RENDERER_CPP
    [=[ window=SDL_CreateWindow(version==8?"Touhou 08":"Touhou 10",640,480,SDL_WINDOW_OPENGL);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowSize(window,640,480);]=]
    [=[ SDL_SetHint(SDL_HINT_ORIENTATIONS,"LandscapeLeft LandscapeRight");
 window=SDL_CreateWindow("Touhou 09",640,480,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowFullscreen(window,true);
 SDL_ShowWindow(window);
 SDL_SyncWindow(window);]=]
    "Renderer.cpp SDL_CreateWindow fullscreen landscape"
)

th09_patch_replace(TH09_RENDERER_CPP
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))"
    "Renderer.cpp base offset cast"
)
th09_patch_replace(TH09_RENDERER_CPP
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    "Renderer.cpp base+offset cast"
)
th09_patch_replace(TH09_RENDERER_CPP
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    "Renderer.cpp base+uv cast"
)
th09_patch_replace(TH09_RENDERER_CPP
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    "Renderer.cpp instance matrix cast"
)
th09_patch_replace(TH09_RENDERER_CPP
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    "Renderer.cpp instance color cast"
)
th09_patch_replace(TH09_RENDERER_CPP
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    "Renderer.cpp index offset cast"
)

# Enable the mobile-GPU-safe per-batch buffer replacement and VAO layout caching
# path on Android as well as Emscripten. On mobile GLES3 drivers (Adreno/Mali),
# glBufferSubData into a single 1 MiB in-flight VBO triggers driver stalls or
# full-buffer ghost copies on every draw call (~100-300 draws/frame).
th09_patch_replace(TH09_RENDERER_CPP
    [=[#ifdef __EMSCRIPTEN__
 // Replace the backing store for each submitted batch.]=]
    [=[#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)
 // Replace the backing store for each submitted batch.]=]
    "Renderer.cpp mobile GLES3 per-batch buffer replacement"
)
th09_patch_replace(TH09_RENDERER_CPP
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
    "Renderer.cpp mobile GLES3 VAO layout caching"
)

th09_patch_replace(TH09_RENDERER_CPP
    [=[bool Renderer::commit(){if(!pending)return false;auto s=resolve(owner,pending);auto& g=surface(pending);pending=0;bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);glBlitFramebuffer(0,0,s.width,s.height,0,480,640,0,GL_COLOR_BUFFER_BIT,GL_NEAREST);SDL_GL_SwapWindow(window);stats.presentations++;return true;}]=]
    [=[bool Renderer::commit(){
 if(!pending)return false;
 auto s=resolve(owner,pending);auto& g=surface(pending);pending=0;
 bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);
 static constexpr GLenum depth_attachment=GL_DEPTH_ATTACHMENT;
 glInvalidateFramebuffer(GL_READ_FRAMEBUFFER,1,&depth_attachment);
 bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);
 glDisable(GL_SCISSOR_TEST);
 glColorMask(true,true,true,true);
 drawState.pipeline.colorMask=15;
 drawState.has_viewport=false;
 EGLint ew=0,eh=0;
 EGLDisplay edpy=eglGetCurrentDisplay();
 EGLSurface esurf=eglGetCurrentSurface(EGL_DRAW);
 if(edpy!=EGL_NO_DISPLAY&&esurf!=EGL_NO_SURFACE){
  eglQuerySurface(edpy,esurf,EGL_WIDTH,&ew);
  eglQuerySurface(edpy,esurf,EGL_HEIGHT,&eh);
 }
 int dw=int(ew),dh=int(eh);
 if((dw<=0||dh<=0)&&window){
  SDL_GetWindowSizeInPixels(window,&dw,&dh);
 }
 if(dw<=0||dh<=0){dw=640;dh=480;}
 glClearColor(0.f,0.f,0.f,1.f);
 glClear(GL_COLOR_BUFFER_BIT);
 const i32 sw=i32(s.width?s.width:640),sh=i32(s.height?s.height:480);
 i32 dstW=dw,dstH=dh;
 if(std::int64_t(dw)*std::int64_t(sh)>std::int64_t(dh)*std::int64_t(sw)){
  dstW=i32((std::int64_t(dh)*std::int64_t(sw))/std::int64_t(sh));
 }else{
  dstH=i32((std::int64_t(dw)*std::int64_t(sh))/std::int64_t(sw));
 }
 const i32 x0=(dw-dstW)/2,y0=(dh-dstH)/2;
 glBlitFramebuffer(0,0,sw,sh,x0,y0+dstH,x0+dstW,y0,GL_COLOR_BUFFER_BIT,GL_LINEAR);
 SDL_GL_SwapWindow(window);
 stats.presentations++;
 return true;
}]=]
    "Renderer.cpp Renderer::commit aspect-preserving fullscreen blit"
)

th09_patch_replace(TH09_RENDERER_CPP
    [=[__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}]=]
    [=[#ifdef __EMSCRIPTEN__
__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}
#endif]=]
    "Renderer.cpp Emscripten exports"
)

file(WRITE "${TH09_STAGE_PORTABLE_DIR}/Renderer.cpp" "${TH09_RENDERER_CPP}")

# ---------------------------------------------------------------------------
# 3. Patch GraphicsDevice.cpp: remove Emscripten-only keyboard canvas hint.
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_SDL_DIR}/GraphicsDevice.cpp" TH09_GFX_CPP)
th09_patch_replace(TH09_GFX_CPP
    "SDL_SetHint(SDL_HINT_EMSCRIPTEN_KEYBOARD_ELEMENT,\"#canvas\");"
    "/* Android native SDL3 window */"
    "GraphicsDevice.cpp Emscripten keyboard hint"
)
file(WRITE "${TH09_STAGE_SDL_DIR}/GraphicsDevice.cpp" "${TH09_GFX_CPP}")

# ---------------------------------------------------------------------------
# Collect staged upstream game & portable SDL sources
# ---------------------------------------------------------------------------
file(GLOB TH09_GAME_SOURCES CONFIGURE_DEPENDS "${TH09_STAGE_GAME_DIR}/*.cpp")
file(GLOB TH09_SDL_SOURCES CONFIGURE_DEPENDS "${TH09_STAGE_SDL_DIR}/*.cpp")
list(REMOVE_ITEM TH09_SDL_SOURCES
    "${TH09_STAGE_SDL_DIR}/Application.cpp"
    "${TH09_STAGE_SDL_DIR}/Assets.cpp"
    "${TH09_STAGE_SDL_DIR}/AudioDevice.cpp"
    "${TH09_STAGE_SDL_DIR}/FontDevice.cpp"
)

add_library(th09 SHARED
    ${TH09_GAME_SOURCES}
    ${TH09_SDL_SOURCES}
    "${TH09_STAGE_PORTABLE_DIR}/Renderer.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/android_move_vector.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th09_android_assets.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th09_android_audio.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th09_android_font.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th09_android_main.cpp"
)

target_include_directories(th09 PRIVATE
    "${TH09_STAGE_SDL_DIR}"
    "${TH09_STAGE_GAME_DIR}"
    "${TH09_STAGE_PORTABLE_DIR}"
    "${TH09_STAGE_INPUT_DIR}"
    "${CMAKE_CURRENT_SOURCE_DIR}"
)

target_compile_features(th09 PRIVATE cxx_std_17)
target_compile_definitions(th09 PRIVATE
    NDEBUG
    TH_NATIVE_PLATFORM=1
    TH09_DEVELOPMENT_HARNESS=0
)
target_compile_options(th09 PRIVATE
    -O2
    -ffp-contract=off
    -fno-strict-aliasing
    -fno-exceptions
    -fno-rtti
    -Wno-switch
    -Wno-sign-compare
    -Wno-unused-parameter
    -Wno-unused-variable
    -Wno-unused-function
)

target_link_libraries(th09 PRIVATE
    SDL3::SDL3
    SDL3_ttf::SDL3_ttf
    GLESv3
    EGL
    android
    log
    m
)

target_link_options(th09 PRIVATE "-Wl,-z,max-page-size=16384")
