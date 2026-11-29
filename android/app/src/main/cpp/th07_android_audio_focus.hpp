#ifndef TH07_ANDROID_AUDIO_FOCUS_HPP
#define TH07_ANDROID_AUDIO_FOCUS_HPP
#ifdef __cplusplus
extern "C" {
#endif
void th07_android_set_audio_focus(int focused);
void th07_android_audio_initialized(void);
void th07_android_audio_shutdown(void);
#ifdef __cplusplus
}
#endif
#endif
