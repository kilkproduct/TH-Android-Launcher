#include "th07_android_audio_focus.hpp"

#include <jni.h>
#include <atomic>
#include <mutex>

#include "th07-upstream/src/SoundPlayer.hpp"

namespace {
std::atomic_bool hasAudioFocus{true};
std::mutex audioDeviceMutex;
bool deviceSuspended = false;
bool audioReady = false;

void synchronizeAudioDevice() {
    std::lock_guard<std::mutex> lock(audioDeviceMutex);
    if (!audioReady) return;
    ma_device* device = g_SoundPlayer.device;
    if (device == nullptr) return;
    if (!hasAudioFocus.load(std::memory_order_acquire) && !deviceSuspended) {
        if (ma_device_stop(device) == MA_SUCCESS) deviceSuspended = true;
    } else if (hasAudioFocus.load(std::memory_order_acquire) && deviceSuspended) {
        if (ma_device_start(device) == MA_SUCCESS) deviceSuspended = false;
    }
}
}

extern "C" void th07_android_set_audio_focus(int focused) {
    hasAudioFocus.store(focused != 0, std::memory_order_release);
    synchronizeAudioDevice();
}

extern "C" void th07_android_audio_initialized(void) {
    {
        std::lock_guard<std::mutex> lock(audioDeviceMutex);
        deviceSuspended = false;
        audioReady = true;
    }
    synchronizeAudioDevice();
}

extern "C" void th07_android_audio_shutdown(void) {
    std::lock_guard<std::mutex> lock(audioDeviceMutex);
    audioReady = false;
    deviceSuspended = false;
}

extern "C" JNIEXPORT void JNICALL
Java_org_touhou_android_Th07GameActivity_nativeSetAudioFocus(JNIEnv*, jclass, jboolean focused) {
    th07_android_set_audio_focus(focused == JNI_TRUE ? 1 : 0);
}
