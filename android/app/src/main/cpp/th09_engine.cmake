# Build the pinned Ritosa2333/th09 engine natively for Android as `libth09.so`.
#
# Reuses SDL3::SDL3 and SDL3_ttf::SDL3_ttf already configured by sdl3_build.cmake.
# Compiles the entire portable C++17 game core (`th09_web/cpp/game/*.cpp`) untouched
# and adapts the SDL3/GLES3 renderer + Android platform layer cleanly at configure
# time without modifying the pinned submodule.
set(TH09_ROOT "${CMAKE_CURRENT_LIST_DIR}/th09-upstream")
if(NOT EXISTS "${TH09_ROOT}/th09_web/cpp/game/GameSession.cpp")
    message(FATAL_ERROR "Pinned TH09 source is missing; initialize android/app/src/main/cpp/th09-upstream")
endif()

include(${CMAKE_CURRENT_LIST_DIR}/sdl3_build.cmake)

set(TH09_PATCH_DIR "${CMAKE_CURRENT_BINARY_DIR}/th09-patched")
file(MAKE_DIRECTORY "${TH09_PATCH_DIR}")

# 1. Patch portable/sdl/Renderer.hpp: strip WASM-only export_name attributes.
file(READ "${TH09_ROOT}/portable/sdl/Renderer.hpp" TH09_RENDERER_HPP)
string(REGEX REPLACE "__attribute__\\(\\(export_name\\(\"[^\"]*\"\\)\\)\\)[ \t]*" "" TH09_RENDERER_HPP "${TH09_RENDERER_HPP}")
file(WRITE "${TH09_PATCH_DIR}/Renderer.hpp" "${TH09_RENDERER_HPP}")

# 2. Patch th09_web/cpp/sdl/GraphicsDevice.hpp & copy FontDevice.hpp so every include
#    chain resolves to our patched Renderer.hpp and direct game include directory.
file(READ "${TH09_ROOT}/th09_web/cpp/sdl/GraphicsDevice.hpp" TH09_GFX_HPP)
string(REPLACE "../../../portable/sdl/Renderer.hpp" "Renderer.hpp" TH09_GFX_HPP "${TH09_GFX_HPP}")
string(REPLACE "../game/" "" TH09_GFX_HPP "${TH09_GFX_HPP}")
file(WRITE "${TH09_PATCH_DIR}/GraphicsDevice.hpp" "${TH09_GFX_HPP}")
file(COPY_FILE "${TH09_ROOT}/th09_web/cpp/sdl/FontDevice.hpp" "${TH09_PATCH_DIR}/FontDevice.hpp")

# 3. Patch th09_web/cpp/sdl/GraphicsDevice.cpp: guard Emscripten-only hint and use patched headers.
file(READ "${TH09_ROOT}/th09_web/cpp/sdl/GraphicsDevice.cpp" TH09_GFX_CPP)
string(REPLACE "../../../portable/sdl/third_party/stb_image.h" "third_party/stb_image.h" TH09_GFX_CPP "${TH09_GFX_CPP}")
set(TH09_EMSCRIPTEN_HINT "SDL_SetHint(SDL_HINT_EMSCRIPTEN_KEYBOARD_ELEMENT,\"#canvas\");")
string(FIND "${TH09_GFX_CPP}" "${TH09_EMSCRIPTEN_HINT}" TH09_HINT_POS)
if(NOT TH09_HINT_POS EQUAL -1)
    string(REPLACE "${TH09_EMSCRIPTEN_HINT}" "#ifdef __EMSCRIPTEN__\n    ${TH09_EMSCRIPTEN_HINT}\n#endif" TH09_GFX_CPP "${TH09_GFX_CPP}")
endif()
file(WRITE "${TH09_PATCH_DIR}/GraphicsDevice.cpp" "${TH09_GFX_CPP}")

# 4. Patch portable/sdl/Renderer.cpp:
#    - guard <emscripten.h>, EM_JS(touhou_clip_control), and sdl_canvas export
#    - create a fullscreen OpenGL ES 3.0 window on Android
#    - blit the 640x480 framebuffer into a centered 4:3 letterboxed viewport
#      matching the Android device's actual drawable pixel dimensions.
file(READ "${TH09_ROOT}/portable/sdl/Renderer.cpp" TH09_RENDERER_CPP)
string(REPLACE "#include <emscripten.h>" "#ifdef __EMSCRIPTEN__\n#include <emscripten.h>\n#endif" TH09_RENDERER_CPP "${TH09_RENDERER_CPP}")
set(TH09_CLIP_ANCHOR [=[EM_JS(int, touhou_clip_control, (), {
  const e=GL.currentContext.GLctx.getExtension('EXT_clip_control');
  if(e)e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return !!e;
});]=])
string(FIND "${TH09_RENDERER_CPP}" "${TH09_CLIP_ANCHOR}" TH09_CLIP_POS)
if(TH09_CLIP_POS EQUAL -1)
    message(FATAL_ERROR "Pinned TH09 Renderer.cpp clip_control block changed")
