# Build the pinned some100/th07 reallyportable engine in this application.
# The engine's SDL callback loop, GL renderer, native input and miniaudio code
# remain upstream-owned; only FileSystem.cpp and background audio focus behavior
# have Android-private adapters maintained in this repository.
set(TH07_ROOT "${CMAKE_CURRENT_LIST_DIR}/th07-upstream")
if(NOT EXISTS "${TH07_ROOT}/src/main.cpp")
    message(FATAL_ERROR "Pinned TH07 source is missing; initialize the documented shallow submodules")
endif()

# Shared pinned-SDL3 configuration (SDL, SDL_image, SDL_ttf) for all engines.
include(${CMAKE_CURRENT_LIST_DIR}/sdl3_build.cmake)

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
    # Supervisor.cpp is not here: the optional-music patch below writes
    # th07-supervisor-android.cpp, which is appended in its place. Listing both would
    # define g_Supervisor twice and fail at link, which is exactly what it did.
    "${TH07_ROOT}/src/TextHelper.cpp"
    "${TH07_ROOT}/src/Touch.cpp"
    "${TH07_ROOT}/src/graphics/Gles.cpp"
    "${TH07_ROOT}/src/pbg4/Pbg4Archive.cpp"
    "${TH07_ROOT}/src/pbg4/Pbg4File.cpp"
    "${TH07_ROOT}/src/sj2utf8/sj2utf8.cpp"
    "${TH07_ROOT}/src/utils.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th07_android_filesystem.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th07_android_audio_focus.cpp"
    "${CMAKE_CURRENT_LIST_DIR}/th07_android_failure.cpp"
)

# A failed startup must be reportable. The engine buffers fatal messages in
# g_GameErrorContext and only writes them to log.txt after the run returns, so
# the launcher would otherwise see only an activity that closes. Record the first
# Fatal() message as it happens; Log() warnings about optional things (music,
# sound, gamepads) deliberately do not count.
set(TH07_ERROR_SOURCE "${TH07_ROOT}/src/GameErrorContext.cpp")
file(READ "${TH07_ERROR_SOURCE}" TH07_ERROR_TEXT)
# `this->m_ShowMessageBox = true;` appears only in Fatal(), so the anchor cannot
# silently land in Log() the way the shared va_start preamble would.
#
# Bracket arguments do not interpret escapes: the newline below is literal, and
# writing "\n" inside the brackets searches for a backslash followed by "n" and
# never matches — which is exactly how this patch first failed to apply.
set(TH07_FATAL_ANCHOR [=[    this->m_ShowMessageBox = true;
    return fmt;]=])
