# Real TH06 engine: the GensokyoClub/th06 portable fork (GPL-3.0), pinned as a
# submodule at android/app/src/main/cpp/th06-upstream.
#
# This is the decompilation's own portable port, not an authored simulation: it
# decodes ANM sprites and ECL stage scripts from the imported PBG3 archives and
# renders them through its GLES2 backend. Its wire formats are 64-bit safe
# (u32 offset arrays with static_asserts), so arm64-v8a needs no layout surgery;
# what follows is the Android platform wiring the fork does not ship:
#   * SDL2 2.30.9 / SDL2_image 2.8.2 / SDL2_ttf 2.22.0 built from pinned sources
#   * Embeds.hpp generated at configure time (upstream generates it via premake)
#   * the SDL2 Java glue in package org.libsdl.app.sdl2 (SDL3 owns org.libsdl.app)
#   * the default MIDI stub, because Android has no ALSA/CoreAudio/Win32 MIDI

if(NOT EXISTS "${CMAKE_CURRENT_LIST_DIR}/th06-upstream/src/main.cpp")
    message(FATAL_ERROR "Pinned TH06 source is missing; initialize the documented shallow submodules")
endif()

set(TH06_ROOT "${CMAKE_CURRENT_LIST_DIR}/th06-upstream")
set(TH06_SDL2_ROOT "${CMAKE_CURRENT_LIST_DIR}/sdl2")
set(TH06_SDL2_IMAGE_ROOT "${CMAKE_CURRENT_LIST_DIR}/sdl2_image")
set(TH06_SDL2_TTF_ROOT "${CMAKE_CURRENT_LIST_DIR}/sdl2_ttf")

# ---------------------------------------------------------------- SDL2 sources
# SDL3 is already built here for TH07; SDL2 is a separate, independently
# versioned library and both must coexist in one APK (libSDL2.so, libSDL3.so).
set(SDL_SHARED ON CACHE BOOL "" FORCE)
set(SDL_STATIC OFF CACHE BOOL "" FORCE)
set(SDL_TEST OFF CACHE BOOL "" FORCE)
set(SDL_TESTS OFF CACHE BOOL "" FORCE)
set(SDL_EXAMPLES OFF CACHE BOOL "" FORCE)
set(SDL_INSTALL OFF CACHE BOOL "" FORCE)
# SDL2's Android core sources are a directory glob, and SDL_android.c hard-codes
# the Java package org/libsdl/app/* -- which SDL3's glue already occupies for
# TH07. Rather than patching the pinned submodule (it must stay pristine) or
# renaming exported JNI symbols, build from a configure-time copy of the SDL2
# tree with just that one file rewritten to org/libsdl/app/sdl2/*.
set(TH06_SDL2_PATCHED "${CMAKE_CURRENT_BINARY_DIR}/th06-sdl2-src")
# Done with file() rather than a cmake subprocess: the copy must exist before
# add_subdirectory() reads it, and this keeps the whole operation in one
# configure pass with explicit failure points.
file(REMOVE_RECURSE "${TH06_SDL2_PATCHED}")
if(NOT EXISTS "${TH06_SDL2_ROOT}/CMakeLists.txt")
    message(FATAL_ERROR
        "Pinned SDL2 sources are missing at ${TH06_SDL2_ROOT}. "
        "Initialize the sdl2 submodule.")
endif()
file(COPY "${TH06_SDL2_ROOT}/" DESTINATION "${TH06_SDL2_PATCHED}")

set(_th06_sdl_android_c "${TH06_SDL2_PATCHED}/src/core/android/SDL_android.c")
if(NOT EXISTS "${_th06_sdl_android_c}")
    message(FATAL_ERROR
        "SDL_android.c was not copied.\n"
        "  source: ${TH06_SDL2_ROOT}/src/core/android/SDL_android.c\n"
        "  copy:   ${_th06_sdl_android_c}")
endif()
file(READ "${_th06_sdl_android_c}" _th06_android_text)
string(REPLACE "org/libsdl/app/" "org/libsdl/app/sdl2/" _th06_android_patched "${_th06_android_text}")
if(_th06_android_patched STREQUAL _th06_android_text)
    message(FATAL_ERROR
        "SDL2's Java package path was not found in SDL_android.c "
        "(${_th06_sdl_android_c}, ${_th06_android_text} bytes). The pinned SDL2 "
        "revision changed; re-check that org/libsdl/app/ is still hard-coded.")
endif()
string(REPLACE "org_libsdl_app" "org_libsdl_app_sdl2" _th06_android_patched "${_th06_android_patched}")
file(WRITE "${_th06_sdl_android_c}" "${_th06_android_patched}")

# The same rewrite, one file further. SDL_android.c registers most of its natives
# by class name at runtime, which is why patching its package strings was enough --
# but the HID code exports plain Java_org_libsdl_app_HIDDeviceManager_* symbols,
# which no class-name registration can redirect. Miss this and
# HIDDeviceManager.HIDDeviceRegisterCallback() throws UnsatisfiedLinkError inside
# SDLActivity.onCreate, so the game never loads: the activity closes with no window
# and no log, which reads as "Play does nothing".
#
# The prefix here is spelled with underscores because it is pasted into a symbol
# name, and it is rewritten to a *third* name rather than to org_libsdl_app_sdl2's
# Java spelling: SDL3's own library exports the org_libsdl_app_HIDDeviceManager_*
# set for TH07, and libmain.so is already loaded in that process. Two libraries
# exporting one symbol name is resolved by whichever the linker bound first, so
# SDL2 must not share it.
set(_th06_hid_source "${TH06_SDL2_PATCHED}/src/hidapi/android/hid.cpp")
if(NOT EXISTS "${_th06_hid_source}")
    message(FATAL_ERROR
        "SDL2's HID source is missing at ${_th06_hid_source}. The pinned SDL2 "
        "revision changed; re-check where the HIDDeviceManager natives live.")
endif()
file(READ "${_th06_hid_source}" _th06_hid_text)
string(REPLACE "#define SDL_JAVA_PREFIX                                 org_libsdl_app"
       "#define SDL_JAVA_PREFIX                                 org_libsdl_app_sdl2"
       _th06_hid_patched "${_th06_hid_text}")
if(_th06_hid_patched STREQUAL _th06_hid_text)
    message(FATAL_ERROR
        "SDL2's HID Java prefix was not found in hid.cpp. It must be rewritten to "
        "match the org.libsdl.app.sdl2 Java glue, or TH06's HIDDeviceManager will "
        "fail to bind its natives at startup.")
endif()
file(WRITE "${_th06_hid_source}" "${_th06_hid_patched}")

add_subdirectory("${TH06_SDL2_PATCHED}" "${CMAKE_CURRENT_BINARY_DIR}/th06-sdl2" EXCLUDE_FROM_ALL)

set(SDL2IMAGE_SAMPLES OFF CACHE BOOL "" FORCE)
set(SDL2IMAGE_TESTS OFF CACHE BOOL "" FORCE)
set(SDL2IMAGE_INSTALL OFF CACHE BOOL "" FORCE)
set(SDL2IMAGE_VENDORED OFF CACHE BOOL "" FORCE)
set(SDL2IMAGE_AVIF OFF CACHE BOOL "" FORCE)
set(SDL2IMAGE_JXL OFF CACHE BOOL "" FORCE)
set(SDL2IMAGE_TIF OFF CACHE BOOL "" FORCE)
set(SDL2IMAGE_WEBP OFF CACHE BOOL "" FORCE)
set(SDL2IMAGE_BACKEND_STB ON CACHE BOOL "" FORCE)
add_subdirectory("${TH06_SDL2_IMAGE_ROOT}" "${CMAKE_CURRENT_BINARY_DIR}/th06-sdl2-image" EXCLUDE_FROM_ALL)

