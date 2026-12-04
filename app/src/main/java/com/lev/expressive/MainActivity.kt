package com.lev.expressive

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

// Экран настройки: открывается по иконке приложения
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (24 * d).toInt()

        fun label(s: String, size: Float) = TextView(this).apply {
            text = s
            textSize = size
            setPadding(0, 0, 0, (16 * d).toInt())
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad)
        }
        root.addView(label("Expressive Keyboard", 30f))
        root.addView(label("1. Включи клавиатуру\n2. Выбери её\n3. Попробуй в поле ниже", 17f))
        root.addView(Button(this).apply {
            text = "1. Включить"
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        })
        root.addView(Button(this).apply {
            text = "2. Выбрать"
            setOnClickListener {
                getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            }
        })
        root.addView(EditText(this).apply { hint = "Напиши что-нибудь…" })
        setContentView(root)
    }
}
