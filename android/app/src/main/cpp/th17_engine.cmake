# Native Android C++17 build of Touhou 17: Wily Beast and Weakest Creature (v1.00b)
# -> libth17.so
#
# Reuses saekaze/th17-switch (CC0-1.0 native port) + pinned patched
# Ritosa2333/eagler-touhou ports/th17 (MIT) + miniaudio (MIT-0 / Public Domain)
# from `android/app/src/main/cpp/th17-upstream/` (fetched & patched by
# `scripts/fetch-eagler-upstream.sh`). The upstream tree stays clean; minimal
# Android staging patches live in `${CMAKE_CURRENT_BINARY_DIR}/th17_patched/`.
#
# Isolated into its own Android process (`:th17`) via `Th17GameActivity` using
# the shared SDL2 (`org.libsdl.app.sdl2`) and SDL2_ttf targets.

set(TH17_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th17-upstream")
set(TH17_PORT_DIR "${TH17_UPSTREAM_DIR}/upstream/ports/th17")
if(NOT EXISTS "${TH17_PORT_DIR}/web/cpp/sdl/ApplicationState.hpp" OR NOT EXISTS "${TH17_PORT_DIR}/portable/sdl/Renderer.cpp")
    message(FATAL_ERROR
        "TH17 upstream sources not found at ${TH17_PORT_DIR}. "
        "Run scripts/fetch-eagler-upstream.sh before configuring CMake.")
endif()

if(NOT TARGET SDL2::SDL2)
    message(FATAL_ERROR "SDL2::SDL2 target must be defined before including th17_engine.cmake")
endif()
if(NOT TARGET SDL2_ttf::SDL2_ttf)
    message(FATAL_ERROR "SDL2_ttf::SDL2_ttf target must be defined before including th17_engine.cmake")
endif()

find_package(Python3 REQUIRED COMPONENTS Interpreter)

set(TH17_PATCHED_DIR "${CMAKE_CURRENT_BINARY_DIR}/th17_patched")
file(REMOVE_RECURSE "${TH17_PATCHED_DIR}")
file(MAKE_DIRECTORY
    "${TH17_PATCHED_DIR}/include/SDL2"
    "${TH17_PATCHED_DIR}/portable/sdl"
    "${TH17_PATCHED_DIR}/generated"
)

# Bridge `#include <SDL2/SDL.h>` and `#include <SDL2/SDL_ttf.h>` used by
# th17-upstream/compat/ and src/Platform.cpp onto the repo's SDL2/SDL2_ttf targets.
file(WRITE "${TH17_PATCHED_DIR}/include/SDL2/SDL.h" "#pragma once\n#include <SDL.h>\n")
file(WRITE "${TH17_PATCHED_DIR}/include/SDL2/SDL_ttf.h" "#pragma once\n#include <SDL_ttf.h>\n")

# Generate CP932 -> UTF-16 table via upstream Python script.
set(TH17_CP932_INC "${TH17_PATCHED_DIR}/generated/cp932_table.inc")
add_custom_command(
    OUTPUT "${TH17_CP932_INC}"
    COMMAND "${Python3_EXECUTABLE}" "${TH17_UPSTREAM_DIR}/scripts/gen_cp932.py" "${TH17_CP932_INC}"
    DEPENDS "${TH17_UPSTREAM_DIR}/scripts/gen_cp932.py"
    COMMENT "Generating TH17 CP932 -> UTF-16 lookup table"
    VERBATIM
)

function(th17_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "th17_engine.cmake: patch anchor not found (${LABEL})")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# 1. Stage `portable/sdl/Renderer.cpp`:
#    - Normalize CRLF to LF before patching
#    - Fullscreen SDL2 OpenGL ES 3.0 window on Android
#    - Per-batch glBufferData upload on Android (avoids Mali/Adreno VBO flicker/stalls)
#    - Cast 32-bit VBO offsets via uintptr_t on 64-bit ARM64
file(READ "${TH17_PORT_DIR}/portable/sdl/Renderer.cpp" TH17_RENDERER_CPP)
string(REPLACE "\r\n" "\n" TH17_RENDERER_CPP "${TH17_RENDERER_CPP}")

th17_patch_replace(TH17_RENDERER_CPP
    "#include <cstdlib>"
    "#include <cstdlib>\n#include <cstdint>"
    "Renderer.cpp cstdint include"
)

th17_patch_replace(TH17_RENDERER_CPP
[=[#ifdef __SWITCH__
 window=th17compat::sdl2_window(title?title:"Touhou",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);
#else
 window=th17compat::sdl2_window(title?title:"Touhou",SDL_WINDOWPOS_CENTERED,SDL_WINDOWPOS_CENTERED,960,720,SDL_WINDOW_OPENGL|SDL_WINDOW_RESIZABLE);
#endif]=]
[=[#if defined(__SWITCH__) || defined(__ANDROID__)
 window=th17compat::sdl2_window(title?title:"Touhou 17",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);
#else
 window=th17compat::sdl2_window(title?title:"Touhou 17",SDL_WINDOWPOS_CENTERED,SDL_WINDOWPOS_CENTERED,960,720,SDL_WINDOW_OPENGL|SDL_WINDOW_RESIZABLE);
#endif]=]
    "Renderer.cpp Android fullscreen window"
)

th17_patch_replace(TH17_RENDERER_CPP
    "#ifdef __EMSCRIPTEN__\n // Replace the backing store"
    "#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)\n // Replace the backing store"
    "Renderer.cpp mobile per-batch buffer replacement"
)

th17_patch_replace(TH17_RENDERER_CPP
    "const u32 base=draining?drainVertexBase:upload(vertices,GL_ARRAY_BUFFER,data,size,1048576);\n#ifdef __EMSCRIPTEN__"
    "const u32 base=draining?drainVertexBase:upload(vertices,GL_ARRAY_BUFFER,data,size,1048576);\n#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)"
    "Renderer.cpp mobile draining bind"
)

th17_patch_replace(TH17_RENDERER_CPP
    "#ifdef __EMSCRIPTEN__\n if(setup){"
    "#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)\n if(setup){"
    "Renderer.cpp mobile VAO caching"
)

th17_patch_replace(TH17_RENDERER_CPP
    "if(instance){u32 b=draining&&instanceOffset!=~0u?instanceOffset:upload(instances,GL_ARRAY_BUFFER,instance,instanceSize,65536);\n#ifdef __EMSCRIPTEN__"
    "if(instance){u32 b=draining&&instanceOffset!=~0u?instanceOffset:upload(instances,GL_ARRAY_BUFFER,instance,instanceSize,65536);\n#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)"
    "Renderer.cpp mobile instance VAO caching"
)

th17_patch_replace(TH17_RENDERER_CPP
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))"
    "Renderer.cpp base cast"
)
th17_patch_replace(TH17_RENDERER_CPP
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    "Renderer.cpp base+offset cast"
)
th17_patch_replace(TH17_RENDERER_CPP
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    "Renderer.cpp base+uv cast"
)
th17_patch_replace(TH17_RENDERER_CPP
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    "Renderer.cpp instance matrix cast"
)
th17_patch_replace(TH17_RENDERER_CPP
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    "Renderer.cpp instance color cast"
)
th17_patch_replace(TH17_RENDERER_CPP
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    "Renderer.cpp index offset cast"
)

file(WRITE "${TH17_PATCHED_DIR}/portable/sdl/Renderer.cpp" "${TH17_RENDERER_CPP}")

# 1b. Stage `web/cpp/sdl/Application.cpp`: overlay ahead of the archive — the
#     shared languages dir (TH17_OVERLAY_DIR) first, legacy <data>/thpatch/ second.
file(MAKE_DIRECTORY "${TH17_PATCHED_DIR}/web/cpp/sdl")
file(READ "${TH17_PORT_DIR}/web/cpp/sdl/Application.cpp" TH17_APP_CPP)
th17_patch_replace(TH17_APP_CPP
    "#include <ctime>"
    "#include <cstdlib>\n#include <ctime>"
    "Application.cpp cstdlib include"
)
th17_patch_replace(TH17_APP_CPP
    "const auto cached=resource_cache.find(name);if(cached!=resource_cache.end()){bytes=cached->second;return true;}\n if(has_language_pack&&"
    [=[const auto cached=resource_cache.find(name);if(cached!=resource_cache.end()){bytes=cached->second;return true;}
 { // Android overlay: loose English files win over the archive.
 if(const char* ov=std::getenv("TH17_OVERLAY_DIR"); ov && *ov){
 const std::string od=std::string(ov)+"/";
 if(host::read_file(od+requested,bytes,64*1024*1024)){resource_cache.emplace(name,bytes);return true;}
 if(name!=requested&&host::read_file(od+name,bytes,64*1024*1024)){resource_cache.emplace(name,bytes);return true;}
 }
 const std::string overlay_dir=host::paths().data+"/thpatch/";
 if(host::read_file(overlay_dir+requested,bytes,64*1024*1024)){resource_cache.emplace(name,bytes);return true;}
 if(name!=requested&&host::read_file(overlay_dir+name,bytes,64*1024*1024)){resource_cache.emplace(name,bytes);return true;}
 }
 if(has_language_pack&&]=]
    "Application.cpp thpatch overlay read"
)
# Bound the memoization cache (upstream 2 sites + 4 overlay sites above):
# upstream never evicts, so every small file ever read stays resident all
# session. The cache is pure memoization (read() returns copies), so
# clearing it is always safe; entries are re-read on their next request.
th17_patch_replace(TH17_APP_CPP
    "resource_cache.emplace(name,bytes)"
    "(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes))"
    "Application.cpp bound resource cache"
)
th17_patch_replace(TH17_APP_CPP
    "#include \"ApplicationState.hpp\""
    "#include \"ApplicationState.hpp\"\n#include <cstdint>\nvoid th17_android_apply_jdiff(const std::string& name, std::vector<std::uint8_t>& bytes);"
    "Application.cpp jdiff decl"
)
th17_patch_replace(TH17_APP_CPP
    "const auto cached=resource_cache.find(name);if(cached!=resource_cache.end()){bytes=cached->second;return true;}"
    "const auto cached=resource_cache.find(name);if(cached!=resource_cache.end()){bytes=cached->second;th17_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff cache hit"
)
th17_patch_replace(TH17_APP_CPP
    "if(host::read_file(od+requested,bytes,64*1024*1024)){(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));return true;}"
    "if(host::read_file(od+requested,bytes,64*1024*1024)){(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));th17_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff overlay env requested"
)
th17_patch_replace(TH17_APP_CPP
    "if(name!=requested&&host::read_file(od+name,bytes,64*1024*1024)){(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));return true;}"
    "if(name!=requested&&host::read_file(od+name,bytes,64*1024*1024)){(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));th17_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff overlay env name"
)
th17_patch_replace(TH17_APP_CPP
    "if(host::read_file(overlay_dir+requested,bytes,64*1024*1024)){(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));return true;}"
    "if(host::read_file(overlay_dir+requested,bytes,64*1024*1024)){(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));th17_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff overlay legacy requested"
)
th17_patch_replace(TH17_APP_CPP
    "if(name!=requested&&host::read_file(overlay_dir+name,bytes,64*1024*1024)){(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));return true;}"
    "if(name!=requested&&host::read_file(overlay_dir+name,bytes,64*1024*1024)){(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));th17_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff overlay legacy name"
)
th17_patch_replace(TH17_APP_CPP
    "(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));\n   return true;"
    "(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));th17_android_apply_jdiff(name,bytes);\n   return true;"
    "Application.cpp jdiff language pack read"
)
th17_patch_replace(TH17_APP_CPP
    "(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));return true;\n}"
    "(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(name,bytes));th17_android_apply_jdiff(name,bytes);return true;\n}"
    "Application.cpp jdiff archive read"
)
file(WRITE "${TH17_PATCHED_DIR}/web/cpp/sdl/Application.cpp" "${TH17_APP_CPP}")

# 2. Collect TH17 sources (matching th17-upstream/CMakeLists.txt, swapping main.cpp & Renderer.cpp).
file(GLOB TH17_GAME_SOURCES CONFIGURE_DEPENDS "${TH17_PORT_DIR}/web/cpp/game/*.cpp")
file(GLOB TH17_HOST_SOURCES CONFIGURE_DEPENDS "${TH17_PORT_DIR}/web/cpp/sdl/*.cpp")
list(REMOVE_ITEM TH17_HOST_SOURCES
    "${TH17_PORT_DIR}/web/cpp/sdl/Application.cpp"
    "${TH17_PORT_DIR}/web/cpp/sdl/BrowserRuntime.cpp"
    "${TH17_PORT_DIR}/web/cpp/sdl/ThpracUi.cpp"
)
file(GLOB TH17_NATIVE_SOURCES CONFIGURE_DEPENDS "${TH17_UPSTREAM_DIR}/src/*.cpp")
list(REMOVE_ITEM TH17_NATIVE_SOURCES
    "${TH17_UPSTREAM_DIR}/src/main.cpp"
)

add_library(th17 SHARED
    "${CMAKE_CURRENT_SOURCE_DIR}/th17_android_main.cpp"
    "${TH17_PATCHED_DIR}/portable/sdl/Renderer.cpp"
    "${TH17_PATCHED_DIR}/web/cpp/sdl/Application.cpp"
    "${TH17_CP932_INC}"
    ${TH17_GAME_SOURCES}
    ${TH17_HOST_SOURCES}
    ${TH17_NATIVE_SOURCES}
)

target_compile_features(th17 PRIVATE cxx_std_17)

target_include_directories(th17 PRIVATE
    "${TH17_PATCHED_DIR}/include"
    "${TH17_UPSTREAM_DIR}/compat"
    "${TH17_UPSTREAM_DIR}/src"
    "${TH17_PORT_DIR}/web/cpp/sdl"
    "${TH17_PORT_DIR}/web/cpp/game"
    "${TH17_PORT_DIR}/portable/sdl"
    "${TH17_PORT_DIR}/portable/input"
    "${TH17_UPSTREAM_DIR}/upstream/common/include"
    "${TH17_PATCHED_DIR}/generated"
)

target_compile_definitions(th17 PRIVATE
    __ANDROID__=1
    TH_NATIVE_PLATFORM=1
    TH17_DEVELOPMENT_HARNESS=0
    TH_ENABLE_THPRAC=0
)

target_compile_options(th17 PRIVATE
    -O2
    -ffp-contract=off
    -fno-strict-aliasing
    -fno-exceptions
    -fno-rtti
    -Wno-attributes
    -Wno-misleading-indentation
    -Wno-parentheses
    -Wno-unused-parameter
    -Wno-unused-variable
    -Wno-unused-function
    -Wno-sign-compare
    -Wno-missing-field-initializers
)

target_link_libraries(th17 PRIVATE
    SDL2::SDL2
    SDL2_ttf::SDL2_ttf
    GLESv3
    EGL
    android
    log
    m
)

target_link_options(th17 PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)
