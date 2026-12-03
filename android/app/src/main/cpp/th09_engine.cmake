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

file(REMOVE_RECURSE "${TH09_STAGE_DIR}")
file(MAKE_DIRECTORY "${TH09_STAGE_GAME_DIR}" "${TH09_STAGE_SDL_DIR}" "${TH09_STAGE_PORTABLE_DIR}")

file(COPY "${TH09_UPSTREAM_DIR}/th09_web/cpp/game/" DESTINATION "${TH09_STAGE_GAME_DIR}")
file(COPY "${TH09_UPSTREAM_DIR}/th09_web/cpp/sdl/" DESTINATION "${TH09_STAGE_SDL_DIR}")
file(COPY "${TH09_UPSTREAM_DIR}/portable/sdl/" DESTINATION "${TH09_STAGE_PORTABLE_DIR}")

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
# 2. Patch Renderer.hpp: add displayWidth / displayHeight fields for aspect-
#    preserving full-screen blitting on arbitrary Android display resolutions.
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_PORTABLE_DIR}/Renderer.hpp" TH09_RENDERER_HPP)
string(REPLACE
    "u32 width=640,height=480;"
    "u32 width=640,height=480,displayWidth=640,displayHeight=480;"
    TH09_RENDERER_HPP
    "${TH09_RENDERER_HPP}"
)
file(WRITE "${TH09_STAGE_PORTABLE_DIR}/Renderer.hpp" "${TH09_RENDERER_HPP}")

# ---------------------------------------------------------------------------
# 3. Patch Renderer.cpp: guard Emscripten-only hooks, use uintptr_t for 64-bit
#    GL buffer offsets, and blit the 640x480 backbuffer into a centered,
#    aspect-preserving 4:3 viewport on the full Android EGL surface.
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_PORTABLE_DIR}/Renderer.cpp" TH09_RENDERER_CPP)

string(REPLACE
    "#include <emscripten.h>"
    "#ifdef __EMSCRIPTEN__\n#include <emscripten.h>\n#endif"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "EM_JS(int,touhou_clip_control,(),{const g=Module.ctx;const e=g&&g.getExtension('EXT_clip_control');if(!e)return 0;e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return 1;});"
    "#ifdef __EMSCRIPTEN__\nEM_JS(int,touhou_clip_control,(),{const g=Module.ctx;const e=g&&g.getExtension('EXT_clip_control');if(!e)return 0;e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return 1;});\n#else\nstatic int touhou_clip_control(){return 0;}\n#endif"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "extern \"C\" EMSCRIPTEN_KEEPALIVE int sdl_canvas(const u8* rgba,int w,int h){"
    "#ifdef __EMSCRIPTEN__\nextern \"C\" EMSCRIPTEN_KEEPALIVE int sdl_canvas(const u8* rgba,int w,int h){"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "return 1;}\nnamespace touhou::sdl {"
    "return 1;}\n#endif\nnamespace touhou::sdl {"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<uintptr_t>(base))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<uintptr_t>(base+offset))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<uintptr_t>(base+d.layout.uv))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<uintptr_t>(b+i*16))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<uintptr_t>(b+64))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<uintptr_t>(b))"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
