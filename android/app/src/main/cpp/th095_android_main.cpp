/*
 * th095_android_main.cpp — Android host for Touhou 09.5: St. Border of the Stars
 *
 * Drives the pinned N0zoM1z0/th095 reconstruction (MIT) with the pinned
 * N0zoM1z0/th08 compatibility backend (MIT), both fetched by
 * scripts/fetch-eagler-upstream.sh. The game's entry point is the Win32
 * WinMain in src/Main.cpp; this file is the SDL2 SDL_main that Android's
 * SDLActivity starts, and it prepares the environment WinMain expects:
 *
 *  - cwd = the imported game directory (th095.dat, thbgm.dat, scoreth095.dat,
 *    replays and configuration all resolve relative to it);
 *  - TH095_DATA_DIR for the Z:\ module-path wrap in platform/paths.cpp;
 *  - TH08_FONT -> the launcher-installed msgothic.ttc, which the backend's
 *    ResolveJapaneseFont reads before any fontconfig lookup (there is no
 *    fontconfig on Android).
 *
 * Users must import their own TH09.5 game data (th095.dat required,
 * thbgm.dat required for WAV music - without it the game falls back to MIDI
 * playback the reconstruction does not implement) via the launcher's folder
 * picker; the APK ships no Touhou copyrighted assets.
 *
 * Part of the TH09.5 Android integration; MIT License.
 */

#include <SDL.h>
#include <jni.h>
#include <android/log.h>
#include <windows.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <fcntl.h>
#include <unistd.h>

// Game entry (src/Main.cpp), bound to the Win32-shaped compatibility layer.
int WINAPI WinMain(HINSTANCE instance, HINSTANCE prevInstance, LPTSTR cmdLine, int showCmd);

// Device id of the backend's SDL audio device (patched accessor in
// linux_compat.cpp) so lifecycle transitions can pause and resume it.
extern "C" Uint32 th095_android_audio_device(void);

// The staged backend's signal handler (linux_runtime.cpp): writes
// modern-crash.txt into the cwd (= the game directory) on a fatal signal,
// then re-raises so the platform tombstone still happens. It was defined
// but never called in the Android build, so a native crash in the engine
// left no trace at all; SDL_main arms it before WinMain.
namespace th08 { namespace modern { void InstallCrashReporter(); } }

static const char *const kLogTag = "TH095Android";

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, kLogTag, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, kLogTag, __VA_ARGS__)

namespace
{
// Storage root injected by Th095Native.setStoragePaths before SDL starts.
char g_dataDir[4096] = "";
// First required game file that failed to open this launch (Kotlin formats
// the "needed <file>" sentence), and the engine's own fatal message.
char g_lastFailure[4096] = "";
char g_lastFatal[4096] = "";
// Last launch stage reached, reported to Kotlin for diagnostics: when the
// engine dies inside WinMain the stage says how far startup got (config,
// D3D interface, window, device, first chain registration).
char g_lastStage[256] = "";

void SetLastFailure(const char *text)
{
    snprintf(g_lastFailure, sizeof(g_lastFailure), "%s", text != NULL ? text : "");
}

void SetLastFatal(const char *text)
{
    snprintf(g_lastFatal, sizeof(g_lastFatal), "%s", text != NULL ? text : "");
}

// The stage trail: every stage is mirrored to modern-stage.txt in the
// game directory (best effort) so a signal death still tells the launcher
// how far startup got — a dying process cannot run Kotlin to report it.
// Writes are deduped: the frame loop re-reports its stage every frame.
// The watchdog reads the trail from disk (CrashDiagnostics.takeNativeStage).
void WriteStageFile()
{
    if (g_dataDir[0] == '\0' || g_lastStage[0] == '\0') return;
    char path[sizeof(g_dataDir) + 32];
    snprintf(path, sizeof(path), "%s/modern-stage.txt", g_dataDir);
    int file = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (file < 0) return;
    write(file, g_lastStage, strlen(g_lastStage));
    close(file);
}

void ClearStageFile()
{
    if (g_dataDir[0] == '\0') return;
    char path[sizeof(g_dataDir) + 32];
    snprintf(path, sizeof(path), "%s/modern-stage.txt", g_dataDir);
    unlink(path);
}

void SetLastStage(const char *text)
{
    const char *value = text != NULL ? text : "";
    if (strcmp(g_lastStage, value) == 0) return;
    snprintf(g_lastStage, sizeof(g_lastStage), "%s", value);
    WriteStageFile();
}

// Missing or empty required data file; returns its name or NULL when present.
const char *CheckRequiredFile(const char *directory, const char *name)
{
    char path[sizeof(g_dataDir) + 64];
    snprintf(path, sizeof(path), "%s/%s", directory, name);
    FILE *file = fopen(path, "rb");
    if (file == NULL) return name;
    fseek(file, 0, SEEK_END);
    long size = ftell(file);
    fclose(file);
    return size > 0 ? NULL : name;
}
} // namespace

