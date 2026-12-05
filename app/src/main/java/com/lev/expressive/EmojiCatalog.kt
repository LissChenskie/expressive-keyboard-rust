package com.lev.expressive

import android.content.Context
import org.json.JSONArray

internal data class EmojiCategory(
    val id: String,
    val icon: String,
    val title: String,
    val emojis: List<String>
)

internal object EmojiCatalog {
    fun load(context: Context): List<EmojiCategory> = runCatching {
        val raw = context.assets.open("emoji-categories.json").bufferedReader().use { it.readText() }
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val values = item.optString("list").split(Regex("\\s+")).filter { it.isNotBlank() }
                add(
                    EmojiCategory(
                        id = item.optString("id"),
                        icon = item.optString("icon"),
                        title = item.optString("title"),
                        emojis = values
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}
