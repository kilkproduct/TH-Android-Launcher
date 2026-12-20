cmake_minimum_required(VERSION 3.22.1)
project(touhou_native LANGUAGES C CXX)

# The 64-bit ARM toolchain in NDK r28 emits 16 KiB-aligned PT_LOAD segments, but
# the 32-bit ARM toolchain does not. Android 15 requires 16 KiB alignment for all
# native libraries, and scripts/check-apk.sh enforces it for every shipped .so,
# so enforce it for every target (engines, SDL, FreeType) in armeabi-v7a builds.
# arm64-v8a builds are unaffected (they already satisfy the stricter default).
if(ANDROID AND CMAKE_ANDROID_ARCH_ABI STREQUAL "armeabi-v7a")
    add_link_options(-Wl,-z,max-page-size=16384)
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
add_library(th06_validation SHARED pbg3_validator.cpp pbgz_validator.cpp
    th09_archive_validator.cpp th10_archive_validator.cpp th11_archive_validator.cpp
    th12_archive_validator.cpp tha1_archive.cpp
    jni_bridge.cpp th06_android_crash.cpp)
# The JNI bridge calls into the TH06 engine's storage adapter.

target_compile_options(th06_validation PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion)
target_link_options(th06_validation PRIVATE -Wl,-z,max-page-size=16384)

include(${CMAKE_CURRENT_SOURCE_DIR}/th07_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th06_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th075_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th095_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th09_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th10_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th11_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th12_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th13_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th14_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th15_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th16_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th17_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th18_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th19_engine.cmake)
include(${CMAKE_CURRENT_SOURCE_DIR}/th20_engine.cmake)

# Cross-library reference: jni_bridge.cpp (libth06_validation.so) calls
# th06_android_storage_set_paths(), which lives in libmain.so.
target_link_libraries(th06_validation PRIVATE th06main)

include(CTest)
if(BUILD_TESTING AND NOT ANDROID)
    add_executable(pbg4_validator_test pbg4_validator.cpp pbg4_validator_test.cpp)
    target_include_directories(pbg4_validator_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_features(pbg4_validator_test PRIVATE cxx_std_17)
    target_compile_options(pbg4_validator_test PRIVATE -Wall -Wextra -Werror -Wconversion -Wsign-conversion)
    add_test(NAME pbg4_validator COMMAND pbg4_validator_test)
endif()
