/*
 * th075_stub.cpp — Minimal stub for libth075.so when upstream sources are absent.
 *
 * Exports JNI_OnLoad and the JNI entry points that Th075Native.kt declares,
 * so the library loads and links. All gameplay functions are no-ops that
 * report "no data available" — TH07.5 becomes playable only when
 * saekaze/th075-switch is fetched into th075-upstream/ (see
 * scripts/fetch-eagler-upstream.sh) and th075_engine.cmake builds the
 * real engine.
 *
 * MIT License (same as th075_android_main.cpp).
 */

#include <jni.h>
#include <string>
#include <android/log.h>

static const char* kLogTag = "TH075AndroidStub";

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, kLogTag, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, kLogTag, __VA_ARGS__)

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    LOGI("TH07.5 stub library loaded; upstream engine sources not present.");
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_setStoragePaths(JNIEnv* env, jobject,
                                                    jstring dataRoot, jstring saveRoot) {
    LOGW("setStoragePaths called on stub; TH07.5 engine data is not imported.");
}

JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th075Native_lastLaunchFailure(JNIEnv* env, jobject) {
    return env->NewStringUTF(
        "This build has no TH07.5 engine. Unlike TH06-TH20, no playable "
        "Immaterial and Missing Power engine is bundled yet, so TH07.5 cannot "
        "start in this version. The other titles are unaffected.");
}

JNIEXPORT jstring JNICALL
Java_org_touhou_android_Th075Native_lastFatalMessage(JNIEnv* env, jobject) {
    return env->NewStringUTF("");
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_setTouchVector(JNIEnv* env, jobject, jfloat x, jfloat y) {
    // No-op on stub.
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_setGpuMode(JNIEnv* env, jobject, jint mode) {
    // No-op on stub.
}

JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th075Native_isInPauseMenu(JNIEnv* env, jobject) {
    return JNI_FALSE;
}

/* The host asks this before it starts SDL. A stub has no SDL_main, and dlopen()
 * of the library followed by dlsym("SDL_main") is what aborted the process on
 * launch, so the answer has to come from the library itself: false here, true
 * in th075_android_main.cpp, which is only compiled with the real engine. */
JNIEXPORT jboolean JNICALL
Java_org_touhou_android_Th075Native_engineBundled(JNIEnv* env, jobject) {
    return JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_beginSession(JNIEnv* env, jobject) {
    // No-op on stub.
}

JNIEXPORT void JNICALL
Java_org_touhou_android_Th075Native_endSession(JNIEnv* env, jobject) {
    // No-op on stub.
}

} // extern "C"
