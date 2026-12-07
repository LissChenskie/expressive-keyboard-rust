package com.lev.expressive

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.BitmapFactory
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Base64
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

class KeyboardService : InputMethodService() {

    private var web: WebView? = null
    private var nativeKeyboard: NativeKeyboardView? = null
    private var keyboardRoot: FrameLayout? = null
    private var loaded = false
    private val main = Handler(Looper.getMainLooper())
    private lateinit var clipboard: ClipboardManager
    private val clips = mutableListOf<String>()
    private var lastSeen: String? = null
    private var lastClipTime = 0L
    private val prefs by lazy { getSharedPreferences("kb", Context.MODE_PRIVATE) }
    private val dictionaryExecutor = Executors.newSingleThreadExecutor()
    private val suggestionExecutor = Executors.newSingleThreadExecutor()
    private val dictionaryLock = Any()
    @Volatile private var loadedDictionaryLanguage: String? = null
    private var requestedDictionaryLanguage: String? = null
    // Keep an immediately-applied correction reversible with one Backspace,
    // just like the original keyboard.
    private var lastAutoCorrection: Pair<String, String>? = null
    private var noAutoCorrectWord: String? = null
    private var hasSelection = false
    private var translator: Translator? = null
    private var translatorPair = ""
    private var nativeTranslationRunnable: Runnable? = null
    private var translationGeneration = 0
    private var keyboardBaseHeightDp = 292

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { grabClip() }

    override fun onCreate() {
        super.onCreate()
        clipboard = getSystemService(ClipboardManager::class.java)
        loadClips()
        clipboard.addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
        translationGeneration++
        translator?.close()
        translator = null
        clipboard.removePrimaryClipChangedListener(clipListener)
        dictionaryExecutor.shutdownNow()
        suggestionExecutor.shutdownNow()
        super.onDestroy()
    }

    /**
     * Copy the selected bundled frequency list once and build the Rust autocomplete
     * and numeric T9 indexes away from the IME/UI thread. Only one language is active.
     */
    private fun ensureDictionaryLoaded(language: String) {
        if (!RustCore.isAvailable() || language !in setOf("uk", "ru", "en")) return
        synchronized(dictionaryLock) {
            if (loadedDictionaryLanguage == language && requestedDictionaryLanguage == null) return
            if (requestedDictionaryLanguage == language) return
            requestedDictionaryLanguage = language
            dictionaryExecutor.execute {
                var success = false
                try {
                    val fileName = when (language) {
                        "uk" -> "uk-50k.txt"
                        "ru" -> "ru-upstream.txt"
                        else -> "en-upstream.txt"
                    }
                    val dictionaryFile = File(filesDir, fileName)
                    if (!dictionaryFile.exists() || dictionaryFile.length() == 0L) {
                        assets.open("dictionaries/$fileName").use { input ->
                            FileOutputStream(dictionaryFile).use { output -> input.copyTo(output) }
                        }
                    }
                    success = RustCore.loadDictionary(language, dictionaryFile.absolutePath)
                    if (success) loadedDictionaryLanguage = language
                } catch (_: Exception) {
                    success = false
                } finally {
                    synchronized(dictionaryLock) {
                        if (requestedDictionaryLanguage == language) requestedDictionaryLanguage = null
                    }
                }
                if (success) main.post { js("onDictionaryReady('$language')"); if (nativeKeyboard?.languageCode == language) refreshNativeSuggestions() }
            }
        }
    }

    private fun currentWordBeforeCursor(): Pair<String, Int>? {
        if (hasSelection) return null
        val before = currentInputConnection?.getTextBeforeCursor(120, 0)?.toString() ?: return null
        val match = Regex("[\\p{L}\\p{M}’'ʼ-]+$").find(before) ?: return null
        return match.value to match.value.length
    }

