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
file(MAKE_DIRECTORY "${TH12_PATCHED_DIR}/src")
file(MAKE_DIRECTORY "${TH12_PATCHED_DIR}/generated")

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

# 2. Patch Game.hpp: expose audio suspend, save_now, and menu/gameplay state queries.
file(READ "${TH12_UPSTREAM_DIR}/src/Game.hpp" TH12_GAME_HPP)
th12_patch_replace(TH12_GAME_HPP
    "    const char* phase_name()const; // host tests and the log"
    [=[    const char* phase_name()const; // host tests and the log
    void set_audio_suspended(bool paused){audio.suspend(paused);}
    void save_now(){if(menus)save_profile();}
    bool is_in_gameplay()const{return phase==Phase::Menu&&menus&&(menus->state.scene==MenuScene::Playing||menus->state.scene==MenuScene::Demo)&&!ending;}
    bool is_in_pause_menu()const{if(phase!=Phase::Menu||!menus||ending)return false;const auto sc=menus->state.scene;return sc==MenuScene::Pause||sc==MenuScene::PauseConfirm||sc==MenuScene::Continue||sc==MenuScene::ResultMenu||sc==MenuScene::Name||sc==MenuScene::ReplaySave||sc==MenuScene::Title||sc==MenuScene::Difficulty||sc==MenuScene::Character||sc==MenuScene::Shot||sc==MenuScene::Practice||sc==MenuScene::Options||sc==MenuScene::KeyConfig||sc==MenuScene::MusicRoom||sc==MenuScene::Replay||sc==MenuScene::ReplayStage||sc==MenuScene::PlayerData;}]=]
    "Game.hpp Android lifecycle & touch state hooks"
)
file(WRITE "${TH12_PATCHED_DIR}/src/Game.hpp" "${TH12_GAME_HPP}")
file(READ "${TH12_UPSTREAM_DIR}/src/Game.cpp" TH12_GAME_CPP)
string(REPLACE "#include \"../core/" "#include \"" TH12_GAME_CPP "${TH12_GAME_CPP}")
file(WRITE "${TH12_PATCHED_DIR}/src/Game.cpp" "${TH12_GAME_CPP}")

# 3. Patch Archive.cpp: check `<data>/thpatch/<basename>` loose English overlay ahead of th12.dat.
file(READ "${TH12_UPSTREAM_DIR}/src/Archive.cpp" TH12_ARCHIVE_CPP)
th12_patch_replace(TH12_ARCHIVE_CPP
    "#include \"Archive.hpp\""
    "#include \"Archive.hpp\"\n#include \"Platform.hpp\""
    "Archive.cpp Platform include"
)
th12_patch_replace(TH12_ARCHIVE_CPP
    "bool Archive::read(const std::string& name,std::vector<u8>& output){\n    output.clear();"
    [=[bool Archive::read(const std::string& name,std::vector<u8>& output){
    output.clear();
    {
        std::string key=name;const auto slash=key.find_last_of("/\\");if(slash!=std::string::npos)key.erase(0,slash+1);
        const std::string patch_path=host::paths().data_file(("thpatch/"+key).c_str());
        if(host::read_file(patch_path,output,64*1024*1024)){return true;}
        const std::string patch_lower=host::paths().data_file(("thpatch/"+lower(key)).c_str());
        if(patch_lower!=patch_path&&host::read_file(patch_lower,output,64*1024*1024)){return true;}
    }]=]
    "Archive.cpp thpatch overlay read"
)
file(WRITE "${TH12_PATCHED_DIR}/src/Archive.cpp" "${TH12_ARCHIVE_CPP}")

# 4. Patch Renderer.cpp: unsynchronized glMapBufferRange on Android GLES 3.0 to
#    prevent Mali/Adreno driver ghost-copy stalls during dense UFO/boss patterns.
file(READ "${TH12_UPSTREAM_DIR}/src/Renderer.cpp" TH12_RENDERER_CPP)
th12_patch_replace(TH12_RENDERER_CPP
    "    glBufferSubData(GL_ARRAY_BUFFER,GLintptr(stream_used),GLsizeiptr(bytes),batch.data());"
    [=[    void* mapped=glMapBufferRange(GL_ARRAY_BUFFER,GLintptr(stream_used),GLsizeiptr(bytes),GL_MAP_WRITE_BIT|GL_MAP_UNSYNCHRONIZED_BIT);
    if(mapped){std::memcpy(mapped,batch.data(),bytes);glUnmapBuffer(GL_ARRAY_BUFFER);}
    else{glBufferSubData(GL_ARRAY_BUFFER,GLintptr(stream_used),GLsizeiptr(bytes),batch.data());}]=]
    "Renderer.cpp unsynchronized glMapBufferRange upload"
)
file(WRITE "${TH12_PATCHED_DIR}/src/Renderer.cpp" "${TH12_RENDERER_CPP}")

# Gather core & host sources (excluding Switch-only main.cpp, Platform.cpp, and
# single-threaded newlib Memory.cpp; Android Bionic Scudo is already thread-cached).
file(GLOB TH12_CORE_SOURCES CONFIGURE_DEPENDS "${TH12_UPSTREAM_DIR}/core/game/*.cpp")
list(APPEND TH12_CORE_SOURCES "${TH12_UPSTREAM_DIR}/core/wasm/Exports.cpp")

file(GLOB TH12_HOST_SOURCES CONFIGURE_DEPENDS "${TH12_UPSTREAM_DIR}/src/*.cpp")
list(REMOVE_ITEM TH12_HOST_SOURCES
    "${TH12_UPSTREAM_DIR}/src/main.cpp"
    "${TH12_UPSTREAM_DIR}/src/Platform.cpp"
    "${TH12_UPSTREAM_DIR}/src/Memory.cpp"
    "${TH12_UPSTREAM_DIR}/src/TextRaster.cpp"
    "${TH12_UPSTREAM_DIR}/src/Archive.cpp"
    "${TH12_UPSTREAM_DIR}/src/Renderer.cpp"
    "${TH12_UPSTREAM_DIR}/src/Game.cpp"
)

add_library(th12 SHARED
    ${TH12_CORE_SOURCES}
    ${TH12_HOST_SOURCES}
    "${TH12_PATCHED_DIR}/src/TextRaster.cpp"
    "${TH12_PATCHED_DIR}/src/Archive.cpp"
    "${TH12_PATCHED_DIR}/src/Renderer.cpp"
    "${TH12_PATCHED_DIR}/src/Game.cpp"
    "${TH12_CP932_INC}"
    "${CMAKE_CURRENT_SOURCE_DIR}/th12_android_platform.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/th12_android_main.cpp"
)

set_target_properties(th12 PROPERTIES
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
)

# Staged patched headers take precedence over upstream src/ headers (Game.hpp).
target_include_directories(th12 PRIVATE
    "${TH12_PATCHED_DIR}/src"
    "${TH12_PATCHED_DIR}/generated"
    "${TH12_UPSTREAM_DIR}/src"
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