set(SDL2TTF_SAMPLES OFF CACHE BOOL "" FORCE)
set(SDL2TTF_TESTS OFF CACHE BOOL "" FORCE)
set(SDL2TTF_INSTALL OFF CACHE BOOL "" FORCE)
set(SDL2TTF_VENDORED ON CACHE BOOL "" FORCE)
set(SDL2TTF_HARFBUZZ OFF CACHE BOOL "" FORCE)
# SDL2_ttf embeds FreeType, whose cmake_minimum_required() predates 3.5; CMake 4
# rejects that unless the floor is raised for the subproject.
if(NOT DEFINED CMAKE_POLICY_VERSION_MINIMUM)
    set(CMAKE_POLICY_VERSION_MINIMUM 3.5)
endif()
# SDL2_ttf vendors FreeType and adds it unconditionally, but TH07's SDL_ttf has
# already created the global `freetype` target from its own vendored copy; CMake
# target names are global, so the second add_subdirectory() collides. Patch this
# build-tree copy to reuse the existing FreeType. As with SDL_android.c, the
# pinned submodule is left untouched.
set(TH06_SDL2_TTF_PATCHED "${CMAKE_CURRENT_BINARY_DIR}/th06-sdl2-ttf-src")
file(REMOVE_RECURSE "${TH06_SDL2_TTF_PATCHED}")
file(COPY "${TH06_SDL2_TTF_ROOT}/" DESTINATION "${TH06_SDL2_TTF_PATCHED}")
set(_th06_ttf_cmake "${TH06_SDL2_TTF_PATCHED}/CMakeLists.txt")
file(READ "${_th06_ttf_cmake}" _th06_ttf_text)
string(REPLACE
    "if(SDL2TTF_FREETYPE)\n    if(SDL2TTF_FREETYPE_VENDORED)"
    "if(SDL2TTF_FREETYPE)\n    if(TARGET Freetype::Freetype AND SDL2TTF_FREETYPE_VENDORED)\n        message(STATUS \"Reusing the FreeType already built for TH07\")\n    elseif(SDL2TTF_FREETYPE_VENDORED)"
    _th06_ttf_patched "${_th06_ttf_text}")
if(_th06_ttf_patched STREQUAL _th06_ttf_text)
    message(FATAL_ERROR
        "Could not patch SDL2_ttf's CMakeLists.txt at ${_th06_ttf_cmake} to reuse "
        "an existing FreeType. The pinned revision changed; re-check the "
        "SDL2TTF_FREETYPE_VENDORED block.")
endif()
file(WRITE "${_th06_ttf_cmake}" "${_th06_ttf_patched}")
add_subdirectory("${TH06_SDL2_TTF_PATCHED}" "${CMAKE_CURRENT_BINARY_DIR}/th06-sdl2-ttf" EXCLUDE_FROM_ALL)

