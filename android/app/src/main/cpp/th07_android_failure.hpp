#pragma once

// First fatal message the pinned TH07 engine produced during this launch, or an
// empty string. Read by the JNI bridge after the engine returns.
extern "C" void th07_android_failure_reset(void);
extern "C" void th07_android_failure_record(const char* message);
extern "C" const char* th07_android_failure(void);