string(FIND "${TH07_ERROR_TEXT}" "${TH07_FATAL_ANCHOR}" TH07_FATAL_OFFSET)
if(TH07_FATAL_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 GameErrorContext::Fatal changed; review the launch-failure record")
endif()
string(REPLACE "${TH07_FATAL_ANCHOR}" "    th07_android_failure_record(tmp);
${TH07_FATAL_ANCHOR}" TH07_ERROR_ANDROID "${TH07_ERROR_TEXT}")
set(TH07_ERROR_HEADER_ANCHOR "#include \"GameErrorContext.hpp\"")
string(FIND "${TH07_ERROR_ANDROID}" "${TH07_ERROR_HEADER_ANCHOR}" TH07_ERROR_HEADER_OFFSET)
if(TH07_ERROR_HEADER_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 GameErrorContext.cpp header block changed")
endif()
string(REPLACE "${TH07_ERROR_HEADER_ANCHOR}" "${TH07_ERROR_HEADER_ANCHOR}
#include \"th07_android_failure.hpp\"" TH07_ERROR_ANDROID "${TH07_ERROR_ANDROID}")
set(TH07_ERROR_COPY "${CMAKE_CURRENT_BINARY_DIR}/th07-game-error-context-android.cpp")
file(WRITE "${TH07_ERROR_COPY}" "${TH07_ERROR_ANDROID}")
list(APPEND TH07_SOURCES "${TH07_ERROR_COPY}")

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

# -------------------------------------------- music is optional, and says so when off
# Supervisor::AddedCallback treats a missing bgm/thbgm.fmt as fatal:
#
#     if (g_SoundPlayer.LoadFmt("bgm/thbgm.fmt")) { Log(...); return ZUN_ERROR; }
#
# so a copy of the game whose audio was never shipped -- or whose folder simply has
# no music -- cannot start at all, even though only `th07.dat` is needed to play.
# Every later music path is already guarded: SoundPlayer::LoadBGM returns early on
# MUSIC_OFF, and ReopenBGM is only reached from it or from AUDIO_START when
# preloadBgm is set. So turning music off when the table is absent is the whole fix.
#
# The message itself is recorded in main.cpp, not here: this file's Log() writes to
# log.txt, which nothing on Android reads. main.cpp can reach the failure recorder
# that the launcher's copyable report is built from.
set(TH07_SUP_SOURCE "${TH07_ROOT}/src/Supervisor.cpp")
file(READ "${TH07_SUP_SOURCE}" TH07_SUP_TEXT)
set(TH07_BGM_ANCHOR [=[    if (g_SoundPlayer.LoadFmt("bgm/thbgm.fmt"))
    {
        g_GameErrorContext.Log("error : BGM の初期化に失敗しました\n");
        return ZUN_ERROR;
    }]=])
string(FIND "${TH07_SUP_TEXT}" "${TH07_BGM_ANCHOR}" TH07_BGM_OFFSET)
if(TH07_BGM_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 Supervisor::AddedCallback BGM setup changed; review the optional-music patch")
endif()
string(REPLACE "${TH07_BGM_ANCHOR}"
    [=[    if (g_SoundPlayer.LoadFmt("bgm/thbgm.fmt"))
    {
        // Android: a missing track table used to be fatal, so a copy of the game
        // without bgm/thbgm.fmt could not start at all even though only th07.dat is
        // needed to play. Run silently; main.cpp records why, for the launcher.
        g_Supervisor.cfg.musicMode = MUSIC_OFF;
        g_Supervisor.cfg.preloadBgm = 0;
    }]=]
    TH07_SUP_ANDROID "${TH07_SUP_TEXT}")
# One oracle, not two: the patched copy must have replaced the upstream file, never
# been added beside it.
list(FIND TH07_SOURCES "${TH07_ROOT}/src/Supervisor.cpp" TH07_SUP_DUPLICATE)
if(NOT TH07_SUP_DUPLICATE EQUAL -1)
    message(FATAL_ERROR "Supervisor.cpp is listed twice; the patched copy replaces it")
endif()
set(TH07_SUP_COPY "${CMAKE_CURRENT_BINARY_DIR}/th07-supervisor-android.cpp")
file(WRITE "${TH07_SUP_COPY}" "${TH07_SUP_ANDROID}")
list(APPEND TH07_SOURCES "${TH07_SUP_COPY}")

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

# A game that starts without music must say so, and the launcher's copyable report is
# built from the failure recorder. Recorded here rather than in Supervisor.cpp because
# this file can see both the configuration and the recorder, and because a launch that
# runs is the only place the "started" part of the message can be true.
set(TH07_MUSIC_NOTICE_ANCHOR [=[    renderRes = g_Supervisor.RegisterChain();]=])
string(FIND "${TH07_MAIN_TEXT}" "${TH07_MUSIC_NOTICE_ANCHOR}" TH07_MUSIC_NOTICE_OFFSET)
if(TH07_MUSIC_NOTICE_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 main.cpp startup sequence changed; review the music-notice patch")
endif()
string(REPLACE "${TH07_MUSIC_NOTICE_ANCHOR}"
    [=[    // Android: the game is about to run. If music was switched off because the track
    // table is missing, say so -- the launcher shows this and can copy it.
    if (g_Supervisor.cfg.musicMode == MUSIC_OFF)
    {
        th07_android_failure_record("The game started without music: bgm/thbgm.fmt was not found.");
    }
    renderRes = g_Supervisor.RegisterChain();]=]
    TH07_MAIN_TEXT "${TH07_MAIN_TEXT}")

# The launch-failure reset inserted into SDL_AppInit below needs its declaration;
# without it C++ rejects the call as undeclared.
string(REPLACE "${TH07_AUDIO_HEADER_ANCHOR}" "${TH07_AUDIO_HEADER_ANCHOR}\n#include \"th07_android_failure.hpp\"" TH07_MAIN_TEXT "${TH07_MAIN_TEXT}")
set(TH07_INIT_ANCHOR [=[SDL_AppResult SDL_AppInit(void **appstate, int argc, char **argv)
{]=])
string(FIND "${TH07_MAIN_TEXT}" "${TH07_INIT_ANCHOR}" TH07_INIT_OFFSET)
if(TH07_INIT_OFFSET EQUAL -1)
    message(FATAL_ERROR "Pinned TH07 SDL_AppInit changed; review the launch-failure record reset")
endif()
string(REPLACE "${TH07_INIT_ANCHOR}" "${TH07_INIT_ANCHOR}
    th07_android_failure_reset();" TH07_MAIN_TEXT "${TH07_MAIN_TEXT}")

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