# ------------------------------------------------------- storage-adapter bypass
# Two places in the engine open files with a bare relative path, which the
# storage adapter cannot intercept because they never reach FileSystem:
#
#   * TextHelper::CreateTextBuffer() calls TTF_OpenFont("msgothic.ttc"). On
#     Android the process working directory is "/", so the font is never found,
#     the redistributable fallback is not shipped either, and the engine calls
#     Fatal() and returns from main() -- the app closes with no game visible.
#   * SoundPlayer::LoadWav() uses SDL_RWFromFile(path) for bgm/th06_*.wav.
#
# Rewrite both to ask the adapter where the file lives. Do not edit the pinned
# submodule: this is a checked configure-time source patch, like the TH07 LZSS
# and GameErrorContext ones, and configuration fails if either anchor moves.
set(TH06_TEXT_HELPER_SOURCE "${TH06_ROOT}/src/TextHelper.cpp")
file(READ "${TH06_TEXT_HELPER_SOURCE}" TH06_TEXT_HELPER_TEXT)
set(TH06_FONT_ANCHOR "TTF_OpenFont(TH_PRIMARY_FONT_FILENAME, 10)")
string(FIND "${TH06_TEXT_HELPER_TEXT}" "${TH06_FONT_ANCHOR}" TH06_FONT_OFFSET)
if(TH06_FONT_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 TextHelper font load changed; review the Android font path patch")
endif()
# .c_str() because TTF_OpenFont takes a const char* while the adapter returns a
# std::string (it has to build the resolved name).
string(REPLACE "TTF_OpenFont(TH_PRIMARY_FONT_FILENAME, 10)"
    "TTF_OpenFont(FileSystem::ResolveDataPath(TH_PRIMARY_FONT_FILENAME).c_str(), 10)"
    TH06_TEXT_HELPER_ANDROID "${TH06_TEXT_HELPER_TEXT}")
string(REPLACE "TTF_OpenFont(TH_FALLBACK_FONT_FILENAME, 10)"
    "TTF_OpenFont(FileSystem::ResolveDataPath(TH_FALLBACK_FONT_FILENAME).c_str(), 10)"
    TH06_TEXT_HELPER_ANDROID "${TH06_TEXT_HELPER_ANDROID}")
set(TH06_HELPER_INCLUDE_ANCHOR "#include \"TextHelper.hpp\"")
string(FIND "${TH06_TEXT_HELPER_ANDROID}" "${TH06_HELPER_INCLUDE_ANCHOR}" TH06_HELPER_INCLUDE_OFFSET)
if(TH06_HELPER_INCLUDE_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 TextHelper include block changed")
endif()
string(REPLACE "${TH06_HELPER_INCLUDE_ANCHOR}" "${TH06_HELPER_INCLUDE_ANCHOR}
#include \"FileSystem.hpp\"
#include \"th06_android_storage_extra.hpp\"" TH06_TEXT_HELPER_ANDROID "${TH06_TEXT_HELPER_ANDROID}")
set(TH06_TEXT_HELPER_COPY "${CMAKE_CURRENT_BINARY_DIR}/th06-text-helper-android.cpp")
file(WRITE "${TH06_TEXT_HELPER_COPY}" "${TH06_TEXT_HELPER_ANDROID}")

set(TH06_SOUND_SOURCE "${TH06_ROOT}/src/SoundPlayer.cpp")
file(READ "${TH06_SOUND_SOURCE}" TH06_SOUND_TEXT)
set(TH06_WAV_ANCHOR "fileStream = SDL_RWFromFile(path, \"r\");")
string(FIND "${TH06_SOUND_TEXT}" "${TH06_WAV_ANCHOR}" TH06_WAV_OFFSET)
if(TH06_WAV_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 wave load changed; review the Android audio path patch")
endif()
string(REPLACE "${TH06_WAV_ANCHOR}"
    "fileStream = SDL_RWFromFile(FileSystem::ResolveDataPath(path).c_str(), \"r\");"
    TH06_SOUND_ANDROID "${TH06_SOUND_TEXT}")
set(TH06_SOUND_INCLUDE_ANCHOR "#include \"SoundPlayer.hpp\"")
string(FIND "${TH06_SOUND_ANDROID}" "${TH06_SOUND_INCLUDE_ANCHOR}" TH06_SOUND_INCLUDE_OFFSET)
if(TH06_SOUND_INCLUDE_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 SoundPlayer include block changed")
endif()
string(REPLACE "${TH06_SOUND_INCLUDE_ANCHOR}" "${TH06_SOUND_INCLUDE_ANCHOR}
#include \"th06_android_storage_extra.hpp\"" TH06_SOUND_ANDROID "${TH06_SOUND_ANDROID}")
set(TH06_SOUND_COPY "${CMAKE_CURRENT_BINARY_DIR}/th06-sound-player-android.cpp")
file(WRITE "${TH06_SOUND_COPY}" "${TH06_SOUND_ANDROID}")

# --------------------------------------------------- GameErrorContext::Fatal()
# Fatal() is how every unrecoverable startup failure ends: a missing archive, no
# usable GL context, the font failing to open. Upstream writes the message to
# log.txt and main() returns, so on Android the activity simply closes and the
# player is left with no explanation. Record the message so the launcher can show
# it. Keep this a separate copy rather than editing the pinned submodule.
set(TH06_ERROR_SOURCE "${TH06_ROOT}/src/GameErrorContext.cpp")
file(READ "${TH06_ERROR_SOURCE}" TH06_ERROR_TEXT)
# The va_start/vsnprintf preamble is shared with Log(), so anchor on the tail.
set(TH06_ERROR_ANCHOR "    va_end(args);\n\n    this->m_ShowMessageBox = true;")
string(FIND "${TH06_ERROR_TEXT}" "${TH06_ERROR_ANCHOR}" TH06_ERROR_OFFSET)
if(TH06_ERROR_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 GameErrorContext::Fatal changed; review the Android failure-report patch")
endif()
string(REPLACE "${TH06_ERROR_ANCHOR}"
    "    va_end(args);\n\n    th06_android_record_fatal(tmpBuffer);\n\n    this->m_ShowMessageBox = true;"
    TH06_ERROR_ANDROID "${TH06_ERROR_TEXT}")
set(TH06_ERROR_INCLUDE_ANCHOR "#include \"GameErrorContext.hpp\"")
string(FIND "${TH06_ERROR_ANDROID}" "${TH06_ERROR_INCLUDE_ANCHOR}" TH06_ERROR_INCLUDE_OFFSET)
if(TH06_ERROR_INCLUDE_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 GameErrorContext include block changed")
endif()
string(REPLACE "${TH06_ERROR_INCLUDE_ANCHOR}" "${TH06_ERROR_INCLUDE_ANCHOR}
#include \"th06_android_storage_extra.hpp\"" TH06_ERROR_ANDROID "${TH06_ERROR_ANDROID}")
set(TH06_ERROR_COPY "${CMAKE_CURRENT_BINARY_DIR}/th06-game-error-context-android.cpp")
file(WRITE "${TH06_ERROR_COPY}" "${TH06_ERROR_ANDROID}")

# ------------------------------------- MainMenu failures must not look like a quit
# MainMenu reports the two failures a player hits while navigating -- the select
# screen failing to load after Play, and the replay menu failing -- by logging and
# then setting SUPERVISOR_STATE_EXITSUCCESS. main() treats that as a normal exit,
# so on Android the activity closes with the same nothing-on-screen as a quit, and
# the Log() patch above cannot help: the message is already recorded before the
# state is set, but only a Fatal is. Mark the decision itself so the launcher has
# a reason to show.
#
# This is a targeted edit rather than a blanket one: only the two sites that turn
# a failure into a clean exit are touched, and the upstream sources stay pinned.
set(TH06_MENU_SOURCE "${TH06_ROOT}/src/MainMenu.cpp")
file(READ "${TH06_MENU_SOURCE}" TH06_MENU_TEXT)
set(TH06_MENU_SELECT_ANCHOR [=[                g_GameErrorContext.Log(TH_ERR_MAINMENU_LOAD_SELECT_SCREEN_FAILED);
                g_Supervisor.curState = SUPERVISOR_STATE_EXITSUCCESS;]=])
string(FIND "${TH06_MENU_TEXT}" "${TH06_MENU_SELECT_ANCHOR}" TH06_MENU_SELECT_OFFSET)
if(TH06_MENU_SELECT_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 MainMenu::LoadDiffCharSelect failure path changed; review the Android failure-report patch")
endif()
string(REPLACE "${TH06_MENU_SELECT_ANCHOR}"
    "                g_GameErrorContext.Log(TH_ERR_MAINMENU_LOAD_SELECT_SCREEN_FAILED);
                // Android: this exits cleanly, so say which screen failed.
                g_GameErrorContext.Fatal(TH_ERR_MAINMENU_LOAD_SELECT_SCREEN_FAILED);
                g_Supervisor.curState = SUPERVISOR_STATE_EXITSUCCESS;"
    TH06_MENU_TEXT "${TH06_MENU_TEXT}")
set(TH06_MENU_REPLAY_ANCHOR [=[                g_GameErrorContext.Log("japanese");
                g_Supervisor.curState = SUPERVISOR_STATE_EXITSUCCESS;]=])
string(FIND "${TH06_MENU_TEXT}" "${TH06_MENU_REPLAY_ANCHOR}" TH06_MENU_REPLAY_OFFSET)
if(TH06_MENU_REPLAY_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 MainMenu replay failure path changed; review the Android failure-report patch")
endif()
string(REPLACE "${TH06_MENU_REPLAY_ANCHOR}"
    "                g_GameErrorContext.Log(\"error : replay menu failed to load\\n\");
                // Android: same clean exit as above, so record why.
                g_GameErrorContext.Fatal(\"error : replay menu failed to load\");
                g_Supervisor.curState = SUPERVISOR_STATE_EXITSUCCESS;"
    TH06_MENU_TEXT "${TH06_MENU_TEXT}")
# ------------------------------------------------- GameErrorContext::Log() errors
# Not every failure is Fatal(). These paths log and then leave with
# SUPERVISOR_STATE_EXITSUCCESS -- a clean exit, so nothing tells the player who
# pressed Play that anything went wrong: the activity closes exactly as a normal
# quit does. MainMenu::LoadDiffCharSelect() failing is the one a player reaches
# without doing anything unusual: that is the screen Play leads to, and it needs
# data/select*.anm and data/title/select00.jpg.
#
# Record those messages so the launcher can show them. Only messages the engine
# itself marks as errors are taken: Log() also carries routine notes such as
# "config not found, using defaults", which are not failures and would make a
# healthy launch look broken.
set(TH06_LOG_ANCHOR [=[    va_end(args);

    return fmt;
}]=])
string(FIND "${TH06_ERROR_ANDROID}" "${TH06_LOG_ANCHOR}" TH06_LOG_OFFSET)
if(TH06_LOG_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 GameErrorContext::Log changed; review the Android failure-report patch")
endif()
string(REPLACE "${TH06_LOG_ANCHOR}"
    "    va_end(args);

    // Android: keep the first error the engine logs, for the launcher.
    if (std::strncmp(tmpBuffer, \"error\", 5) == 0)
    {
        th06_android_record_fatal(tmpBuffer);
    }

    return fmt;
}"
    TH06_ERROR_ANDROID "${TH06_ERROR_ANDROID}")

# ------------------------------------------------------------------- Embeds.hpp
# premake5 embeds the fixed-function shaders; Android builds do not run premake,
# so generate the same header (as `static char`, which createShader expects).
set(TH06_EMBEDS_DIR "${CMAKE_CURRENT_BINARY_DIR}/th06-autogenerated")
set(TH06_EMBEDS_HEADER "${TH06_EMBEDS_DIR}/autogenerated/Embeds.hpp")
add_custom_command(
    OUTPUT "${TH06_EMBEDS_HEADER}"
    COMMAND ${CMAKE_COMMAND} -E make_directory "${TH06_EMBEDS_DIR}/autogenerated"
    # VERBATIM already quotes each argument; extra quotes here would end
    # up inside the value and break file(READ).
    COMMAND ${CMAKE_COMMAND} -DTH06_SRC_DIR=${TH06_ROOT}/src -DOUT=${TH06_EMBEDS_HEADER}
            -P "${CMAKE_CURRENT_LIST_DIR}/th06_gen_embeds.cmake"
    DEPENDS "${TH06_ROOT}/src/graphics/ff.vert" "${TH06_ROOT}/src/graphics/ff.frag"
    COMMENT "Generating TH06 Embeds.hpp"
    VERBATIM)
add_custom_target(th06_embeds DEPENDS "${TH06_EMBEDS_HEADER}")

# ---------------------------------------- no attract demo, and a joystick for menus
# Two edits to MainMenu.cpp and one to AsciiManager.cpp. All three are about input a
# phone needs and a keyboard did not.
#
# 1. The attract demo. After 720 frames -- twelve seconds -- with no input, the title
#    screen jumps to `load_menu_rpy` and plays data/demo/demo00.rpy. That replay is not
#    in every copy of the game, so a player who did not touch the screen got a demo, or
#    a failure, instead of the menu. Once the player has touched the screen at all the
#    demo is skipped: the menu waits for them. A session nobody touches keeps the
#    desktop behaviour, which is what a keyboard user who walked away expects.
#
#    There are two ways in and both are patched. STATE_PRE_INPUT is the one that runs
#    on a cold start; STATE_MAIN_MENU is the one the menu returns to, which is what a
#    player reaches after leaving the Options screen -- and choosing options for more
#    than twelve seconds is exactly how a real player triggers this. The second check
#    is anchored on the `load_menu_rpy:` label so it cannot be confused with the
#    first, which has no label after it.
#
# 2. Menu navigation by tap. The engine moves a cursor with the arrow keys and confirms
#    with TH_BUTTON_SELECTMENU (ENTER|SHOOT). The joystick presses the arrow keys, so
#    the only missing piece is confirm: a tap presses and releases SHOOT without moving,
#    which never confirmed anything. The three screens a player navigates by tapping are
#    the title, difficulty and character screens, and each gains SHOOT as a confirm.
#    Nothing else changes, so no screen that worked before stops working.
#
# 3. The pause menu. TH_BUTTON_MENU opens it from GameManager and closes it from
#    StageMenu, which works on a keyboard where Escape means both. A phone's pause
#    button must be able to redraw the menu while it is open, so on Android the
#    close-on-Escape is skipped; the menu keeps its own "return to game" option, which
#    is confirmed with SHOOT and is how a phone leaves it.
# Continues the patched copy the failure-report section above already made: that
# section writes th06-main-menu-android.cpp, and this one patches the same text further,
# so there is exactly one copy of the file and one write.
set(TH06_INPUT_MENU "${TH06_MENU_TEXT}")

# 1. Skip the attract demo once the screen has been touched.
set(TH06_DEMO_ANCHOR [=[        if (720 <= menu->idleFrames)
        {
            goto load_menu_rpy;
        }]=])
string(FIND "${TH06_INPUT_MENU}" "${TH06_DEMO_ANCHOR}" TH06_DEMO_OFFSET)
if(TH06_DEMO_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 MainMenu idle-demo path changed; review the Android demo-skip patch")
endif()
string(REPLACE "${TH06_DEMO_ANCHOR}"
    [=[        if (720 <= menu->idleFrames && !android_move_vector_touched())
        {
            goto load_menu_rpy;
        }]=]
    TH06_INPUT_MENU "${TH06_INPUT_MENU}")

# The same idle check in STATE_MAIN_MENU, told apart by the label that follows it.
set(TH06_DEMO_ANCHOR_2 [=[        if (720 <= menu->idleFrames)
        {
        load_menu_rpy:]=])
string(FIND "${TH06_INPUT_MENU}" "${TH06_DEMO_ANCHOR_2}" TH06_DEMO_OFFSET_2)
if(TH06_DEMO_OFFSET_2 EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 MainMenu state-menu idle-demo path changed; review the Android demo-skip patch")
endif()
string(REPLACE "${TH06_DEMO_ANCHOR_2}"
    [=[        if (720 <= menu->idleFrames && !android_move_vector_touched())
        {
        load_menu_rpy:]=]
    TH06_INPUT_MENU "${TH06_INPUT_MENU}")

# Both idle checks must now be guarded. Counting them is how a missing patch shows up
# as a configure error rather than as a demo that appears on a phone.
string(REGEX MATCHALL "720 <= menu->idleFrames" TH06_IDLE_FOUND "${TH06_INPUT_MENU}")
list(LENGTH TH06_IDLE_FOUND TH06_IDLE_COUNT)
string(REGEX MATCHALL "720 <= menu->idleFrames && !android_move_vector_touched\\(\\)" TH06_IDLE_GUARDED "${TH06_INPUT_MENU}")
list(LENGTH TH06_IDLE_GUARDED TH06_IDLE_GUARDED_COUNT)
if(NOT TH06_IDLE_COUNT EQUAL TH06_IDLE_GUARDED_COUNT)
    message(FATAL_ERROR "TH06 has ${TH06_IDLE_COUNT} idle-demo checks but only ${TH06_IDLE_GUARDED_COUNT} are guarded; review the Android demo-skip patch")
endif()
if(NOT TH06_IDLE_COUNT EQUAL 2)
    message(FATAL_ERROR "Expected 2 idle-demo checks in TH06 MainMenu.cpp, found ${TH06_IDLE_COUNT}; review the Android demo-skip patch")
endif()

# 2. SHOOT alone confirms, on every screen that asks for it.
#
# MainMenu has nine SELECTMENU checks and eight are "confirm this choice": title,
# difficulty, character, shot type, stage, both replay screens and the options menu.
# All eight gain SHOOT.
#
# The ninth is the joystick remapping screen, and it must not: there, SHOOT is the
# thing being assigned, so confirming with it would mean the button the player is
# trying to bind also presses OK. Its check is the only one preceded by
# g_LastJoystickInput, which appears once in the whole file, so it is put back by
# that anchor after the general replacement.
set(TH06_SELECT_CHECKS [=[WAS_PRESSED(TH_BUTTON_SELECTMENU)]=])
string(FIND "${TH06_INPUT_MENU}" "${TH06_SELECT_CHECKS}" TH06_SELECT_OFFSET)
if(TH06_SELECT_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 MainMenu SELECTMENU checks changed; review the Android tap-confirm patch")
endif()
# Nine today. A different count means a screen was added or removed, and the eight
# below may no longer be the eight intended, so stop and ask.
# The pattern is escaped: plain parentheses would be read as a regex group and
# match without them.
string(REGEX MATCHALL "WAS_PRESSED\\(TH_BUTTON_SELECTMENU\\)" TH06_SELECT_FOUND "${TH06_INPUT_MENU}")
list(LENGTH TH06_SELECT_FOUND TH06_SELECT_COUNT)
if(NOT TH06_SELECT_COUNT EQUAL 9)
    message(FATAL_ERROR "Expected 9 TH_BUTTON_SELECTMENU checks in MainMenu.cpp, found ${TH06_SELECT_COUNT}; review the Android tap-confirm patch")
endif()
string(REPLACE "${TH06_SELECT_CHECKS}"
    [=[(WAS_PRESSED(TH_BUTTON_SELECTMENU) || WAS_PRESSED(TH_BUTTON_SHOOT))]=]
    TH06_INPUT_MENU "${TH06_INPUT_MENU}")

# ...except the one on the joystick remapping screen.
set(TH06_PAD_CONFIRM [=[g_LastJoystickInput = sVar1;
            if ((WAS_PRESSED(TH_BUTTON_SELECTMENU) || WAS_PRESSED(TH_BUTTON_SHOOT)))]=])
string(FIND "${TH06_INPUT_MENU}" "${TH06_PAD_CONFIRM}" TH06_PAD_CONFIRM_OFFSET)
if(TH06_PAD_CONFIRM_OFFSET EQUAL -1)
    message(FATAL_ERROR "Could not find the joystick-remap confirm to restore; review the Android tap-confirm patch")
endif()
string(REPLACE "${TH06_PAD_CONFIRM}"
    [=[g_LastJoystickInput = sVar1;
            if (WAS_PRESSED(TH_BUTTON_SELECTMENU))]=]
    TH06_INPUT_MENU "${TH06_INPUT_MENU}")

# Eight patched confirms must remain, no more and no fewer.
string(REGEX MATCHALL "WAS_PRESSED\\(TH_BUTTON_SHOOT\\)" TH06_SHOOT_FOUND "${TH06_INPUT_MENU}")
list(LENGTH TH06_SHOOT_FOUND TH06_SHOOT_COUNT)
if(NOT TH06_SHOOT_COUNT EQUAL 8)
    message(FATAL_ERROR "Expected 8 tap-confirm checks after patching, found ${TH06_SHOOT_COUNT}; review the Android tap-confirm patch")
endif()

# 3. The pause menu keeps one way out: its own.
set(TH06_PAUSE_SOURCE "${TH06_ROOT}/src/AsciiManager.cpp")
file(READ "${TH06_PAUSE_SOURCE}" TH06_INPUT_PAUSE)
set(TH06_PAUSE_ANCHOR [=[i32 StageMenu::OnUpdateGameMenu()
{
    i32 vmIdx;

    if (WAS_PRESSED(TH_BUTTON_MENU))]=])
string(FIND "${TH06_INPUT_PAUSE}" "${TH06_PAUSE_ANCHOR}" TH06_PAUSE_OFFSET)
if(TH06_PAUSE_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 StageMenu::OnUpdateGameMenu changed; review the Android pause-menu patch")
endif()
string(REPLACE "${TH06_PAUSE_ANCHOR}"
    [=[i32 StageMenu::OnUpdateGameMenu()
{
    i32 vmIdx;

    // Android: Escape closed this menu as well as opening it, so a phone's pause
    // button could not redraw it. "return to game" below is confirmed with SHOOT and
    // remains the way out. Only this one call site is disabled.
    if (false && WAS_PRESSED(TH_BUTTON_MENU))]=]
    TH06_INPUT_PAUSE "${TH06_INPUT_PAUSE}")

# Both patched files call android_move_vector.cpp, which both engines link.
foreach(_th06_input_var TH06_INPUT_MENU TH06_INPUT_PAUSE)
    set(_th06_input_head "#include \"MainMenu.hpp\"")
    if(_th06_input_var STREQUAL "TH06_INPUT_PAUSE")
        set(_th06_input_head "#include \"AsciiManager.hpp\"")
    endif()
    if(NOT ${_th06_input_var} MATCHES "android_move_vector.hpp")
        string(REPLACE "${_th06_input_head}" "${_th06_input_head}\n#include \"android_move_vector.hpp\""
            ${_th06_input_var} "${${_th06_input_var}}")
    endif()
    string(FIND "${${_th06_input_var}}" "android_move_vector.hpp" _th06_input_ok)
    if(_th06_input_ok EQUAL -1)
        message(FATAL_ERROR "Could not add the Android touch header to ${_th06_input_var}")
    endif()
endforeach()
set(TH06_MENU_COPY "${CMAKE_CURRENT_BINARY_DIR}/th06-main-menu-android.cpp")
file(WRITE "${TH06_MENU_COPY}" "${TH06_INPUT_MENU}")
set(TH06_PAUSE_COPY "${CMAKE_CURRENT_BINARY_DIR}/th06-ascii-manager-android.cpp")
file(WRITE "${TH06_PAUSE_COPY}" "${TH06_INPUT_PAUSE}")


# ------------------------------------------- the player follows a real direction
# TH06 moves with eight button combinations and picks one speed per axis out of a
# table, so the on-screen stick could only ever give eight directions, 45 degrees
# apart. A thumb between two of them is indistinguishable from a thumb on one, which
# on a bullet-hell screen is the difference between slipping a gap and dying in it.
#
# The board sends a direction vector instead, and this patch uses it when it is there.
# Two things make it a small change rather than a rewrite:
#
#   * The speed table is reused, not replaced. Whatever the character's diagonal or
#     orthogonal speed is, and whether focus is held, the patch multiplies that same
#     number by the vector's length, so walking at half stick is half that speed and
#     the game's own constants stay the only authority on how fast anyone moves.
#   * The button ladder is untouched. With no vector -- a physical gamepad, a
#     keyboard, the stick released -- the original code runs unchanged, and the
#     patched build behaves exactly like upstream for every player not using a phone.
#
# The vector also drives the sprite choice: the walk animation should follow the
# direction the player is actually moving, not the nearest of eight.
set(TH06_PLAYER_SOURCE "${TH06_ROOT}/src/Player.cpp")
file(READ "${TH06_PLAYER_SOURCE}" TH06_PLAYER_TEXT)

set(TH06_PLAYER_ANCHOR [=[    float horizontalSpeed = 0.0;
    float verticalSpeed = 0.0;
    PlayerDirection playerDirection = this->playerDirection;

    this->playerDirection = MOVEMENT_NONE;]=])
string(FIND "${TH06_PLAYER_TEXT}" "${TH06_PLAYER_ANCHOR}" TH06_PLAYER_OFFSET)
if(TH06_PLAYER_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 Player::HandlePlayerInputs changed; review the Android analog movement patch")
endif()

string(REPLACE "${TH06_PLAYER_ANCHOR}" [=[    float horizontalSpeed = 0.0f;
    float verticalSpeed = 0.0f;
    PlayerDirection playerDirection = this->playerDirection;

    // Android: a direction from the on-screen stick, if one is held. This runs before
    // the button ladder below and, when present, replaces its speeds without touching
    // it: a gamepad or keyboard leaves no vector set and gets the original behaviour.
    float th06AndroidDirection[2] = {0.0f, 0.0f};
    const bool th06AndroidAnalog = android_move_vector_get(th06AndroidDirection);

    this->playerDirection = MOVEMENT_NONE;]=]
    TH06_PLAYER_TEXT "${TH06_PLAYER_TEXT}")

# The vector itself becomes the speed: the game's own table supplies the magnitude,
# the stick supplies the direction and the fraction of it.
# Applied before the sprite animation block, not after it: the animation is chosen from
# the sign of this frame's speed, so a speed set later would move the player without ever
# changing the sprite, and the ship would slide about in its idle pose.
set(TH06_PLAYER_ANIM_ANCHOR [=[    if (horizontalSpeed < 0.0f && this->previousHorizontalSpeed >= 0.0f)]=])
string(FIND "${TH06_PLAYER_TEXT}" "${TH06_PLAYER_ANIM_ANCHOR}" TH06_PLAYER_ANIM_OFFSET)
if(TH06_PLAYER_ANIM_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 Player::HandlePlayerInputs animation block changed; review the Android analog movement patch")
endif()

string(REPLACE "${TH06_PLAYER_ANIM_ANCHOR}" [=[    if (th06AndroidAnalog)
    {
        // The orthogonal speed, not the diagonal one. This engine keeps a per-axis speed
        // and sets *both* axes for a diagonal, so diagonalMovementSpeed is already
        // divided by sqrt(2) (Player.cpp:115) and a diagonal's real speed is
        // (S/sqrt2, S/sqrt2) -- magnitude S, the same as orthogonal. Scaling both axes of
        // a unit vector by that value instead divides twice and walks every diagonal at
        // seventy per cent speed. The stick supplies the direction and the fraction; this
        // supplies the one speed the game has.
        constexpr float kAndroidSpeedBoost = 1.15f;
        const float maxSpeed = (IS_PRESSED(TH_BUTTON_FOCUS)
                                    ? this->characterData.orthogonalMovementSpeedFocus
                                    : this->characterData.orthogonalMovementSpeed) *
                               kAndroidSpeedBoost;
        horizontalSpeed = th06AndroidDirection[0] * maxSpeed;
        verticalSpeed = th06AndroidDirection[1] * maxSpeed;

        // Sprite direction from the vector, so the walk animation matches the walk.
        if (horizontalSpeed < -0.05f)
            this->playerDirection = verticalSpeed < -0.05f   ? MOVEMENT_UP_LEFT
                                    : verticalSpeed > 0.05f ? MOVEMENT_DOWN_LEFT
                                                            : MOVEMENT_LEFT;
        else if (horizontalSpeed > 0.05f)
            this->playerDirection = verticalSpeed < -0.05f   ? MOVEMENT_UP_RIGHT
                                    : verticalSpeed > 0.05f ? MOVEMENT_DOWN_RIGHT
                                                            : MOVEMENT_RIGHT;
        else if (verticalSpeed < -0.05f)
            this->playerDirection = MOVEMENT_UP;
        else if (verticalSpeed > 0.05f)
            this->playerDirection = MOVEMENT_DOWN;
    }

    if (horizontalSpeed < 0.0f && this->previousHorizontalSpeed >= 0.0f)]=]
    TH06_PLAYER_TEXT "${TH06_PLAYER_TEXT}")

set(TH06_PLAYER_INCLUDE "#include \"Player.hpp\"")
string(FIND "${TH06_PLAYER_TEXT}" "${TH06_PLAYER_INCLUDE}" TH06_PLAYER_INCLUDE_OFFSET)
if(TH06_PLAYER_INCLUDE_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 Player.cpp include block changed")
endif()
string(REPLACE "${TH06_PLAYER_INCLUDE}" "${TH06_PLAYER_INCLUDE}\n#include \"android_move_vector.hpp\""
    TH06_PLAYER_TEXT "${TH06_PLAYER_TEXT}")

set(TH06_PLAYER_COPY "${CMAKE_CURRENT_BINARY_DIR}/th06-player-android.cpp")
file(WRITE "${TH06_PLAYER_COPY}" "${TH06_PLAYER_TEXT}")

# ------------------------------------------------- the framebuffer is not 640x480
# On Android the engine drew a 640x480 image in the corner of the screen. Two
# separate facts combine to do that, and both are in the pinned sources:
#
#   * GameWindow.hpp's GAME_WINDOW_*_REAL default to 640x480, so the scale macros
#     are 1 and ZunViewport::Set() calls glViewport(0, 0, 640, 480) for the
#     full-screen viewport on every frame.
#   * SDL2's Android driver ignores the size handed to SDL_CreateWindow and sizes
#     the window to the real surface ("window->w = Android_SurfaceWidth" in
#     SDL_androidwindow.c), so the framebuffer is the whole screen, not 640x480.
#
# The result is a correctly drawn, correctly paced 640x480 game in the bottom-left
# corner of a 2412x1080 display. The mapping that fixes it -- the largest centred
# 4:3 area of the drawable, with the bars left black -- is in
# th06_android_viewport.hpp, which is host-tested.
#
# Only one engine function needs changing. Every engine viewport, without
# exception, is set through g_GfxBackend->SetViewport (ZunViewport::Set in
# ZunMath.cpp), so WebGL::SetViewport is the single choke point: the fixed 640x480
# rectangle arrives there from every caller, including the pause menu's and the
# aspect-select screen's narrower ones. Patching that one function keeps the
# GfxInterface abstraction intact -- FixedFunctionGL and Software keep their own
# behaviour -- and needs no change to the pinned engine's geometry.
#
# WIDTH_RESOLUTION_SCALE is deliberately left alone. AnmManager::TakeScreenshot
# allocates its readback buffer from it (AnmManager.cpp, "width *
# WIDTH_RESOLUTION_SCALE"), so raising the scale would overrun that buffer. The
# mapping lives in the GL calls instead.
set(TH06_WEBGL_SOURCE "${TH06_ROOT}/src/graphics/WebGL.cpp")
file(READ "${TH06_WEBGL_SOURCE}" TH06_WEBGL_TEXT)
# Create(): remember the window where every later GL call can find it, and set up
# the initial mapping before the first frame draws.
set(TH06_WEBGL_CREATE_ANCHOR "    SDL_GL_SetSwapInterval(1);")
if(NOT TH06_WEBGL_TEXT MATCHES "SDL_GL_SetSwapInterval")
    message(FATAL_ERROR "Pinned TH06 WebGL::Create changed; review the Android viewport patch")
endif()
string(REPLACE "${TH06_WEBGL_CREATE_ANCHOR}"
    "    SDL_GL_SetSwapInterval(1);\n\n    // Android: the surface is the whole screen, so map 640x480 onto it.\n    th06_android_display_set_window(window);\n    th06_android_display_refresh(window);"
    TH06_WEBGL_PATCHED "${TH06_WEBGL_TEXT}")
# SetViewport(): every viewport goes through the mapping.
set(TH06_WEBGL_VIEWPORT_ANCHOR [=[void WebGL::SetViewport(i32 x, i32 y, i32 width, i32 height)
{
    g_glFuncTable.glViewport(x, y, width, height);
}]=])
if(NOT TH06_WEBGL_PATCHED MATCHES "void WebGL::SetViewport")
    message(FATAL_ERROR "Pinned TH06 WebGL::SetViewport changed; review the Android viewport patch")
endif()
string(REPLACE "${TH06_WEBGL_VIEWPORT_ANCHOR}"
    "void WebGL::SetViewport(i32 x, i32 y, i32 width, i32 height)\n{\n    // Android: engine coordinates in, framebuffer coordinates out.\n    th06_android_display_map_viewport(this->window, x, y, width, height);\n}"
    TH06_WEBGL_PATCHED "${TH06_WEBGL_PATCHED}")
string(FIND "${TH06_WEBGL_PATCHED}" "th06_android_display_map_viewport(this->window" TH06_MAP_OFFSET)
if(TH06_MAP_OFFSET EQUAL -1)
    message(FATAL_ERROR "TH06 WebGL::SetViewport anchor not found; the pinned revision changed")
endif()
# GetViewport(): reads back in engine coordinates, so the engine's own round trips
# keep working (AnmManager's screenshot path sets a 640x480 viewport and reads it).
set(TH06_WEBGL_GETVIEWPORT_ANCHOR [=[void WebGL::GetViewport(u32 *viewport)
{
    g_glFuncTable.glGetIntegerv(GL_VIEWPORT, (GLint *)viewport);
}]=])
string(REPLACE "${TH06_WEBGL_GETVIEWPORT_ANCHOR}"
    "void WebGL::GetViewport(u32 *viewport)\n{\n    th06_android_display_get_viewport(this->window, (int *)viewport);\n}"
    TH06_WEBGL_PATCHED "${TH06_WEBGL_PATCHED}")
if(NOT TH06_WEBGL_PATCHED MATCHES "th06_android_display_get_viewport")
    message(FATAL_ERROR "TH06 WebGL::GetViewport anchor not found; the pinned revision changed")
endif()
# ReadPixels(): the screenshot path reads back an engine-space rectangle, so it
# needs the same translation. Identity mapping leaves it byte-for-byte unchanged.
set(TH06_WEBGL_READPIXELS_ANCHOR [=[void WebGL::ReadPixels(i32 x, i32 y, i32 width, i32 height, const void *pixels)
{
    g_glFuncTable.glReadPixels(x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, (void *)pixels);
}]=])
string(REPLACE "${TH06_WEBGL_READPIXELS_ANCHOR}"
    "void WebGL::ReadPixels(i32 x, i32 y, i32 width, i32 height, const void *pixels)\n{\n    th06_android_display_read_pixels(this->window, x, y, width, height, (void *)pixels);\n}"
    TH06_WEBGL_PATCHED "${TH06_WEBGL_PATCHED}")
if(NOT TH06_WEBGL_PATCHED MATCHES "th06_android_display_read_pixels")
    message(FATAL_ERROR "TH06 WebGL::ReadPixels anchor not found; the pinned revision changed")
endif()
# SwapBuffers(): paint the letterbox bars before presenting, when the engine has
# not already cleared the whole framebuffer itself.
set(TH06_WEBGL_SWAP_ANCHOR [=[void WebGL::SwapBuffers()
{
    SDL_GL_SwapWindow(window);
}]=])
if(NOT TH06_WEBGL_PATCHED MATCHES "void WebGL::SwapBuffers")
    message(FATAL_ERROR "Pinned TH06 WebGL::SwapBuffers changed; review the Android viewport patch")
endif()
string(REPLACE "${TH06_WEBGL_SWAP_ANCHOR}"
    "void WebGL::SwapBuffers()\n{\n    // Android: repaint the letterbox bars before presenting.\n    th06_android_display_prepare_present(window);\n    SDL_GL_SwapWindow(window);\n    th06_android_display_end_frame(window);\n}"
    TH06_WEBGL_PATCHED "${TH06_WEBGL_PATCHED}")
if(NOT TH06_WEBGL_PATCHED MATCHES "th06_android_display_prepare_present")
    message(FATAL_ERROR "TH06 WebGL::SwapBuffers anchor not found; the pinned revision changed")
endif()
# Clear(): measure the drawable before a clear, because the very first one happens
# before the engine has set any viewport -- ScreenEffect::SetViewport calls
# Clear() then Set(). Without this the first frame would clear a stale rectangle.
set(TH06_WEBGL_CLEAR_ANCHOR [=[void WebGL::Clear(u32 clearBits)
{
]=])
# string(FIND) with -1 for "absent", not if(... MATCHES ...): MATCHES treats the
# parentheses in a C++ signature as a regex group, so the guard passes for text that
# string(REPLACE) cannot then find. That combination fails silently, which on a
# patched engine means the fix is not applied.
string(FIND "${TH06_WEBGL_PATCHED}" "${TH06_WEBGL_CLEAR_ANCHOR}" TH06_CLEAR_OFFSET)
if(TH06_CLEAR_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH06 WebGL::Clear changed; review the Android viewport patch")
endif()
string(REPLACE "${TH06_WEBGL_CLEAR_ANCHOR}"
    "void WebGL::Clear(u32 clearBits)\n{\n    // Android: the framebuffer may have changed size since the last frame.\n    th06_android_display_refresh(this->window);\n"
    TH06_WEBGL_PATCHED "${TH06_WEBGL_PATCHED}")
string(FIND "${TH06_WEBGL_PATCHED}" "th06_android_display_refresh(this->window)" TH06_CLEAR_PATCHED)
if(TH06_CLEAR_PATCHED EQUAL -1)
    message(FATAL_ERROR "TH06 WebGL::Clear body was not patched; review the Android viewport patch")
endif()
# WebGL.cpp includes its own header first; that is the stable anchor for adding the
# declaration header, and it must come after SDL's types are in scope (WebGL.hpp
# pulls in SDL).
string(FIND "${TH06_WEBGL_PATCHED}" "#include \"WebGL.hpp\"" TH06_WEBGL_INCLUDE_OFFSET)
if(TH06_WEBGL_INCLUDE_OFFSET EQUAL -1)
    message(FATAL_ERROR "WebGL.cpp no longer includes WebGL.hpp; review the Android viewport patch")
endif()
# Declarations for the display mapping, included after WebGL.hpp so SDL's types are
# already in scope. The header itself is linked in beside the copy below.
string(REPLACE "#include \"WebGL.hpp\""
    "#include \"WebGL.hpp\"\n#include \"th06_android_viewport_api.hpp\""
    TH06_WEBGL_PATCHED "${TH06_WEBGL_PATCHED}")
string(FIND "${TH06_WEBGL_PATCHED}" "th06_android_viewport_api.hpp" TH06_WEBGL_API_INCLUDED)
if(TH06_WEBGL_API_INCLUDED EQUAL -1)
    message(FATAL_ERROR "Could not add the Android viewport header to WebGL.cpp")
endif()

# The patched copy goes into a directory of its own, one that holds no headers. Its
# includes -- "WebGL.hpp", "GfxInterface.hpp" -- must reach the *original* headers in
# src/graphics, which the target's include path provides; copying those headers beside
# the copy instead would make every one of them a second, distinct header. "#pragma
# once" identifies a file by path, so the copy of GfxInterface.hpp and the original
# reachable through GameWindow.hpp would both be included and DepthFunc would be
# defined twice. So: no copies, just a directory for the one changed file.
set(TH06_PATCHED_DIR "${CMAKE_CURRENT_BINARY_DIR}/th06-patched")
file(MAKE_DIRECTORY "${TH06_PATCHED_DIR}")
# The declaration header is linked in beside the copy, where a quoted include finds it,
# rather than adding an include path for one header.
file(CREATE_LINK
    "${CMAKE_CURRENT_LIST_DIR}/th06_android_viewport_api.hpp"
    "${TH06_PATCHED_DIR}/th06_android_viewport_api.hpp"
    SYMBOLIC COPY_ON_ERROR)
set(TH06_WEBGL_COPY "${TH06_PATCHED_DIR}/WebGL.cpp")
file(WRITE "${TH06_WEBGL_COPY}" "${TH06_WEBGL_PATCHED}")

# ------------------------------------------------------------------- the engine
# Mirror upstream's premake file list exactly; keep the platform MIDI selection
# explicit, since the fork otherwise picks ALSA on Linux-like hosts.
set(TH06_SOURCES
    "${TH06_ROOT}/src/AnmManager.cpp"
    # AsciiManager.cpp is not here: the touch patch writes th06-ascii-manager-android.cpp,
    # which is added in its place. Listing both would duplicate every symbol in it.
    "${TH06_ROOT}/src/BombData.cpp"
    "${TH06_ROOT}/src/BulletData.cpp"
    "${TH06_ROOT}/src/BulletManager.cpp"
    "${TH06_ROOT}/src/Chain.cpp"
    "${TH06_ROOT}/src/Controller.cpp"
    "${TH06_ROOT}/src/EclManager.cpp"
    "${TH06_ROOT}/src/EffectManager.cpp"
    "${TH06_ROOT}/src/Ending.cpp"
    "${TH06_ROOT}/src/EnemyEclInstr.cpp"
    "${TH06_ROOT}/src/EnemyManager.cpp"
    "${TH06_ERROR_COPY}"
    "${TH06_ROOT}/src/GameManager.cpp"
    "${TH06_ROOT}/src/GameWindow.cpp"
    "${TH06_ROOT}/src/Gui.cpp"
    "${TH06_ROOT}/src/ItemManager.cpp"
    # Patched copy: reports its two clean-exit failures to the launcher.
    "${TH06_MENU_COPY}"
    "${TH06_PAUSE_COPY}"
    "${CMAKE_CURRENT_LIST_DIR}/android_move_vector.cpp"
    "${TH06_ROOT}/src/MidiOutput.cpp"
    "${TH06_ROOT}/src/MusicRoom.cpp"
    # The analog-movement patch writes th06-player-android.cpp in its place.
    "${TH06_PLAYER_COPY}"
    "${TH06_ROOT}/src/ReplayManager.cpp"
    "${TH06_ROOT}/src/ResultScreen.cpp"
    "${TH06_ROOT}/src/Rng.cpp"
    "${TH06_ROOT}/src/ScreenEffect.cpp"
    "${TH06_SOUND_COPY}"
    "${TH06_ROOT}/src/Stage.cpp"
    "${TH06_ROOT}/src/Supervisor.cpp"
    "${TH06_TEXT_HELPER_COPY}"
    "${TH06_ROOT}/src/ZunMath.cpp"
    "${TH06_ROOT}/src/utils.cpp"
    "${TH06_ROOT}/src/ZunTimer.cpp"
    "${TH06_ROOT}/src/main.cpp"
    "${TH06_ROOT}/src/graphics/FixedFunctionGL.cpp"
    "${TH06_ROOT}/src/graphics/GLFunc.cpp"
    "${TH06_WEBGL_COPY}"
    "${TH06_ROOT}/src/graphics/Software.cpp"
    "${TH06_ROOT}/src/pbg3/FileAbstraction.cpp"
    "${TH06_ROOT}/src/pbg3/IPbg3Parser.cpp"
    "${TH06_ROOT}/src/pbg3/Pbg3Archive.cpp"
    "${TH06_ROOT}/src/pbg3/Pbg3Parser.cpp"
    "${TH06_ROOT}/src/thirdparty/sjis_converter.cpp"
    "${TH06_ROOT}/src/midi/MidiDefault.cpp"
    # Android storage adapter, maintained here. It defines the same four
    # FileSystem entry points as the fork's FileSystem.cpp, which is therefore
    # excluded above (otherwise the symbols would collide).
    "${CMAKE_CURRENT_LIST_DIR}/th06_android_storage.cpp"
    # Android display mapping: letterboxing and the GL call sites above.
    "${CMAKE_CURRENT_LIST_DIR}/th06_android_viewport.cpp"
)

# FixedFunctionGL is compiled even though a GLES2 context cannot run its GL 1.x
# path: GameWindow.cpp takes its Init address for the backend table, so omitting
# the file leaves an undefined symbol that Android's link fails on. It resolves
# every GL entry point through g_glFuncTable, and WebGL (GLES2) is first in the
# backend list, so it is never selected on Android.
# Each patched file replaces its upstream source; both define symbols, so listing the
# original and the copy links twice and fails with "duplicate symbol". That is how the
# TH07 Supervisor was found, so every patched copy is checked the same way.
foreach(_th06_patch_pair
        "${TH06_ROOT}/src/MainMenu.cpp;${TH06_MENU_COPY}"
        "${TH06_ROOT}/src/AsciiManager.cpp;${TH06_PAUSE_COPY}"
        "${TH06_ROOT}/src/Player.cpp;${TH06_PLAYER_COPY}")
    list(GET _th06_patch_pair 0 _th06_original)
    list(GET _th06_patch_pair 1 _th06_copy)
    list(FIND TH06_SOURCES "${_th06_copy}" _th06_copy_at)
    list(FIND TH06_SOURCES "${_th06_original}" _th06_original_at)
    if(_th06_copy_at EQUAL -1)
        message(FATAL_ERROR "The patched ${_th06_original} is missing from TH06_SOURCES")
    endif()
    if(NOT _th06_original_at EQUAL -1)
        message(FATAL_ERROR "${_th06_original} is listed beside its patched copy; it must be replaced, not joined")
    endif()
endforeach()

add_library(th06main SHARED ${TH06_SOURCES})
add_dependencies(th06main th06_embeds)
# The engine includes <SDL2/SDL.h>, <SDL2/SDL_image.h> and <SDL2/SDL_ttf.h>,
# while the pinned trees keep those headers at their own roots. Rather than
# patching 43 sources, expose a generated SDL2/ directory of links.
set(TH06_SDL2_SHIM "${CMAKE_CURRENT_BINARY_DIR}/th06-sdl2-include")
file(MAKE_DIRECTORY "${TH06_SDL2_SHIM}/SDL2")
file(GLOB _th06_sdl2_headers LIST_DIRECTORIES FALSE "${TH06_SDL2_ROOT}/include/*.h")
foreach(_th06_header IN LISTS _th06_sdl2_headers)
    get_filename_component(_th06_name "${_th06_header}" NAME)
    file(CREATE_LINK "${_th06_header}" "${TH06_SDL2_SHIM}/SDL2/${_th06_name}" SYMBOLIC COPY_ON_ERROR)
endforeach()
file(CREATE_LINK "${TH06_SDL2_IMAGE_ROOT}/include/SDL_image.h"
    "${TH06_SDL2_SHIM}/SDL2/SDL_image.h" SYMBOLIC COPY_ON_ERROR)
file(CREATE_LINK "${TH06_SDL2_TTF_ROOT}/SDL_ttf.h"
    "${TH06_SDL2_SHIM}/SDL2/SDL_ttf.h" SYMBOLIC COPY_ON_ERROR)

# src/graphics is where the patched WebGL.cpp's own includes resolve, and where the
# engine's other graphics sources already look. Upstream's premake sets both, so this
# matches its configuration rather than inventing one.
target_include_directories(th06main PRIVATE
    "${TH06_ROOT}/src"
    "${TH06_ROOT}/src/graphics"
    "${TH06_EMBEDS_DIR}"
    "${TH06_SDL2_SHIM}"
    "${TH06_SDL2_ROOT}/include"
    "${TH06_SDL2_IMAGE_ROOT}/include"
    "${TH06_SDL2_TTF_ROOT}"
    "${CMAKE_CURRENT_LIST_DIR}")

# -fsigned-char: ARM defaults char to unsigned; the engine's text/encoding code
# assumes signed char like x86.
target_compile_options(th06main PRIVATE -fsigned-char -Wall -Wextra -Wno-unused-parameter)
target_compile_features(th06main PRIVATE cxx_std_20)

find_library(th06_log_lib log)
find_library(th06_gles_lib GLESv2)
find_library(th06_egl_lib EGL)

target_link_libraries(th06main PRIVATE
    SDL2::SDL2
    SDL2_image::SDL2_image
    SDL2_ttf::SDL2_ttf
    ${th06_log_lib}
    ${th06_gles_lib}
    ${th06_egl_lib}
    m)

# TH07's target is itself named `main` (libmain.so). Two targets producing
# libmain.so collides at generate time, so TH06 gets its own library name and
# Th06Native/Th06GameActivity load "th06main".
set_property(TARGET th06main PROPERTY OUTPUT_NAME "th06main")
target_link_options(th06main PRIVATE -Wl,-z,max-page-size=16384)
