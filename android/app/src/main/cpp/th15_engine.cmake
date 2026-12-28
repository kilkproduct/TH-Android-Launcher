# Native Android C++17 build of Touhou 15: Legacy of Lunatic Kingdom (v1.00b)
# -> libth15.so
#
# Reuses saekaze/th15-switch (CC0-1.0 native port) + Ritosa2333 TH15 C++17
# gameplay core (MIT) + miniaudio (MIT-0 / Public Domain) from the pinned
# checkout at `android/app/src/main/cpp/th15-upstream/` (fetched by
# `scripts/fetch-eagler-upstream.sh`). The upstream tree stays clean; minimal
# Android staging patches live in `${CMAKE_CURRENT_BINARY_DIR}/th15_patched/`.
#
# Isolated into its own Android process (`:th15`) via `Th15GameActivity` using
# the shared SDL2 (`org.libsdl.app.sdl2`) and FreeType targets.

set(TH15_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th15-upstream")
if(NOT EXISTS "${TH15_UPSTREAM_DIR}/src/Application.cpp" OR NOT EXISTS "${TH15_UPSTREAM_DIR}/portable/sdl/Renderer.cpp")
    message(FATAL_ERROR
        "TH15 upstream sources not found at ${TH15_UPSTREAM_DIR}. "
        "Run scripts/fetch-eagler-upstream.sh before configuring CMake.")
endif()

if(NOT TARGET SDL2::SDL2)
    message(FATAL_ERROR "SDL2::SDL2 target must be defined before including th15_engine.cmake")
endif()
if(NOT TARGET Freetype::Freetype)
    message(FATAL_ERROR "Freetype::Freetype target must be defined before including th15_engine.cmake")
endif()

find_package(Python3 REQUIRED COMPONENTS Interpreter)

set(TH15_PATCHED_DIR "${CMAKE_CURRENT_BINARY_DIR}/th15_patched")
file(REMOVE_RECURSE "${TH15_PATCHED_DIR}")
file(MAKE_DIRECTORY
    "${TH15_PATCHED_DIR}/src"
    "${TH15_PATCHED_DIR}/portable/sdl"
    "${TH15_PATCHED_DIR}/generated"
)

# Generate CP932 -> UTF-16 table via upstream Python script.
set(TH15_CP932_INC "${TH15_PATCHED_DIR}/generated/cp932_table.inc")
add_custom_command(
    OUTPUT "${TH15_CP932_INC}"
    COMMAND "${Python3_EXECUTABLE}" "${TH15_UPSTREAM_DIR}/scripts/gen_cp932.py" "${TH15_CP932_INC}"
    DEPENDS "${TH15_UPSTREAM_DIR}/scripts/gen_cp932.py"
    COMMENT "Generating TH15 CP932 -> UTF-16 lookup table"
    VERBATIM
)

function(th15_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "th15_engine.cmake: patch anchor not found (${LABEL})")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# 1. Stage `portable/sdl/Renderer.cpp`:
#    - Fullscreen SDL2 OpenGL ES 3.0 window on Android
#    - Per-batch glBufferData upload on Android (avoids Mali/Adreno VBO flicker/stalls)
#    - Cast 32-bit VBO offsets via uintptr_t on 64-bit ARM64
file(READ "${TH15_UPSTREAM_DIR}/portable/sdl/Renderer.cpp" TH15_RENDERER_CPP)

th15_patch_replace(TH15_RENDERER_CPP
    "#include <cstdlib>"
    "#include <cstdlib>\n#include <cstdint>"
    "Renderer.cpp cstdint include"
)

th15_patch_replace(TH15_RENDERER_CPP
[=[#ifdef __SWITCH__
 window=SDL_CreateWindow(title?title:"Touhou",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);
#else
 window=SDL_CreateWindow(title?title:"Touhou",SDL_WINDOWPOS_CENTERED,SDL_WINDOWPOS_CENTERED,960,720,SDL_WINDOW_OPENGL|SDL_WINDOW_RESIZABLE);
#endif]=]
[=[#if defined(__SWITCH__) || defined(__ANDROID__)
 window=SDL_CreateWindow(title?title:"Touhou 15",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);
#else
 window=SDL_CreateWindow(title?title:"Touhou 15",SDL_WINDOWPOS_CENTERED,SDL_WINDOWPOS_CENTERED,960,720,SDL_WINDOW_OPENGL|SDL_WINDOW_RESIZABLE);
#endif]=]
    "Renderer.cpp Android fullscreen window"
)

th15_patch_replace(TH15_RENDERER_CPP
    "#ifdef __EMSCRIPTEN__\n // Replace the backing store"
    "#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)\n // Replace the backing store"
    "Renderer.cpp mobile per-batch buffer replacement"
)

th15_patch_replace(TH15_RENDERER_CPP
    "const u32 base=upload(vertices,GL_ARRAY_BUFFER,data,size,1048576);\n#ifdef __EMSCRIPTEN__"
    "const u32 base=upload(vertices,GL_ARRAY_BUFFER,data,size,1048576);\n#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)"
    "Renderer.cpp mobile VAO caching"
)

th15_patch_replace(TH15_RENDERER_CPP
    "if(instance){u32 b=upload(instances,GL_ARRAY_BUFFER,instance,instanceSize,65536);\n#ifdef __EMSCRIPTEN__"
    "if(instance){u32 b=upload(instances,GL_ARRAY_BUFFER,instance,instanceSize,65536);\n#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)"
    "Renderer.cpp mobile instance VAO caching"
)

th15_patch_replace(TH15_RENDERER_CPP
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))"
    "Renderer.cpp base cast"
)
th15_patch_replace(TH15_RENDERER_CPP
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    "Renderer.cpp base+offset cast"
)
th15_patch_replace(TH15_RENDERER_CPP
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    "Renderer.cpp base+uv cast"
)
th15_patch_replace(TH15_RENDERER_CPP
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    "Renderer.cpp instance matrix cast"
)
th15_patch_replace(TH15_RENDERER_CPP
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    "Renderer.cpp instance color cast"
)
th15_patch_replace(TH15_RENDERER_CPP
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    "Renderer.cpp index offset cast"
)

file(WRITE "${TH15_PATCHED_DIR}/portable/sdl/Renderer.cpp" "${TH15_RENDERER_CPP}")

# 2. Stage `src/FontBaker.cpp`: add Android system font fallbacks after msgothic.ttc.
file(READ "${TH15_UPSTREAM_DIR}/src/FontBaker.cpp" TH15_FONTBAKER_CPP)
th15_patch_replace(TH15_FONTBAKER_CPP
    [=[        else for(const char* c:{"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc","/usr/share/fonts/truetype/fonts-japanese-gothic.ttf","/usr/share/fonts/truetype/takao-gothic/TakaoGothic.ttf"})if(open_file(probe.ft,c)){fallback_path=c;result.source=c;break;}]=]
    [=[        else for(const char* c:{"/system/fonts/NotoSansCJK-Regular.ttc","/system/fonts/DroidSansFallback.ttf","/system/fonts/NotoSansJP-Regular.otf","/system/fonts/Roboto-Regular.ttf","/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc","/usr/share/fonts/truetype/fonts-japanese-gothic.ttf","/usr/share/fonts/truetype/takao-gothic/TakaoGothic.ttf"})if(open_file(probe.ft,c)){fallback_path=c;result.source=c;break;}]=]
    "FontBaker.cpp Android system font fallbacks"
)
file(WRITE "${TH15_PATCHED_DIR}/src/FontBaker.cpp" "${TH15_FONTBAKER_CPP}")

# 2b. Stage `src/Application.cpp`: overlay ahead of the game archive — the
#     shared languages dir (TH15_OVERLAY_DIR) first, legacy <data>/thpatch/ second.
file(READ "${TH15_UPSTREAM_DIR}/src/Application.cpp" TH15_APP_CPP)
th15_patch_replace(TH15_APP_CPP
    "#include <cstring>"
    "#include <cstdlib>\n#include <cstring>"
    "Application.cpp cstdlib include"
)
th15_patch_replace(TH15_APP_CPP
    "const auto found=resource_cache.find(base);if(found!=resource_cache.end()){bytes=found->second;return true;}\n if(!archive_bytes.empty()){const auto entry=archive_names.find(base);"
    [=[const auto found=resource_cache.find(base);if(found!=resource_cache.end()){bytes=found->second;return true;}
 { // Android overlay: loose English files win over the archive.
 if(const char* ov=std::getenv("TH15_OVERLAY_DIR"); ov && *ov){
 const std::string od=std::string(ov)+"/";
 if(host::read_file(od+name,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)resource_cache.emplace(base,bytes);return true;}
 if(base!=name&&host::read_file(od+base,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)resource_cache.emplace(base,bytes);return true;}
 }
 const std::string overlay_dir=host::paths().data+"/thpatch/";
 if(host::read_file(overlay_dir+name,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)resource_cache.emplace(base,bytes);return true;}
 if(base!=name&&host::read_file(overlay_dir+base,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)resource_cache.emplace(base,bytes);return true;}
 }
 if(!archive_bytes.empty()){const auto entry=archive_names.find(base);]=]
    "Application.cpp thpatch overlay read"
)
# Bound the memoization cache (upstream 2 sites + 4 overlay sites above):
# upstream never evicts, so every small file ever read stays resident all
# session. The cache is pure memoization (read() returns copies), so
# clearing it is always safe; entries are re-read on their next request.
th15_patch_replace(TH15_APP_CPP
    "resource_cache.emplace(base,bytes)"
    "(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes))"
    "Application.cpp bound resource cache"
)
th15_patch_replace(TH15_APP_CPP
    "#include \"ApplicationState.hpp\""
    "#include \"ApplicationState.hpp\"\n#include <cstdint>\nvoid th15_android_apply_jdiff(const std::string& name, std::vector<std::uint8_t>& bytes);"
    "Application.cpp jdiff decl"
)
th15_patch_replace(TH15_APP_CPP
    "const auto found=resource_cache.find(base);if(found!=resource_cache.end()){bytes=found->second;return true;}"
    "const auto found=resource_cache.find(base);if(found!=resource_cache.end()){bytes=found->second;th15_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff cache hit"
)
th15_patch_replace(TH15_APP_CPP
    "if(host::read_file(od+name,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));return true;}"
    "if(host::read_file(od+name,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));th15_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff overlay env name"
)
th15_patch_replace(TH15_APP_CPP
    "if(base!=name&&host::read_file(od+base,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));return true;}"
    "if(base!=name&&host::read_file(od+base,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));th15_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff overlay env base"
)
th15_patch_replace(TH15_APP_CPP
    "if(host::read_file(overlay_dir+name,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));return true;}"
    "if(host::read_file(overlay_dir+name,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));th15_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff overlay legacy name"
)
th15_patch_replace(TH15_APP_CPP
    "if(base!=name&&host::read_file(overlay_dir+base,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));return true;}"
    "if(base!=name&&host::read_file(overlay_dir+base,bytes,64*1024*1024)){if(bytes.size()<=1024*1024)(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));th15_android_apply_jdiff(name,bytes);return true;}"
    "Application.cpp jdiff overlay legacy base"
)
th15_patch_replace(TH15_APP_CPP
    "(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));return true;}\n size_t size=0;"
    "(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));th15_android_apply_jdiff(name,bytes);return true;}\n size_t size=0;"
    "Application.cpp jdiff archive read"
)
th15_patch_replace(TH15_APP_CPP
    "bytes.assign(data,data+size);SDL_free(data);if(bytes.size()<=1024*1024&&base.size()>=4&&base.substr(base.size()-4)!=\".wav\"&&base.substr(base.size()-4)!=\".anm\")(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));return true;"
    "bytes.assign(data,data+size);SDL_free(data);if(bytes.size()<=1024*1024&&base.size()>=4&&base.substr(base.size()-4)!=\".wav\"&&base.substr(base.size()-4)!=\".anm\")(resource_cache.size()>256?resource_cache.clear():(void)0,resource_cache.emplace(base,bytes));th15_android_apply_jdiff(name,bytes);return true;"
    "Application.cpp jdiff loose read"
)
file(WRITE "${TH15_PATCHED_DIR}/src/Application.cpp" "${TH15_APP_CPP}")

# 3. Collect TH15 sources (replacing main.cpp, FontBaker.cpp, and Renderer.cpp).
file(GLOB TH15_GAME_SOURCES CONFIGURE_DEPENDS "${TH15_UPSTREAM_DIR}/game/*.cpp")
file(GLOB TH15_HOST_SOURCES CONFIGURE_DEPENDS "${TH15_UPSTREAM_DIR}/src/*.cpp")
list(REMOVE_ITEM TH15_HOST_SOURCES
    "${TH15_UPSTREAM_DIR}/src/Application.cpp"
    "${TH15_UPSTREAM_DIR}/src/main.cpp"
    "${TH15_UPSTREAM_DIR}/src/FontBaker.cpp"
)

add_library(th15 SHARED
    "${CMAKE_CURRENT_SOURCE_DIR}/th15_android_main.cpp"
    "${TH15_PATCHED_DIR}/portable/sdl/Renderer.cpp"
    "${TH15_PATCHED_DIR}/src/FontBaker.cpp"
    "${TH15_PATCHED_DIR}/src/Application.cpp"
    "${TH15_CP932_INC}"
    ${TH15_GAME_SOURCES}
    ${TH15_HOST_SOURCES}
)

target_compile_features(th15 PRIVATE cxx_std_17)

target_include_directories(th15 PRIVATE
    "${TH15_UPSTREAM_DIR}/src"
    "${TH15_UPSTREAM_DIR}/game"
    "${TH15_UPSTREAM_DIR}/portable/sdl"
    "${TH15_UPSTREAM_DIR}/portable/input"
    "${TH15_PATCHED_DIR}/generated"
)

target_compile_definitions(th15 PRIVATE
    __ANDROID__=1
    TH_NATIVE_PLATFORM=1
    TH15_DEVELOPMENT_HARNESS=0
)

# Preserve upstream bit-exact float order (-ffp-contract=off) and no strict aliasing.
target_compile_options(th15 PRIVATE
    -O2
    -ffp-contract=off
    -fno-strict-aliasing
    -fno-exceptions
    -fno-rtti
    -Wno-misleading-indentation
    -Wno-parentheses
    -Wno-unused-parameter
    -Wno-unused-variable
    -Wno-unused-function
    -Wno-sign-compare
    -Wno-missing-field-initializers
)

target_link_libraries(th15 PRIVATE
    SDL2::SDL2
    Freetype::Freetype
    GLESv3
    EGL
    android
    log
    m
)

target_link_options(th15 PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)
