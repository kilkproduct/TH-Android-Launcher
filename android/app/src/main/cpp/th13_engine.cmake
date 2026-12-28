# Native Android C++17 build of Touhou 13: Ten Desires (v1.00c) -> libth13.so
#
# Reuses Ritosa2333/eagler-touhou/ports/th13 (MIT License — AgentMystia &
# YomotsuHisami) from the pinned sparse checkout `eagler-upstream`, linked
# against the shared SDL3, SDL3_ttf, and GLES3 stack already built by
# th07_engine.cmake. All Android patches are staged into the CMake binary tree
# so upstream stays clean.
#
# Isolated into its own Android process (`:th13`) via `Th13GameActivity`.

set(TH13_EAGLER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/eagler-upstream")
set(TH13_UPSTREAM_DIR "${TH13_EAGLER_DIR}/ports/th13")
if(NOT EXISTS "${TH13_UPSTREAM_DIR}/web/cpp/sdl/Application.cpp")
    message(FATAL_ERROR
        "TH13 upstream sources missing at ${TH13_UPSTREAM_DIR}. "
        "Run: scripts/fetch-eagler-upstream.sh")
endif()

set(TH13_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th13_patched")
set(TH13_STAGE_GAME_DIR "${TH13_STAGE_DIR}/web/cpp/game")
set(TH13_STAGE_SDL_DIR "${TH13_STAGE_DIR}/web/cpp/sdl")
set(TH13_STAGE_PORTABLE_DIR "${TH13_STAGE_DIR}/portable/sdl")
set(TH13_STAGE_INPUT_DIR "${TH13_STAGE_DIR}/portable/input")

file(REMOVE_RECURSE "${TH13_STAGE_DIR}")
file(MAKE_DIRECTORY
    "${TH13_STAGE_GAME_DIR}"
    "${TH13_STAGE_SDL_DIR}"
    "${TH13_STAGE_PORTABLE_DIR}"
    "${TH13_STAGE_INPUT_DIR}"
)

file(COPY "${TH13_UPSTREAM_DIR}/web/cpp/game/" DESTINATION "${TH13_STAGE_GAME_DIR}")
file(COPY "${TH13_UPSTREAM_DIR}/web/cpp/sdl/" DESTINATION "${TH13_STAGE_SDL_DIR}")
file(COPY "${TH13_UPSTREAM_DIR}/portable/sdl/" DESTINATION "${TH13_STAGE_PORTABLE_DIR}")
file(COPY "${TH13_UPSTREAM_DIR}/portable/input/" DESTINATION "${TH13_STAGE_INPUT_DIR}")

function(th13_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "th13_engine.cmake: patch anchor not found (${LABEL})")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# 1. Patch portable/sdl/Renderer.cpp for native Android SDL3 + GLES3 + EGL.
file(READ "${TH13_STAGE_PORTABLE_DIR}/Renderer.cpp" TH13_RENDERER_CPP)
th13_patch_replace(TH13_RENDERER_CPP
    "#include <emscripten.h>"
    [=[#ifdef __EMSCRIPTEN__
#include <emscripten.h>
#endif
#include <EGL/egl.h>
#include <cstdint>]=]
    "Renderer.cpp emscripten include"
)
th13_patch_replace(TH13_RENDERER_CPP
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
th13_patch_replace(TH13_RENDERER_CPP
    [=[ window=SDL_CreateWindow(version==8?"Touhou 08":"Touhou 10",640,480,SDL_WINDOW_OPENGL);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowSize(window,640,480);]=]
    [=[ SDL_SetHint(SDL_HINT_ORIENTATIONS,"LandscapeLeft LandscapeRight");
 window=SDL_CreateWindow("Touhou 13",640,480,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);if(!window){failure=SDL_GetError();return false;}
 SDL_SetWindowFullscreen(window,true);
 SDL_ShowWindow(window);
 SDL_SyncWindow(window);]=]
    "Renderer.cpp fullscreen landscape window"
)
th13_patch_replace(TH13_RENDERER_CPP
    [=[#ifdef __EMSCRIPTEN__
 // Replace the backing store for each submitted batch.]=]
    [=[#if defined(__EMSCRIPTEN__) || defined(__ANDROID__)
 // Replace the backing store for each submitted batch.]=]
    "Renderer.cpp mobile per-batch buffer replacement"
)
th13_patch_replace(TH13_RENDERER_CPP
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
th13_patch_replace(TH13_RENDERER_CPP
    "reinterpret_cast<void*>(base)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base))"
    "Renderer.cpp base cast"
)
th13_patch_replace(TH13_RENDERER_CPP
    "reinterpret_cast<void*>(base+offset)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+offset))"
    "Renderer.cpp base+offset cast"
)
th13_patch_replace(TH13_RENDERER_CPP
    "reinterpret_cast<void*>(base+d.layout.uv)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(base+d.layout.uv))"
    "Renderer.cpp base+uv cast"
)
th13_patch_replace(TH13_RENDERER_CPP
    "reinterpret_cast<void*>(b+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+i*16))"
    "Renderer.cpp instance matrix cast"
)
th13_patch_replace(TH13_RENDERER_CPP
    "reinterpret_cast<void*>(b+64)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+64))"
    "Renderer.cpp instance color cast"
)
th13_patch_replace(TH13_RENDERER_CPP
    "reinterpret_cast<void*>(b+68+i*16)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b+68+i*16))"
    "Renderer.cpp instance extra cast"
)
th13_patch_replace(TH13_RENDERER_CPP
    "reinterpret_cast<void*>(b)"
    "reinterpret_cast<void*>(static_cast<std::uintptr_t>(b))"
    "Renderer.cpp index offset cast"
)
th13_patch_replace(TH13_RENDERER_CPP
    [=[bool Renderer::commit(bool repeat){u32 id=pending;if(!id){if(!repeat||!presented||!surfaces.count(presented))return false;id=presented;}auto s=resolve(owner,id);auto& g=surface(id);pending=0;presented=id;bind_framebuffer(GL_READ_FRAMEBUFFER,g.framebuffer);bind_framebuffer(GL_DRAW_FRAMEBUFFER,0);glDisable(GL_SCISSOR_TEST);int width=640,height=480;SDL_GetWindowSizeInPixels(window,&width,&height);glBlitFramebuffer(0,0,s.width*s.renderScale,s.height*s.renderScale,0,flip_present_y?0:height,width,flip_present_y?height:0,GL_COLOR_BUFFER_BIT,GL_NEAREST);SDL_GL_SwapWindow(window);stats.presentations++;return true;}]=]
    [=[bool Renderer::commit(bool repeat){
 u32 id=pending;if(!id){if(!repeat||!presented||!surfaces.count(presented))return false;id=presented;}
 auto s=resolve(owner,id);auto& g=surface(id);pending=0;presented=id;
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
 if((dw<=0||dh<=0)&&window){SDL_GetWindowSizeInPixels(window,&dw,&dh);}
 if(dw<=0||dh<=0){dw=640;dh=480;}
 glClearColor(0.f,0.f,0.f,1.f);
 glClear(GL_COLOR_BUFFER_BIT);
 const i32 sw=i32((s.width?s.width:640)*s.renderScale),sh=i32((s.height?s.height:480)*s.renderScale);
 i32 dstW=dw,dstH=dh;
 if(std::int64_t(dw)*std::int64_t(sh)>std::int64_t(dh)*std::int64_t(sw)){
  dstW=i32((std::int64_t(dh)*std::int64_t(sw))/std::int64_t(sh));
 }else{
  dstH=i32((std::int64_t(dw)*std::int64_t(sh))/std::int64_t(sw));
 }
 const i32 x0=(dw-dstW)/2,y0=(dh-dstH)/2;
 const i32 dy0=flip_present_y?y0:(y0+dstH);
 const i32 dy1=flip_present_y?(y0+dstH):y0;
 glBlitFramebuffer(0,0,sw,sh,x0,dy0,x0+dstW,dy1,GL_COLOR_BUFFER_BIT,GL_LINEAR);
 SDL_GL_SwapWindow(window);
 stats.presentations++;
 return true;
}]=]
    "Renderer.cpp aspect-preserving fullscreen EGL commit"
)
th13_patch_replace(TH13_RENDERER_CPP
    [=[__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}]=]
    [=[#ifdef __EMSCRIPTEN__
__attribute__((export_name("sdl_canvas"))) void sdl_canvas(const char* selector){SDL_SetHint(SDL_HINT_EMSCRIPTEN_CANVAS_SELECTOR,selector);}
__attribute__((export_name("sdl_pump"))) void sdl_pump(){SDL_Event event;while(SDL_PollEvent(&event)){};}
#endif]=]
    "Renderer.cpp emscripten exports"
)
file(WRITE "${TH13_STAGE_PORTABLE_DIR}/Renderer.cpp" "${TH13_RENDERER_CPP}")

# 2. Patch GraphicsDevice.cpp: remove Emscripten keyboard hint and fixed 640x480 resize.
file(READ "${TH13_STAGE_SDL_DIR}/GraphicsDevice.cpp" TH13_GFX_CPP)
th13_patch_replace(TH13_GFX_CPP
    "SDL_SetHint(SDL_HINT_EMSCRIPTEN_KEYBOARD_ELEMENT, \"#canvas\");"
    "/* Android native SDL3 window */"
    "GraphicsDevice.cpp keyboard hint"
)
th13_patch_replace(TH13_GFX_CPP
    "SDL_SetWindowSize(SDL_GL_GetCurrentWindow(), 640 * render_scale, 480 * render_scale);"
    "/* Preserve Android fullscreen surface */"
    "GraphicsDevice.cpp window resize"
)
file(WRITE "${TH13_STAGE_SDL_DIR}/GraphicsDevice.cpp" "${TH13_GFX_CPP}")

# 3. Patch Application.cpp: stream assets directly from th13.dat (+ thpatch overlay).
file(READ "${TH13_STAGE_SDL_DIR}/Application.cpp" TH13_APP_CPP)
th13_patch_replace(TH13_APP_CPP
    "#include <cstring>"
    "#include <cstring>\nextern \"C\" bool th13_android_read_asset(const char* base, std::vector<std::uint8_t>& out);"
    "Application.cpp asset hook decl"
)
th13_patch_replace(TH13_APP_CPP
    [=[    data = static_cast<u8*>(SDL_LoadFile(("/assets/" + base).c_str(), &size));
    if (!data) return required ? fail("Missing game asset: " + base) : false;
    bytes.assign(data, data + size);
    SDL_free(data);]=]
    [=[    (void)size; (void)data;
    if (!th13_android_read_asset(base.c_str(), bytes))
        return required ? fail("Missing game asset: " + base) : false;]=]
    "Application.cpp th13.dat asset loader"
)
# Bound the memoization cache: upstream never evicts, so every small file
# ever read (scripts, configs, message files) stays resident all session.
# The cache is pure memoization (read() returns copies), so clearing it is
# always safe; evicted entries are simply re-read on their next request.
th13_patch_replace(TH13_APP_CPP
    [=[            if (bytes.size() <= 1024 * 1024 && base.size() >= 4 && base.substr(base.size() - 4) != ".wav" &&
                base.substr(base.size() - 4) != ".anm")
                resource_cache.emplace(base, bytes);]=]
    [=[            if (resource_cache.size() > 256) resource_cache.clear();
            if (bytes.size() <= 1024 * 1024 && base.size() >= 4 && base.substr(base.size() - 4) != ".wav" &&
                base.substr(base.size() - 4) != ".anm")
                resource_cache.emplace(base, bytes);]=]
    "Application.cpp bound resource cache (language path)"
)
th13_patch_replace(TH13_APP_CPP
    [=[    if (bytes.size() <= 1024 * 1024 && base.size() >= 4 && base.substr(base.size() - 4) != ".wav" &&
        base.substr(base.size() - 4) != ".anm")
        resource_cache.emplace(base, bytes);]=]
    [=[    if (resource_cache.size() > 256) resource_cache.clear();
    if (bytes.size() <= 1024 * 1024 && base.size() >= 4 && base.substr(base.size() - 4) != ".wav" &&
        base.substr(base.size() - 4) != ".anm")
        resource_cache.emplace(base, bytes);]=]
    "Application.cpp bound resource cache (archive path)"
)
file(WRITE "${TH13_STAGE_SDL_DIR}/Application.cpp" "${TH13_APP_CPP}")

# 4. Patch ApplicationGame.cpp: save replays under <saveDir>/replay/th13_NN.rpy with overwrite.
file(READ "${TH13_STAGE_SDL_DIR}/ApplicationGame.cpp" TH13_APPGAME_CPP)
th13_patch_replace(TH13_APPGAME_CPP
    [=[    char filename[32]; std::snprintf(filename,sizeof filename,"th13_%02d.rpy",slot);
    FILE* file = std::fopen(filename, "wbx");]=]
    [=[    extern std::string th13_android_replay_path(int slot);
    const std::string rpath = th13_android_replay_path(slot);
    FILE* file = std::fopen(rpath.c_str(), "wb");]=]
    "ApplicationGame.cpp replay save path"
)
file(WRITE "${TH13_STAGE_SDL_DIR}/ApplicationGame.cpp" "${TH13_APPGAME_CPP}")

# 5. Patch AudioDevice.cpp: load SE WAVs + thbgm.fmt from th13.dat and stream
#    unmodified retail raw 16-bit stereo PCM directly from <dataDir>/thbgm.dat
#    (falling back to thbgm.ogg or silent mode if absent).
file(READ "${TH13_STAGE_SDL_DIR}/AudioDevice.cpp" TH13_AUDIO_CPP)
th13_patch_replace(TH13_AUDIO_CPP
    "#include <vector>"
    [=[#include <vector>
#include <sys/types.h>
extern "C" bool th13_android_read_asset(const char* base, std::vector<std::uint8_t>& out);
extern std::string th13_android_bgm_path();
extern std::string th13_android_ogg_path();]=]
    "AudioDevice.cpp Android asset/bgm hooks"
)
th13_patch_replace(TH13_AUDIO_CPP
    "    stb_vorbis* music = nullptr;"
    [=[    stb_vorbis* music = nullptr;
    std::FILE* pcm_music = nullptr;
    u64 pcm_file_size = 0;]=]
    "AudioDevice.cpp raw PCM handle"
)
th13_patch_replace(TH13_AUDIO_CPP
    "        if (music) stb_vorbis_close(music);"
    [=[        if (music) stb_vorbis_close(music);
        if (pcm_music) std::fclose(pcm_music);]=]
    "AudioDevice.cpp close raw PCM handle"
)
th13_patch_replace(TH13_AUDIO_CPP
    [=[    bool seek(u32 frame) {
        const auto* t = layout.track(track);
        if (!music || !t || frame >= t->frames()) return false;
        // The installed thbgm.dat is one OGG stream over the original virtual
        // PCM archive (including its 16-byte header). Offsets remain byte units.
        if (!stb_vorbis_seek(music, t->offset / 4 + frame)) return false;
        music_cursor = frame; music_buffer_size = music_buffer_at = 0;
        music_fraction = 0; held_music = {}; return true;
    }]=]
    [=[    bool seek(u32 frame) {
        const auto* t = layout.track(track);
        if ((!music && !pcm_music) || !t || frame >= t->frames()) return false;
        if (pcm_music) {
            const u64 byte_pos = u64(t->offset) + u64(frame) * 4u;
            if (byte_pos >= pcm_file_size || ::fseeko(pcm_music, static_cast<off_t>(byte_pos), SEEK_SET) != 0)
                return false;
        } else {
            if (!stb_vorbis_seek(music, t->offset / 4 + frame)) return false;
        }
        music_cursor = frame; music_buffer_size = music_buffer_at = 0;
        music_fraction = 0; held_music = {}; return true;
    }
    bool open_music_pcm(const std::vector<u8>& fmt_bytes, const std::string& dat_path,
                        std::string& why) {
        if (!layout.open(fmt_bytes.data(), u32(fmt_bytes.size()))) {
            why = layout.error.empty() ? "Invalid thbgm.fmt" : layout.error;
            return false;
        }
        pcm_music = std::fopen(dat_path.c_str(), "rb");
        if (!pcm_music) {
            why = "Unable to open TH13 thbgm.dat";
            return false;
        }
        if (::fseeko(pcm_music, 0, SEEK_END) != 0) { std::fclose(pcm_music); pcm_music = nullptr; return false; }
        const off_t sz = ::ftello(pcm_music);
        if (sz <= 16 || ::fseeko(pcm_music, 0, SEEK_SET) != 0) { std::fclose(pcm_music); pcm_music = nullptr; return false; }
        pcm_file_size = u64(sz);
        decoded_frames = u32((pcm_file_size - 16u) / 4u);
        return true;
    }]=]
    "AudioDevice.cpp PCM seek and open"
)
th13_patch_replace(TH13_AUDIO_CPP
    [=[    bool music_sample(float& l, float& r) {
        auto* t = layout.track(track);
        if (!t || !music) return false;
        if (music_cursor >= t->frames()) {
            if (!seek(t->loop_frame())) return false;
            ++stats.music_loops;
        }
        if (music_buffer_at == music_buffer_size) {
            const u32 want = std::min(2048u, t->frames() - music_cursor);
            const int read = stb_vorbis_get_samples_float_interleaved(music, 2,
                music_buffer.data(), int(want * 2));
            if (read != int(want)) return false;
            music_buffer_at = 0; music_buffer_size = u32(read);
        }
        l = music_buffer[size_t(music_buffer_at) * 2];
        r = music_buffer[size_t(music_buffer_at) * 2 + 1];
        ++music_buffer_at; ++music_cursor; return true;
    }]=]
    [=[    bool music_sample(float& l, float& r) {
        auto* t = layout.track(track);
        if (!t || (!music && !pcm_music)) return false;
        if (music_cursor >= t->frames()) {
            if (!seek(t->loop_frame())) return false;
            ++stats.music_loops;
        }
        if (music_buffer_at == music_buffer_size) {
            const u32 want = std::min(2048u, t->frames() - music_cursor);
            if (pcm_music) {
                std::array<i16, 4096> raw{};
                const size_t got = std::fread(raw.data(), 4u, want, pcm_music);
                if (got == 0) return false;
                for (size_t i = 0; i < got * 2u; ++i) {
                    music_buffer[i] = float(raw[i]) * (1.0f / 32768.0f);
                }
                music_buffer_at = 0; music_buffer_size = u32(got);
            } else {
                const int read = stb_vorbis_get_samples_float_interleaved(music, 2,
                    music_buffer.data(), int(want * 2));
                if (read != int(want)) return false;
                music_buffer_at = 0; music_buffer_size = u32(read);
            }
        }
        l = music_buffer[size_t(music_buffer_at) * 2];
        r = music_buffer[size_t(music_buffer_at) * 2 + 1];
        ++music_buffer_at; ++music_cursor; return true;
    }]=]
    "AudioDevice.cpp PCM sample streaming"
)
th13_patch_replace(TH13_AUDIO_CPP
    [=[    for (u32 n = 0; n < sound_samples.size(); ++n) {
        const std::string path = std::string("/assets/") + sound_samples[n];
        if (!read_file(path, bytes) || !a.decode_wave(bytes, a.samples[n])) {
            error = "Missing or invalid original TH13 sound: " + path; return false;
        }
    }
    if (auto* soundtrack = std::fopen("/assets/thbgm.ogg", "rb")) {
        std::fclose(soundtrack);
        if (!a.open_music("/assets/thbgm.fmt", "/assets/thbgm.ogg", error)) return false;
    } else {
        a.soundtrack_absent = true;
    }]=]
    [=[    for (u32 n = 0; n < sound_samples.size(); ++n) {
        if (!th13_android_read_asset(sound_samples[n], bytes) || !a.decode_wave(bytes, a.samples[n])) {
            error = std::string("Missing or invalid TH13 sound: ") + sound_samples[n]; return false;
        }
    }
    std::vector<u8> fmt_bytes;
    const std::string dat_path = th13_android_bgm_path();
    const std::string ogg_path = th13_android_ogg_path();
    if (th13_android_read_asset("thbgm.fmt", fmt_bytes)) {
        if (!dat_path.empty()) {
            if (!a.open_music_pcm(fmt_bytes, dat_path, error)) {
                error.clear();
                a.soundtrack_absent = true;
            }
        } else if (!ogg_path.empty()) {
            if (!a.layout.open(fmt_bytes.data(), u32(fmt_bytes.size()))) {
                a.soundtrack_absent = true;
            } else {
                int dec_err = 0;
                a.music = stb_vorbis_open_filename(ogg_path.c_str(), &dec_err, nullptr);
                if (!a.music) a.soundtrack_absent = true;
                else a.decoded_frames = stb_vorbis_stream_length_in_samples(a.music);
            }
        } else {
            a.soundtrack_absent = true;
        }
    } else {
        a.soundtrack_absent = true;
    }]=]
    "AudioDevice.cpp Android SE & thbgm.dat init"
)
file(WRITE "${TH13_STAGE_SDL_DIR}/AudioDevice.cpp" "${TH13_AUDIO_CPP}")

# 6. Stage eagler/text/RuntimeFontRaster.hpp with TH_FONT_PATH / TH_FONT_FALLBACK_PATH
#    env overrides so FontDevice loads user msgothic.ttc, bundled M PLUS 1p, or
#    Android system CJK fonts cleanly without altering initialize() semantics.
file(MAKE_DIRECTORY "${TH13_STAGE_DIR}/include/eagler/text")
file(READ "${TH13_EAGLER_DIR}/common/include/eagler/text/RuntimeFontRaster.hpp" TH13_FONTRASTER_HPP)
th13_patch_replace(TH13_FONTRASTER_HPP
    "#include <cstring>"
    "#include <cstdlib>\n#include <cstring>"
    "RuntimeFontRaster.hpp cstdlib include"
)
th13_patch_replace(TH13_FONTRASTER_HPP
    "        if(initialized)return true;if(!primary||!fallback||faces.empty())return false;\n        primaryPath=primary;fallbackPath=fallback;"
    [=[        if(initialized)return true;if(!primary||!fallback||faces.empty())return false;
        if(std::strcmp(primary,"/msgothic.ttc")==0){if(const char* e=std::getenv("TH_FONT_PATH");e&&*e)primary=e;}
        if(std::strcmp(fallback,"/unifont.otf")==0){if(const char* e=std::getenv("TH_FONT_FALLBACK_PATH");e&&*e)fallback=e;}
        primaryPath=primary;fallbackPath=fallback;]=]
    "RuntimeFontRaster.hpp TH_FONT_PATH override"
)
file(WRITE "${TH13_STAGE_DIR}/include/eagler/text/RuntimeFontRaster.hpp" "${TH13_FONTRASTER_HPP}")

# Collect staged C++17 game & SDL sources (excluding BrowserRuntime.cpp).
file(GLOB TH13_GAME_SOURCES CONFIGURE_DEPENDS "${TH13_STAGE_GAME_DIR}/*.cpp")
file(GLOB TH13_SDL_SOURCES CONFIGURE_DEPENDS "${TH13_STAGE_SDL_DIR}/*.cpp")
list(REMOVE_ITEM TH13_SDL_SOURCES "${TH13_STAGE_SDL_DIR}/BrowserRuntime.cpp")

add_library(th13 SHARED
    ${TH13_GAME_SOURCES}
    ${TH13_SDL_SOURCES}
    "${TH13_STAGE_PORTABLE_DIR}/Renderer.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/tha1_archive.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th13_android_main.cpp"
)

target_include_directories(th13 PRIVATE
    "${TH13_STAGE_DIR}/include"
    "${TH13_STAGE_DIR}/web/cpp"
    "${TH13_STAGE_SDL_DIR}"
    "${TH13_STAGE_GAME_DIR}"
    "${TH13_STAGE_PORTABLE_DIR}"
    "${TH13_STAGE_INPUT_DIR}"
    "${TH13_EAGLER_DIR}/common/include"
    "${CMAKE_CURRENT_SOURCE_DIR}"
)

target_compile_features(th13 PRIVATE cxx_std_17)
target_compile_definitions(th13 PRIVATE
    TH_SDL3=1
    TH_NATIVE_PLATFORM=1
)
target_compile_options(th13 PRIVATE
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

target_link_options(th13 PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)
target_link_libraries(th13 PRIVATE
    SDL3::SDL3
    SDL3_ttf::SDL3_ttf
    GLESv3
    EGL
    log
    android
    m
)
