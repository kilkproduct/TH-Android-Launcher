# Native Android C++20 build of Touhou 12: Undefined Fantastic Object (v1.00b) -> libth12.so
#
# Reuses saekaze/th12-switch (CC0-1.0 native port) + Tweet-META / Ritosa2333 TH12
# C++20 gameplay core (MIT) + miniaudio (MIT-0 / Public Domain) from the pinned
# submodule `android/app/src/main/cpp/th12-upstream`. The submodule stays clean;
# minimal Android patches are staged into the CMake build tree.
#
# Isolated into its own Android process (`:th12`) via `Th12GameActivity` using
# the shared SDL2 (`org.libsdl.app.sdl2`) and FreeType targets.

set(TH12_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th12-upstream")
if(NOT EXISTS "${TH12_UPSTREAM_DIR}/src/Game.cpp" OR NOT EXISTS "${TH12_UPSTREAM_DIR}/core/game/Ufo.cpp")
    message(FATAL_ERROR
        "TH12 upstream submodule is missing at ${TH12_UPSTREAM_DIR}. "
        "Run: git submodule update --init --depth 1 android/app/src/main/cpp/th12-upstream")
endif()

if(NOT TARGET SDL2::SDL2)
    message(FATAL_ERROR "SDL2::SDL2 target must be defined before including th12_engine.cmake")
endif()
if(NOT TARGET Freetype::Freetype)
    message(FATAL_ERROR "Freetype::Freetype target must be defined before including th12_engine.cmake")
endif()

find_package(Python3 REQUIRED COMPONENTS Interpreter)

set(TH12_PATCHED_DIR "${CMAKE_CURRENT_BINARY_DIR}/th12_patched")
file(REMOVE_RECURSE "${TH12_PATCHED_DIR}")
file(MAKE_DIRECTORY "${TH12_PATCHED_DIR}/src")
file(MAKE_DIRECTORY "${TH12_PATCHED_DIR}/generated")
file(COPY "${TH12_UPSTREAM_DIR}/src/" DESTINATION "${TH12_PATCHED_DIR}/src")

# Rewrite relative "../core/..." includes in staged host sources so every
# translation unit compiles exclusively against ${TH12_PATCHED_DIR}/src headers
# (preventing duplicate #pragma once inclusion of Renderer.hpp / Game.hpp).
file(GLOB TH12_STAGED_ALL "${TH12_PATCHED_DIR}/src/*.cpp" "${TH12_PATCHED_DIR}/src/*.hpp")
foreach(_th12_f IN LISTS TH12_STAGED_ALL)
    file(READ "${_th12_f}" _th12_txt)
    if(_th12_txt MATCHES "#include \"\\.\\./core/")
        string(REPLACE "#include \"../core/" "#include \"" _th12_txt "${_th12_txt}")
        file(WRITE "${_th12_f}" "${_th12_txt}")
    endif()
endforeach()

# Generate CP932 -> UTF-16 table via upstream Python script.
set(TH12_CP932_INC "${TH12_PATCHED_DIR}/generated/cp932_table.inc")
add_custom_command(
    OUTPUT "${TH12_CP932_INC}"
    COMMAND "${Python3_EXECUTABLE}" "${TH12_UPSTREAM_DIR}/scripts/gen_cp932.py" "${TH12_CP932_INC}"
    DEPENDS "${TH12_UPSTREAM_DIR}/scripts/gen_cp932.py"
    COMMENT "Generating TH12 CP932 -> UTF-16 lookup table"
    VERBATIM)

function(th12_patch_replace VAR MATCH REPLACEMENT LABEL)
    set(_before "${${VAR}}")
    string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
    if(_after STREQUAL _before)
        message(FATAL_ERROR "th12_engine.cmake: patch anchor not found (${LABEL})")
    endif()
    set(${VAR} "${_after}" PARENT_SCOPE)
endfunction()

# 1. Patch TextRaster.cpp: add Android system font fallbacks after user/bundled msgothic.ttc.
file(READ "${TH12_UPSTREAM_DIR}/src/TextRaster.cpp" TH12_TEXTRASTER_SRC)
th12_patch_replace(TH12_TEXTRASTER_SRC
    [=[    for(const char* path:{"/usr/share/fonts/opentype/ipafont-gothic/ipag.ttf","/usr/share/fonts/truetype/fonts-japanese-gothic.ttf","/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"})
        if(!a.shared.face&&a.open(a.shared,path))break;]=]
    [=[    for(const char* path:{"/system/fonts/NotoSansCJK-Regular.ttc","/system/fonts/DroidSansFallback.ttf","/system/fonts/NotoSansJP-Regular.otf","/system/fonts/Roboto-Regular.ttf","/usr/share/fonts/opentype/ipafont-gothic/ipag.ttf","/usr/share/fonts/truetype/fonts-japanese-gothic.ttf","/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc"})
        if(!a.shared.face&&a.open(a.shared,path))break;]=]
    "TextRaster.cpp Android system fonts"
)
file(WRITE "${TH12_PATCHED_DIR}/src/TextRaster.cpp" "${TH12_TEXTRASTER_SRC}")

# 2. Patch Game.hpp & Game.cpp: expose audio suspend, save_now, Android direct
#    touch/keyboard input bits, native 360-degree analog stick (`th12_motion`),
#    and accurate pause/gameplay queries matching TH10/TH11.
file(READ "${TH12_UPSTREAM_DIR}/src/Game.hpp" TH12_GAME_HPP)
th12_patch_replace(TH12_GAME_HPP
    "    const char* phase_name()const; // host tests and the log"
    [=[    const char* phase_name()const; // host tests and the log
    void set_audio_suspended(bool paused){audio.suspend(paused);}
    void save_now(){if(menus)save_profile();}
    void set_android_stick(float x,float y){android_stick_x=x;android_stick_y=y;}
    void set_android_direct_bits(u32 bits){android_direct_bits=bits;}
    bool is_in_gameplay()const{return phase==Phase::Menu&&menus&&(menus->state.scene==MenuScene::Playing||menus->state.scene==MenuScene::Demo)&&!ending;}
    bool is_in_pause_menu()const{if(phase!=Phase::Menu||!menus||ending)return false;const auto sc=menus->state.scene;return sc==MenuScene::Pause||sc==MenuScene::PauseConfirm||sc==MenuScene::Continue||sc==MenuScene::ResultMenu||sc==MenuScene::Name||sc==MenuScene::ReplaySave;}]=]
    "Game.hpp Android lifecycle & touch state hooks"
)
th12_patch_replace(TH12_GAME_HPP
    "    i32 fixed_seed=-1;        // tools: the RNG seed of new games instead of the clock"
    [=[    i32 fixed_seed=-1;        // tools: the RNG seed of new games instead of the clock
    float android_stick_x=0.0f,android_stick_y=0.0f;
    u32 android_direct_bits=0;]=]
    "Game.hpp Android stick & direct bits fields"
)
file(WRITE "${TH12_PATCHED_DIR}/src/Game.hpp" "${TH12_GAME_HPP}")
file(READ "${TH12_PATCHED_DIR}/src/Game.cpp" TH12_GAME_CPP)
th12_patch_replace(TH12_GAME_CPP
    "    th12_motion(0,0,0);th12_tick(int(held),int(pressed));++s.hud_age;"
    [=[    if(!s.replay&&(held&0xf0)==0&&(android_stick_x!=0.0f||android_stick_y!=0.0f)){
        const double mag=std::hypot(double(android_stick_x),double(android_stick_y));
        if(mag>0.01){
            const double sc=mag>1.0?(1.0/mag):1.0;
            th12_motion(3,int(std::lround(double(android_stick_x)*sc*32767.0)),int(std::lround(double(android_stick_y)*sc*32767.0)));
        }else{th12_motion(0,0,0);}
    }else{th12_motion(0,0,0);}
    th12_tick(int(held),int(pressed));++s.hud_age;]=]
    "Game.cpp Android 360-degree analog touch motion"
)
th12_patch_replace(TH12_GAME_CPP
    "    if(!x_bound&&(pad.buttons>>5&1))held|=InEnter;if(!y_bound&&(pad.buttons>>6&1))held|=InRetry;\n    return held;"
    [=[    if(!x_bound&&(pad.buttons>>5&1))held|=InEnter;if(!y_bound&&(pad.buttons>>6&1))held|=InRetry;
    held|=android_direct_bits;
    return held;]=]
    "Game.cpp Android direct keyboard/touch bits"
)
file(WRITE "${TH12_PATCHED_DIR}/src/Game.cpp" "${TH12_GAME_CPP}")

# 3. Patch Archive.cpp: check the shared languages dir (TH12_OVERLAY_DIR),
#    then the legacy `<data>/thpatch/<name>` loose English overlay, ahead of th12.dat.
file(READ "${TH12_UPSTREAM_DIR}/src/Archive.cpp" TH12_ARCHIVE_CPP)
th12_patch_replace(TH12_ARCHIVE_CPP
    "#include \"Archive.hpp\""
    "#include \"Archive.hpp\"\n#include \"Platform.hpp\"\n#include <cstdlib>\n#include <cstdint>\nextern \"C\" bool th12_android_jdiff_overlay(const char* name);\nextern \"C\" void th12_android_apply_jdiff(const char* name, std::vector<std::uint8_t>& output);"
    "Archive.cpp Platform include"
)
th12_patch_replace(TH12_ARCHIVE_CPP
    "bool Archive::read(const std::string& name,std::vector<u8>& output){\n    output.clear();"
    [=[bool Archive::read(const std::string& name,std::vector<u8>& output){
    output.clear();
    {
        std::string key=name;const auto slash=key.find_last_of("/\\");if(slash!=std::string::npos)key.erase(0,slash+1);
        if(const char* ov=std::getenv("TH12_OVERLAY_DIR"); ov && *ov){
            const std::string ovr(ov);
            if(host::read_file(ovr+"/"+name,output,64*1024*1024)){return true;}
            const std::string o_path=ovr+"/"+key;
            if(host::read_file(o_path,output,64*1024*1024)){return true;}
            const std::string o_lower=ovr+"/"+lower(key);
            if(o_lower!=o_path&&host::read_file(o_lower,output,64*1024*1024)){return true;}
        }
        const std::string patch_full=host::paths().data_file(("thpatch/"+name).c_str());
        if(host::read_file(patch_full,output,64*1024*1024)){return true;}
        const std::string patch_path=host::paths().data_file(("thpatch/"+key).c_str());
        if(host::read_file(patch_path,output,64*1024*1024)){return true;}
        const std::string patch_lower=host::paths().data_file(("thpatch/"+lower(key)).c_str());
        if(patch_lower!=patch_path&&host::read_file(patch_lower,output,64*1024*1024)){return true;}
    }
    {
        static thread_local bool th12_jdiff_guard=false;
        if(!th12_jdiff_guard&&th12_android_jdiff_overlay(name.c_str())){
            th12_jdiff_guard=true;
            const bool ok=read(name,output);
            th12_jdiff_guard=false;
            if(ok)th12_android_apply_jdiff(name.c_str(),output);
            return ok;
        }
    }]=]
    "Archive.cpp thpatch overlay read + jdiff apply"
)
file(WRITE "${TH12_PATCHED_DIR}/src/Archive.cpp" "${TH12_ARCHIVE_CPP}")

# 4. Patch Renderer.hpp & Renderer.cpp: 4-slot rotating (VAO, VBO) ring buffer
#    with synchronized glBufferSubData so Adreno/Mali TBDR drivers never overwrite
#    vertices from in-flight tiled frames (fixes flickering & sprite glitches).
file(READ "${TH12_UPSTREAM_DIR}/src/Renderer.hpp" TH12_RENDERER_HPP)
th12_patch_replace(TH12_RENDERER_HPP
    "    size_t stream_capacity=0,stream_used=0; // bytes: one orphaned vertex buffer per frame, appended to by each draw"
    [=[    size_t stream_capacity=0,stream_used=0;
    u32 ring_vbo[4]{};u32 ring_vao[4]{};size_t ring_capacity[4]{};u32 ring_slot=0;]=]
    "Renderer.hpp 4-slot VBO/VAO ring fields"
)
file(WRITE "${TH12_PATCHED_DIR}/src/Renderer.hpp" "${TH12_RENDERER_HPP}")

file(READ "${TH12_UPSTREAM_DIR}/src/Renderer.cpp" TH12_RENDERER_CPP)
th12_patch_replace(TH12_RENDERER_CPP
    [=[    glGenVertexArrays(1,&vao);glBindVertexArray(vao);glGenBuffers(1,&vbo);glBindBuffer(GL_ARRAY_BUFFER,vbo);
    const struct {GLuint slot;GLint count;size_t offset;} attributes[]{{0,2,0},{1,2,8},{2,4,16},{3,2,32}};
    for(const auto& a:attributes){glEnableVertexAttribArray(a.slot);glVertexAttribPointer(a.slot,a.count,GL_FLOAT,GL_FALSE,sizeof(Vertex),reinterpret_cast<const void*>(a.offset));}]=]
    [=[    const struct {GLuint slot;GLint count;size_t offset;} attributes[]{{0,2,0},{1,2,8},{2,4,16},{3,2,32}};
    glGenVertexArrays(4,ring_vao);glGenBuffers(4,ring_vbo);
    for(u32 i=0;i<4;++i){
        glBindVertexArray(ring_vao[i]);glBindBuffer(GL_ARRAY_BUFFER,ring_vbo[i]);
        ring_capacity[i]=size_t(1)<<20;
        glBufferData(GL_ARRAY_BUFFER,GLsizeiptr(ring_capacity[i]),nullptr,GL_STREAM_DRAW);
        for(const auto& a:attributes){glEnableVertexAttribArray(a.slot);glVertexAttribPointer(a.slot,a.count,GL_FLOAT,GL_FALSE,sizeof(Vertex),reinterpret_cast<const void*>(a.offset));}
    }
    ring_slot=0;vao=ring_vao[0];vbo=ring_vbo[0];stream_capacity=ring_capacity[0];stream_used=0;
    glBindVertexArray(vao);glBindBuffer(GL_ARRAY_BUFFER,vbo);]=]
    "Renderer.cpp 4-slot ring init"
)
th12_patch_replace(TH12_RENDERER_CPP
    "    if(program)glDeleteProgram(program);if(vbo)glDeleteBuffers(1,&vbo);if(vao)glDeleteVertexArrays(1,&vao);"
    "    if(program)glDeleteProgram(program);glDeleteBuffers(4,ring_vbo);glDeleteVertexArrays(4,ring_vao);for(u32 i=0;i<4;++i){ring_vbo[i]=ring_vao[i]=0;ring_capacity[i]=0;}"
    "Renderer.cpp 4-slot ring shutdown"
)
th12_patch_replace(TH12_RENDERER_CPP
    [=[    glClearColor(c.r,c.g,c.b,c.a);glClear(GL_COLOR_BUFFER_BIT);glUseProgram(program);glBindVertexArray(vao);glBindBuffer(GL_ARRAY_BUFFER,vbo);
    draws=vertices=0;current=0;batch.clear();primitive_=Triangles;blend_=-2;surface_ready=false;material(0);fog_color(0,0,0);
    // A fresh store for this frame's vertices (the GPU may still read the last one).
    if(!stream_capacity)stream_capacity=size_t(1)<<20;glBufferData(GL_ARRAY_BUFFER,GLsizeiptr(stream_capacity),nullptr,GL_STREAM_DRAW);stream_used=0;]=]
    [=[    ring_slot=(ring_slot+1u)&3u;vao=ring_vao[ring_slot];vbo=ring_vbo[ring_slot];stream_capacity=ring_capacity[ring_slot];stream_used=0;
    glClearColor(c.r,c.g,c.b,c.a);glClear(GL_COLOR_BUFFER_BIT);glUseProgram(program);glBindVertexArray(vao);glBindBuffer(GL_ARRAY_BUFFER,vbo);
    draws=vertices=0;current=0;batch.clear();primitive_=Triangles;blend_=-2;surface_ready=false;material(0);fog_color(0,0,0);]=]
    "Renderer.cpp 4-slot ring begin"
)
th12_patch_replace(TH12_RENDERER_CPP
    [=[        while(stream_capacity<bytes)stream_capacity=std::max<size_t>(stream_capacity*2,size_t(1)<<20);
        glBufferData(GL_ARRAY_BUFFER,GLsizeiptr(stream_capacity),nullptr,GL_STREAM_DRAW);stream_used=0;]=]
    [=[        while(stream_capacity<stream_used+bytes)stream_capacity=std::max<size_t>(stream_capacity*2,size_t(1)<<20);
        ring_capacity[ring_slot]=stream_capacity;glBufferData(GL_ARRAY_BUFFER,GLsizeiptr(stream_capacity),nullptr,GL_STREAM_DRAW);stream_used=0;]=]
    "Renderer.cpp 4-slot ring grow"
)
file(WRITE "${TH12_PATCHED_DIR}/src/Renderer.cpp" "${TH12_RENDERER_CPP}")

# Gather core & staged host sources (excluding Switch-only main.cpp, Platform.cpp,
# and single-threaded newlib Memory.cpp; Android Bionic Scudo is thread-cached).
file(GLOB TH12_CORE_SOURCES CONFIGURE_DEPENDS "${TH12_UPSTREAM_DIR}/core/game/*.cpp")
list(APPEND TH12_CORE_SOURCES "${TH12_UPSTREAM_DIR}/core/wasm/Exports.cpp")

file(GLOB TH12_HOST_SOURCES CONFIGURE_DEPENDS "${TH12_PATCHED_DIR}/src/*.cpp")
list(REMOVE_ITEM TH12_HOST_SOURCES
    "${TH12_PATCHED_DIR}/src/main.cpp"
    "${TH12_PATCHED_DIR}/src/Platform.cpp"
    "${TH12_PATCHED_DIR}/src/Memory.cpp"
)

add_library(th12 SHARED
    ${TH12_CORE_SOURCES}
    ${TH12_HOST_SOURCES}
    "${TH12_CP932_INC}"
    "${CMAKE_CURRENT_SOURCE_DIR}/th12_android_platform.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th12_android_main.cpp"
)

set_target_properties(th12 PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
)

# Use ONLY staged src/ headers (never upstream src/) so every translation unit
# shares identical Game.hpp & Renderer.hpp layouts with zero duplicate #pragma once.
target_include_directories(th12 PRIVATE
    "${TH12_PATCHED_DIR}/src"
    "${TH12_PATCHED_DIR}/generated"
    "${TH12_UPSTREAM_DIR}/core"
    "${TH12_UPSTREAM_DIR}/portable/sdl/third_party"
)

# Preserve deterministic replay codegen flags (-ffp-contract=off, -fsigned-char).
target_compile_options(th12 PRIVATE
    -O2
    -ffp-contract=off
    -fno-strict-aliasing
    -fsigned-char
    -Wno-misleading-indentation
    -Wno-parentheses
    -Wno-deprecated-declarations
    -Wno-unused-parameter
    -Wno-sign-compare
)

target_link_libraries(th12 PRIVATE
    SDL2::SDL2
    Freetype::Freetype
    GLESv3
    EGL
    log
    android
    m
)

target_link_options(th12 PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)
