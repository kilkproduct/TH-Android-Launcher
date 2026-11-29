# Build the pinned some100/th07 reallyportable engine in this application.
# The engine's SDL callback loop, GL renderer, native input and miniaudio code
# remain upstream-owned; only FileSystem.cpp and background audio focus behavior
# have Android-private adapters maintained in this repository.
set(TH07_ROOT "${CMAKE_CURRENT_LIST_DIR}/th07-upstream")
if(NOT EXISTS "${TH07_ROOT}/src/main.cpp" OR NOT EXISTS "${TH07_ROOT}/vendored/SDL/CMakeLists.txt")
    message(FATAL_ERROR "Pinned TH07 source or SDL submodule is missing; initialize the documented shallow submodules")
endif()

# Match the upstream vendored dependency feature profile while avoiding unused
# codec stacks and optional transitive submodules (JPEG uses the included stb decoder).
set(SDL_SHARED ON CACHE BOOL "Build SDL shared library for SDLActivity" FORCE)
set(SDL_STATIC OFF CACHE BOOL "Avoid duplicate static SDL" FORCE)
set(SDL_TESTS OFF CACHE BOOL "No SDL tests in the Android app" FORCE)
set(SDL_EXAMPLES OFF CACHE BOOL "No SDL examples in the Android app" FORCE)
set(SDL_INSTALL OFF CACHE BOOL "No SDK installation from app build" FORCE)
set(SDLIMAGE_BACKEND_STB ON CACHE BOOL "Use the bundled stb image backend" FORCE)
set(SDLIMAGE_BACKEND_IMAGEIO OFF CACHE BOOL "No Apple image backend" FORCE)
set(SDLIMAGE_ANI OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_AVIF OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_BMP OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_GIF OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_JPG ON CACHE BOOL "TH07 game resources use JPEG images" FORCE)
set(SDLIMAGE_JXL OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_LBM OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_PCX OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_PNG OFF CACHE BOOL "Not used by the selected upstream port" FORCE)
set(SDLIMAGE_PNM OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_QOI OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_SVG OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_TGA OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_TIF OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_WEBP OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_XCF OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_XPM OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_XV OFF CACHE BOOL "Unused image format" FORCE)
set(SDLIMAGE_SAMPLES OFF CACHE BOOL "No SDL_image samples in the app" FORCE)
set(SDLIMAGE_TESTS OFF CACHE BOOL "No SDL_image tests in the app" FORCE)
set(SDLIMAGE_INSTALL OFF CACHE BOOL "No SDL_image install from app build" FORCE)
set(SDLTTF_VENDORED ON CACHE BOOL "Build pinned FreeType source" FORCE)
set(SDLTTF_HARFBUZZ OFF CACHE BOOL "Not required by TH07's legacy font rendering" FORCE)
set(SDLTTF_PLUTOSVG OFF CACHE BOOL "No SVG text dependency" FORCE)
set(SDLTTF_SAMPLES OFF CACHE BOOL "No SDL_ttf samples in the app" FORCE)
set(SDLTTF_INSTALL OFF CACHE BOOL "No SDL_ttf install from app build" FORCE)
set(BUILD_SHARED_LIBS ON)

add_subdirectory("${TH07_ROOT}/vendored/SDL" "${CMAKE_CURRENT_BINARY_DIR}/th07-sdl" EXCLUDE_FROM_ALL)
add_subdirectory("${TH07_ROOT}/vendored/SDL_image" "${CMAKE_CURRENT_BINARY_DIR}/th07-image" EXCLUDE_FROM_ALL)
add_subdirectory("${TH07_ROOT}/vendored/SDL_ttf" "${CMAKE_CURRENT_BINARY_DIR}/th07-ttf" EXCLUDE_FROM_ALL)

