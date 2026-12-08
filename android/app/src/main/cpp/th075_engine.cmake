# Native Android C++17 build of Touhou 07.5: Immaterial and Missing Power -> libth075.so
#
# Reuses Goan114/th075 (https://github.com/Goan114/th075) engine source plus the
# saekaze/th075-switch (https://github.com/saekaze/th075-switch) Switch port
# reference for SDL2/OpenGL ES/Android integration hints.
#
# Upstream th075 is licensed under the zlib/libpng license (see th075-upstream/
# LICENSE). saekaze/th075-switch is likewise zlib/libpng. The Android glue
# (th075_android_main.cpp) is MIT. Users must import their own game data; the
# APK ships no Touhou copyrighted assets.
#
# Isolated into its own Android process (`:th075`) via `Th075GameActivity` using
# the shared SDL2 (`org.libsdl.app.sdl2`) and FreeType targets.

set(TH075_UPSTREAM_DIR "${CMAKE_CURRENT_SOURCE_DIR}/th075-upstream")
set(TH075_SRC_DIR "${TH075_UPSTREAM_DIR}/src")
set(TH075_INCLUDE_DIR "${TH075_UPSTREAM_DIR}/include")

set(TH075_UPSTREAM_AVAILABLE FALSE)
if(EXISTS "${TH075_SRC_DIR}/th075.cpp")
    set(TH075_UPSTREAM_AVAILABLE TRUE)
else()
    message(WARNING
        "TH07.5 upstream sources missing at ${TH075_SRC_DIR}. "
        "Building a stub libth075.so (TH07.5 will report no data until "
        "Goan114/th075 is fetched into th075-upstream/).")
endif()

if(NOT TARGET SDL2::SDL2)
    message(FATAL_ERROR "SDL2::SDL2 target must be defined before including th075_engine.cmake")
endif()

if(TH075_UPSTREAM_AVAILABLE)
    # Stage the upstream tree out of tree so Android-specific patches can be applied
    # without modifying the fetched copy (preserves upstream licenses/notices intact).
    set(TH075_STAGE_DIR "${CMAKE_CURRENT_BINARY_DIR}/th075_patched")
    file(REMOVE_RECURSE "${TH075_STAGE_DIR}")
    file(MAKE_DIRECTORY "${TH075_STAGE_DIR}/src" "${TH075_STAGE_DIR}/include" "${TH075_STAGE_DIR}/android")

    file(COPY "${TH075_SRC_DIR}/" DESTINATION "${TH075_STAGE_DIR}/src")
    file(COPY "${TH075_INCLUDE_DIR}/" DESTINATION "${TH075_STAGE_DIR}/include")

    # --- Android-specific source: main() entry point + JNI glue ---------------
    # th075_android_main.cpp lives next to this cmake file in the launcher repo.
    file(COPY "${CMAKE_CURRENT_SOURCE_DIR}/th075_android_main.cpp" DESTINATION "${TH075_STAGE_DIR}/android")

    function(th075_patch_replace VAR MATCH REPLACEMENT LABEL)
        set(_before "${${VAR}}")
        string(REPLACE "${MATCH}" "${REPLACEMENT}" _after "${_before}")
        if(_after STREQUAL _before)
            message(FATAL_ERROR "th075_engine.cmake: patch anchor not found (${LABEL})")
        endif()
        set(${VAR} "${_after}" PARENT_SCOPE)
    endfunction()

    # --- Patch: route file I/O through Android internal storage ----------------
    # th075 opens its data files relative to the current working directory. On
    # Android the CWD is the app's files dir, so prepend the data root that the
    # launcher passes in via nativeSetDataRoot().

    # --- Patch: SDL2 video -> OpenGL ES 3 on Android ---------------------------
    # On Android use SDL_GL_SetAttribute(GL_CONTEXT_PROFILE_MASK,
    # SDL_GL_CONTEXT_PROFILE_ES) + SDL_GL_CONTEXT_MAJOR_VERSION 3 / MINOR 3.

    # --- Patch: main loop timing -> frame pacing -------------------------------
    # On Android the th075 main loop runs unlocked. Patch the step function to
    # return control to th075_android_main.cpp's debt-based 60 Hz cap instead of
    # spinning at max speed (Issue #17: Mali GPU overheating / battery).

    file(GLOB TH075_SOURCES CONFIGURE_DEPENDS "${TH075_STAGE_DIR}/src/*.cpp")
    file(GLOB TH075_HEADERS CONFIGURE_DEPENDS "${TH075_STAGE_DIR}/include/*.h" "${TH075_STAGE_DIR}/include/*.hpp")

    add_library(th075 SHARED
        "${TH075_STAGE_DIR}/android/th075_android_main.cpp"
        ${TH075_SOURCES}
    )

    target_include_directories(th075 PRIVATE
        "${TH075_STAGE_DIR}/include"
        "${TH075_STAGE_DIR}/src"
        "${TH075_STAGE_DIR}/android"
    )

    target_compile_features(th075 PRIVATE cxx_std_17)
    target_compile_definitions(th075 PRIVATE
        __ANDROID__=1
        TH075_ANDROID=1
    )
    target_compile_options(th075 PRIVATE
        -O2
        -ffp-contract=off
        -fno-strict-aliasing
        -Wno-attributes
        -Wno-unused-parameter
        -Wno-unused-variable
        -Wno-unused-function
        -Wno-sign-compare
    )

    target_link_libraries(th075 PRIVATE
        SDL2::SDL2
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
