package com.lev.expressive

/**
 * Small JNI boundary for CPU-heavy text ranking.
 * The app remains fully usable if a native library is unavailable.
 */
internal object RustCore {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("expressive_core")
    }.isSuccess

    private external fun rankCandidatesNative(input: String, candidatesJson: String): String

    fun rankCandidates(input: String, candidatesJson: String): String {
        if (!loaded) return "[]"
        return runCatching { rankCandidatesNative(input, candidatesJson) }
            .getOrDefault("[]")
    }

    fun isAvailable(): Boolean = loaded
}
