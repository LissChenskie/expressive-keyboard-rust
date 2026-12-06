package com.lev.expressive

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

// Экран PRIMM: включение клавиатуры и выбор фона
class MainActivity : Activity() {

    private var fromKeyboard = false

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
        root.addView(label("PRIMM", 30f))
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
        root.addView(label("Экспериментальный нативный интерфейс", 16f))
        root.addView(label("Предпросмотр включает нативные раскладки, T9, подсказки, буфер обмена, эмодзи, переводчик и настройки. Это экспериментальная версия: возможны отличия от старой клавиатуры.", 13f))
        root.addView(Button(this).apply {
            text = "Включить новый интерфейс"
            setOnClickListener {
                getSharedPreferences("kb", Context.MODE_PRIVATE).edit()
                    .putBoolean("nativeKeyboardPreview", true).apply()
                Toast.makeText(this@MainActivity, "Новый интерфейс включён. Открой поле ввода и выбери PRIMM.", Toast.LENGTH_LONG).show()
                getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            }
        })
        root.addView(Button(this).apply {
            text = "Вернуться к старому интерфейсу"
            setOnClickListener {
                getSharedPreferences("kb", Context.MODE_PRIVATE).edit()
                    .putBoolean("nativeKeyboardPreview", false).apply()
                Toast.makeText(this@MainActivity, "Старый интерфейс восстановлен. Перезапусти поле ввода.", Toast.LENGTH_SHORT).show()
                getSystemService(InputMethodManager::class.java).showInputMethodPicker()
            }
        })
        root.addView(Button(this).apply {
            text = "Фон клавиатуры"
            setOnClickListener { pickImage() }
        })
        root.addView(EditText(this).apply { hint = "Напиши что-нибудь…" })
        setContentView(root)

        // открыли из настроек клавиатуры — сразу показываем выбор фото
        if (savedInstanceState == null && intent.getBooleanExtra("pickBg", false)) {
            fromKeyboard = true
            pickImage()
        }
    }

    private fun pickImage() {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES)
        else Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
        @Suppress("DEPRECATION")
        startActivityForResult(i, REQ_BG)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_BG) return
        val uri = data?.data
        if (resultCode == RESULT_OK && uri != null) {
            try {
                saveBackground(this, uri)
                Toast.makeText(this, "Фон установлен", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Не получилось открыть фото", Toast.LENGTH_SHORT).show()
            }
        }
        if (fromKeyboard) finish()
    }

    companion object {
        private const val REQ_BG = 7

        // уменьшаем фото (до 1440px) и сохраняем в память приложения
        fun saveBackground(ctx: Context, uri: Uri) {
            val src = ImageDecoder.createSource(ctx.contentResolver, uri)
            val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val scale = minOf(1f, 1440f / maxOf(w, h))
                decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }
            File(ctx.filesDir, "bg.jpg").outputStream().use {
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, it)
            }
            ctx.getSharedPreferences("kb", Context.MODE_PRIVATE).edit()
                .putLong("bgVer", System.currentTimeMillis()).apply()
        }
    }
}