endif()
string(REPLACE "${TH09_CLIP_ANCHOR}" [=[#ifdef __EMSCRIPTEN__
EM_JS(int, touhou_clip_control, (), {
  const e=GL.currentContext.GLctx.getExtension('EXT_clip_control');
  if(e)e.clipControlEXT(e.LOWER_LEFT_EXT,e.ZERO_TO_ONE_EXT);return !!e;
});
#else
static int touhou_clip_control() { return 0; }
#endif]=] TH09_RENDERER_CPP "${TH09_RENDERER_CPP}")

set(TH09_WIN_ANCHOR [=[window=SDL_CreateWindow(version==8?"Touhou 08":"Touhou 10",640,480,SDL_WINDOW_OPENGL);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowSize(window,640,480);]=])
string(FIND "${TH09_RENDERER_CPP}" "${TH09_WIN_ANCHOR}" TH09_WIN_POS)
if(TH09_WIN_POS EQUAL -1)
    message(FATAL_ERROR "Pinned TH09 Renderer.cpp window creation block changed")
endif()
string(REPLACE "${TH09_WIN_ANCHOR}" [=[window=SDL_CreateWindow("Touhou 09",640,480,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);if(!window){failure=SDL_GetError();return false;}]=] TH09_RENDERER_CPP "${TH09_RENDERER_CPP}")

set(TH09_COMMIT_ANCHOR [=[glBlitFramebuffer(0,0,s.width,s.height,0,480,640,0,GL_COLOR_BUFFER_BIT,GL_NEAREST);]=])
string(FIND "${TH09_RENDERER_CPP}" "${TH09_COMMIT_ANCHOR}" TH09_COMMIT_POS)
if(TH09_COMMIT_POS EQUAL -1)
    message(FATAL_ERROR "Pinned TH09 Renderer.cpp commit blit block changed")
endif()
string(REPLACE "${TH09_COMMIT_ANCHOR}" [=[int winW=640,winH=480;
 SDL_GetWindowSizeInPixels(window,&winW,&winH);
 if(winW<=0||winH<=0){winW=640;winH=480;}
 glViewport(0,0,winW,winH);
 glColorMask(GL_TRUE,GL_TRUE,GL_TRUE,GL_TRUE);
 glClearColor(0.0f,0.0f,0.0f,1.0f);
 glClear(GL_COLOR_BUFFER_BIT);
 int dstW=winW,dstH=winH;
 if(winW*3>winH*4){dstW=(winH*4)/3;}else{dstH=(winW*3)/4;}
 int dstX=(winW-dstW)/2,dstY=(winH-dstH)/2;
 glBlitFramebuffer(0,0,s.width,s.height,dstX,dstY+dstH,dstX+dstW,dstY,GL_COLOR_BUFFER_BIT,GL_LINEAR);]=] TH09_RENDERER_CPP "${TH09_RENDERER_CPP}")

string(REGEX REPLACE "__attribute__\\(\\(export_name\\(\"[^\"]*\"\\)\\)\\)[ \t]*" "" TH09_RENDERER_CPP "${TH09_RENDERER_CPP}")
string(REPLACE "void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}" "void sdl_canvas(const char* selector){(void)selector;}" TH09_RENDERER_CPP "${TH09_RENDERER_CPP}")
file(WRITE "${TH09_PATCH_DIR}/Renderer.cpp" "${TH09_RENDERER_CPP}")

# Collect every portable C++17 game simulation & presentation unit untouched.
file(GLOB TH09_GAME_SOURCES CONFIGURE_DEPENDS "${TH09_ROOT}/th09_web/cpp/game/*.cpp")
list(SORT TH09_GAME_SOURCES)

set(TH09_SOURCES
    ${TH09_GAME_SOURCES}
    "${TH09_PATCH_DIR}/Renderer.cpp"
    "${TH09_PATCH_DIR}/GraphicsDevice.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th09_android_assets.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th09_android_font.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th09_android_audio.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th09_android_main.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/android_move_vector.cpp"
)

add_library(th09 SHARED ${TH09_SOURCES})
target_include_directories(th09 PRIVATE
    "${TH09_PATCH_DIR}"
    "${TH09_ROOT}/th09_web/cpp/sdl"
    "${TH09_ROOT}/th09_web/cpp/game"
    "${TH09_ROOT}/portable/sdl"
    "${TH09_ROOT}/portable/input"
    "${CMAKE_CURRENT_LIST_DIR}"
)
target_compile_definitions(th09 PRIVATE
    TH_NATIVE_PLATFORM=1
    TH09_DEVELOPMENT_HARNESS=0
)
target_compile_options(th09 PRIVATE
    -ffp-contract=off
    -fno-strict-aliasing
    -fno-exceptions
    -fno-rtti
    -Wno-unknown-attributes
    -Wno-error
)
target_link_libraries(th09 PRIVATE
    SDL3::SDL3
    SDL3_ttf::SDL3_ttf
    GLESv3
    log
    android
    m
)
target_link_options(th09 PRIVATE -Wl,-z,max-page-size=16384)
