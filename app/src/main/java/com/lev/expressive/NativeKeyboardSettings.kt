package com.lev.expressive

internal data class NativeKeyboardSettings(
    val style: String = "m3",
    val color: String = "you",
    val mode: String = "auto",
    val font: String = "system",
    val suggestions: Boolean = true,
    val autocorrect: Boolean = true,
    val t9Mode: Boolean = false,
    val enabledLanguages: List<String> = listOf("uk", "ru", "en")
) {
    fun normalized(): NativeKeyboardSettings {
        val validLanguages = enabledLanguages.filter { it in setOf("uk", "ru", "en") }.distinct()
            .ifEmpty { listOf("uk") }
        return copy(
            style = style.takeIf { it in setOf("m3", "matte", "glass") } ?: "m3",
            color = color.takeIf { it in setOf("you", "violet", "pink", "red", "orange", "green", "teal", "blue", "mono") } ?: "you",
            mode = mode.takeIf { it in setOf("auto", "light", "dark") } ?: "auto",
            font = font.takeIf { it in setOf("system", "nunito", "comfortaa", "unbounded", "mono", "caveat") } ?: "system",
            enabledLanguages = validLanguages
        )
    }
}
