// Launch-failure reporting for the pinned TH07 engine.
//
// TH07's own startup path is `SDL_AppInit`, which reports problems through
// `g_GameErrorContext` — a message buffer that is only written to `log.txt` in
// `SDL_AppQuit`, and only after the native run has returned. That leaves the
// player with an activity that closes and no reason. This records the first
// fatal line as it happens so the launcher can say what went wrong.
//
// Only `Fatal()` counts. The engine also uses `Log()` for warnings about
// optional things (music, sound, gamepads), and treating those as failures
// would report a game that starts fine as broken.
#include "th07_android_failure.hpp"

#if defined(__ANDROID__)
#include <jni.h>
#endif

#include <cstdio>
#include <cstring>

namespace {
char g_failure[512];
} // namespace

extern "C" void th07_android_failure_reset(void) {
    g_failure[0] = '\0';
}

extern "C" void th07_android_failure_record(const char* message) {
    if (message == nullptr || g_failure[0] != '\0') return;

    // The engine's messages are Japanese, multi-line and often only meaningful
    // next to the path it just tried; keep the first line and trim it.
    std::size_t length = 0;
    while (message[length] != '\0' && message[length] != '\n' && length + 1 < sizeof(g_failure)) {
        g_failure[length] = message[length];
        ++length;
    }
    while (length > 0 && (g_failure[length - 1] == ' ' || g_failure[length - 1] == '\r')) {
        --length;
    }
    g_failure[length] = '\0';
}

extern "C" const char* th07_android_failure(void) {
    return g_failure;
}

// Read by Th07GameActivity after the engine returns. Declared as a static native
// method on that class, because the failure record belongs to this library
// (libmain.so) and the JNI bridge lives in a different one. Guarded so the
// recorder above can be exercised by a host test without Android headers.
#if defined(__ANDROID__)
extern "C" JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th07GameActivity_nativeLastLaunchFailure(JNIEnv* env, jclass) {
    return env->NewStringUTF(g_failure);
}
#endif