// Stage entry point for the staged game sources: th095_engine.cmake
// patches stage calls into WinMain's startup steps, and the declaration
// reaches every TU through the force-included th095_android_port.hpp.
// Synchronous on purpose: the stage must already be on disk when the
// next step crashes.
extern "C" void th095_android_set_launch_stage(const char *stage)
{
    SetLastStage(stage);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th095Native_setStoragePaths(JNIEnv *env, jobject, jstring dataRoot)
{
    if (dataRoot == NULL) return;
    const char *chars = env->GetStringUTFChars(dataRoot, NULL);
    if (chars == NULL) return;
    snprintf(g_dataDir, sizeof(g_dataDir), "%s", chars);
    env->ReleaseStringUTFChars(dataRoot, chars);
    // Flush a stage recorded before the directory was known (prepare's
    // "engine-loaded" checkpoint) so the trail starts from launch.
    WriteStageFile();
}

// True for the engine build; the stub (th095_stub.cpp) answers false so the
// activity can stop before SDL starts on a library with no SDL_main.
extern "C" JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th095Native_engineBundled(JNIEnv *, jobject)
{
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th095Native_beginSession(JNIEnv *, jobject)
{
    g_lastFailure[0] = '\0';
    g_lastFatal[0] = '\0';
    ClearStageFile();
    g_lastStage[0] = '\0';
    SetLastStage("session-begun");
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th095Native_endSession(JNIEnv *, jobject)
{
    // Deliberately does NOT clear the stage file. The activity reads the
    // trail as it is destroyed -- a silent early exit leaves its last stage
    // there and nowhere else -- and the next launch's beginSession clears it
    // before writing its own first stage, so a stale trail can never be
    // attributed to the wrong launch. Clearing here deleted exactly the
    // evidence a clean-but-dead startup needed.
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th095Native_lastLaunchFailure(JNIEnv *env, jobject)
{
    return env->NewStringUTF(g_lastFailure);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th095Native_lastFatalMessage(JNIEnv *env, jobject)
{
    return env->NewStringUTF(g_lastFatal);
}

extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th095Native_lastLaunchStage(JNIEnv *env, jobject)
{
    return env->NewStringUTF(g_lastStage);
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th095Native_setLaunchStage(JNIEnv *env, jobject, jstring stage)
{
    if (stage == NULL) return;
    const char *chars = env->GetStringUTFChars(stage, NULL);
    if (chars == NULL) return;
    SetLastStage(chars);
    env->ReleaseStringUTFChars(stage, chars);
}

// Lifecycle-aware audio: the activity pauses playback whenever the game
// leaves the foreground and resumes it on return, independent of SDL's own
// background handling.
extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th095Native_setAudioSuspended(JNIEnv *, jobject, jboolean suspended)
{
    Uint32 device = th095_android_audio_device();
    if (device != 0) SDL_PauseAudioDevice(device, suspended ? 1 : 0);
}

extern "C" int SDL_main(int argc, char *argv[])
{
    (void)argc;
    (void)argv;

    // Stage BEFORE arming: if the process dies between the two (or the
    // arming itself ever faults), the trail still says SDL_main was entered.
    SetLastStage("sdl-main-entered");
    th08::modern::InstallCrashReporter();
    SetLastStage("crash-reporter-armed");

    if (g_dataDir[0] == '\0')
    {
        SetLastFatal("The launcher did not hand the game directory to the engine.");
        LOGE("TH095: setStoragePaths was never called");
        return 1;
    }

    // Kotlin's Th095InstallValidation runs before launch; this is the native
    // backstop so a direct start still fails with the missing file's name.
    const char *missing = CheckRequiredFile(g_dataDir, "th095.dat");
    if (missing == NULL) missing = CheckRequiredFile(g_dataDir, "thbgm.dat");
    if (missing != NULL)
    {
        SetLastFailure(missing);
        LOGE("TH095: required game data missing: %s", missing);
        return 1;
    }

    SetLastStage("data-verified");
    setenv("TH095_DATA_DIR", g_dataDir, 1);
    char fontPath[sizeof(g_dataDir) + 32];
    snprintf(fontPath, sizeof(fontPath), "%s/msgothic.ttc", g_dataDir);
    if (access(fontPath, F_OK) == 0) setenv("TH08_FONT", fontPath, 1);

    if (chdir(g_dataDir) != 0)
    {
        SetLastFatal("The imported game directory could not be opened.");
        LOGE("TH095: chdir(%s) failed", g_dataDir);
        return 1;
    }

    LOGI("TH095: starting WinMain in %s", g_dataDir);
    struct timespec winMainStarted;
    clock_gettime(CLOCK_MONOTONIC, &winMainStarted);
    SetLastStage("winmain-entered");
    int result = WinMain(NULL, NULL, NULL, 1);
    // The stage WinMain reached, captured before "winmain-returned" overwrites
    // it: a clean return seconds after launch is a startup gate giving up
    // (device creation, window creation, config), and this stage is the only
    // evidence of which one. Recorded as a fatal so the exit reports itself
    // instead of looking like the player simply quit.
    char reachedStage[sizeof(g_lastStage)];
    snprintf(reachedStage, sizeof(reachedStage), "%s", g_lastStage);
    SetLastStage("winmain-returned");
    if (result != 0 && g_lastFailure[0] == '\0' && g_lastFatal[0] == '\0')
    {
        snprintf(g_lastFatal, sizeof(g_lastFatal), "the game exited with code %d", result);
        LOGE("TH095: WinMain returned %d", result);
    }
    else if (result == 0 && g_lastFailure[0] == '\0' && g_lastFatal[0] == '\0')
    {
        struct timespec now;
        clock_gettime(CLOCK_MONOTONIC, &now);
        double elapsedSeconds = (double)(now.tv_sec - winMainStarted.tv_sec)
            + (double)(now.tv_nsec - winMainStarted.tv_nsec) / 1.0e9;
        if (elapsedSeconds < 10.0)
        {
            snprintf(g_lastFatal, sizeof(g_lastFatal),
                     "the game exited during startup at stage %s", reachedStage);
            LOGE("TH095: WinMain returned 0 after %.2fs at stage %s", elapsedSeconds, reachedStage);
        }
    }
    return result;
}