set(TH07_SOURCES
    "${TH07_ROOT}/src/AnmManager.cpp"
    "${TH07_ROOT}/src/AnmVm.cpp"
    "${TH07_ROOT}/src/AsciiManager.cpp"
    "${TH07_ROOT}/src/BombData.cpp"
    "${TH07_ROOT}/src/BulletManager.cpp"
    "${TH07_ROOT}/src/Chain.cpp"
    "${TH07_ROOT}/src/Controller.cpp"
    "${TH07_ROOT}/src/EclManager.cpp"
    "${TH07_ROOT}/src/EffectManager.cpp"
    "${TH07_ROOT}/src/Ending.cpp"
    "${TH07_ROOT}/src/EnemyEclInstr.cpp"
    "${TH07_ROOT}/src/EnemyManager.cpp"
    "${TH07_ROOT}/src/GameErrorContext.cpp"
    "${TH07_ROOT}/src/GameManager.cpp"
    "${TH07_ROOT}/src/GameWindow.cpp"
    "${TH07_ROOT}/src/Gui.cpp"
    "${TH07_ROOT}/src/ItemManager.cpp"
    "${TH07_ROOT}/src/MainMenu.cpp"
    "${TH07_ROOT}/src/MidiOutput.cpp"
    "${TH07_ROOT}/src/MusicRoom.cpp"
    "${TH07_ROOT}/src/Player.cpp"
    "${TH07_ROOT}/src/ReplayManager.cpp"
    "${TH07_ROOT}/src/ResultScreen.cpp"
    "${TH07_ROOT}/src/Rng.cpp"
    "${TH07_ROOT}/src/ScreenEffect.cpp"
    "${TH07_ROOT}/src/SoundPlayer.cpp"
    "${TH07_ROOT}/src/Stage.cpp"
    "${TH07_ROOT}/src/Supervisor.cpp"
    "${TH07_ROOT}/src/TextHelper.cpp"
    "${TH07_ROOT}/src/Touch.cpp"
    "${TH07_ROOT}/src/graphics/Gles.cpp"
    "${TH07_ROOT}/src/pbg4/Pbg4Archive.cpp"
    "${TH07_ROOT}/src/pbg4/Pbg4File.cpp"
    "${TH07_ROOT}/src/sj2utf8/sj2utf8.cpp"
    "${TH07_ROOT}/src/utils.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th07_android_filesystem.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th07_android_audio_focus.cpp"
)

