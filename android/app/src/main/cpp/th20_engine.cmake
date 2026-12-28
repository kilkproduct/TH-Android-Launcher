# Native Android ARM64 build of Touhou 20: Fossilized Wonders (v1.00a)
# -> libth20.so
#
# Reuses saekaze/th20-switch (CC0-1.0 native wasm2c host) + pinned patched
# Ritosa2333/eagler-touhou ports/th20 (MIT, compiled to C via wasm2c into
# `th20-upstream/generated/`) + libdeflate 1.22 (MIT) + stb_image (MIT/PD)
# from `android/app/src/main/cpp/th20-upstream/`.
#
# Isolated into its own Android process (`:th20`) via `Th20GameActivity` using
# the shared SDL2 (`org.libsdl.app.sdl2`) and FreeType targets.

set(TH20_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th20-upstream")
set(TH20_GEN_DIR "${TH20_UPSTREAM_DIR}/generated")
set(TH20_LIBDEFLATE_DIR "${TH20_UPSTREAM_DIR}/third_party/libdeflate")

if(NOT EXISTS "${TH20_GEN_DIR}/th20.h" OR NOT EXISTS "${TH20_LIBDEFLATE_DIR}/libdeflate.h")
    message(FATAL_ERROR
        "TH20 generated wasm2c sources or libdeflate missing at ${TH20_UPSTREAM_DIR}. "
        "Run FETCH_TH20=1 bash scripts/fetch-eagler-upstream.sh before configuring CMake.")
endif()

if(NOT TARGET SDL2::SDL2)
    message(FATAL_ERROR "SDL2::SDL2 target must be defined before including th20_engine.cmake")
endif()
if(NOT TARGET Freetype::Freetype)
    message(FATAL_ERROR "Freetype::Freetype target must be defined before including th20_engine.cmake")
endif()

set(TH20_PATCHED_DIR "${CMAKE_CURRENT_BINARY_DIR}/th20_patched")
file(REMOVE_RECURSE "${TH20_PATCHED_DIR}")
file(MAKE_DIRECTORY
    "${TH20_PATCHED_DIR}/include/SDL2"
    "${TH20_PATCHED_DIR}/native"
    "${TH20_PATCHED_DIR}/generated"
)

# Bridge `#include <SDL2/SDL.h>` and `#include <SDL2/SDL_timer.h>` onto our SDL2::SDL2 target.
file(WRITE "${TH20_PATCHED_DIR}/include/SDL2/SDL.h" "#pragma once\n#include <SDL.h>\n")
file(WRITE "${TH20_PATCHED_DIR}/include/SDL2/SDL_timer.h" "#pragma once\n#include <SDL_timer.h>\n")

# Stage generated headers so we can ensure strict C++17 Clang compatibility
# for wasm-rt.h's const null funcref definition without touching upstream.
# All generated headers (th20.h, wasm-rt.h, wasm-rt-impl.h, wasm-rt-exceptions.h)
# must be copied together so `#include "wasm-rt.h"` from `th20.h` resolves to
# the patched copy rather than the unpatched sibling in `${TH20_GEN_DIR}`.
file(GLOB TH20_GEN_HEADERS CONFIGURE_DEPENDS "${TH20_GEN_DIR}/*.h")
file(COPY ${TH20_GEN_HEADERS} DESTINATION "${TH20_PATCHED_DIR}/generated")
file(READ "${TH20_PATCHED_DIR}/generated/wasm-rt.h" TH20_WASM_RT_H)
string(REPLACE
    "static const wasm_rt_funcref_t wasm_rt_funcref_null_value;"
    "static const wasm_rt_funcref_t wasm_rt_funcref_null_value = {0};"
    TH20_WASM_RT_H "${TH20_WASM_RT_H}"
)
file(WRITE "${TH20_PATCHED_DIR}/generated/wasm-rt.h" "${TH20_WASM_RT_H}")

# Stage all native host sources so every translation unit sees the patched
# Host.hpp and GlImports.hpp in the same directory.
file(COPY "${TH20_UPSTREAM_DIR}/native/" DESTINATION "${TH20_PATCHED_DIR}/native")

function(th20_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "th20_engine.cmake: patch anchor not found (${LABEL})")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# 1. Patch Host.hpp: disable Linux PC sampler on Android, expose audio suspend hook.
file(READ "${TH20_PATCHED_DIR}/native/Host.hpp" TH20_HOST_HPP)
th20_patch_replace(TH20_HOST_HPP
    "#ifndef __SWITCH__\nnamespace sampler { void start(); void frame(std::uint32_t number); }   // Sampler.cpp (desktop profiling)\n#endif"
    "#if !defined(__SWITCH__) && !defined(__ANDROID__)\nnamespace sampler { void start(); void frame(std::uint32_t number); }   // Sampler.cpp (desktop profiling)\n#endif"
    "Host.hpp disable desktop sampler on Android"
)
th20_patch_replace(TH20_HOST_HPP
    "void push_finger(int type, std::uint64_t finger, float x, float y, float dx, float dy);"
    "void push_finger(int type, std::uint64_t finger, float x, float y, float dx, float dy);\nvoid set_audio_suspended(bool paused);"
    "Host.hpp audio suspend hook"
)
file(WRITE "${TH20_PATCHED_DIR}/native/Host.hpp" "${TH20_HOST_HPP}")

# 2. Patch GlImports.hpp & GlProfile.cpp: use inline no-op glprof stubs on Android (no desktop <GL/gl.h>).
file(READ "${TH20_PATCHED_DIR}/native/GlImports.hpp" TH20_GL_HPP)
th20_patch_replace(TH20_GL_HPP
    "#ifdef __SWITCH__\ninline void start() {}"
    "#if defined(__SWITCH__) || defined(__ANDROID__)\ninline void start() {}"
    "GlImports.hpp Android inline glprof stubs"
)
file(WRITE "${TH20_PATCHED_DIR}/native/GlImports.hpp" "${TH20_GL_HPP}")

file(READ "${TH20_PATCHED_DIR}/native/GlProfile.cpp" TH20_GLPROF_CPP)
th20_patch_replace(TH20_GLPROF_CPP
    "#ifndef __SWITCH__"
    "#if !defined(__SWITCH__) && !defined(__ANDROID__)"
    "GlProfile.cpp disable desktop GL profiler on Android"
)
file(WRITE "${TH20_PATCHED_DIR}/native/GlProfile.cpp" "${TH20_GLPROF_CPP}")

# 3. Patch Sampler.cpp: disable Linux ucontext/SIGPROF sampler on Android.
file(READ "${TH20_PATCHED_DIR}/native/Sampler.cpp" TH20_SAMPLER_CPP)
th20_patch_replace(TH20_SAMPLER_CPP
    "#ifndef __SWITCH__"
    "#if !defined(__SWITCH__) && !defined(__ANDROID__)"
    "Sampler.cpp disable Linux sampler on Android"
)
file(WRITE "${TH20_PATCHED_DIR}/native/Sampler.cpp" "${TH20_SAMPLER_CPP}")

# 4. Patch FontHost.cpp: resolve Cp932.hpp via include path (staged out-of-tree).
file(READ "${TH20_PATCHED_DIR}/native/FontHost.cpp" TH20_FONTHOST_CPP)
th20_patch_replace(TH20_FONTHOST_CPP
    "#include \"../upstream/ports/th20/web/cpp/platform/Cp932.hpp\""
    "#include \"Cp932.hpp\""
    "FontHost.cpp Cp932.hpp include path"
)
file(WRITE "${TH20_PATCHED_DIR}/native/FontHost.cpp" "${TH20_FONTHOST_CPP}")

# 5. Patch Images.cpp: use PngFast (libdeflate) + stb_image fallback without libpng.
file(READ "${TH20_PATCHED_DIR}/native/Images.cpp" TH20_IMAGES_CPP)
th20_patch_replace(TH20_IMAGES_CPP
    "#include <png.h>\n"
    "// Android uses PngFast (libdeflate) + stb_image fallback without libpng.\n"
    "Images.cpp remove png.h"
)
th20_patch_replace(TH20_IMAGES_CPP
[=[struct Reader { const std::uint8_t* data; std::size_t size, at; };
void read_bytes(png_structp png, png_bytep out, png_size_t n) {
    auto* r = static_cast<Reader*>(png_get_io_ptr(png));
    if (r->at + n > r->size) png_error(png, "truncated");
    std::memcpy(out, r->data + r->at, n); r->at += n;
}

bool decode_png(const std::uint8_t* bytes, std::size_t size, std::vector<std::uint8_t>& out, std::uint32_t& w, std::uint32_t& h) {
    png_structp png = png_create_read_struct(PNG_LIBPNG_VER_STRING, nullptr, nullptr, nullptr);
    if (!png) return false;
    png_infop info = png_create_info_struct(png);
    if (!info) { png_destroy_read_struct(&png, nullptr, nullptr); return false; }
    // Not an automatic variable: it changes after setjmp (libpng errors longjmp back).
    static std::vector<png_bytep> rows;
    if (setjmp(png_jmpbuf(png))) { png_destroy_read_struct(&png, &info, nullptr); return false; }
    Reader reader{bytes, size, 0};
    png_set_read_fn(png, &reader, read_bytes);
    png_read_info(png, info);
    const int type = png_get_color_type(png, info), depth = png_get_bit_depth(png, info);
    if (type == PNG_COLOR_TYPE_PALETTE) png_set_palette_to_rgb(png);
    if (type == PNG_COLOR_TYPE_GRAY && depth < 8) png_set_expand_gray_1_2_4_to_8(png);
    if (png_get_valid(png, info, PNG_INFO_tRNS)) png_set_tRNS_to_alpha(png);
    if (depth == 16) png_set_strip_16(png);
    if (type == PNG_COLOR_TYPE_GRAY || type == PNG_COLOR_TYPE_GRAY_ALPHA) png_set_gray_to_rgb(png);
    png_set_filler(png, 0xff, PNG_FILLER_AFTER);   // no effect when there is alpha
    png_set_bgr(png);
    png_set_interlace_handling(png);
    png_read_update_info(png, info);
    w = png_get_image_width(png, info); h = png_get_image_height(png, info);
    if (!w || !h || png_get_rowbytes(png, info) != std::size_t(w) * 4) { png_destroy_read_struct(&png, &info, nullptr); return false; }
    out.resize(std::size_t(w) * h * 4);
    rows.resize(h);
    for (std::uint32_t y = 0; y < h; ++y) rows[y] = out.data() + std::size_t(y) * w * 4;
    png_read_image(png, rows.data());
    png_read_end(png, nullptr);
    png_destroy_read_struct(&png, &info, nullptr);
    return true;
}]=]
[=[bool decode_stb(const std::uint8_t* bytes, std::size_t size, std::vector<std::uint8_t>& out, std::uint32_t& w, std::uint32_t& h);
bool decode_png(const std::uint8_t* bytes, std::size_t size, std::vector<std::uint8_t>& out, std::uint32_t& w, std::uint32_t& h) {
    return decode_stb(bytes, size, out, w, h);
}]=]
    "Images.cpp replace libpng fallback with stb_image"
)
file(WRITE "${TH20_PATCHED_DIR}/native/Images.cpp" "${TH20_IMAGES_CPP}")

# 6. Patch SdlImports.cpp: fullscreen window on Android, skip desktop GL 4.5 profiler,
#    and expose th20n::set_audio_suspended for Android audio focus/backgrounding.
file(READ "${TH20_PATCHED_DIR}/native/SdlImports.cpp" TH20_SDL_CPP)
th20_patch_replace(TH20_SDL_CPP
[=[#ifdef __SWITCH__
    window = SDL_CreateWindow(name, SDL_WINDOWPOS_UNDEFINED, SDL_WINDOWPOS_UNDEFINED, 1280, 720, SDL_WINDOW_OPENGL | SDL_WINDOW_FULLSCREEN);
#else
    window = SDL_CreateWindow(name, SDL_WINDOWPOS_CENTERED, SDL_WINDOWPOS_CENTERED, 960, 720, SDL_WINDOW_OPENGL | SDL_WINDOW_RESIZABLE);
#endif]=]
[=[#if defined(__SWITCH__) || defined(__ANDROID__)
    window = SDL_CreateWindow(name, SDL_WINDOWPOS_UNDEFINED, SDL_WINDOWPOS_UNDEFINED, 1280, 720, SDL_WINDOW_OPENGL | SDL_WINDOW_FULLSCREEN);
#else
    window = SDL_CreateWindow(name, SDL_WINDOWPOS_CENTERED, SDL_WINDOWPOS_CENTERED, 960, 720, SDL_WINDOW_OPENGL | SDL_WINDOW_RESIZABLE);
#endif]=]
    "SdlImports.cpp Android fullscreen window"
)
th20_patch_replace(TH20_SDL_CPP
    "#ifndef __SWITCH__\n    if (!context && std::getenv(\"TH20_GLPROF\")) {"
    "#if !defined(__SWITCH__) && !defined(__ANDROID__)\n    if (!context && std::getenv(\"TH20_GLPROF\")) {"
    "SdlImports.cpp disable desktop GL 4.5 profiler on Android"
)
th20_patch_replace(TH20_SDL_CPP
    "struct Stream { SDL_AudioDeviceID device = 0; };"
    "struct Stream { SDL_AudioDeviceID device = 0; bool saw_data = false; unsigned underruns = 0; bool underrun_reported = false; };"
    "SdlImports.cpp underrun diagnostic state"
)
th20_patch_replace(TH20_SDL_CPP
[=[std::uint32_t w2c_env_SDL_GetAudioStreamQueued(struct w2c_env*, std::uint32_t stream) {
    auto it = streams.find(stream); return it == streams.end() ? 0 : SDL_GetQueuedAudioSize(it->second.device);
}]=]
[=[std::uint32_t w2c_env_SDL_GetAudioStreamQueued(struct w2c_env*, std::uint32_t stream) {
    auto it = streams.find(stream); if (it == streams.end()) return 0;
    const std::uint32_t queued = SDL_GetQueuedAudioSize(it->second.device);
    // Issue #23 diagnostic: once data has flowed, an empty queue means the
    // game thread went too long without pumping (the audible gap under
    // investigation) - or the stream simply ended. Log once per stream.
    if (queued == 0) {
        if (it->second.saw_data) {
            ++it->second.underruns;
            if (!it->second.underrun_reported) {
                it->second.underrun_reported = true;
                log("audio: queue empty on stream %u after data began (possible underrun)", stream);
            }
        }
    } else {
        it->second.saw_data = true;
    }
    return queued;
}]=]
    "SdlImports.cpp underrun diagnostic"
)
th20_patch_replace(TH20_SDL_CPP
[=[void w2c_env_SDL_DestroyAudioStream(struct w2c_env*, std::uint32_t stream) {
    auto it = streams.find(stream); if (it == streams.end()) return;
    SDL_CloseAudioDevice(it->second.device); streams.erase(it);
}]=]
[=[void w2c_env_SDL_DestroyAudioStream(struct w2c_env*, std::uint32_t stream) {
    auto it = streams.find(stream); if (it == streams.end()) return;
    if (it->second.underruns) log("audio: stream %u saw %u empty-queue poll(s) after data began", stream, it->second.underruns);
    SDL_CloseAudioDevice(it->second.device); streams.erase(it);
}]=]
    "SdlImports.cpp underrun session total"
)
th20_patch_replace(TH20_SDL_CPP
    "void push_event(const std::uint8_t (&event)[128])"
    "void set_audio_suspended(bool paused) { for (auto& [id, s] : streams) if (s.device) SDL_PauseAudioDevice(s.device, paused ? 1 : 0); }\nvoid push_event(const std::uint8_t (&event)[128])"
    "SdlImports.cpp audio suspend helper"
)
# 6c. Android has no dedicated audio thread to hide behind: the wasm game
#     thread both renders and pushes audio (SDL_QueueAudio). Upstream's
#     1024-sample device buffer (~23 ms at 44.1 kHz) starves whenever one
#     frame costs more than that — the audible glitch/crackle reported on
#     device. 4096 samples (~93 ms) gives the pump a real cushion for a
#     modest latency cost. Paired with the host's fixed-step accumulator
#     (th20_android_main.cpp), pushes arrive at a steady 60 Hz cadence.
th20_patch_replace(TH20_SDL_CPP
    "want.freq = freq; want.channels = Uint8(channels); want.samples = 1024;"
    "want.freq = freq; want.channels = Uint8(channels); want.samples = 4096;"
    "SdlImports.cpp Android audio buffer cushion"
)
# 6d. The Android host paces frames itself (fixed-step accumulator in
#     th20_android_main.cpp), so vsync must not pace a second time. The
#     upstream host relies on SDL_GL_SwapWindow blocking on vsync as its
#     ONLY pacer; when the module requests a swap interval of 1 on a
#     90/120 Hz panel, every presented frame slides to the next refresh
#     boundary after our 60 Hz step, producing uneven frame repeats
#     (judder — the same fighting-pacers disease TH075 had). Forcing
#     interval 0 leaves exactly one pacer.
th20_patch_replace(TH20_SDL_CPP
    "std::uint32_t w2c_env_SDL_GL_SetSwapInterval(struct w2c_env*, std::uint32_t interval) { return SDL_GL_SetSwapInterval(int(interval)) == 0; }"
    "std::uint32_t w2c_env_SDL_GL_SetSwapInterval(struct w2c_env*, std::uint32_t) { return SDL_GL_SetSwapInterval(0) == 0; }"
    "SdlImports.cpp Android host owns pacing (swap interval 0)"
)
file(WRITE "${TH20_PATCHED_DIR}/native/SdlImports.cpp" "${TH20_SDL_CPP}")

# 6b. Patch Wasi.cpp: read-only opens of data files prefer the overlay —
#     shared languages dir (TH20_OVERLAY_DIR) first, legacy <data>/thpatch/ second.
file(READ "${TH20_PATCHED_DIR}/native/Wasi.cpp" TH20_WASI_CPP)
th20_patch_replace(TH20_WASI_CPP
    "#include <cstdio>"
    "#include <cstdio>\n#include <cstdlib>"
    "Wasi.cpp cstdlib include"
)
th20_patch_replace(TH20_WASI_CPP
    "struct Entry { std::string name; std::uint8_t type; };"
    [=[bool read_small_file(const std::string& path, std::vector<std::uint8_t>& out) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    out.clear();
    std::uint8_t buf[8192];
    std::size_t n = 0;
    bool ok = true;
    while ((n = std::fread(buf, 1, sizeof(buf), f)) > 0) {
        if (out.size() + n > 16u * 1024u * 1024u) { ok = false; break; }
        out.insert(out.end(), buf, buf + n);
    }
    std::fclose(f);
    return ok;
}
// If an overlay THPatch dialogue .jdiff applies to [chosen], materializes
// the patched bytes under <data>/.jdiff_cache/<rel> and returns that path
// (rewritten on every open, so it is always fresh). Any failure returns
// [chosen] unchanged.
std::string jdiff_materialize(const std::string& chosen, const std::string& rel) {
    const std::string& data = paths().data;
    if (data.empty()) return chosen;
    const std::size_t slash = rel.find_last_of("/\\");
    std::string base = slash == std::string::npos ? rel : rel.substr(slash + 1);
    for (char& c : base) { if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a'); }
    if (msg_jdiff::jdiff_kind_for_basename(base) == msg_jdiff::JdiffKind::None) return chosen;
    std::vector<std::uint8_t> bytes;
    if (!read_small_file(chosen, bytes) || bytes.empty()) return chosen;
    auto read_overlay = [&data](const std::string& r) -> std::optional<std::vector<std::uint8_t>> {
        std::vector<std::uint8_t> b;
        if (const char* ov = std::getenv("TH20_OVERLAY_DIR"); ov && *ov) {
            if (read_small_file(std::string(ov) + "/" + r, b)) return b;
        }
        if (read_small_file(data + "/thpatch/" + r, b)) return b;
        return std::nullopt;
    };
    if (!msg_jdiff::apply_jdiff_if_present("th20", rel, bytes, read_overlay)) return chosen;
    const std::string tmp = data + "/.jdiff_cache/" + rel;
    for (std::size_t i = data.size() + 1; i < tmp.size(); ++i) {
        if (tmp[i] == '/') ::mkdir(tmp.substr(0, i).c_str(), 0755);
    }
    FILE* o = std::fopen(tmp.c_str(), "wb");
    if (!o) return chosen;
    const bool wrote = std::fwrite(bytes.data(), 1, bytes.size(), o) == bytes.size();
    std::fclose(o);
    return wrote ? tmp : chosen;
}
std::string overlay_candidate(const std::string& host) {
    const std::string& data = paths().data;
    if (data.empty() || host.size() <= data.size() + 1) return host;
    if (host.compare(0, data.size(), data) != 0 || host[data.size()] != '/') return host;
    const std::string rel = host.substr(data.size() + 1);
    struct stat st {};
    std::string chosen = host;
    if (const char* ov = std::getenv("TH20_OVERLAY_DIR"); ov && *ov) {
        const std::string cand = std::string(ov) + "/" + rel;
        if (::stat(cand.c_str(), &st) == 0 && S_ISREG(st.st_mode)) chosen = cand;
    }
    if (chosen == host) {
        const std::string cand = data + "/thpatch/" + rel;
        if (::stat(cand.c_str(), &st) == 0 && S_ISREG(st.st_mode)) chosen = cand;
    }
    return jdiff_materialize(chosen, rel);
}
struct Entry { std::string name; std::uint8_t type; };]=]
    "Wasi.cpp thpatch overlay candidate"
)
th20_patch_replace(TH20_WASI_CPP
    [=[    const std::string host = host_path(relative);
    auto h = std::make_unique<Handle>(); h->path = relative;]=]
    [=[    const bool want_write = (rights & (1ull << 6)) || (oflags & 1) || (oflags & 8);
    const std::string host = want_write ? host_path(relative) : overlay_candidate(host_path(relative));
    auto h = std::make_unique<Handle>(); h->path = relative;]=]
    "Wasi.cpp path_open thpatch overlay"
)
th20_patch_replace(TH20_WASI_CPP
    [=[    struct stat st {};
    if (::stat(host_path(relative).c_str(), &st) != 0) return errno_to_wasi(errno);]=]
    [=[    struct stat st {};
    if (::stat(overlay_candidate(host_path(relative)).c_str(), &st) != 0) return errno_to_wasi(errno);]=]
    "Wasi.cpp path_filestat_get thpatch overlay"
)
th20_patch_replace(TH20_WASI_CPP
    "#include \"Host.hpp\""
    "#include \"Host.hpp\"\n#include \"msg_jdiff.hpp\""
    "Wasi.cpp msg_jdiff include"
)
file(WRITE "${TH20_PATCHED_DIR}/native/Wasi.cpp" "${TH20_WASI_CPP}")

# 7. Build wasm2c C module + runtime as an OBJECT library.
file(GLOB TH20_WASM2C_SOURCES CONFIGURE_DEPENDS "${TH20_GEN_DIR}/th20_*.c")
add_library(th20_module OBJECT
    ${TH20_WASM2C_SOURCES}
    "${TH20_GEN_DIR}/wasm-rt-impl.c"
    "${TH20_GEN_DIR}/wasm-rt-exceptions-impl.c"
)
target_include_directories(th20_module PUBLIC
    "${TH20_PATCHED_DIR}/generated"
    "${TH20_GEN_DIR}"
)
target_compile_definitions(th20_module PUBLIC
    WASM_RT_USE_MMAP=0
    WASM_RT_MEMCHECK_BOUNDS_CHECK=1
    WASM_RT_MAX_CALL_STACK_DEPTH=8000
)
target_compile_options(th20_module PRIVATE
    -std=gnu99
    -O2
    -ffp-contract=off
    -fno-strict-aliasing
    -w
)

# 8. Build libdeflate (MIT) for the fast PNG decoder.
set(TH20_LIBDEFLATE_SOURCES
    "${TH20_LIBDEFLATE_DIR}/lib/deflate_decompress.c"
    "${TH20_LIBDEFLATE_DIR}/lib/zlib_decompress.c"
    "${TH20_LIBDEFLATE_DIR}/lib/adler32.c"
    "${TH20_LIBDEFLATE_DIR}/lib/utils.c"
)
if(CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64|ARM64|arm")
    list(APPEND TH20_LIBDEFLATE_SOURCES "${TH20_LIBDEFLATE_DIR}/lib/arm/cpu_features.c")
elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64|i[3-6]86")
    list(APPEND TH20_LIBDEFLATE_SOURCES "${TH20_LIBDEFLATE_DIR}/lib/x86/cpu_features.c")
endif()
add_library(th20_deflate STATIC ${TH20_LIBDEFLATE_SOURCES})
target_include_directories(th20_deflate PUBLIC "${TH20_LIBDEFLATE_DIR}")
target_compile_options(th20_deflate PRIVATE -O2 -w)

# 9. Build libth20.so (native host + Android entry point + wasm2c module).
file(GLOB TH20_NATIVE_SOURCES CONFIGURE_DEPENDS "${TH20_PATCHED_DIR}/native/*.cpp")
list(REMOVE_ITEM TH20_NATIVE_SOURCES "${TH20_PATCHED_DIR}/native/main.cpp")

add_library(th20 SHARED
    "${CMAKE_CURRENT_SOURCE_DIR}/th20_android_main.cpp"
    ${TH20_NATIVE_SOURCES}
    $<TARGET_OBJECTS:th20_module>
)

target_compile_features(th20 PRIVATE cxx_std_17)

target_include_directories(th20 PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${TH20_PATCHED_DIR}/include"
    "${TH20_PATCHED_DIR}/native"
    "${TH20_PATCHED_DIR}/generated"
    "${TH20_UPSTREAM_DIR}/upstream/ports/th20/web/cpp/platform"
    "${TH20_UPSTREAM_DIR}/upstream/ports/th20/portable/sdl/third_party"
)

target_compile_definitions(th20 PRIVATE
    __ANDROID__=1
    WASM_RT_USE_MMAP=0
    WASM_RT_MEMCHECK_BOUNDS_CHECK=1
    WASM_RT_MAX_CALL_STACK_DEPTH=8000
)

target_compile_options(th20 PRIVATE
    -O2
    -ffp-contract=off
    -Wno-attributes
    -Wno-unused-parameter
    -Wno-unused-variable
    -Wno-unused-function
    -Wno-sign-compare
)

target_link_libraries(th20 PRIVATE
    th20_deflate
    SDL2::SDL2
    Freetype::Freetype
    GLESv3
    EGL
    android
    log
    m
)

target_link_options(th20 PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
)
