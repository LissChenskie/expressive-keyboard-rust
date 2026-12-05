package com.lev.expressive

import org.json.JSONArray

/**
 * JNI boundary for frequency-ranked suggestions, numeric T9 and autocorrection in Rust.
 * The UI remains usable if the native library or a dictionary is unavailable.
 */
internal object RustCore {
    private val loaded: Boolean = runCatching {
        System.loadLibrary("expressive_core")
    }.isSuccess

    private external fun loadDictionaryNative(language: String, path: String): Boolean
    private external fun suggestNative(input: String, language: String): String
    private external fun correctNative(input: String, language: String): String
    private external fun t9SuggestionsNative(sequence: String, language: String): String
    private external fun keyboardRowsNative(language: String): String
    private external fun nextLanguageNative(current: String, enabledJson: String, direction: Int): String
    private external fun t9AppendDigitNative(digit: String): String
    private external fun t9BackspaceNative(): String
    private external fun t9ResetNative(): String
    private external fun t9CurrentSequenceNative(): String
    private external fun keyboardSymbolRowsNative(layer: Int): String
    private external fun t9GroupsNative(language: String): String
    private external fun punctuationOptionsNative(): String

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

    fun keyboardRows(language: String): List<String> {
        val fallback = when (language) {
            "ru" -> listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
            "uk" -> listOf("йцукенгшщзхї", "фівапролджє", "ячсмитьбюґ")
            else -> listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        }
        if (!loaded) return fallback
        return runCatching {
            val json = JSONArray(keyboardRowsNative(language))
            (0 until json.length()).map { json.getString(it) }.takeIf { it.size == 3 } ?: fallback
        }.getOrDefault(fallback)
    }

    fun nextLanguage(current: String, enabled: List<String>, direction: Int): String {
        if (!loaded) {
            val ordered = listOf("uk", "ru", "en").filter { it in enabled }.ifEmpty { listOf(current) }
            if (direction == 0) return current
            val index = ordered.indexOf(current).coerceAtLeast(0)
            val step = if (direction < 0) -1 else 1
            return ordered[(index + step + ordered.size) % ordered.size]
        }
        return runCatching { nextLanguageNative(current, JSONArray(enabled).toString(), direction) }
            .getOrDefault(current)
    }
    fun keyboardSymbolRows(layer: Int): List<String> {
        val fallback = if (layer == 2) {
            listOf("~\u0060|•√π÷×¶∆", "£€¥^°={}\\", "%©®™✓[]")
        } else {
            listOf("1234567890", "@#\u0024_&-+()/", "*\"':;!?")
        }
        if (!loaded) return fallback
        return runCatching {
            val json = JSONArray(keyboardSymbolRowsNative(layer.coerceIn(1, 2)))
            (0 until json.length()).map { json.getString(it) }.takeIf { it.size == 3 } ?: fallback
        }.getOrDefault(fallback)
    }

    fun t9Groups(language: String): List<String> {
        val fallback = when (language) {
            "ru" -> listOf(".,?!", "АБВГ", "ДЕЁЖЗ", "ИЙКЛ", "МНОП", "РСТУ", "ФХЦЧ", "ШЩЪЫ", "ЬЭЮЯ")
            "uk" -> listOf(".,?!", "АБВГҐ", "ДЕЄЖЗ", "ИІЇЙ", "КЛМН", "ОПРС", "ТХУФ", "ЦЧШЩ", "ЬЮЯ")
            else -> listOf(".,?!", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
        }
        if (!loaded) return fallback
        return runCatching {
            val json = JSONArray(t9GroupsNative(language))
            (0 until json.length()).map { json.getString(it) }.takeIf { it.size == 9 } ?: fallback
        }.getOrDefault(fallback)
    }

    fun punctuationOptions(): List<String> {
        if (!loaded) return listOf(",", ".", "?", "!", ";", ":", "…", "—", "-", "(", ")", "[", "]", "<", ">", "\"", "'", "@", "#", "$", "%", "&", "/")
        return runCatching {
            val json = JSONArray(punctuationOptionsNative())
            (0 until json.length()).map { json.getString(it) }
        }.getOrDefault(listOf(",", ".", "?", "!", ";", ":", "…", "—", "-", "(", ")", "[", "]", "<", ">", "\"", "'", "@", "#", "$", "%", "&", "/"))
    }

    fun t9AppendDigit(digit: String): String {
        if (!loaded || digit.length != 1) return t9CurrentSequence()
        return runCatching { t9AppendDigitNative(digit) }.getOrDefault(t9CurrentSequence())
    }

    fun t9Backspace(): String {
        if (!loaded) return ""
        return runCatching { t9BackspaceNative() }.getOrDefault("")
    }

    fun t9Reset(): String {
        if (!loaded) return ""
        return runCatching { t9ResetNative() }.getOrDefault("")
    }

    fun t9CurrentSequence(): String {
        if (!loaded) return ""
        return runCatching { t9CurrentSequenceNative() }.getOrDefault("")
    }
    fun isAvailable(): Boolean = loaded
}
