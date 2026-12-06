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
    private external fun keyboardUiSetLayerNative(layer: Int): Int
    private external fun keyboardUiSetShiftNative(shifted: Boolean, capsLocked: Boolean): Int
    private external fun keyboardUiSetAutoCapsNative(shifted: Boolean): Int
    private external fun keyboardUiToggleShiftNative(): Int
    private external fun keyboardUiShiftFlagsNative(): Int
    private external fun keyboardUiConsumeShiftNative(text: String): String
    private external fun keyboardPunctuationSetNative(side: String, value: String): Boolean
    private external fun keyboardPunctuationGetNative(side: String): String

    // Fallback state keeps the preview usable if the native library cannot be loaded.
    private var fallbackKeyboardLayer = 0
    private var fallbackKeyboardShifted = false
    private var fallbackKeyboardCapsLocked = false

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

    private fun fallbackKeyboardFlags(): Int =
        (if (fallbackKeyboardShifted) 1 else 0) or
            (if (fallbackKeyboardCapsLocked) 2 else 0)

    private fun decodeKeyboardFlags(flags: Int): Pair<Boolean, Boolean> =
        (flags and 1 != 0) to (flags and 2 != 0)

    @Synchronized
    fun setKeyboardLayer(layer: Int): Int {
        val requested = layer.coerceIn(0, 2)
        fallbackKeyboardLayer = requested
        val result = if (loaded) runCatching { keyboardUiSetLayerNative(requested) }.getOrDefault(requested) else requested
        fallbackKeyboardLayer = result.coerceIn(0, 2)
        return fallbackKeyboardLayer
    }

    @Synchronized
    fun setKeyboardShift(shifted: Boolean, capsLocked: Boolean): Pair<Boolean, Boolean> {
        fallbackKeyboardShifted = shifted
        fallbackKeyboardCapsLocked = shifted && capsLocked
        val flags = if (loaded) runCatching {
            keyboardUiSetShiftNative(shifted, capsLocked)
        }.getOrDefault(fallbackKeyboardFlags()) else fallbackKeyboardFlags()
        return decodeKeyboardFlags(flags)
    }

    @Synchronized
    fun setKeyboardAutoCaps(shifted: Boolean): Pair<Boolean, Boolean> {
        if (!fallbackKeyboardCapsLocked) fallbackKeyboardShifted = shifted
        val flags = if (loaded) runCatching {
            keyboardUiSetAutoCapsNative(shifted)
        }.getOrDefault(fallbackKeyboardFlags()) else fallbackKeyboardFlags()
        return decodeKeyboardFlags(flags)
    }

    @Synchronized
    fun toggleKeyboardShift(): Pair<Boolean, Boolean> {
        when {
            !fallbackKeyboardShifted -> {
                fallbackKeyboardShifted = true
                fallbackKeyboardCapsLocked = false
            }
            !fallbackKeyboardCapsLocked -> {
                fallbackKeyboardShifted = true
                fallbackKeyboardCapsLocked = true
            }
            else -> {
                fallbackKeyboardShifted = false
                fallbackKeyboardCapsLocked = false
            }
        }
        val flags = if (loaded) runCatching {
            keyboardUiToggleShiftNative()
        }.getOrDefault(fallbackKeyboardFlags()) else fallbackKeyboardFlags()
        return decodeKeyboardFlags(flags)
    }

    @Synchronized
    fun keyboardShiftState(): Pair<Boolean, Boolean> {
        val flags = if (loaded) runCatching {
            keyboardUiShiftFlagsNative()
        }.getOrDefault(fallbackKeyboardFlags()) else fallbackKeyboardFlags()
        val decoded = decodeKeyboardFlags(flags)
        fallbackKeyboardShifted = decoded.first
        fallbackKeyboardCapsLocked = decoded.second
        return decoded
    }

    @Synchronized
    fun consumeKeyboardShift(text: String): String {
        if (loaded) {
            val result = runCatching { keyboardUiConsumeShiftNative(text) }
            if (result.isSuccess) {
                keyboardShiftState()
                return result.getOrThrow()
            }
        }
        if (!fallbackKeyboardShifted) return text
        val formatted = text.uppercase()
        if (!fallbackKeyboardCapsLocked) fallbackKeyboardShifted = false
        return formatted
    }

    private var fallbackPunctuationLeft = ","
    private var fallbackPunctuationRight = "."

    @Synchronized
    fun keyboardPunctuation(side: String): String {
        val fallback = when (side) {
            "left" -> fallbackPunctuationLeft
            "right" -> fallbackPunctuationRight
            else -> ""
        }
        if (!loaded) return fallback
        return runCatching { keyboardPunctuationGetNative(side) }
            .getOrDefault(fallback)
            .ifEmpty { fallback }
    }

    @Synchronized
    fun setKeyboardPunctuation(side: String, value: String): String {
        if (value !in punctuationOptions() || value.codePointCount(0, value.length) != 1) {
            return keyboardPunctuation(side)
        }
        val fallback = when (side) {
            "left" -> fallbackPunctuationLeft
            "right" -> fallbackPunctuationRight
            else -> return ""
        }
        if (loaded) {
            val accepted = runCatching { keyboardPunctuationSetNative(side, value) }.getOrDefault(false)
            if (!accepted) return keyboardPunctuation(side)
        }
        when (side) {
            "left" -> fallbackPunctuationLeft = value
            "right" -> fallbackPunctuationRight = value
        }
        return value
    }

    fun isAvailable(): Boolean = loaded
}