    // ---------- вид клавиатуры: WebView с keyboard.html ----------

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreateInputView(): View {
        loaded = false
        if (prefs.getBoolean("nativeKeyboardPreview", false)) {
            web = null
            return createNativeInputView()
        }
        nativeKeyboard = null
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.setBackgroundColor(Color.TRANSPARENT)
        w.isVerticalScrollBarEnabled = false
        w.overScrollMode = View.OVER_SCROLL_NEVER
        w.addJavascriptInterface(Bridge(), "Android")
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                loaded = true
                syncState()
            }
        }
        w.loadUrl("file:///android_asset/keyboard.html")
        web = w

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        keyboardBaseHeightDp = if (landscape) 210 else 292
        val height = (keyboardBaseHeightDp * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply {
            addView(w, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, height))
        }
        keyboardRoot = container
        return container
    }

    private fun createNativeInputView(): View {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        keyboardBaseHeightDp = if (landscape) 210 else 292
        val view = NativeKeyboardView(this)
        val baseHeightPx = (keyboardBaseHeightDp * resources.displayMetrics.density).toInt()
        view.fixedHeightPx = baseHeightPx
        view.keyboardSettings = loadNativeSettings()
        view.privacyMode = isSensitiveField()
        loadNativeBackground(view)
        val storedLanguage = prefs.getString("nativeLanguage", "uk") ?: "uk"
        view.setLanguage(storedLanguage.takeIf { it in view.keyboardSettings.enabledLanguages } ?: view.keyboardSettings.enabledLanguages.first())
        view.emojiCategories = EmojiCatalog.load(this)
        view.recentEmojis = loadNativeEmojiRecents()
        val translatorFrom = prefs.getString("nativeTranslatorFrom", view.languageCode) ?: view.languageCode
        val translatorTo = prefs.getString("nativeTranslatorTo", if (translatorFrom == "uk") "ru" else "uk") ?: if (translatorFrom == "uk") "ru" else "uk"
        view.setTranslatorLanguages(translatorFrom, if (translatorTo == translatorFrom) "en" else translatorTo)
        view.punctuationLeft = prefs.getString("nativePunctLeft", ",") ?: ","
        view.punctuationRight = prefs.getString("nativePunctRight", ".") ?: "."
        view.enterLabel = when (enterKind()) {
            "search" -> "⌕"
            "send" -> "➤"
            "go", "next" -> "→"
            "done" -> "✓"
            else -> "↵"
        }
        view.listener = object : NativeKeyboardView.Listener {
            override fun onText(text: String) { Bridge().type(text) }
            override fun onBackspace() { Bridge().backspace() }
            override fun onSpace() {
                if (view.t9InputActive) nativeT9Accept()
                else Bridge().space(view.keyboardSettings.autocorrect, view.languageCode)
            }
            override fun onEnter() {
                if (view.t9InputActive) nativeT9Enter()
                Bridge().enter()
            }
            override fun onSuggestion(word: String) {
                if (view.t9InputActive) nativeT9Choose(word)
                else Bridge().acceptSuggestion(word)
            }
            override fun onT9Digit(digit: String) {
                if (digit == "1") {
                    RustCore.t9Reset()
                    view.suggestions = emptyList()
                    view.showSuggestions = false
                    view.suggestionPlaceholder = false
                    Bridge().type(view.punctuationRight)
                } else if (digit in "2".."9") {
                    RustCore.t9AppendDigit(digit)
                    refreshNativeT9Suggestions()
                }
            }
            override fun onT9Backspace() {
                if (RustCore.t9CurrentSequence().isNotEmpty()) {
                    RustCore.t9Backspace()
                    refreshNativeT9Suggestions()
                } else Bridge().backspace()
            }
            override fun onT9Accept() { nativeT9Accept() }
            override fun onLanguageSwitch(direction: Int) {
                val enabled = try {
                    val saved = prefs.getString("nativeEnabledLanguages", null)?.let { JSONArray(it) }
                        ?: JSONArray().put("uk").put("ru").put("en")
                    (0 until saved.length()).map { saved.optString(it) }.filter { it in setOf("uk", "ru", "en") }
                } catch (_: Exception) { listOf("uk", "ru", "en") }
                val next = RustCore.nextLanguage(view.languageCode, enabled, direction)
                RustCore.t9Reset()
                view.setLanguage(next)
                prefs.edit().putString("nativeLanguage", next).apply()
                ensureDictionaryLoaded(next)
                refreshNativeSuggestions()
            }
            override fun onMoveCursor(direction: Int, steps: Int) { Bridge().moveCursor(direction, steps) }
            override fun onPunctuationChanged(side: String, value: String) {
                if (side == "left") {
                    view.punctuationLeft = value
                    prefs.edit().putString("nativePunctLeft", value).apply()
                } else {
                    view.punctuationRight = value
                    prefs.edit().putString("nativePunctRight", value).apply()
                }
            }
            override fun onToolbarAction(action: String) {
                when (action) {
                    "clipboard" -> {
                        if (!isSensitiveField()) {
                            view.clipboardItems = synchronized(clips) { clips.toList() }
                            view.toggleClipboardPanel()
                        }
                    }
                    "emoji" -> {
                        view.recentEmojis = loadNativeEmojiRecents()
                        view.toggleEmojiPanel()
                    }
                    "translate" -> if (!isSensitiveField()) view.toggleTranslatorPanel()
                    else -> view.toggleSettingsPanel()
                }
            }
            override fun onClipboardPaste(index: Int) {
                if (isSensitiveField()) return
                val value = synchronized(clips) { clips.getOrNull(index) } ?: return
                currentInputConnection?.commitText(value, 1)
                updateCaps()
                view.toggleClipboardPanel()
                main.postDelayed({ refreshNativeSuggestions() }, 35)
            }
            override fun onClipboardDelete(index: Int) {
                if (isSensitiveField()) return
                synchronized(clips) { if (index in clips.indices) clips.removeAt(index) }
                saveClips()
                view.clipboardItems = synchronized(clips) { clips.toList() }
            }
            override fun onClipboardClear() {
                if (isSensitiveField()) return
                synchronized(clips) { clips.clear() }
                saveClips()
                view.clipboardItems = emptyList()
            }
            override fun onEmojiSelected(emoji: String) {
                currentInputConnection?.commitText(emoji, 1)
                rememberNativeEmoji(emoji)
                updateCaps()
                main.postDelayed({ refreshNativeSuggestions() }, 35)
            }
            override fun onEmojiBackspace() {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
            override fun onTranslatorTextChanged(text: String, from: String, to: String) {
                scheduleNativeTranslation(text, from, to)
            }
            override fun onTranslatorLanguagesChanged(from: String, to: String) {
                prefs.edit().putString("nativeTranslatorFrom", from).putString("nativeTranslatorTo", to).apply()
                scheduleNativeTranslation(view.translatorText, from, to)
            }
            override fun onTranslationInsert(text: String) {
                if (text.isNotBlank()) currentInputConnection?.commitText(text, 1)
                updateCaps()
                main.postDelayed({ refreshNativeSuggestions() }, 35)
            }
            override fun onTranslatorVisibilityChanged(visible: Boolean) {
                if (!visible) {
                    nativeTranslationRunnable?.let { main.removeCallbacks(it) }
                    nativeTranslationRunnable = null
                    // Ignore any ML Kit completion callback belonging to the closed panel.
                    translationGeneration++
                }
                val density = resources.displayMetrics.density
                val target = ((keyboardBaseHeightDp + if (visible) 104 else 0) * density).toInt()
                view.fixedHeightPx = target
                keyboardRoot?.let { root ->
                    root.layoutParams = root.layoutParams?.apply { height = target }
                    root.requestLayout()
                }
                view.requestLayout()
            }
            override fun onSettingsChanged(settings: NativeKeyboardSettings) {
                RustCore.t9Reset()
                saveNativeSettings(settings)
                if (!settings.suggestions) {
                    view.suggestions = emptyList()
                    view.showSuggestions = false
                } else refreshNativeSuggestions()
            }
            override fun onPickBackground() { Bridge().pickBg() }
            override fun onClearBackground() { Bridge().clearBg() }
        }
        nativeKeyboard = view
        view.clipboardItems = synchronized(clips) { clips.toList() }
        ensureDictionaryLoaded(view.languageCode)
        main.post { refreshNativeSuggestions() }
        // The IME frame offers up to the whole screen height. A bare custom View would
        // take all of it, so (like the WebView path) host it in a fixed-height container.
        val container = FrameLayout(this).apply {
            addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, baseHeightPx))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, baseHeightPx)
        }
        keyboardRoot = container
        return container
    }
    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        lastAutoCorrection = null
        noAutoCorrectWord = null
        hasSelection = false
        grabClip()
        nativeKeyboard?.let { loadNativeBackground(it) }
        syncState()
        refreshNativeSuggestions()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        hasSelection = newSelStart >= 0 && newSelEnd >= 0 && newSelStart != newSelEnd
        // Keep suggestions in sync when the cursor is moved outside keyboard key taps.
        js("refreshSuggestions()")
        refreshNativeSuggestions()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        nativeKeyboard?.releaseAll()
        // Never carry a partially typed T9 word into another editor or app.
        RustCore.t9Reset()
        nativeKeyboard?.let { view ->
            view.suggestions = emptyList()
            view.showSuggestions = false
            view.suggestionPlaceholder = false
        }
        js("releaseAll()")
        super.onFinishInputView(finishingInput)
    }

    private fun js(code: String) {
        if (loaded) web?.evaluateJavascript(code, null)
    }

    private fun syncState() {
        nativeKeyboard?.let { view ->
            // The same IME view can be reused across apps and editor types.
            // Re-evaluate privacy restrictions on every editor transition.
            view.privacyMode = isSensitiveField()
            view.clipboardItems = if (view.privacyMode) emptyList() else synchronized(clips) { clips.toList() }
            view.setLayer(if (modeOf() == "sym") 1 else 0)
            view.enterLabel = when (enterKind()) {
                "search" -> "⌕"
                "send" -> "➤"
                "go", "next" -> "→"
                "done" -> "✓"
                else -> "↵"
            }
            ensureDictionaryLoaded(view.languageCode)
            refreshNativeSuggestions()
            updateCaps()
            return
        }
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val theme = JSONObject()
            .put("light", JSONObject(colors(false)))
            .put("dark", JSONObject(colors(true)))
            .put("night", night)
        js("setTheme($theme)")
        js("setEnter('${enterKind()}')")
        js("setMode('${modeOf()}')")
        js("setPrivacyMode(${isSensitiveField()})")
        js("onClipsChanged()")
        js("loadBg()")
        updateCaps()
    }

    // ---------- цвета Material You (из обоев) ----------

    private fun c(id: Int) = String.format("#%06X", 0xFFFFFF and getColor(id))

    // цвета системы для светлой и тёмной темы (на Android 12+ из обоев)
    private fun colors(night: Boolean): Map<String, String> {
        if (Build.VERSION.SDK_INT >= 31) {
            return if (night) mapOf(
                "bg" to c(android.R.color.system_neutral1_900),
                "key" to c(android.R.color.system_neutral2_800),
                "keyText" to c(android.R.color.system_neutral1_50),
                "fn" to c(android.R.color.system_accent2_700),
                "fnText" to c(android.R.color.system_accent2_100),
                "accent" to c(android.R.color.system_accent1_200),
                "onAccent" to c(android.R.color.system_accent1_800),
                "press" to c(android.R.color.system_accent1_700)
            ) else mapOf(
                "bg" to c(android.R.color.system_neutral1_50),
                "key" to c(android.R.color.system_neutral1_10),
                "keyText" to c(android.R.color.system_neutral1_900),
                "fn" to c(android.R.color.system_accent2_100),
                "fnText" to c(android.R.color.system_accent2_900),
                "accent" to c(android.R.color.system_accent1_600),
                "onAccent" to c(android.R.color.system_accent1_0),
                "press" to c(android.R.color.system_accent1_200)
            )
        }
        return if (night) mapOf(
            "bg" to "#141218", "key" to "#2B2930", "keyText" to "#E6E0E9", "fn" to "#4A4458",
            "fnText" to "#E8DEF8", "accent" to "#D0BCFF", "onAccent" to "#381E72", "press" to "#4F378B"
        ) else mapOf(
            "bg" to "#F3EDF7", "key" to "#FFFBFE", "keyText" to "#1D1B20", "fn" to "#E8DEF8",
            "fnText" to "#1D192B", "accent" to "#6750A4", "onAccent" to "#FFFFFF", "press" to "#D0BCFF"
        )
    }

    // ---------- что за поле ввода ----------

    private fun enterKind(): String {
        val ei = currentInputEditorInfo ?: return "enter"
        if ((ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return "enter"
        return when (ei.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEARCH -> "search"
            EditorInfo.IME_ACTION_SEND -> "send"
            EditorInfo.IME_ACTION_GO -> "go"
            EditorInfo.IME_ACTION_NEXT -> "next"
            EditorInfo.IME_ACTION_DONE -> "done"
            else -> "enter"
        }
    }

    private fun modeOf(): String {
        val cls = (currentInputEditorInfo?.inputType ?: 0) and InputType.TYPE_MASK_CLASS
        return when (cls) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> "sym"
            else -> "abc"
        }
    }

    private fun isSensitiveField(): Boolean {
        val inputType = currentInputEditorInfo?.inputType ?: return true
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION

        // Original keyboard only predicts in ordinary text fields, never in passwords,
        // email addresses, URLs, numeric fields or fields explicitly disabling suggestions.
        if (inputClass != InputType.TYPE_CLASS_TEXT) return true
        val blockedVariation = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_URI
        val noSuggestions = (inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        return blockedVariation || noSuggestions
    }

    private fun updateCaps() {
        val ic = currentInputConnection
        val ei = currentInputEditorInfo
        val caps = ic != null && ei != null && ei.inputType != 0 &&
            ic.getCursorCapsMode(ei.inputType) != 0
        nativeKeyboard?.updateAutomaticCaps(caps)
        js("autoCaps($caps)")
    }

    private fun scheduleNativeTranslation(text: String, from: String, to: String) {
        nativeTranslationRunnable?.let { main.removeCallbacks(it) }
        val generation = ++translationGeneration
        val task = Runnable { translateNative(generation, text, from, to) }
        nativeTranslationRunnable = task
        main.postDelayed(task, 300L)
    }

    private fun translateNative(generation: Int, text: String, from: String, to: String) {
        val view = nativeKeyboard ?: return
        if (generation != translationGeneration) return
        if (text.isBlank()) {
            view.setTranslationResult("", "ready")
            return
        }
        if (text.length > 5000) {
            view.setTranslationResult("", "error")
            return
        }
        val source = TranslateLanguage.fromLanguageTag(from)
        val target = TranslateLanguage.fromLanguageTag(to)
        if (source == null || target == null) {
            view.setTranslationResult("", "error")
            return
        }
        if (source == target) {
            view.setTranslationResult(text, "ready")
            return
        }
        val pair = "$source-$target"
        if (pair != translatorPair || translator == null) {
            translatorGenerationClose()
            translator = Translation.getClient(
                TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build()
            )
            translatorPair = pair
        }
        val activeTranslator = translator ?: run { view.setTranslationResult("", "error"); return }
        view.setTranslationResult("", "load")
        try {
            activeTranslator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener {
                    if (generation != translationGeneration || activeTranslator !== translator) return@addOnSuccessListener
                    view.setTranslationResult("", "translate")
                    activeTranslator.translate(text)
                        .addOnSuccessListener { translated ->
                            if (generation == translationGeneration && activeTranslator === translator) {
                                view.setTranslationResult(translated, "ready")
                            }
                        }
                        .addOnFailureListener {
                            if (generation == translationGeneration && activeTranslator === translator) {
                                view.setTranslationResult("", "error")
                            }
                        }
                }
                .addOnFailureListener {
                    if (generation == translationGeneration && activeTranslator === translator) {
                        view.setTranslationResult("", "offline")
                    }
                }
        } catch (_: Exception) {
            if (generation == translationGeneration && activeTranslator === translator) {
                view.setTranslationResult("", "error")
            }
        }
    }

    private fun translatorGenerationClose() {
        translator?.close()
        translator = null
        translatorPair = ""
    }
    private fun loadNativeBackground(view: NativeKeyboardView) {
        val file = File(filesDir, "bg.jpg")
        val bitmap = if (file.exists() && file.length() > 0L) {
            runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        } else null
        view.setBackgroundImage(bitmap)
    }

    private fun loadNativeSettings(): NativeKeyboardSettings = runCatching {
        val json = JSONObject(prefs.getString("nativeSettings", "{}") ?: "{}")
        val languageArray = json.optJSONArray("enabledLanguages")
        val languages = if (languageArray == null) listOf("uk", "ru", "en") else
            (0 until languageArray.length()).map { languageArray.optString(it) }
        NativeKeyboardSettings(
            style = json.optString("style", "m3"),
            color = json.optString("color", "you"),
            mode = json.optString("mode", "auto"),
            font = json.optString("font", "system"),
            suggestions = json.optBoolean("suggestions", true),
            autocorrect = json.optBoolean("autocorrect", true),
            t9Mode = json.optBoolean("t9Mode", false),
            enabledLanguages = languages
        ).normalized()
    }.getOrDefault(NativeKeyboardSettings())

    private fun saveNativeSettings(settings: NativeKeyboardSettings) {
        val normalized = settings.normalized()
        val json = JSONObject()
            .put("style", normalized.style)
            .put("color", normalized.color)
            .put("mode", normalized.mode)
            .put("font", normalized.font)
            .put("suggestions", normalized.suggestions)
            .put("autocorrect", normalized.autocorrect)
            .put("t9Mode", normalized.t9Mode)
            .put("enabledLanguages", JSONArray(normalized.enabledLanguages))
        prefs.edit()
            .putString("nativeSettings", json.toString())
            .putBoolean("nativeAutocorrect", normalized.autocorrect)
            .putString("nativeEnabledLanguages", JSONArray(normalized.enabledLanguages).toString())
            .apply()
    }
    private fun loadNativeEmojiRecents(): List<String> = runCatching {
        val array = JSONArray(prefs.getString("nativeRecentEmojis", "[]") ?: "[]")
        (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }.take(30)
    }.getOrDefault(emptyList())

    private fun rememberNativeEmoji(emoji: String) {
        val updated = (listOf(emoji) + loadNativeEmojiRecents().filterNot { it == emoji }).take(30)
        prefs.edit().putString("nativeRecentEmojis", JSONArray(updated).toString()).apply()
        nativeKeyboard?.recentEmojis = updated
    }
    private fun refreshNativeT9Suggestions() {
        val view = nativeKeyboard ?: return
        val sequence = RustCore.t9CurrentSequence()
        val language = view.languageCode
        if (sequence.isEmpty()) {
            view.suggestions = emptyList()
            view.showSuggestions = false
            view.suggestionPlaceholder = false
            return
        }
        if (loadedDictionaryLanguage != language) {
            view.suggestions = emptyList()
            view.showSuggestions = true
            view.suggestionPlaceholder = true
            ensureDictionaryLoaded(language)
            return
        }
        suggestionExecutor.execute {
            val result = try {
                val json = JSONArray(Bridge().t9Suggestions(sequence, language))
                (0 until json.length()).map { json.optString(it) }.filter { it.isNotBlank() }.take(3)
            } catch (_: Exception) {
                emptyList()
            }
            main.post {
                if (nativeKeyboard === view && RustCore.t9CurrentSequence() == sequence && view.languageCode == language) {
                    view.suggestions = result
                    view.showSuggestions = true
                    view.suggestionPlaceholder = result.isEmpty()
                }
            }
        }
    }

    private fun resetNativeT9() {
        RustCore.t9Reset()
        nativeKeyboard?.suggestions = emptyList()
        nativeKeyboard?.showSuggestions = false
        nativeKeyboard?.suggestionPlaceholder = false
    }

    private fun nativeT9Accept() {
        val view = nativeKeyboard ?: return
        val candidate = view.suggestions.firstOrNull()
        resetNativeT9()
        if (!candidate.isNullOrBlank()) Bridge().commitT9Word(candidate)
        else Bridge().space(false, view.languageCode)
        main.postDelayed({ refreshNativeSuggestions() }, 45)
    }

    private fun nativeT9Choose(word: String) {
        val view = nativeKeyboard ?: return
        if (!isValidWordCandidate(word)) return
        val index = view.suggestions.indexOf(word)
        val sequence = RustCore.t9CurrentSequence()
        if (index > 0 && sequence.isNotBlank()) Bridge().recordT9Correction(sequence, view.languageCode, word)
        resetNativeT9()
        Bridge().commitT9Word(word)
        main.postDelayed({ refreshNativeSuggestions() }, 45)
    }

    private fun nativeT9Enter() {
        val view = nativeKeyboard ?: return
        val candidate = view.suggestions.firstOrNull()
        if (!candidate.isNullOrBlank() && isValidWordCandidate(candidate)) {
            currentInputConnection?.commitText(candidate, 1)
            updateCaps()
        }
        resetNativeT9()
    }

    private fun refreshNativeSuggestions() {
        val view = nativeKeyboard ?: return
        view.privacyMode = isSensitiveField()
        if (isSensitiveField()) {
            view.suggestions = emptyList()
            view.showSuggestions = false
            view.suggestionPlaceholder = false
            RustCore.t9Reset()
            return
        }
        if (view.translatorPanelOpen) {
            view.suggestions = emptyList()
            view.showSuggestions = false
            view.suggestionPlaceholder = false
            return
        }
        if (view.t9InputActive) {
            refreshNativeT9Suggestions()
            return
        }
        if (!view.keyboardSettings.suggestions) {
            view.suggestions = emptyList()
            view.showSuggestions = false
            view.suggestionPlaceholder = false
            return
        }
        val language = view.languageCode
        if (loadedDictionaryLanguage != language) {
            view.suggestions = emptyList()
            view.showSuggestions = false
            view.suggestionPlaceholder = false
            ensureDictionaryLoaded(language)
            return
        }
        val word = currentWordBeforeCursor()?.first.orEmpty()
        if (word.isBlank()) {
            view.suggestions = emptyList()
            view.showSuggestions = false
            view.suggestionPlaceholder = false
            return
        }
        suggestionExecutor.execute {
            val result = try {
                val items = JSONObject(RustCore.suggestions(word, language)).optJSONArray("list")
                if (items == null) emptyList() else (0 until items.length())
                    .map { items.optString(it) }
                    .filter { it.isNotBlank() }
            } catch (_: Exception) {
                emptyList()
            }
            main.post {
                val currentWord = currentWordBeforeCursor()?.first.orEmpty()
                if (
                    nativeKeyboard === view &&
                    view.languageCode == language &&
                    currentWord == word &&
                    view.keyboardSettings.suggestions &&
                    !view.t9InputActive &&
                    !view.translatorPanelOpen &&
                    !isSensitiveField()
                ) {
                    view.suggestions = result
                    view.showSuggestions = result.isNotEmpty()
                    view.suggestionPlaceholder = false
                }
            }
        }
    }

    // ---------- буфер обмена ----------

    private fun grabClip() {
        // Do not add clipboard contents to keyboard history while a restricted editor is active.
        if (isSensitiveField()) return
        val clip = try { clipboard.primaryClip } catch (e: Exception) { null } ?: return
        if (clip.itemCount == 0) return
        // пароли и прочее "секретное" не сохраняем
        if (clip.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
        val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
        if (text.isBlank() || text == lastSeen) return
        lastSeen = text
        lastClipTime = System.currentTimeMillis()
        synchronized(clips) {
            clips.remove(text)
            clips.add(0, text)
            while (clips.size > 30) clips.removeAt(clips.size - 1)
        }
        saveClips()
        nativeKeyboard?.clipboardItems = synchronized(clips) { clips.toList() }
        js("onClipsChanged()")
    }

    private fun saveClips() {
        val s = synchronized(clips) { JSONArray(clips).toString() }
        prefs.edit().putString("clips", s).putString("last", lastSeen).apply()
    }

    private fun loadClips() {
        val a = JSONArray(prefs.getString("clips", "[]"))
        for (i in 0 until a.length()) clips.add(a.getString(i))
        lastSeen = prefs.getString("last", null)
    }

    // ---------- мост: эти функции вызывает JavaScript ----------

    private fun isValidWordCandidate(word: String): Boolean =
        word.isNotBlank() && word.all {
            it.isLetter() || it == '\'' || it == '’' || it == 'ʼ' || it == '-'
        }

    inner class Bridge {
        @JavascriptInterface
        fun persistNativeSettings(serialized: String) {
            if (serialized.length > 16_384) return
            try {
                val json = JSONObject(serialized)
                val languageArray = json.optJSONArray("enabledLanguages")
                val languages = if (languageArray == null) listOf("uk", "ru", "en") else
                    (0 until languageArray.length()).map { languageArray.optString(it) }
                val settings = NativeKeyboardSettings(
                    style = json.optString("style", "m3"),
                    color = json.optString("color", "you"),
                    mode = json.optString("mode", "auto"),
                    font = json.optString("font", "system"),
                    suggestions = json.optBoolean("suggestions", true),
                    autocorrect = json.optBoolean("autocorrect", true),
                    t9Mode = json.optBoolean("t9Mode", false),
                    enabledLanguages = languages
                ).normalized()
                saveNativeSettings(settings)
                val activeLanguage = json.optString("language", "uk")
                    .takeIf { it in settings.enabledLanguages } ?: settings.enabledLanguages.first()
                val target = json.optString("translatorTo", "")
                val recentEmojiArray = json.optJSONArray("recentEmojis")
                if (recentEmojiArray != null) prefs.edit().putString("nativeRecentEmojis", recentEmojiArray.toString()).apply()
                val punctLeft = json.optString("punctLeft", ",")
                val punctRight = json.optString("punctRight", ".")
                val punctuation = listOf(",", ".", "?", "!", ";", ":", "…", "—", "-", "(", ")", "[", "]", "<", ">", 34.toChar().toString(), "'", "@", "#", "$", "%", "&", "/")
                prefs.edit()
                    .putString("nativeLanguage", activeLanguage)
                    .putString("nativePunctLeft", punctLeft.takeIf { it in punctuation } ?: ",")
                    .putString("nativePunctRight", punctRight.takeIf { it in punctuation } ?: ".")
                    .putString("nativeTranslatorFrom", activeLanguage)
                    .putString("nativeTranslatorTo", target.takeIf { it in setOf("en", "ru", "uk") && it != activeLanguage } ?: if (activeLanguage == "uk") "ru" else "en")
                    .apply()
            } catch (_: Exception) {
                // Invalid or partially-written legacy settings must not break the IME.
            }
        }

        @JavascriptInterface
        fun setLanguage(language: String) {
            ensureDictionaryLoaded(language)
        }

        @JavascriptInterface
        fun setTranslatorVisible(visible: Boolean) {
            main.post {
                val view = web ?: return@post
                val density = resources.displayMetrics.density
                // Grow both the IME root and its WebView together. Resizing only the
                // WebView made the translator steal height from the keyboard rows.
                val extra = if (visible) 104 else 0
                val targetHeight = ((keyboardBaseHeightDp + extra) * density).toInt()
                val viewParams = view.layoutParams
                if (viewParams != null && viewParams.height != targetHeight) {
                    viewParams.height = targetHeight
                    view.layoutParams = viewParams
                }
                val root = keyboardRoot
                val rootParams = root?.layoutParams
                if (root != null && rootParams != null && rootParams.height != targetHeight) {
                    rootParams.height = targetHeight
                    root.layoutParams = rootParams
                }
            }
        }

        // Google ML Kit translates locally after the requested language model is downloaded.
        @JavascriptInterface
        fun translate(id: Int, text: String, from: String, to: String) {
            main.post {
                if (text.isBlank() || text.length > 5000 ||
                    from !in setOf("en", "ru", "uk") || to !in setOf("en", "ru", "uk")
                ) {
                    js("onTrStatus($id, 'error')")
                    return@post
                }

                val source = TranslateLanguage.fromLanguageTag(from)
                val target = TranslateLanguage.fromLanguageTag(to)
                if (source == null || target == null || source == target) {
                    js("onTranslated($id, ${JSONObject.quote(text)})")
                    return@post
                }

                val pair = "$source-$target"
                if (pair != translatorPair || translator == null) {
                    translationGeneration++
                    translator?.close()
                    translator = Translation.getClient(
                        TranslatorOptions.Builder()
                            .setSourceLanguage(source)
                            .setTargetLanguage(target)
                            .build()
                    )
                    translatorPair = pair
                }

                val generation = translationGeneration
                val activeTranslator = translator
                if (activeTranslator == null) {
                    js("onTrStatus($id, 'error')")
                    return@post
                }

                try {
                    val download = activeTranslator.downloadModelIfNeeded(
                        DownloadConditions.Builder().build()
                    )
                    if (!download.isComplete) js("onTrStatus($id, 'load')")
                    download
                        .addOnSuccessListener {
                            if (generation != translationGeneration || activeTranslator !== translator) return@addOnSuccessListener
                            js("onTrStatus($id, 'translate')")
                            activeTranslator.translate(text)
                                .addOnSuccessListener { translated ->
                                    if (generation == translationGeneration && activeTranslator === translator) {
                                        js("onTranslated($id, ${JSONObject.quote(translated)})")
                                    }
                                }
                                .addOnFailureListener {
                                    if (generation == translationGeneration && activeTranslator === translator) {
                                        js("onTrStatus($id, 'error')")
                                    }
                                }
                        }
                        .addOnFailureListener {
                            if (generation == translationGeneration && activeTranslator === translator) {
                                js("onTrStatus($id, 'offline')")
                            }
                        }
                } catch (_: Exception) {
                    if (generation == translationGeneration && activeTranslator === translator) {
                        js("onTrStatus($id, 'error')")
                    }
                }
            }
        }

        @JavascriptInterface
        fun t9Suggestions(sequence: String, language: String): String {
            if (loadedDictionaryLanguage != language) return "[]"
            val merged = JSONArray()
            val seen = HashSet<String>()
            try {
                val learned = JSONObject(prefs.getString("t9Learned", "{}") ?: "{}")
                    .optJSONArray("$language:$sequence")
                if (learned != null) {
                    for (i in 0 until learned.length()) {
                        val word = learned.optString(i)
                        if (word.isNotBlank() && seen.add(word.lowercase())) merged.put(word)
                    }
                }
                val base = JSONArray(RustCore.t9Suggestions(sequence, language))
                for (i in 0 until base.length()) {
                    val word = base.optString(i)
                    if (word.isNotBlank() && seen.add(word.lowercase()) && merged.length() < 3) merged.put(word)
                }
            } catch (_: Exception) {
                return RustCore.t9Suggestions(sequence, language)
            }
            return merged.toString()
        }

        @JavascriptInterface
        fun recordT9Correction(sequence: String, language: String, word: String) {
            if (loadedDictionaryLanguage != language || sequence.length < 2 ||
                !sequence.all { it in '2'..'9' } || word.isBlank() || !word.all { it.isLetter() }
            ) return
            val key = "$language:$sequence"
            val countKey = "t9Correction:$key:${word.lowercase()}"
            val count = (prefs.getInt(countKey, 0) + 1).coerceAtMost(3)
            val edit = prefs.edit().putInt(countKey, count)
            if (count >= 3) {
                val learned = JSONObject(prefs.getString("t9Learned", "{}") ?: "{}")
                val previous = learned.optJSONArray(key) ?: JSONArray()
                val updated = JSONArray().put(word)
                for (i in 0 until previous.length()) {
                    val old = previous.optString(i)
                    if (old.isNotBlank() && !old.equals(word, ignoreCase = true) && updated.length() < 8) {
                        updated.put(old)
                    }
                }
                learned.put(key, updated)
                edit.putString("t9Learned", learned.toString())
            }
            edit.apply()
        }

        @JavascriptInterface
        fun requestSuggestions(language: String, requestId: Int) {
            if (loadedDictionaryLanguage != language) return
            main.post {
                val word = currentWordBeforeCursor()?.first.orEmpty()
                suggestionExecutor.execute {
                    val result = RustCore.suggestions(word, language)
                    main.post {
                        if (loadedDictionaryLanguage == language) {
                            js("onSuggestionsResult($requestId, ${JSONObject.quote(language)}, ${JSONObject.quote(result)})")
                        }
                    }
                }
            }
        }

        @JavascriptInterface
        fun replaceCurrentWord(word: String) {
            if (!isValidWordCandidate(word)) return
            main.post {
                lastAutoCorrection = null
                noAutoCorrectWord = null
                val ic = currentInputConnection ?: return@post
                val current = currentWordBeforeCursor() ?: return@post
                ic.deleteSurroundingText(current.second, 0)
                ic.commitText(word, 1)
                updateCaps()
                main.postDelayed({ js("refreshSuggestions()") }, 35)
            }
        }

        @JavascriptInterface
        fun acceptSuggestion(word: String) {
            if (!isValidWordCandidate(word)) return
            main.post {
                lastAutoCorrection = null
                noAutoCorrectWord = null
                val ic = currentInputConnection ?: return@post
                val current = currentWordBeforeCursor() ?: return@post
                ic.deleteSurroundingText(current.second, 0)
                ic.commitText("$word ", 1)
                updateCaps()
                main.postDelayed({ js("refreshSuggestions()"); refreshNativeSuggestions() }, 35)
            }
        }

        @JavascriptInterface
        fun commitT9Word(word: String) {
            if (!isValidWordCandidate(word)) return
            main.post {
                lastAutoCorrection = null
                noAutoCorrectWord = null
                currentInputConnection?.commitText("$word ", 1)
                updateCaps()
            }
        }

        @JavascriptInterface
        fun moveCursor(direction: Int, steps: Int) {
            val keyCode = if (direction < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            main.post {
                lastAutoCorrection = null
                repeat(steps.coerceIn(1, 8)) { sendDownUpKeyEvents(keyCode) }
            }
        }

        @JavascriptInterface
        fun space(autocorrect: Boolean, language: String) {
            main.post {
                val ic = currentInputConnection ?: return@post
                val current = currentWordBeforeCursor()
                lastAutoCorrection = null

                if (autocorrect && loadedDictionaryLanguage == language && current != null) {
                    val original = current.first
                    if (original.lowercase() != noAutoCorrectWord) {
                        val corrected = RustCore.correct(original, language)
                        if (corrected.isNotEmpty() && corrected != original) {
                            ic.beginBatchEdit()
                            ic.deleteSurroundingText(current.second, 0)
                            ic.commitText(corrected, 1)
                            ic.endBatchEdit()
                            lastAutoCorrection = original to corrected
                        }
                    }
                }
                ic.commitText(" ", 1)
                // A space accepts the word the user explicitly kept; do not suppress
                // future occurrences after this boundary.
                noAutoCorrectWord = null
                updateCaps()
                refreshNativeSuggestions()
            }
        }

        @JavascriptInterface
        fun type(text: String) {
            main.post {
                lastAutoCorrection = null
                noAutoCorrectWord = null
                currentInputConnection?.commitText(text, 1)
                js("clearNoFix()")
                updateCaps()
                main.postDelayed({ refreshNativeSuggestions() }, 35)
            }
        }

        @JavascriptInterface
        fun backspace() {
            main.post {
                val correction = lastAutoCorrection
                val ic = currentInputConnection
                val beforeCursor = if (correction != null) {
                    ic?.getTextBeforeCursor(correction.second.length + 1, 0)?.toString()
                } else null
                if (correction != null && ic != null && beforeCursor == correction.second + " ") {
                    ic.beginBatchEdit()
                    ic.deleteSurroundingText(correction.second.length + 1, 0)
                    ic.commitText(correction.first, 1)
                    ic.endBatchEdit()
                    noAutoCorrectWord = correction.first.lowercase()
                    lastAutoCorrection = null
                    js("onAutoCorrectionUndone(${JSONObject.quote(correction.first)})")
                } else {
                    lastAutoCorrection = null
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                }
                main.postDelayed({ updateCaps(); refreshNativeSuggestions() }, 60)
            }
        }

        @JavascriptInterface
        fun enter() {
            main.post {
                lastAutoCorrection = null
                val ic = currentInputConnection ?: return@post
                val ei = currentInputEditorInfo
                val action = ei.imeOptions and EditorInfo.IME_MASK_ACTION
                val noEnter = (ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                if (!noEnter && action != EditorInfo.IME_ACTION_NONE &&
                    action != EditorInfo.IME_ACTION_UNSPECIFIED
                ) {
                    ic.performEditorAction(action)
                } else {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                }
                main.postDelayed({ updateCaps() }, 60)
            }
        }

        @JavascriptInterface
        fun haptic() {
            main.post { web?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
        }

        @JavascriptInterface
        fun setNavColor(color: String) {
            main.post {
                try { window.window?.navigationBarColor = Color.parseColor(color) } catch (e: Exception) {}
            }
        }

        // ---- свой фон ----
        @JavascriptInterface
        fun bgVersion(): Long = prefs.getLong("bgVer", 0)

        @JavascriptInterface
        fun getBg(): String {
            val f = File(filesDir, "bg.jpg")
            if (!f.exists()) return ""
            return "data:image/jpeg;base64," + Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        }

        @JavascriptInterface
        fun pickBg() {
            main.post {
                requestHideSelf(0)
                startActivity(
                    Intent(this@KeyboardService, MainActivity::class.java)
                        .putExtra("pickBg", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
            }
        }

        @JavascriptInterface
        fun clearBg() {
            File(filesDir, "bg.jpg").delete()
            prefs.edit().putLong("bgVer", System.currentTimeMillis()).apply()
            main.post {
                nativeKeyboard?.setBackgroundImage(null)
                js("loadBg()")
            }
        }

        @JavascriptInterface
        fun switchIme() {
            main.post { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        }

        @JavascriptInterface
        fun getClips(): String = synchronized(clips) { JSONArray(clips).toString() }

        @JavascriptInterface
        fun lastClipAge(): Long = System.currentTimeMillis() - lastClipTime

        @JavascriptInterface
        fun pasteClip(i: Int) {
            main.post {
                val t = synchronized(clips) { clips.getOrNull(i) } ?: return@post
                currentInputConnection?.commitText(t, 1)
                updateCaps()
            }
        }

        @JavascriptInterface
        fun deleteClip(i: Int) {
            synchronized(clips) { if (i in clips.indices) clips.removeAt(i) }
            saveClips()
            main.post { js("onClipsChanged()") }
        }

        @JavascriptInterface
        fun clearClips() {
            synchronized(clips) { clips.clear() }
            saveClips()
            main.post { js("onClipsChanged()") }
        }
    }
}
