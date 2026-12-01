# SDL2 registers its Java glue by hard-coded class name ("org/libsdl/app/*").
# This app also ships SDL3's glue in that package for TH07, so SDL2's copy must
# move to org/libsdl/app/sdl2. The pinned SDL2 submodule is left untouched: the
# caller copies the tree into the build directory first and this rewrites the
# single file whose names matter.
#
# Inputs:
#   SDL2_SRC_DIR      SDL2 tree root (a build-tree copy)
#   TH06_GENERATED_DIR directory to write into
#   OUTPUT_NAME       file name to write (default SDL_android_sdl2pkg.c)

if(NOT OUTPUT_NAME)
    set(OUTPUT_NAME "SDL_android_sdl2pkg.c")
endif()

set(_source "${SDL2_SRC_DIR}/src/core/android/SDL_android.c")
set(_destination "${TH06_GENERATED_DIR}/${OUTPUT_NAME}")

if(NOT EXISTS "${_source}")
    message(FATAL_ERROR "Pinned SDL2 source is missing: ${_source}")
endif()

file(READ "${_source}" _text)
string(REPLACE "org/libsdl/app/" "org/libsdl/app/sdl2/" _patched "${_text}")
if(_patched STREQUAL _text)
    message(FATAL_ERROR
        "SDL2's Java package path was not found in SDL_android.c. The pinned "
        "SDL2 revision changed; re-check that org/libsdl/app/ is still hard-coded.")
endif()
file(WRITE "${_destination}" "${_patched}")
