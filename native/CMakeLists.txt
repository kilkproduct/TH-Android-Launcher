cmake_minimum_required(VERSION 3.22)
project(th06_import_validation LANGUAGES CXX)
include(CTest)

# SDL2 is needed only for the TH06 storage-adapter test's headers; building SDL2
# itself is the Android job's task, and this target compiles the engine's PBG3
# reader directly.
find_path(TH06_SDL2_INCLUDE_DIR SDL.h
    HINTS ../android/app/src/main/cpp/sdl2/include)
if(NOT TH06_SDL2_INCLUDE_DIR)
    message(FATAL_ERROR "SDL2 headers missing; initialize the pinned sdl2 submodule")
endif()
add_executable(pbg3_validator_test
    ../android/app/src/main/cpp/pbg3_validator.cpp
    ../android/app/src/main/cpp/pbg3_validator_test.cpp)
target_include_directories(pbg3_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(pbg3_validator_test PRIVATE cxx_std_17)
target_compile_options(pbg3_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME pbg3_validator COMMAND pbg3_validator_test)

add_executable(pbg4_validator_test
    ../android/app/src/main/cpp/pbg4_validator.cpp
    ../android/app/src/main/cpp/pbg4_validator_test.cpp)
target_include_directories(pbg4_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(pbg4_validator_test PRIVATE cxx_std_17)
target_compile_options(pbg4_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME pbg4_validator COMMAND pbg4_validator_test)

add_executable(pbgz_validator_test
    ../android/app/src/main/cpp/pbgz_validator.cpp
    ../android/app/src/main/cpp/pbgz_validator_test.cpp)
target_include_directories(pbgz_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(pbgz_validator_test PRIVATE cxx_std_17)
target_compile_options(pbgz_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME pbgz_validator COMMAND pbgz_validator_test)

add_executable(th09_archive_validator_test
    ../android/app/src/main/cpp/th09_archive_validator.cpp
    ../android/app/src/main/cpp/th09_archive_validator_test.cpp)
target_include_directories(th09_archive_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th09_archive_validator_test PRIVATE cxx_std_17)
target_compile_options(th09_archive_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th09_archive_validator COMMAND th09_archive_validator_test)

add_executable(th10_archive_validator_test
    ../android/app/src/main/cpp/th10_archive_validator.cpp
    ../android/app/src/main/cpp/th10_archive_validator_test.cpp)
target_include_directories(th10_archive_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th10_archive_validator_test PRIVATE cxx_std_17)
target_compile_options(th10_archive_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th10_archive_validator COMMAND th10_archive_validator_test)

if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/../android/app/src/main/cpp/th10-upstream/game/ArchiveLifecycle.cpp")
    add_executable(th10_engine_host_test
        ../android/app/src/main/cpp/th10_engine_host_test.cpp
        ../android/app/src/main/cpp/th10_archive_validator.cpp
        ../android/app/src/main/cpp/th10-upstream/game/PointerHandles.cpp
        ../android/app/src/main/cpp/th10-upstream/game/TextFormat.cpp
        ../android/app/src/main/cpp/th10-upstream/game/ArchiveStreams.cpp
        ../android/app/src/main/cpp/th10-upstream/game/ArchiveLifecycle.cpp
        ../android/app/src/main/cpp/th10-upstream/game/ArchiveCatalog.cpp
        ../android/app/src/main/cpp/th10-upstream/game/ResourceArchive.cpp
        ../android/app/src/main/cpp/th10-upstream/game/ResourceCodec.cpp
        ../android/app/src/main/cpp/th10-upstream/game/ResourceEncoder.cpp
        ../android/app/src/main/cpp/th10-upstream/game/ResourceFiles.cpp
        ../android/app/src/main/cpp/th10-upstream/platform/FileSystem.cpp
        ../android/app/src/main/cpp/th10-upstream/platform/FileExports.cpp
        ../android/app/src/main/cpp/th10-upstream/platform/MenuData.cpp
        ../android/app/src/main/cpp/th10-upstream/src/FileHost.cpp)
    target_include_directories(th10_engine_host_test PRIVATE
        ../android/app/src/main/cpp
        ../android/app/src/main/cpp/th10-upstream
        ../android/app/src/main/cpp/th10-upstream/src)
    target_compile_features(th10_engine_host_test PRIVATE cxx_std_17)
    target_compile_definitions(th10_engine_host_test PRIVATE TH_NATIVE_PLATFORM=1 TH_SDL3=1)
    target_compile_options(th10_engine_host_test PRIVATE
        -O2 -ffp-contract=off -fno-strict-aliasing -fno-exceptions -fno-rtti
        -Wno-attributes -UNDEBUG)
    add_test(NAME th10_engine_host COMMAND th10_engine_host_test)
endif()

add_executable(th11_archive_validator_test
    ../android/app/src/main/cpp/th11_archive_validator.cpp
    ../android/app/src/main/cpp/th11_archive_validator_test.cpp)
target_include_directories(th11_archive_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th11_archive_validator_test PRIVATE cxx_std_17)
target_compile_options(th11_archive_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th11_archive_validator COMMAND th11_archive_validator_test)

if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/../android/app/src/main/cpp/th11-upstream/game/Archive.cpp")
    add_executable(th11_engine_host_test
        ../android/app/src/main/cpp/th11_engine_host_test.cpp
        ../android/app/src/main/cpp/th11_archive_validator.cpp
        ../android/app/src/main/cpp/th11-upstream/game/Archive.cpp
        ../android/app/src/main/cpp/th11-upstream/game/Lzss.cpp
        ../android/app/src/main/cpp/th11-upstream/game/ResourceCrypt.cpp)
    target_include_directories(th11_engine_host_test PRIVATE
        ../android/app/src/main/cpp
        ../android/app/src/main/cpp/th11-upstream)
    target_compile_features(th11_engine_host_test PRIVATE cxx_std_17)
    target_compile_definitions(th11_engine_host_test PRIVATE TH_NATIVE_PLATFORM=1 TH11_DEVELOPMENT_HARNESS=0)
    target_compile_options(th11_engine_host_test PRIVATE
        -O2 -ffp-contract=off -fno-strict-aliasing -fno-exceptions -fno-rtti
        -Wno-attributes -UNDEBUG)
    add_test(NAME th11_engine_host COMMAND th11_engine_host_test)
endif()

add_executable(th12_archive_validator_test
    ../android/app/src/main/cpp/th12_archive_validator.cpp
    ../android/app/src/main/cpp/th12_archive_validator_test.cpp)
target_include_directories(th12_archive_validator_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th12_archive_validator_test PRIVATE cxx_std_20)
target_compile_options(th12_archive_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th12_archive_validator COMMAND th12_archive_validator_test)

add_executable(tha1_archive_test
    ../android/app/src/main/cpp/tha1_archive.cpp
    ../android/app/src/main/cpp/tha1_archive_test.cpp)
target_include_directories(tha1_archive_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(tha1_archive_test PRIVATE cxx_std_17)
target_compile_options(tha1_archive_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME tha1_archive COMMAND tha1_archive_test)

if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/../android/app/src/main/cpp/th12-upstream/src/Archive.cpp")
    add_executable(th12_engine_host_test
        ../android/app/src/main/cpp/th12_engine_host_test.cpp
        ../android/app/src/main/cpp/th12_archive_validator.cpp
        ../android/app/src/main/cpp/th12-upstream/src/Archive.cpp
        ../android/app/src/main/cpp/th12-upstream/src/ExeTables.cpp
        ../android/app/src/main/cpp/th12-upstream/src/Profile.cpp)
    target_include_directories(th12_engine_host_test PRIVATE
        ../android/app/src/main/cpp
        ../android/app/src/main/cpp/th12-upstream
        ../android/app/src/main/cpp/th12-upstream/src)
    target_compile_features(th12_engine_host_test PRIVATE cxx_std_20)
    target_compile_options(th12_engine_host_test PRIVATE
        -O2 -ffp-contract=off -fno-strict-aliasing -fsigned-char -UNDEBUG)
    add_test(NAME th12_engine_host COMMAND th12_engine_host_test)
endif()

add_executable(th07_filesystem_path_test
    ../android/app/src/main/cpp/th07_filesystem_path_test.cpp)
target_include_directories(th07_filesystem_path_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th07_filesystem_path_test PRIVATE cxx_std_17)
target_compile_options(th07_filesystem_path_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th07_filesystem_path COMMAND th07_filesystem_path_test)

# TH07 launch-failure recorder: what the launcher is told when TH07 does not
# start. No Android headers needed; the JNI entry is compiled only on Android.
add_executable(th07_android_failure_test
    ../android/app/src/main/cpp/th07_android_failure_test.cpp
    ../android/app/src/main/cpp/th07_android_failure.cpp)
target_include_directories(th07_android_failure_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th07_android_failure_test PRIVATE cxx_std_17)
target_compile_options(th07_android_failure_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th07_android_failure COMMAND th07_android_failure_test)

# The movement channel the Android board hands both engines: a direction and the
# fraction of full speed to walk at. No Android or SDL headers; the JNI bridges and the
# two engine patches are what call it.
add_executable(android_move_vector_test
    ../android/app/src/main/cpp/android_move_vector_test.cpp
    ../android/app/src/main/cpp/android_move_vector.cpp)
target_include_directories(android_move_vector_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(android_move_vector_test PRIVATE cxx_std_17)
target_compile_options(android_move_vector_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME android_move_vector COMMAND android_move_vector_test)

# The speed the TH06 analog patch walks at, checked against the engine's own button
# table. The patch itself is a CMake text substitution no host test can call, but the
# numeric claim it makes is exactly what this pins: that a direction vector at the
# game's speed gives the same velocity the eight buttons give. The first version of the
# patch used the diagonal speed as the scalar and walked every diagonal at 70% speed.
add_executable(th06_analog_speed_test
    ../android/app/src/main/cpp/th06_analog_speed_test.cpp)
target_include_directories(th06_analog_speed_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th06_analog_speed_test PRIVATE cxx_std_17)
target_compile_options(th06_analog_speed_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th06_analog_speed COMMAND th06_analog_speed_test)

# TH06 Android storage adapter, exercised against the pinned engine's real PBG3
# reader. The engine sources are compiled from the pinned submodule.
add_executable(th06_android_storage_test
    ../android/app/src/main/cpp/th06_android_storage_test.cpp
    ../android/app/src/main/cpp/th06_android_storage.cpp
    ../android/app/src/main/cpp/th06-upstream/src/pbg3/Pbg3Archive.cpp
    ../android/app/src/main/cpp/th06-upstream/src/pbg3/Pbg3Parser.cpp
    ../android/app/src/main/cpp/th06-upstream/src/pbg3/IPbg3Parser.cpp
    ../android/app/src/main/cpp/th06-upstream/src/pbg3/FileAbstraction.cpp
    ../android/app/src/main/cpp/th06-upstream/src/utils.cpp
    ../android/app/src/main/cpp/th06-upstream/src/ZunMath.cpp
    ../android/app/src/main/cpp/th06-upstream/src/Chain.cpp)
# The engine includes <SDL2/SDL_*.h>, while the pinned SDL2 tree puts those
# headers directly in include/. Generate a header shim mirroring the layout the
# engine expects rather than copying any source.
set(TH06_SDL2_SHIM_DIR "${CMAKE_CURRENT_BINARY_DIR}/sdl2-shim")
file(WRITE "${TH06_SDL2_SHIM_DIR}/SDL2/SDL_engine_shim.h" "/* generated: see native/CMakeLists.txt */\n")
file(REMOVE "${TH06_SDL2_SHIM_DIR}/SDL2/SDL_engine_shim.h")
file(GLOB TH06_SDL2_HEADERS RELATIVE "${TH06_SDL2_INCLUDE_DIR}" "${TH06_SDL2_INCLUDE_DIR}/*.h")
file(MAKE_DIRECTORY "${TH06_SDL2_SHIM_DIR}/SDL2")
foreach(_header IN LISTS TH06_SDL2_HEADERS)
    file(CREATE_LINK "${TH06_SDL2_INCLUDE_DIR}/${_header}"
        "${TH06_SDL2_SHIM_DIR}/SDL2/${_header}" SYMBOLIC COPY_ON_ERROR)
endforeach()
# SDL_image and SDL_ttf expose their headers at their own roots; the engine
# includes them as <SDL2/SDL_image.h> and <SDL2/SDL_ttf.h>.
file(CREATE_LINK
    "${CMAKE_CURRENT_SOURCE_DIR}/../android/app/src/main/cpp/sdl2_image/include/SDL_image.h"
    "${TH06_SDL2_SHIM_DIR}/SDL2/SDL_image.h" SYMBOLIC COPY_ON_ERROR)
file(CREATE_LINK
    "${CMAKE_CURRENT_SOURCE_DIR}/../android/app/src/main/cpp/sdl2_ttf/SDL_ttf.h"
    "${TH06_SDL2_SHIM_DIR}/SDL2/SDL_ttf.h" SYMBOLIC COPY_ON_ERROR)

target_include_directories(th06_android_storage_test PRIVATE
    ../android/app/src/main/cpp
    ../android/app/src/main/cpp/th06-upstream/src
    ${TH06_SDL2_INCLUDE_DIR}
    ${TH06_SDL2_SHIM_DIR})
target_compile_features(th06_android_storage_test PRIVATE cxx_std_20)
target_compile_options(th06_android_storage_test PRIVATE -fsigned-char -Wall -Wextra -UNDEBUG)
# No SDL2 library link: the adapter and PBG3 reader only need SDL2's headers for
# type declarations, and neither calls into SDL2 itself.
target_link_libraries(th06_android_storage_test PRIVATE m)
add_test(NAME th06_android_storage COMMAND th06_android_storage_test)

# The TH06 on-screen display mapping. Pure arithmetic, and the thing that decides
# where the game appears on a phone: a device report showed a 640x480 image in the
# corner of a 2412x1080 screen. No SDL2, no GL, no Android headers.
add_executable(th06_android_viewport_test
    ../android/app/src/main/cpp/th06_android_viewport_test.cpp)
target_include_directories(th06_android_viewport_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th06_android_viewport_test PRIVATE cxx_std_17)
target_compile_options(th06_android_viewport_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th06_android_viewport COMMAND th06_android_viewport_test)

# Issue #18: the GPU-mode -> render-resolution preset and the
# TH19_RENDER_W/H environment contract the staged TH19 GraphicsDevice reads.
# Header-only, no SDL/GL/Android.
add_executable(th19_render_config_test
    ../android/app/src/main/cpp/th19_render_config_test.cpp)
target_include_directories(th19_render_config_test PRIVATE ../android/app/src/main/cpp)
target_compile_features(th19_render_config_test PRIVATE cxx_std_17)
target_compile_options(th19_render_config_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion -UNDEBUG)
add_test(NAME th19_render_config COMMAND th19_render_config_test)

# Clean-room Touhou 18 native engine tests (assets, THA1/thbgm.fmt/ANM/THTX, 60 Hz sim).
add_executable(th18_engine_test
    ../android/app/src/main/cpp/tha1_archive.cpp
    ../android/app/src/main/cpp/th18/th18_assets.cpp
    ../android/app/src/main/cpp/th18/th18_sim.cpp
    ../android/app/src/main/cpp/th18/th18_engine_test.cpp)
target_include_directories(th18_engine_test PRIVATE
    ../android/app/src/main/cpp
    ../android/app/src/main/cpp/th18)
target_compile_features(th18_engine_test PRIVATE cxx_std_17)
target_compile_options(th18_engine_test PRIVATE -Wall -Wextra -Werror -UNDEBUG)
add_test(NAME th18_engine COMMAND th18_engine_test)
