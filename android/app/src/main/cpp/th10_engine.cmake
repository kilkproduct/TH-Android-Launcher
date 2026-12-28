# Native Android C++17 build of Touhou 10: Mountain of Faith (v1.00a),
# adapted from saekaze/th10-switch (CC0-1.0 Switch adaptations) and
# Ritosa2333/th10 (MIT License), plus Berkeley SoftFloat 3e (BSD-3-Clause)
# and miniaudio (MIT-0 / Public Domain).
#
# Builds libth10.so linked against the shared SDL2 library (org.libsdl.app.sdl2)
# built by th06_engine.cmake and the vendored FreeType target already built by
# sdl3_build.cmake. All Android patches are applied to configure-time copies
# inside ${CMAKE_CURRENT_BINARY_DIR}/th10_patched so the upstream submodule
# stays completely clean.

set(TH10_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th10-upstream")
if(NOT EXISTS "${TH10_UPSTREAM_DIR}/game/ArchiveLifecycle.cpp")
    message(FATAL_ERROR
        "TH10 upstream sources missing at ${TH10_UPSTREAM_DIR}. "
        "Run: git submodule update --init --depth 1 android/app/src/main/cpp/th10-upstream")
endif()

set(TH10_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th10_patched")
file(REMOVE_RECURSE "${TH10_STAGE_DIR}")
file(MAKE_DIRECTORY "${TH10_STAGE_DIR}")

foreach(_dir game platform portable rebuild src)
    file(COPY "${TH10_UPSTREAM_DIR}/${_dir}" DESTINATION "${TH10_STAGE_DIR}")
endforeach()

function(th10_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "TH10 configure-time patch failed to match: ${LABEL}")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# ---------------------------------------------------------------------------
# 1. Patch portable/sdl/Renderer.cpp for Android SDL2 + GLES3:
#    - Include <EGL/egl.h> for live EGL drawable dimensions on immersive screens
#    - Create a fullscreen landscape window on Android (never desktop resizable)
#    - Enable per-batch glBufferData & cached VAO setup on Android mobile GPUs
#    - Fix 64-bit pointer offset casts (uintptr_t)
#    - Query live EGL surface size and invalidate offscreen depth before blit
# ---------------------------------------------------------------------------
file(READ "${TH10_STAGE_DIR}/portable/sdl/Renderer.cpp" TH10_RENDERER_CPP)

th10_patch_replace(TH10_RENDERER_CPP
    "#include <cstdlib>"
    [=[#include <cstdlib>
#ifdef __ANDROID__
#include <EGL/egl.h>
#endif]=]
    "Renderer.cpp EGL include"
)

th10_patch_replace(TH10_RENDERER_CPP
    [=[#ifdef __SWITCH__
 window=SDL_CreateWindow(title?title:"Touhou",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);
#else
 window=SDL_CreateWindow(title?title:"Touhou",SDL_WINDOWPOS_CENTERED,SDL_WINDOWPOS_CENTERED,960,720,SDL_WINDOW_OPENGL|SDL_WINDOW_RESIZABLE);
#endif]=]
    [=[#ifdef __SWITCH__
 window=SDL_CreateWindow(title?title:"Touhou",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);
#elif defined(__ANDROID__)
 SDL_SetHint(SDL_HINT_ORIENTATIONS,"LandscapeLeft LandscapeRight");
 window=SDL_CreateWindow(title?title:"Touhou 10",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,0,0,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);
#else
 window=SDL_CreateWindow(title?title:"Touhou",SDL_WINDOWPOS_CENTERED,SDL_WINDOWPOS_CENTERED,960,720,SDL_WINDOW_OPENGL|SDL_WINDOW_RESIZABLE);
#endif]=]
    "Renderer.cpp Android fullscreen window"
)

# Keep synchronized glBufferSubData on upstream's ring buffer to avoid Adreno/Mali
# TBDR unsynchronized map flicker across tiled frames.

th10_patch_replace(TH10_RENDERER_CPP
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))"
    "Renderer.cpp base offset cast"
)
th10_patch_replace(TH10_RENDERER_CPP
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    "Renderer.cpp base+offset cast"
)
th10_patch_replace(TH10_RENDERER_CPP
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    "Renderer.cpp base+uv cast"
)
th10_patch_replace(TH10_RENDERER_CPP
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    "Renderer.cpp instance matrix offset cast"
)
th10_patch_replace(TH10_RENDERER_CPP
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    "Renderer.cpp instance color offset cast"
)
th10_patch_replace(TH10_RENDERER_CPP
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    "Renderer.cpp index offset cast"
)

th10_patch_replace(TH10_RENDERER_CPP
    [=[ int dw=0,dh=0;SDL_GL_GetDrawableSize(window,&dw,&dh);if(dw<=0||dh<=0){dw=640;dh=480;}
 int pw=dw,ph=dw*3/4;if(ph>dh){ph=dh;pw=dh*4/3;}const int px=(dw-pw)/2,py=(dh-ph)/2;
 picture={px,py,pw,ph,dw,dh};
 bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);glColorMask(true,true,true,true);drawState.pipeline.colorMask=15;
 glViewport(0,0,dw,dh);drawState.has_viewport=false;glClearColor(0,0,0,1);glClear(GL_COLOR_BUFFER_BIT);
 bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);
 glBlitFramebuffer(0,0,s.width,s.height,px,py+ph,px+pw,py,GL_COLOR_BUFFER_BIT,pw==int(s.width)&&ph==int(s.height)?GL_NEAREST:GL_LINEAR);]=]
    [=[ int dw=0,dh=0;
#ifdef __ANDROID__
 EGLDisplay eglDisplay=eglGetCurrentDisplay();
 EGLSurface eglSurface=eglGetCurrentSurface(EGL_DRAW);
 if(eglDisplay!=EGL_NO_DISPLAY&&eglSurface!=EGL_NO_SURFACE){
  EGLint ew=0,eh=0;
  if(eglQuerySurface(eglDisplay,eglSurface,EGL_WIDTH,&ew)&&eglQuerySurface(eglDisplay,eglSurface,EGL_HEIGHT,&eh)&&ew>0&&eh>0){dw=ew;dh=eh;}
 }
#endif
 if(dw<=0||dh<=0)SDL_GL_GetDrawableSize(window,&dw,&dh);
 if(dw<=0||dh<=0){dw=640;dh=480;}
 int pw=dw,ph=dw*3/4;if(ph>dh){ph=dh;pw=dh*4/3;}const int px=(dw-pw)/2,py=(dh-ph)/2;
 picture={px,py,pw,ph,dw,dh};
 bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);glColorMask(true,true,true,true);drawState.pipeline.colorMask=15;
 glViewport(0,0,dw,dh);drawState.has_viewport=false;glClearColor(0,0,0,1);glClear(GL_COLOR_BUFFER_BIT);
 bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);
#ifdef __ANDROID__
 const GLenum discardDepth=GL_DEPTH_ATTACHMENT;
 glInvalidateFramebuffer(GL_READ_FRAMEBUFFER,1,&discardDepth);
#endif
 glBlitFramebuffer(0,0,s.width,s.height,px,py+ph,px+pw,py,GL_COLOR_BUFFER_BIT,pw==int(s.width)&&ph==int(s.height)?GL_NEAREST:GL_LINEAR);]=]
    "Renderer.cpp Android EGL commit and depth invalidate"
)

file(WRITE "${TH10_STAGE_DIR}/portable/sdl/Renderer.cpp" "${TH10_RENDERER_CPP}")

# ---------------------------------------------------------------------------
# 1b. Patch game/ArchiveCatalog.cpp for optional `<dataDir>/thpatch/` loose-file
#     overlay so thpatch English translations work cleanly without modifying th10.dat.
# ---------------------------------------------------------------------------
file(READ "${TH10_STAGE_DIR}/game/ArchiveCatalog.cpp" TH10_ARCHIVE_CAT_CPP)
th10_patch_replace(TH10_ARCHIVE_CAT_CPP
    "#include \"ArchiveCatalog.hpp\""
    [=[#include "ArchiveCatalog.hpp"
#include <cstdint>
#include <cstring>
#include <vector>
extern "C" std::uint32_t th10_android_thpatch_size(const char* name);
extern "C" bool th10_android_thpatch_read(const char* name, std::uint8_t* out, std::uint32_t capacity);
extern "C" bool th10_android_jdiff_overlay(const char* name);
extern "C" bool th10_android_jdiff_cached(const char* name, std::vector<std::uint8_t>& out);
extern "C" bool th10_android_jdiff_store(const char* name, const std::uint8_t* base, std::uint32_t base_size, std::uint32_t& patched_size);]=]
    "ArchiveCatalog.cpp thpatch externs"
)
th10_patch_replace(TH10_ARCHIVE_CAT_CPP
    "u8* ArchiveCatalog::read(const char* name,u8* output){\n    auto& env=environment;if(auto* archive=find(name))return env.read_archive(*archive,basename(name),output);"
    [=[u8* ArchiveCatalog::read(const char* name,u8* output){
    auto& env=environment;
    if(name){
        const u32 patch_len=th10_android_thpatch_size(name);
        if(patch_len>0&&(output||env.streams)){
            u8* buf=output?output:env.streams->allocate_bytes(patch_len);
            if(buf&&th10_android_thpatch_read(name,buf,patch_len))return buf;
            if(buf&&buf!=output)env.streams->release_bytes(buf);
        }
        {
            std::vector<std::uint8_t> cached;
            if(th10_android_jdiff_cached(name,cached)){
                u8* buf=output?output:(env.streams?env.streams->allocate_bytes(u32(cached.size())):nullptr);
                if(buf){std::memcpy(buf,cached.data(),cached.size());return buf;}
            }else if(th10_android_jdiff_overlay(name)){
                if(auto* archive=find(name)){
                    const u32 base_size=env.archive_size(*archive,basename(name));
                    std::vector<std::uint8_t> tmpv;
                    u8* tmp=env.streams?env.streams->allocate_bytes(base_size):nullptr;
                    const bool heap_tmp=tmp!=nullptr;
                    if(!tmp){tmpv.resize(base_size);tmp=tmpv.data();}
                    if(tmp){
                        u8* raw=env.read_archive(*archive,basename(name),tmp);
                        u32 patched_size=0;
                        const bool ok=raw&&th10_android_jdiff_store(name,raw,base_size,patched_size);
                        if(heap_tmp&&env.streams)env.streams->release_bytes(tmp);
                        if(ok&&th10_android_jdiff_cached(name,cached)){
                            u8* buf=output?output:(env.streams?env.streams->allocate_bytes(patched_size):nullptr);
                            if(buf){std::memcpy(buf,cached.data(),patched_size);return buf;}
                        }
                    }
                }
            }
        }
    }
    if(auto* archive=find(name))return env.read_archive(*archive,basename(name),output);]=]
    "ArchiveCatalog.cpp thpatch read"
)
th10_patch_replace(TH10_ARCHIVE_CAT_CPP
    "u32 ArchiveCatalog::size(const char* name){auto& env=environment;if(auto* archive=find(name))return env.archive_size(*archive,basename(name));"
    [=[u32 ArchiveCatalog::size(const char* name){auto& env=environment;if(name){if(const u32 patch_len=th10_android_thpatch_size(name);patch_len>0)return patch_len;{std::vector<std::uint8_t> cached;if(th10_android_jdiff_cached(name,cached))return u32(cached.size());if(env.streams&&th10_android_jdiff_overlay(name)){if(auto* archive=find(name)){const u32 base_size=env.archive_size(*archive,basename(name));if(u8* tmp=env.streams->allocate_bytes(base_size)){u8* buf=env.read_archive(*archive,basename(name),tmp);u32 patched_size=0;const bool ok=buf&&th10_android_jdiff_store(name,buf,base_size,patched_size);env.streams->release_bytes(tmp);if(ok)return patched_size;}}}}}if(auto* archive=find(name))return env.archive_size(*archive,basename(name));]=]
    "ArchiveCatalog.cpp thpatch size"
)
file(WRITE "${TH10_STAGE_DIR}/game/ArchiveCatalog.cpp" "${TH10_ARCHIVE_CAT_CPP}")

# ---------------------------------------------------------------------------
# 2. Patch src/FontHost.cpp for Android system font fallbacks and safe failure
# ---------------------------------------------------------------------------
file(READ "${TH10_STAGE_DIR}/src/FontHost.cpp" TH10_FONT_HOST_CPP)

th10_patch_replace(TH10_FONT_HOST_CPP
    [=[#else
    if(!faces[0])for(const char* c:{"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc","/usr/share/fonts/opentype/noto/NotoSerifCJK-Regular.ttc"})if(th10::host::exists(c)&&(faces[0]=open_file(c)))break;
#endif]=]
    [=[#elif defined(__ANDROID__)
    if(!faces[0])for(const char* c:{"/system/fonts/NotoSansCJK-Regular.ttc","/system/fonts/NotoSerifCJK-Regular.ttc","/system/fonts/DroidSansFallback.ttf","/system/fonts/Roboto-Regular.ttf"})if(th10::host::exists(c)&&(faces[0]=open_file(c)))break;
#else
    if(!faces[0])for(const char* c:{"/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc","/usr/share/fonts/opentype/noto/NotoSerifCJK-Regular.ttc"})if(th10::host::exists(c)&&(faces[0]=open_file(c)))break;
#endif]=]
    "FontHost.cpp Android fallback fonts"
)

th10_patch_replace(TH10_FONT_HOST_CPP
    "if(!initialize())std::abort();"
    "initialize();"
    "FontHost.cpp non-fatal font init"
)

file(WRITE "${TH10_STAGE_DIR}/src/FontHost.cpp" "${TH10_FONT_HOST_CPP}")

# ---------------------------------------------------------------------------
# 3. Patch staged game/StageHints.cpp for Android NDK libc++ compatibility
#    (libc++ on Android minSdk 26 omits floating-point std::from_chars).
# ---------------------------------------------------------------------------
set(TH10_STAGE_HINTS "${TH10_STAGE_DIR}/game/StageHints.cpp")
file(READ "${TH10_STAGE_HINTS}" TH10_STAGE_HINTS_CPP)

th10_patch_replace(
    TH10_STAGE_HINTS_CPP
    "#include <charconv>"
    "#include <cstdlib>"
    "StageHints.cpp: include cstdlib for Android strtod fallback"
)

th10_patch_replace(
    TH10_STAGE_HINTS_CPP
    "static double decimal(const char* text) noexcept {while(whitespace(*text))++text;if(*text=='+')++text;double value=0;std::from_chars(text,text+std::strlen(text),value);return value;}"
    "static double decimal(const char* text) noexcept {while(whitespace(*text))++text;if(*text=='+')++text;char* end=nullptr;const double value=std::strtod(text,&end);return end==text?0.0:value;}"
    "StageHints.cpp: use std::strtod instead of libc++ unavailable floating-point std::from_chars"
)

file(WRITE "${TH10_STAGE_HINTS}" "${TH10_STAGE_HINTS_CPP}")

# ---------------------------------------------------------------------------
# 4. Build libth10.so from patched upstream sources + Android host adapters
# ---------------------------------------------------------------------------
file(GLOB TH10_GAME_SOURCES
    "${TH10_STAGE_DIR}/game/*.cpp"
    "${TH10_STAGE_DIR}/platform/*.cpp"
)
list(REMOVE_ITEM TH10_GAME_SOURCES
    "${TH10_STAGE_DIR}/game/LegacyBridge.cpp"
    "${TH10_STAGE_DIR}/game/LegacyCallbacks.cpp"
    "${TH10_STAGE_DIR}/game/Exports.cpp"
    "${TH10_STAGE_DIR}/game/Freestanding.cpp"
)

set(TH10_HOST_SOURCES
    "${TH10_STAGE_DIR}/src/AudioHost.cpp"
    "${TH10_STAGE_DIR}/src/FileHost.cpp"
    "${TH10_STAGE_DIR}/src/FontHost.cpp"
    "${TH10_STAGE_DIR}/src/GraphicsHost.cpp"
    "${TH10_STAGE_DIR}/src/TimeHost.cpp"
    "${TH10_STAGE_DIR}/portable/sdl/Renderer.cpp"
    "${TH10_STAGE_DIR}/rebuild/third_party/softfloat.c"
    "${CMAKE_CURRENT_SOURCE_DIR}/th10_android_platform.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th10_android_main.cpp"
)

set_source_files_properties("${TH10_STAGE_DIR}/rebuild/third_party/softfloat.c"
    PROPERTIES COMPILE_DEFINITIONS "SOFTFLOAT_FAST_INT64;INLINE_LEVEL=5"
)

add_library(th10 SHARED
    ${TH10_GAME_SOURCES}
    ${TH10_HOST_SOURCES}
)

target_include_directories(th10 PRIVATE
    "${TH10_STAGE_DIR}/src"
    "${TH10_STAGE_DIR}/portable/sdl"
    "${TH10_STAGE_DIR}"
    "${TH06_SDL2_ROOT}/include"
)

# Preserve saekaze/th10-switch's exact codegen contract: -ffp-contract=off is
# load-bearing on AArch64 for bit-exact float/replay determinism.
target_compile_options(th10 PRIVATE
    -O2
    -ffp-contract=off
    -fno-strict-aliasing
    $<$<COMPILE_LANGUAGE:CXX>:-fno-exceptions -fno-rtti>
    -Wno-attributes
    -Wno-misleading-indentation
    -Wno-parentheses
    -Wno-unused-parameter
    -Wno-unused-variable
    -Wno-sign-compare
)

target_compile_definitions(th10 PRIVATE
    TH_NATIVE_PLATFORM=1
    TH_SDL3=1
)

target_link_libraries(th10 PRIVATE
    SDL2::SDL2
    Freetype::Freetype
    GLESv3
    EGL
    android
    log
    m
)

target_link_options(th10 PRIVATE -Wl,-z,max-page-size=16384)