string(REPLACE
    "void Renderer::commit(){flush();if(readFramebuffer!=backbuffer){glBindFramebuffer(GL_READ_FRAMEBUFFER,backbuffer);readFramebuffer=backbuffer;}if(drawFramebuffer!=0){glBindFramebuffer(GL_DRAW_FRAMEBUFFER,0);drawFramebuffer=0;}glDisable(GL_SCISSOR_TEST);glBlitFramebuffer(0,0,width,height,0,height,width,0,GL_COLOR_BUFFER_BIT,GL_NEAREST);}"
    "void Renderer::commit(){\n"
    " flush();\n"
    " if(readFramebuffer!=backbuffer){glBindFramebuffer(GL_READ_FRAMEBUFFER,backbuffer);readFramebuffer=backbuffer;}\n"
    " if(drawFramebuffer!=0){glBindFramebuffer(GL_DRAW_FRAMEBUFFER,0);drawFramebuffer=0;}\n"
    " glDisable(GL_SCISSOR_TEST);\n"
    " glColorMask(true,true,true,true);\n"
    " drawState.pipeline.colorMask=15;\n"
    " const i32 dw=displayWidth?i32(displayWidth):i32(width);\n"
    " const i32 dh=displayHeight?i32(displayHeight):i32(height);\n"
    " glViewport(0,0,dw,dh);\n"
    " glClearColor(0.f,0.f,0.f,1.f);\n"
    " glClear(GL_COLOR_BUFFER_BIT);\n"
    " i32 dstW=dw,dstH=dh;\n"
    " if(i64(dw)*i64(height)>i64(dh)*i64(width)){dstW=i32((i64(dh)*i64(width))/i64(height));}else{dstH=i32((i64(dw)*i64(height))/i64(width));}\n"
    " const i32 x0=(dw-dstW)/2,y0=(dh-dstH)/2;\n"
    " glBlitFramebuffer(0,0,i32(width),i32(height),x0,y0+dstH,x0+dstW,y0,GL_COLOR_BUFFER_BIT,GL_LINEAR);\n"
    "}"
    TH09_RENDERER_CPP
    "${TH09_RENDERER_CPP}"
)
file(WRITE "${TH09_STAGE_PORTABLE_DIR}/Renderer.cpp" "${TH09_RENDERER_CPP}")

# ---------------------------------------------------------------------------
# 4. Patch GraphicsDevice.hpp & GraphicsDevice.cpp: remove Emscripten keyboard
#    hint and update Renderer::displayWidth/displayHeight from SDL window pixels.
# ---------------------------------------------------------------------------
file(READ "${TH09_STAGE_SDL_DIR}/GraphicsDevice.hpp" TH09_GFX_HPP)
string(REPLACE
    "void present();"
    "void present();\n    void sync_display_size();"
    TH09_GFX_HPP
    "${TH09_GFX_HPP}"
)
file(WRITE "${TH09_STAGE_SDL_DIR}/GraphicsDevice.hpp" "${TH09_GFX_HPP}")

file(READ "${TH09_STAGE_SDL_DIR}/GraphicsDevice.cpp" TH09_GFX_CPP)
string(REPLACE
    "SDL_SetHint(SDL_HINT_EMSCRIPTEN_KEYBOARD_ELEMENT,\"#canvas\");"
    "/* Android native SDL3 window */"
    TH09_GFX_CPP
    "${TH09_GFX_CPP}"
)
string(REPLACE
    "window=SDL_CreateWindow(\"TH09\",640,480,SDL_WINDOW_OPENGL);"
    "window=SDL_CreateWindow(\"TH09\",640,480,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN|SDL_WINDOW_RESIZABLE);"
    TH09_GFX_CPP
    "${TH09_GFX_CPP}"
)
string(REPLACE
    "if(!backend->initialize(640,480)){error=\"GLES initialization failed\";return false;}"
    "if(!backend->initialize(640,480)){error=\"GLES initialization failed\";return false;}\n    sync_display_size();"
    TH09_GFX_CPP
    "${TH09_GFX_CPP}"
)
string(REPLACE
    "void GraphicsDevice::present(){if(!backend)return;backend->commit();SDL_GL_SwapWindow(window);}"
    "void GraphicsDevice::sync_display_size(){if(!window||!backend)return;int w=640,h=480;if(SDL_GetWindowSizeInPixels(window,&w,&h)&&w>0&&h>0){backend->displayWidth=u32(w);backend->displayHeight=u32(h);}}\n"
    "void GraphicsDevice::present(){if(!backend)return;sync_display_size();backend->commit();SDL_GL_SwapWindow(window);}"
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
    "${CMAKE_CURRENT_SOURCE_DIR}/th09_android_assets.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th09_android_audio.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th09_android_font.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th09_android_main.cpp"
)

target_include_directories(th09 PRIVATE
    "${TH09_STAGE_SDL_DIR}"
    "${TH09_STAGE_GAME_DIR}"
    "${TH09_STAGE_PORTABLE_DIR}"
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
