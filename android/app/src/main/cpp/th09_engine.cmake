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

# ---------------------------------------------------------------------------
# 1. Patch AnmLayout.hpp: guard 32-bit-pointer struct size static_asserts
#    (AnmVmBase and AnmVm are runtime-only VM structs holding raw pointers;
#    their sizeof grows by pointer width on 64-bit arm64-v8a).
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_GAME_DIR}/AnmLayout.hpp" TH09_ANM_LAYOUT_HPP)
string(REPLACE
    "static_assert(sizeof(AnmVmBase) == 0x208);"
    "static_assert(sizeof(void*) != 4 || sizeof(AnmVmBase) == 0x208);"
    TH09_ANM_LAYOUT_HPP
    "${TH09_ANM_LAYOUT_HPP}"
)
string(REPLACE
    "static_assert(sizeof(AnmVm) == 0x2a4);"
    "static_assert(sizeof(void*) != 4 || sizeof(AnmVm) == 0x2a4);"
    TH09_ANM_LAYOUT_HPP
    "${TH09_ANM_LAYOUT_HPP}"
)
file(WRITE "${TH09_STAGE_GAME_DIR}/AnmLayout.hpp" "${TH09_ANM_LAYOUT_HPP}")

# ---------------------------------------------------------------------------
# 2. Patch Renderer.cpp: guard Emscripten-only hooks, use uintptr_t for 64-bit
#    GL buffer offsets, open fullscreen resizable Android window, and blit
#    the 640x480 backbuffer into a centered, aspect-preserving 4:3 viewport
#    on the full Android EGL surface.
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_PORTABLE_DIR}/Renderer.cpp" TH09_RENDERER_CPP)

string(REPLACE
    "#include <emscripten.h>"
    "#ifdef __EMSCRIPTEN__\n#include <emscripten.h>\n#endif\n#include <cstdint>"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "EM_JS(int, touhou_clip_control, (), {\n  const e=GL.currentContext.GLctx.getExtension('EXT_clip_control');\n  if(e)e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return !!e;\n});"
    "#ifdef __EMSCRIPTEN__\nEM_JS(int, touhou_clip_control, (), {\n  const e=GL.currentContext.GLctx.getExtension('EXT_clip_control');\n  if(e)e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return !!e;\n});\n#else\nstatic int touhou_clip_control(){return 0;}\n#endif"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "window=SDL_CreateWindow(version==8?\"Touhou 08\":\"Touhou 10\",640,480,SDL_WINDOW_OPENGL);"
    "window=SDL_CreateWindow(\"Touhou 09\",640,480,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN|SDL_WINDOW_RESIZABLE);"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "bool Renderer::commit(){if(!pending)return false;auto s=resolve(owner,pending);auto& g=surface(pending);pending=0;bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);glBlitFramebuffer(0,0,s.width,s.height,0,480,640,0,GL_COLOR_BUFFER_BIT,GL_NEAREST);SDL_GL_SwapWindow(window);stats.presentations++;return true;}"
    "bool Renderer::commit(){\n"
    " if(!pending)return false;\n"
    " auto s=resolve(owner,pending);auto& g=surface(pending);pending=0;\n"
    " bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);\n"
    " bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);\n"
    " glDisable(GL_SCISSOR_TEST);\n"
    " glColorMask(true,true,true,true);\n"
    " drawState.pipeline.colorMask=15;\n"
    " int dw=640,dh=480;\n"
    " if(window)SDL_GetWindowSizeInPixels(window,&dw,&dh);\n"
    " if(dw<=0||dh<=0){dw=640;dh=480;}\n"
    " glViewport(0,0,dw,dh);\n"
    " glClearColor(0.f,0.f,0.f,1.f);\n"
    " glClear(GL_COLOR_BUFFER_BIT);\n"
    " const i32 sw=i32(s.width?s.width:640),sh=i32(s.height?s.height:480);\n"
    " i32 dstW=dw,dstH=dh;\n"
    " if(i64(dw)*i64(sh)>i64(dh)*i64(sw)){dstW=i32((i64(dh)*i64(sw))/i64(sh));}else{dstH=i32((i64(dw)*i64(sh))/i64(sw));}\n"
    " const i32 x0=(dw-dstW)/2,y0=(dh-dstH)/2;\n"
    " glBlitFramebuffer(0,0,sw,sh,x0,y0+dstH,x0+dstW,y0,GL_COLOR_BUFFER_BIT,GL_LINEAR);\n"
    " SDL_GL_SwapWindow(window);stats.presentations++;return true;\n"
    "}"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "__attribute__((export_name(\"sdl_canvas\"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}\n__attribute__((export_name(\"sdl_pump\"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}"
    "#ifdef __EMSCRIPTEN__\n__attribute__((export_name(\"sdl_canvas\"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}\n__attribute__((export_name(\"sdl_pump\"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}\n#endif"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
file(WRITE "${TH09_STAGE_PORTABLE_DIR}/Renderer.cpp" "${TH09_RENDERER_CPP}")

# ---------------------------------------------------------------------------
# 3. Patch GraphicsDevice.cpp: remove Emscripten-only keyboard canvas hint.
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_SDL_DIR}/GraphicsDevice.cpp" TH09_GFX_CPP)
string(REPLACE
    "SDL_SetHint(SDL_HINT_EMSCRIPTEN_KEYBOARD_ELEMENT,\"#canvas\");"
    "/* Android native SDL3 window */"
    TH09_GFX_CPP
    "${TH09_GFX_CPP}"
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