# The upstream compressor resets its 8 KiB dictionary for every stream, while
# the pinned decompressor omitted that reset. Apply the matching reset before
# each stream so the table and archive entries decode independently.
set(TH07_LZSS_SOURCE "${TH07_ROOT}/src/pbg4/Lzss.cpp")
file(READ "${TH07_LZSS_SOURCE}" TH07_LZSS_TEXT)
set(TH07_LZSS_ANCHOR [=[u8 *Lzss::Decompress(u8 *src, i32 srcLen, u8 *dst, u32 decompressedSize)
{]=])
string(FIND "${TH07_LZSS_TEXT}" "${TH07_LZSS_ANCHOR}" TH07_LZSS_OFFSET)
if(TH07_LZSS_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 LZSS decoder changed; re-audit per-stream dictionary semantics")
endif()
string(REPLACE "${TH07_LZSS_ANCHOR}" "${TH07_LZSS_ANCHOR}\n    InitializeDictionary();" TH07_LZSS_ANDROID "${TH07_LZSS_TEXT}")
set(TH07_LZSS_COPY "${CMAKE_CURRENT_BINARY_DIR}/th07-lzss-android.cpp")
file(WRITE "${TH07_LZSS_COPY}" "${TH07_LZSS_ANDROID}")
list(APPEND TH07_SOURCES "${TH07_LZSS_COPY}")

# Android lifecycle stops miniaudio's device while the SDL activity is backgrounded.
# Do not edit the submodule: use a checked, exact source patch at configure time.
set(TH07_MAIN_SOURCE "${TH07_ROOT}/src/main.cpp")
file(READ "${TH07_MAIN_SOURCE}" TH07_MAIN_TEXT)
set(TH07_AUDIO_HEADER_ANCHOR "#include \"Supervisor.hpp\"")
string(FIND "${TH07_MAIN_TEXT}" "${TH07_AUDIO_HEADER_ANCHOR}" TH07_AUDIO_HEADER_OFFSET)
if(TH07_AUDIO_HEADER_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 main.cpp changed; review the audio-focus adapter include")
endif()
string(REPLACE "${TH07_AUDIO_HEADER_ANCHOR}" "${TH07_AUDIO_HEADER_ANCHOR}\n#include \"th07_android_audio_focus.hpp\"" TH07_MAIN_TEXT "${TH07_MAIN_TEXT}")
set(TH07_AUDIO_INIT_ANCHOR "    g_SoundPlayer.InitializeSound();")
string(FIND "${TH07_MAIN_TEXT}" "${TH07_AUDIO_INIT_ANCHOR}" TH07_AUDIO_INIT_OFFSET)
if(TH07_AUDIO_INIT_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 SDL audio initialization changed; review the focus synchronization")
endif()
string(REPLACE "${TH07_AUDIO_INIT_ANCHOR}" "${TH07_AUDIO_INIT_ANCHOR}\n    th07_android_audio_initialized();" TH07_MAIN_TEXT "${TH07_MAIN_TEXT}")
set(TH07_BACKGROUND_BLOCK [=[        while (g_SoundPlayer.ProcessQueues())
            ;
        Touch::CancelTouches();]=])
set(TH07_BACKGROUND_ADAPTER [=[        while (g_SoundPlayer.ProcessQueues())
            ;
        th07_android_set_audio_focus(0);
        Touch::CancelTouches();]=])
string(FIND "${TH07_MAIN_TEXT}" "${TH07_BACKGROUND_BLOCK}" TH07_BACKGROUND_OFFSET)
if(TH07_BACKGROUND_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 SDL background event block changed; review the Android audio-focus patch")
endif()
string(REPLACE "${TH07_BACKGROUND_BLOCK}" "${TH07_BACKGROUND_ADAPTER}" TH07_MAIN_ANDROID "${TH07_MAIN_TEXT}")
set(TH07_FOREGROUND_BLOCK [=[    case SDL_EVENT_WILL_ENTER_FOREGROUND:
    case SDL_EVENT_DID_ENTER_FOREGROUND:
        g_GameWindow.isAppActive = 1;]=])
set(TH07_FOREGROUND_ADAPTER [=[    case SDL_EVENT_WILL_ENTER_FOREGROUND:
    case SDL_EVENT_DID_ENTER_FOREGROUND:
        g_GameWindow.isAppActive = 1;
        th07_android_set_audio_focus(1);]=])
string(FIND "${TH07_MAIN_ANDROID}" "${TH07_FOREGROUND_BLOCK}" TH07_FOREGROUND_OFFSET)
if(TH07_FOREGROUND_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 foreground event block changed; review the Android audio-focus patch")
endif()
string(REPLACE "${TH07_FOREGROUND_BLOCK}" "${TH07_FOREGROUND_ADAPTER}" TH07_MAIN_ANDROID "${TH07_MAIN_ANDROID}")
set(TH07_AUDIO_SHUTDOWN_ANCHOR "    g_SoundPlayer.Release();")
string(FIND "${TH07_MAIN_ANDROID}" "${TH07_AUDIO_SHUTDOWN_ANCHOR}" TH07_AUDIO_SHUTDOWN_OFFSET)
if(TH07_AUDIO_SHUTDOWN_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 shutdown sequence changed; review Android audio teardown")
endif()
string(REPLACE "${TH07_AUDIO_SHUTDOWN_ANCHOR}" "    th07_android_audio_shutdown();\n${TH07_AUDIO_SHUTDOWN_ANCHOR}" TH07_MAIN_ANDROID "${TH07_MAIN_ANDROID}")
set(TH07_MAIN_COPY "${CMAKE_CURRENT_BINARY_DIR}/th07-main-android.cpp")
file(WRITE "${TH07_MAIN_COPY}" "${TH07_MAIN_ANDROID}")
list(APPEND TH07_SOURCES "${TH07_MAIN_COPY}")

add_library(main SHARED ${TH07_SOURCES})
target_include_directories(main PRIVATE "${TH07_ROOT}/src" "${TH07_ROOT}/src/pbg4" "${CMAKE_CURRENT_LIST_DIR}")
target_compile_options(main PRIVATE -Wno-error)
target_link_libraries(main PRIVATE SDL3::SDL3 SDL3_image::SDL3_image SDL3_ttf::SDL3_ttf GLESv3 log android)

foreach(target_name IN ITEMS main SDL3-shared SDL3_image-shared SDL3_ttf-shared)
    if(TARGET ${target_name})
        target_link_options(${target_name} PRIVATE -Wl,-z,max-page-size=16384)
    endif()
endforeach()
