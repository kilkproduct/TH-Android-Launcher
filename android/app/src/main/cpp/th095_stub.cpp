/*
 * th095_stub.cpp — TH09.5 engine-absent stub (part of the TH09.5 Android
 * integration, MIT).
 *
 * Mirrors the th075 stub contract: scripts/fetch-eagler-upstream.sh pins
 * N0zoM1z0/th095 + N0zoM1z0/th08 into th095-upstream/ and th08-upstream/,
 * and th095_engine.cmake only builds the real engine when both are present.
 * Until then this library still exports the JNI surface so the activity can
 * load it, ask engineBundled(), and report a clear "fetch the upstream
 * sources" state instead of crashing in dlopen.
 */

#include <jni.h>

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *, void *)
{
    return JNI_VERSION_1_6;
}

// Th095Native.engineBundled() reads this: false while the stub stands in.
extern "C" jboolean Java_org_touhou_android_Th095Native_engineBundled(JNIEnv *, jobject)
{
    return JNI_FALSE;
}

// Remaining Th095Native surface: no-ops returning empty text. prepare()
// stops at engineBundled() == false before any of these run, but an
// activity restart must never meet an UnsatisfiedLinkError either.
extern "C" void Java_org_touhou_android_Th095Native_setStoragePaths(JNIEnv *, jobject, jstring) {}
extern "C" void Java_org_touhou_android_Th095Native_beginSession(JNIEnv *, jobject) {}
extern "C" void Java_org_touhou_android_Th095Native_endSession(JNIEnv *, jobject) {}
extern "C" jstring Java_org_touhou_android_Th095Native_lastLaunchFailure(JNIEnv *env, jobject)
{
    return env->NewStringUTF("");
}
extern "C" jstring Java_org_touhou_android_Th095Native_lastFatalMessage(JNIEnv *env, jobject)
{
    return env->NewStringUTF("");
}
extern "C" jstring Java_org_touhou_android_Th095Native_lastLaunchStage(JNIEnv *env, jobject)
{
    return env->NewStringUTF("");
}
extern "C" void Java_org_touhou_android_Th095Native_setLaunchStage(JNIEnv *, jobject, jstring) {}
extern "C" void Java_org_touhou_android_Th095Native_setAudioSuspended(JNIEnv *, jobject, jboolean) {}
