package com.lev.expressive

/**
 * JNI boundary for dictionary loading, predictive suggestions and conservative autocorrection.
 * The UI remains usable if the native library or a dictionary is unavailable.
 */
internal object RustCore {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("expressive_core")
    }.isSuccess

    private external fun rankCandidatesNative(input: String, candidatesJson: String): String
    private external fun loadDictionaryNative(language: String, path: String): Boolean
    private external fun suggestNative(input: String, language: String): String
    private external fun correctNative(input: String, language: String): String
    private external fun t9SuggestionsNative(sequence: String, language: String): String

    fun rankCandidates(input: String, candidatesJson: String): String {
        if (!loaded) return "[]"
        return runCatching { rankCandidatesNative(input, candidatesJson) }.getOrDefault("[]")
    }

    fun loadDictionary(language: String, path: String): Boolean {
        if (!loaded) return false
        return runCatching { loadDictionaryNative(language, path) }.getOrDefault(false)
    }

    fun suggestions(input: String, language: String): String {
        if (!loaded || input.isBlank()) return """{"input":"","list":[],"fix":null}"""
        return runCatching { suggestNative(input, language) }
            .getOrDefault("""{"input":"","list":[],"fix":null}""")
    }

    fun correct(input: String, language: String): String {
        if (!loaded || input.isBlank()) return ""
        return runCatching { correctNative(input, language) }.getOrDefault("")
    }

    fun t9Suggestions(sequence: String, language: String): String {
        if (!loaded || sequence.length < 2) return "[]"
        return runCatching { t9SuggestionsNative(sequence, language) }.getOrDefault("[]")
    }

    fun isAvailable(): Boolean = loaded
}
