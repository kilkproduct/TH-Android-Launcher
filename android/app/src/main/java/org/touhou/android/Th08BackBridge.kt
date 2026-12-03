package org.touhou.android

/**
 * JNI bridge for Android API 33+ predictive-back callbacks (`OnBackInvokedCallback`)
 * routed into `libth08.so`'s `src/platform/back.rs`.
 *
 * `nativeBack` is bound via `RegisterNatives` once `libth08.so` creates its
 * `winit` window. Kept public with `@JvmStatic` so JNI lookup from the `:th08`
 * process resolves `org.touhou.android.Th08BackBridge.nativeBack()V`.
 */
object Th08BackBridge {
    @JvmStatic
    external fun nativeBack()

    fun invokeSafely() {
        try {
            nativeBack()
        } catch (_: UnsatisfiedLinkError) {
            // Back pressed before libth08.so registered the callback; ignore safely.
        }
    }
}
