# Native Android C++17 build of Touhou 07.5: Immaterial and Missing Power -> libth075.so
#
# Vendors saekaze/th075-switch (https://github.com/saekaze/th075-switch,
# CC0-1.0) - the playable SDL2 + OpenGL ES 3 port whose game logic descends
# from Goan114/th075 (the repository the original build recipe named no longer
# exists; commit 19be378 records that switch). Fetched, pinned and gitignored
# by scripts/fetch-eagler-upstream.sh into th075-upstream/.
#
# The launcher's th075_android_main.cpp (JNI, lifecycle, frame pacing) and
# th075_engine_shim.cpp (the th075_engine_* host interface, replacing
# upstream's src/main.cpp) are MIT. Users must import their own game data; the
# APK ships no Touhou copyrighted assets.
#
# Isolated into its own Android process (`:th075`) via `Th075GameActivity`
# using the shared SDL2 (`org.libsdl.app.sdl2`) and FreeType targets.

set(TH075_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th075-upstream")

set(TH075_UPSTREAM_AVAILABLE FALSE)
if(EXISTS "${TH075_UPSTREAM_DIR}/src/Application.cpp"
   AND EXISTS "${TH075_UPSTREAM_DIR}/game/BattleLoading.hpp")
    set(TH075_UPSTREAM_AVAILABLE TRUE)
else()
    message(WARNING
        "TH07.5 upstream sources missing at ${TH075_UPSTREAM_DIR}. "
        "Building a stub libth075.so (TH07.5 will report no engine until "
        "saekaze/th075-switch is fetched - run scripts/fetch-eagler-upstream.sh).")
endif()

if(NOT TARGET SDL2::SDL2)
    message(FATAL_ERROR "SDL2::SDL2 target must be defined before including th075_engine.cmake")
endif()
if(NOT TARGET Freetype::Freetype)
    message(FATAL_ERROR "Freetype::Freetype target must be defined before including th075_engine.cmake")
endif()

if(TH075_UPSTREAM_AVAILABLE)
    # Stage the upstream tree out of tree so Android-specific patches can be
    # applied without modifying the fetched copy (preserves upstream
    # licenses/notices intact).
    set(TH075_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th075_patched")
    file(REMOVE_RECURSE "${TH075_STAGE_DIR}")
    file(MAKE_DIRECTORY "${TH075_STAGE_DIR}")

    file(COPY "${TH075_UPSTREAM_DIR}/src/" DESTINATION "${TH075_STAGE_DIR}/src")
    file(COPY "${TH075_UPSTREAM_DIR}/game/" DESTINATION "${TH075_STAGE_DIR}/game")
    file(COPY "${TH075_UPSTREAM_DIR}/portable/" DESTINATION "${TH075_STAGE_DIR}/portable")
    file(COPY "${TH075_UPSTREAM_DIR}/scripts/gen_cp932.py" DESTINATION "${TH075_STAGE_DIR}/scripts")
    # Upstream's entry point is replaced by th075_android_main.cpp (SDL_main)
    # plus th075_engine_shim.cpp (host interface); leaving main.cpp in would
    # define a second SDL_main after SDL2's main -> SDL_main redirection.
    file(REMOVE "${TH075_STAGE_DIR}/src/main.cpp")

    # --- Android-specific sources: SDL_main entry + JNI glue ------------------
    file(COPY "${CMAKE_CURRENT_SOURCE_DIR}/th075_android_main.cpp" DESTINATION "${TH075_STAGE_DIR}/android")
    file(COPY "${CMAKE_CURRENT_SOURCE_DIR}/th075_engine_shim.cpp" DESTINATION "${TH075_STAGE_DIR}/android")

    function(th075_patch_replace VAR MATCH REPLACEMENT LABEL)
        set(_before "${${VAR}}")
        string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
        if(_after STREQUAL _before)
            message(FATAL_ERROR "th075_engine.cmake: patch anchor not found (${LABEL})")
        endif()
        set(${VAR} "${_after}" PARENT_SCOPE)
    endfunction()

    # --- Patch: route file I/O through Android internal storage ---------------
    # th075_android_main.cpp publishes the imported data root and the save
    # root as TH075_DATA_DIR / TH075_SAVE_DIR before SDL starts. locate_data
    # only knew argv[1] and "." on non-Switch builds, so seed its candidates
    # from the environment and keep saves (and the engine log) in the save
    # root the launcher handed us.
    # Anchors are CMake bracket arguments ([[...]]): the text is taken
    # literally, so a quote or newline in the C++ needs no backslash ladder
    # that can silently shift the function's arguments (the quoted form did
    # exactly that, and CI's configure died on "anchor not found"). Every
    # anchor must exist verbatim in the vendored sources -- scripts/
    # test_th075_engine_contract.py checks them against th075-upstream.
    file(READ "${TH075_STAGE_DIR}/src/Platform.cpp" TH075_PLATFORM_CPP)
    th075_patch_replace(TH075_PLATFORM_CPP
        [[#include "Platform.hpp"]]
        [[#include "Platform.hpp"
#include <cstdlib>]]
        "Platform.cpp getenv include"
    )
    th075_patch_replace(TH075_PLATFORM_CPP
        [[#else
    if(argc>1&&argv[1])candidates.push_back(argv[1]);
    candidates.push_back(".");
#endif]]
        [[#else
    if(const char* data_env=std::getenv("TH075_DATA_DIR"))candidates.push_back(data_env);
    if(argc>1&&argv[1])candidates.push_back(argv[1]);
    candidates.push_back(".");
#endif]]
        "Platform.cpp Android data-dir candidates"
    )
    th075_patch_replace(TH075_PLATFORM_CPP
        [[    if(!exists(paths().data+"/th075.dat")&&!candidates.empty())paths().data=paths().save=candidates.front();]]
        [[    if(!exists(paths().data+"/th075.dat")&&!candidates.empty())paths().data=paths().save=candidates.front();
    if(const char* save_env=std::getenv("TH075_SAVE_DIR"))paths().save=save_env;]]
        "Platform.cpp Android save-dir override"
    )
    file(WRITE "${TH075_STAGE_DIR}/src/Platform.cpp" "${TH075_PLATFORM_CPP}")

    # --- Patch: SDL2 video -> fullscreen window on Android --------------------
    # The renderer already requests an OpenGL ES 3 context; the Switch-only
    # fullscreen branch has to cover Android too (same pattern as the TH20
    # SdlImports patch), or the game opens windowed inside the activity.
    file(READ "${TH075_STAGE_DIR}/portable/sdl/Renderer.cpp" TH075_RENDERER_CPP)
    th075_patch_replace(TH075_RENDERER_CPP
        [[#ifdef __SWITCH__
 window=SDL_CreateWindow(title?title:"Touhou",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);]]
        [[#if defined(__SWITCH__) || defined(__ANDROID__)
 window=SDL_CreateWindow(title?title:"Touhou",SDL_WINDOWPOS_UNDEFINED,SDL_WINDOWPOS_UNDEFINED,1280,720,SDL_WINDOW_OPENGL|SDL_WINDOW_FULLSCREEN);]]
        "Renderer.cpp Android fullscreen window"
    )
    # The host paces steps at 60 Hz (th075_android_main.cpp) and the shim's
    # FrameCadence derives logic ticks from real elapsed time. Upstream's
    # vsync-blocking swap (interval 1) made commit() wait for the display,
    # so three pacers fought: steps landed on vsync boundaries, cadence
    # emitted 0-tick duplicate frames, and the host discarded owed slots.
    # Interval 0 leaves pacing to the host + cadence, which agree.
    th075_patch_replace(TH075_RENDERER_CPP
        [[SDL_GL_SetSwapInterval(1);]]
        [[SDL_GL_SetSwapInterval(0);]]
        "Renderer.cpp non-blocking swap (host-paced)"
    )
    file(WRITE "${TH075_STAGE_DIR}/portable/sdl/Renderer.cpp" "${TH075_RENDERER_CPP}")

    # --- CP932 -> UTF-16 table for the on-demand glyph renderer --------------
    find_package(Python3 REQUIRED COMPONENTS Interpreter)
    set(TH075_CP932_TABLE "${TH075_STAGE_DIR}/generated/cp932_table.inc")
    add_custom_command(
        OUTPUT "${TH075_CP932_TABLE}"
        COMMAND ${CMAKE_COMMAND} -E make_directory "${TH075_STAGE_DIR}/generated"
        COMMAND ${Python3_EXECUTABLE} "${TH075_STAGE_DIR}/scripts/gen_cp932.py" "${TH075_CP932_TABLE}"
        DEPENDS "${TH075_STAGE_DIR}/scripts/gen_cp932.py"
        COMMENT "Generating TH07.5 CP932 table"
        VERBATIM)

    file(GLOB TH075_GAME_SOURCES CONFIGURE_DEPENDS "${TH075_STAGE_DIR}/game/*.cpp")
    file(GLOB TH075_HOST_SOURCES CONFIGURE_DEPENDS "${TH075_STAGE_DIR}/src/*.cpp")

    add_library(th075 SHARED
        "${TH075_STAGE_DIR}/android/th075_android_main.cpp"
        "${TH075_STAGE_DIR}/android/th075_engine_shim.cpp"
        ${TH075_HOST_SOURCES}
        ${TH075_GAME_SOURCES}
        "${TH075_STAGE_DIR}/portable/sdl/Renderer.cpp"
        "${TH075_CP932_TABLE}"
    )

    target_include_directories(th075 PRIVATE
        "${TH075_STAGE_DIR}"
        "${TH075_STAGE_DIR}/src"
        "${TH075_STAGE_DIR}/generated"
        "${TH075_STAGE_DIR}/android"
    )

    target_compile_features(th075 PRIVATE cxx_std_17)
    target_compile_definitions(th075 PRIVATE
        TH075_ANDROID=1
        TH_NATIVE_PLATFORM=1
        TH075_DEVELOPMENT_HARNESS=0
    )
    # Same contract as upstream's th075_core: no FMA contraction (bit-exact
    # float order with the original), no strict aliasing, no exceptions/RTTI,
    # signed char - the load-bearing flags for replay/RNG determinism.
    target_compile_options(th075 PRIVATE
        -O2
        -ffp-contract=off
        -fno-strict-aliasing
        -fsigned-char
        -fno-exceptions
        -fno-rtti
        -Wno-class-memaccess
        -Wno-misleading-indentation
        -Wno-parentheses
        -Wno-attributes
        -Wno-unused-parameter
        -Wno-unused-variable
        -Wno-unused-function
        -Wno-sign-compare
    )

    target_link_libraries(th075 PRIVATE
        SDL2::SDL2
        Freetype::Freetype
        GLESv3
        EGL
        android
        log
        m
    )

    target_link_options(th075 PRIVATE
        -Wl,-z,max-page-size=16384
    )
else()
    # Stub libth075.so: exports JNI_OnLoad so the library can be loaded, but
    # TH07.5 gameplay is unavailable until upstream sources are fetched.
    add_library(th075 SHARED "${CMAKE_CURRENT_SOURCE_DIR}/th075_stub.cpp")
    target_compile_features(th075 PRIVATE cxx_std_17)
    target_compile_definitions(th075 PRIVATE __ANDROID__=1 TH075_ANDROID=1)
    target_link_libraries(th075 PRIVATE log)
    target_link_options(th075 PRIVATE -Wl,-z,max-page-size=16384)
endif()
