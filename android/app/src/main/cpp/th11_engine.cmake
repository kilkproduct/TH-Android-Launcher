# Native Android build of Touhou 11: Subterranean Animism (v1.00a) -> libth11.so
#
# Reuses saekaze/th11-switch (which wraps Ritosa2333/th11's portable C++17
# gameplay engine and SDL2/GLES3 renderer) from the pinned git submodule
# `android/app/src/main/cpp/th11-upstream`, leaving the submodule working tree
# untouched. All Android-only patches are staged into the CMake binary tree.
#
# Isolated into its own Android process (`:th11`) via `Th11GameActivity` so it
# shares `libSDL2.so` (`org.libsdl.app.sdl2`) and FreeType cleanly without any
# symbol or global-state collisions with TH06, TH07, TH08, TH09, or TH10.

set(TH11_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th11-upstream")
if(NOT EXISTS "${TH11_UPSTREAM_DIR}/game/GameSession.cpp")
    message(FATAL_ERROR
        "TH11 upstream submodule is missing at ${TH11_UPSTREAM_DIR}. "
        "Run: git submodule update --init --depth 1 android/app/src/main/cpp/th11-upstream")
endif()

# Verify SDL2 and FreeType targets from th06_engine.cmake / th07_engine.cmake exist.
if(NOT TARGET SDL2::SDL2)
    message(FATAL_ERROR "SDL2::SDL2 target must be defined before including th11_engine.cmake")
endif()
if(NOT TARGET Freetype::Freetype)
    message(FATAL_ERROR "Freetype::Freetype target must be defined before including th11_engine.cmake")
endif()

find_package(Python3 REQUIRED COMPONENTS Interpreter)

# Stage patched files into the CMake build tree so th11-upstream stays clean.
set(TH11_PATCHED_DIR "${CMAKE_CURRENT_BINARY_DIR}/th11_patched")
file(MAKE_DIRECTORY "${TH11_PATCHED_DIR}/portable/sdl")
file(MAKE_DIRECTORY "${TH11_PATCHED_DIR}/src")

# Generate cp932_table.inc at configure/build time via upstream Python 3 script.
set(TH11_CP932_INC "${TH11_PATCHED_DIR}/src/cp932_table.inc")
add_custom_command(
    OUTPUT "${TH11_CP932_INC}"
    COMMAND "${Python3_EXECUTABLE}" "${TH11_UPSTREAM_DIR}/scripts/gen_cp932.py" "${TH11_CP932_INC}"
    DEPENDS "${TH11_UPSTREAM_DIR}/scripts/gen_cp932.py"
    COMMENT "Generating TH11 CP932 -> UTF-16 lookup table"
    VERBATIM)

# 1. Patch portable/sdl/Renderer.cpp for Android GLES3 + EGL surface lifecycle:
#    - Fullscreen SDL2 window on Android
#    - Live EGL surface dimension query (prevents stale portrait/landscape size)
#    - Per-batch glBufferData replacement + VAO setup (mobile Adreno/Mali safe)
#    - Explicit 64-bit uintptr_t casts for glVertexAttribPointer/glDrawElements
#    - Invalidate transient FBO depth renderbuffer before final blit (TBDR opt)
file(READ "${TH11_UPSTREAM_DIR}/portable/sdl/Renderer.cpp" TH11_RENDERER_SRC)

set(_th11_inc_old "#include <cstdlib>")
set(_th11_inc_new "#include <cstdlib>\n#include <cstdint>\n#ifdef __ANDROID__\n#include <EGL/egl.h>\n#endif")
string(FIND "${TH11_RENDERER_SRC}" "${_th11_inc_old}" _th11_pos)
if(_th11_pos EQUAL -1)
    message(FATAL_ERROR "th11_engine.cmake: include anchor not found in portable/sdl/Renderer.cpp")
endif()
string(REPLACE "${_th11_inc_old}" "${_th11_inc_new}" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")

set(_th11_win_old "#ifdef __SWITCH__\n window=SDL_CreateWindow(title?title:\"Touhou\",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);\n#else")
set(_th11_win_new "#if defined(__SWITCH__) || defined(__ANDROID__)\n window=SDL_CreateWindow(title?title:\"Touhou\",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,0,0,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN_DESKTOP);\n#else")
string(FIND "${TH11_RENDERER_SRC}" "${_th11_win_old}" _th11_pos)
if(_th11_pos EQUAL -1)
    message(FATAL_ERROR "th11_engine.cmake: SDL_CreateWindow anchor not found in portable/sdl/Renderer.cpp")
endif()
string(REPLACE "${_th11_win_old}" "${_th11_win_new}" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")

# Keep synchronized glBufferSubData on upstream's ring buffer to avoid Adreno/Mali
# TBDR unsynchronized map flicker across tiled frames.
string(REPLACE "reinterpret_cast<void*>(base)" "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")
string(REPLACE "reinterpret_cast<void*>(base+offset)" "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")
string(REPLACE "reinterpret_cast<void*>(base+d.layout.uv)" "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")
string(REPLACE "reinterpret_cast<void*>(b+i*16)" "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")
string(REPLACE "reinterpret_cast<void*>(b+64)" "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")
string(REPLACE "reinterpret_cast<void*>(b)" "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")

set(_th11_commit_old " int dw=0,dh=0;SDL_GL_GetDrawableSize(window,&dw,&dh);if(dw<=0||dh<=0){dw=640;dh=480;}")
set(_th11_commit_new " int dw=0,dh=0;SDL_GL_GetDrawableSize(window,&dw,&dh);\n#ifdef __ANDROID__\n { EGLDisplay edpy=eglGetCurrentDisplay(); EGLSurface esurf=eglGetCurrentSurface(EGL_DRAW);\n   if(edpy!=EGL_NO_DISPLAY && esurf!=EGL_NO_SURFACE){ EGLint ew=0,eh=0;\n     if(eglQuerySurface(edpy,esurf,EGL_WIDTH,&ew) && eglQuerySurface(edpy,esurf,EGL_HEIGHT,&eh) && ew>0 && eh>0){ dw=ew; dh=eh; } } }\n#endif\n if(dw<=0||dh<=0){dw=640;dh=480;}")
string(FIND "${TH11_RENDERER_SRC}" "${_th11_commit_old}" _th11_pos)
if(_th11_pos EQUAL -1)
    message(FATAL_ERROR "th11_engine.cmake: commit() drawable size anchor not found in portable/sdl/Renderer.cpp")
endif()
string(REPLACE "${_th11_commit_old}" "${_th11_commit_new}" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")

set(_th11_blit_old " bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);\n glBlitFramebuffer(")
set(_th11_blit_new " bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);\n#ifdef __ANDROID__\n if(g.attached){ const GLenum disc[2]{GL_DEPTH_ATTACHMENT,GL_STENCIL_ATTACHMENT}; glInvalidateFramebuffer(GL_READ_FRAMEBUFFER,2,disc); }\n#endif\n glBlitFramebuffer(")
string(FIND "${TH11_RENDERER_SRC}" "${_th11_blit_old}" _th11_pos)
if(_th11_pos EQUAL -1)
    message(FATAL_ERROR "th11_engine.cmake: commit() blit anchor not found in portable/sdl/Renderer.cpp")
endif()
string(REPLACE "${_th11_blit_old}" "${_th11_blit_new}" TH11_RENDERER_SRC "${TH11_RENDERER_SRC}")

file(WRITE "${TH11_PATCHED_DIR}/portable/sdl/Renderer.cpp" "${TH11_RENDERER_SRC}")

# 2. Patch src/FontBaker.cpp to include Android system Japanese/Sans font fallbacks
#    when neither user-supplied msgothic.ttc/msmincho.ttc nor bundled M PLUS 1p is found.
file(READ "${TH11_UPSTREAM_DIR}/src/FontBaker.cpp" TH11_FONTBAKER_SRC)
set(_th11_font_old "if(!gothic||!mincho)for(const char* c:{\"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc\",\"/usr/share/fonts/truetype/fonts-japanese-gothic.ttf\",\"/usr/share/fonts/truetype/takao-gothic/TakaoGothic.ttf\"})")
set(_th11_font_new "if(!gothic||!mincho)for(const char* c:{\"/system/fonts/NotoSansCJK-Regular.ttc\",\"/system/fonts/NotoSerifCJK-Regular.ttc\",\"/system/fonts/DroidSansJapanese.ttf\",\"/system/fonts/DroidSansFallback.ttf\",\"/system/fonts/Roboto-Regular.ttf\",\"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc\"})")
string(FIND "${TH11_FONTBAKER_SRC}" "${_th11_font_old}" _th11_pos)
if(_th11_pos EQUAL -1)
    message(FATAL_ERROR "th11_engine.cmake: fallback font list anchor not found in src/FontBaker.cpp")
endif()
string(REPLACE "${_th11_font_old}" "${_th11_font_new}" TH11_FONTBAKER_SRC "${TH11_FONTBAKER_SRC}")
file(WRITE "${TH11_PATCHED_DIR}/src/FontBaker.cpp" "${TH11_FONTBAKER_SRC}")

# 2b. Patch game/Archive.cpp for optional `<dataDir>/thpatch/` loose-file overlay
#     so thpatch English translations apply without mutating th11.dat.
file(MAKE_DIRECTORY "${TH11_PATCHED_DIR}/game")
file(READ "${TH11_UPSTREAM_DIR}/game/Archive.cpp" TH11_ARCHIVE_SRC)
set(_th11_arch_inc_old "#include \"Archive.hpp\"")
set(_th11_arch_inc_new "#include \"Archive.hpp\"\n#include <cstdint>\nextern \"C\" bool th11_android_try_read_thpatch(const char* name, std::vector<std::uint8_t>& out);\nextern \"C\" bool th11_android_jdiff_overlay(const char* name);\nextern \"C\" void th11_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& out);")
string(FIND "${TH11_ARCHIVE_SRC}" "${_th11_arch_inc_old}" _th11_pos)
if(_th11_pos EQUAL -1)
    message(FATAL_ERROR "th11_engine.cmake: include anchor not found in game/Archive.cpp")
endif()
string(REPLACE "${_th11_arch_inc_old}" "${_th11_arch_inc_new}" TH11_ARCHIVE_SRC "${TH11_ARCHIVE_SRC}")
set(_th11_arch_read_old "const auto& e=entries[index];u8 sum=0;")
set(_th11_arch_read_new "const auto& e=entries[index];\n    if(th11_android_try_read_thpatch(e.name.c_str(), output))return true;\n    static thread_local bool th11_jdiff_guard=false;\n    if(!th11_jdiff_guard&&th11_android_jdiff_overlay(e.name.c_str())){th11_jdiff_guard=true;const bool ok=read(index,output);th11_jdiff_guard=false;if(ok)th11_android_apply_jdiff(e.name.c_str(),output);return ok;}\n    u8 sum=0;")
string(FIND "${TH11_ARCHIVE_SRC}" "${_th11_arch_read_old}" _th11_pos)
if(_th11_pos EQUAL -1)
    message(FATAL_ERROR "th11_engine.cmake: Archive::read anchor not found in game/Archive.cpp")
endif()
string(REPLACE "${_th11_arch_read_old}" "${_th11_arch_read_new}" TH11_ARCHIVE_SRC "${TH11_ARCHIVE_SRC}")
file(WRITE "${TH11_PATCHED_DIR}/game/Archive.cpp" "${TH11_ARCHIVE_SRC}")

# Collect upstream C++17 game engine sources.
file(GLOB TH11_GAME_SOURCES CONFIGURE_DEPENDS "${TH11_UPSTREAM_DIR}/game/*.cpp")
if(NOT TH11_GAME_SOURCES)
    message(FATAL_ERROR "th11_engine.cmake: no game/*.cpp sources found in ${TH11_UPSTREAM_DIR}")
endif()
list(REMOVE_ITEM TH11_GAME_SOURCES "${TH11_UPSTREAM_DIR}/game/Archive.cpp")

add_library(th11 SHARED
    ${TH11_GAME_SOURCES}
    "${TH11_PATCHED_DIR}/game/Archive.cpp"
    "${TH11_UPSTREAM_DIR}/src/GraphicsDevice.cpp"
    "${TH11_UPSTREAM_DIR}/src/AudioDevice.cpp"
    "${TH11_UPSTREAM_DIR}/src/BgmStream.cpp"
    "${TH11_UPSTREAM_DIR}/src/FontDevice.cpp"
    "${TH11_PATCHED_DIR}/src/FontBaker.cpp"
    "${TH11_PATCHED_DIR}/portable/sdl/Renderer.cpp"
    "${TH11_CP932_INC}"
    "${CMAKE_CURRENT_SOURCE_DIR}/th11_android_platform.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th11_android_main.cpp"
)

target_include_directories(th11 PRIVATE
    "${TH11_PATCHED_DIR}/src"
    "${TH11_UPSTREAM_DIR}"
    "${TH11_UPSTREAM_DIR}/src"
    "${TH11_UPSTREAM_DIR}/game"
    "${TH11_UPSTREAM_DIR}/portable/sdl"
    "${TH11_UPSTREAM_DIR}/portable/sdl/third_party"
    "${TH11_UPSTREAM_DIR}/portable/input"
)

target_compile_features(th11 PRIVATE cxx_std_17)
target_compile_definitions(th11 PRIVATE
    TH_NATIVE_PLATFORM=1
    TH11_DEVELOPMENT_HARNESS=0
)
# Match upstream saekaze/th11-switch determinstic math & ABI flags.
target_compile_options(th11 PRIVATE
    -O2
    -ffp-contract=off
    -fno-strict-aliasing
    -fno-exceptions
    -fno-rtti
    -Wno-attributes
    -Wno-unused-function
    -Wno-unused-parameter
    -Wno-sign-compare
    -Wno-missing-field-initializers
)

target_link_options(th11 PRIVATE -Wl,-z,max-page-size=16384)
target_link_libraries(th11 PRIVATE
    SDL2::SDL2
    Freetype::Freetype
    GLESv3
    EGL
    log
    android
    m
)
