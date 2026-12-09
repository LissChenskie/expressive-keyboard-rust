package com.lev.expressive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Canvas-backed native keyboard surface.
 *
 * Kept behind the explicit preview preference until the remaining panels
 * (clipboard, emoji, translator and settings) reach feature parity.
 */
internal class NativeKeyboardView(context: Context) : View(context) {
    interface Listener {
        fun onText(text: String)
        fun onBackspace()
        fun onSpace()
        fun onEnter()
        fun onSuggestion(word: String)
        fun onLanguageSwitch(direction: Int)
        fun onMoveCursor(direction: Int, steps: Int)
        fun onPunctuationChanged(side: String, value: String)
        fun onToolbarAction(action: String)
        fun onClipboardPaste(index: Int)
        fun onClipboardDelete(index: Int)
        fun onClipboardClear()
        fun onEmojiSelected(emoji: String)
        fun onEmojiBackspace()
        fun onTranslatorTextChanged(text: String, from: String, to: String)
        fun onTranslatorLanguagesChanged(from: String, to: String)
        fun onTranslationInsert(text: String)
        fun onTranslatorVisibilityChanged(visible: Boolean)
        fun onSettingsChanged(settings: NativeKeyboardSettings)
        fun onPickBackground()
        fun onClearBackground()
        fun onT9Digit(digit: String)
        fun onT9Backspace()
        fun onT9Accept()
    }

    private data class KeySpec(
        val id: String,
        val label: String,
        val weight: Float = 1f,
        val type: Type = Type.NORMAL,
        val secondary: String? = null
    ) {
        enum class Type { NORMAL, FUNCTION, ACCENT, SPACE, SPACER }
    }

    private data class Hit(val id: String, val rect: RectF, val kind: String = "key")

    var listener: Listener? = null
    var languageCode: String = "uk"
        private set
    var keyboardSettings: NativeKeyboardSettings = NativeKeyboardSettings().normalized()
        set(value) { field = value.normalized(); invalidate() }
    private var rowsForLanguage: List<String> = RustCore.keyboardRows("uk")
    var shifted: Boolean = false
        private set
    var capsLocked: Boolean = false
        private set
    var suggestions: List<String> = emptyList()
        set(value) { field = value.take(3); invalidate() }
    var showSuggestions: Boolean = false
        set(value) { field = value; invalidate() }
    var suggestionPlaceholder: Boolean = false
        set(value) { field = value; invalidate() }
    var privacyMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (value) {
                val closeTranslator = panel == "translator"
                if (panel == "translator" || panel == "clipboard") panel = "keyboard"
                if (closeTranslator) listener?.onTranslatorVisibilityChanged(false)
                // Never retain user text or clipboard snippets while a restricted editor is active.
                translatorText = ""
                translatedText = ""
                translatorStatus = "ready"
                clipboardItems = emptyList()
                suggestions = emptyList()
                showSuggestions = false
                suggestionPlaceholder = false
            }
            invalidate()
        }
    var clipboardItems: List<String> = emptyList()
        set(value) { field = value.take(30); invalidate() }
    var emojiCategories: List<EmojiCategory> = emptyList()
        set(value) { field = value; invalidate() }
    var recentEmojis: List<String> = emptyList()
        set(value) { field = value.take(30); invalidate() }
    var translatorFrom: String = "en"
        private set
    var translatorTo: String = "ru"
        private set
    var translatorText: String = ""
        private set
    var translatedText: String = ""
        private set
    var translatorStatus: String = "ready"
        private set
    var enterLabel: String = "↵"
        set(value) { field = value; invalidate() }
    var punctuationLeft: String = RustCore.keyboardPunctuation("left")
        set(value) { field = RustCore.setKeyboardPunctuation("left", value); invalidate() }
    var punctuationRight: String = RustCore.keyboardPunctuation("right")
        set(value) { field = RustCore.setKeyboardPunctuation("right", value); invalidate() }

    // Cached for drawing only; the Rust core owns the authoritative layer value.
    private var layer = RustCore.setKeyboardLayer(0)
    private var panel = "keyboard"
    private var panelHits: List<Hit> = emptyList()
    private var panelScroll = 0f
    private var selectedEmojiCategory = "recent"
    private val translatorPanelHeight = 104f * resources.displayMetrics.density
    private var backgroundBitmap: Bitmap? = null
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 90 }
    private var panelDownScroll = 0f
    private var panelMoved = false
    private var downId: String? = null
    private var downKind = "key"
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastCursorX = 0f
    private var cursorMode = false
    private var languageSwipeHandled = false
    private var longPressHandled = false
    private var popupSide: String? = null
    private var popupOptions: List<String> = emptyList()
    private var popupRects: List<RectF> = emptyList()
    private var hits: List<Hit> = emptyList()
    private var topHits: List<Hit> = emptyList()
    private var pressedRect: RectF? = null
    private var repeatBackspace = false

    // ---- per-pointer key handling, mirrors keyboard.html pointer logic in main ----
    private class KeyPointer(val id: String, val rect: RectF, val startX: Float, val startY: Float, val at: Long) {
        var dx = 0f
        var swiped = false
        var done = false
        var picker = false
        var cursorMode = false
        var cursorLastX = startX
        var longTask: Runnable? = null
        var cursorTask: Runnable? = null
        var repeatTask: Runnable? = null
        var selected: String? = null
    }
    private val keyPointers = HashMap<Int, KeyPointer>()
    private val pressedIds = HashSet<String>()
    private val poppedIds = HashSet<String>()
    private var legacyActive = false
    private var popupAnchor: RectF? = null
    private var pickerSelected: String? = null
    private var previewText: String? = null
    private var previewKeyId: String? = null
    private var previewRect: RectF? = null
    private var spaceLabelOverride: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private val longPress = Runnable { handleLongPress() }
    private val repeatDelete = object : Runnable {
        override fun run() {
            if (downId != "bksp" || !repeatBackspace) return
            inputBackspace()
            handler.postDelayed(this, 55L)
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    private val density = resources.displayMetrics.density
    private val gap = 5f * density
    private val radius = 10f * density
    private val punctuation by lazy { RustCore.punctuationOptions() }

    init {
        val shiftState = RustCore.keyboardShiftState()
        shifted = shiftState.first
        capsLocked = shiftState.second
        isFocusable = true
        isClickable = true
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        contentDescription = "PRIMM native keyboard preview"
    }

    private fun applyShiftSnapshot(state: Pair<Boolean, Boolean>) {
        shifted = state.first
        capsLocked = state.second
        invalidate()
    }

    fun setShiftState(value: Boolean, locked: Boolean = false) {
        applyShiftSnapshot(RustCore.setKeyboardShift(value, locked))
    }

    fun updateAutomaticCaps(value: Boolean) {
        applyShiftSnapshot(RustCore.setKeyboardAutoCaps(value))
    }

    private fun toggleShift() {
        applyShiftSnapshot(RustCore.toggleKeyboardShift())
    }

    fun setLayer(value: Int) {
        layer = RustCore.setKeyboardLayer(value)
        invalidate()
    }

    fun getLayer(): Int = layer

    fun toggleClipboardPanel() {
        if (privacyMode) return
        if (panel == "translator") listener?.onTranslatorVisibilityChanged(false)
        panel = if (panel == "clipboard") "keyboard" else "clipboard"
        panelScroll = 0f
        invalidate()
    }

    fun toggleEmojiPanel() {
        if (panel == "translator") listener?.onTranslatorVisibilityChanged(false)
        panel = if (panel == "emoji") "keyboard" else "emoji"
        selectedEmojiCategory = "recent"
        panelScroll = 0f
        invalidate()
    }

    fun toggleSettingsPanel() {
        if (panel == "translator") listener?.onTranslatorVisibilityChanged(false)
        panel = if (panel == "settings") "keyboard" else "settings"
        panelScroll = 0f
        invalidate()
    }

    fun toggleTranslatorPanel() {
        if (privacyMode) return
        val visible = panel != "translator"
        panel = if (visible) "translator" else "keyboard"
        if (visible) {
            translatorFrom = languageCode
            if (translatorTo == translatorFrom) translatorTo = nextOtherLanguage(translatorTo, translatorFrom)
        }
        listener?.onTranslatorVisibilityChanged(visible)
        invalidate()
    }

    fun setTranslationResult(output: String, status: String) {
        translatedText = output
        translatorStatus = status
        invalidate()
    }

    fun setTranslatorLanguages(from: String, to: String) {
        if (from in listOf("en", "ru", "uk") && to in listOf("en", "ru", "uk") && from != to) {
            translatorFrom = from
            translatorTo = to
            invalidate()
        }
    }

    private fun nextOtherLanguage(current: String, excluded: String): String {
        val choices = listOf("en", "ru", "uk").filter { it != excluded }
        val index = choices.indexOf(current)
        return choices[(index + 1).mod(choices.size)]
    }

    private fun notifyTranslatorChanged() {
        translatedText = ""
        translatorStatus = if (translatorText.isBlank()) "ready" else "translate"
        listener?.onTranslatorTextChanged(translatorText, translatorFrom, translatorTo)
        invalidate()
    }

    private fun notifyTranslatorLanguagesChanged() {
        translatedText = ""
        translatorStatus = if (translatorText.isBlank()) "ready" else "translate"
        listener?.onTranslatorLanguagesChanged(translatorFrom, translatorTo)
        invalidate()
    }

    private fun inputText(text: String) {
        if (panel == "translator") {
            translatorText += text
            notifyTranslatorChanged()
        } else listener?.onText(text)
    }

    private fun inputSpace() {
        if (panel == "translator") {
            translatorText += " "
            notifyTranslatorChanged()
        } else listener?.onSpace()
    }

    private fun inputBackspace() {
        when {
            panel == "translator" -> {
                if (translatorText.isNotEmpty()) {
                    val end = translatorText.offsetByCodePoints(translatorText.length, -1)
                    translatorText = translatorText.substring(0, end)
                    notifyTranslatorChanged()
                }
            }
            t9InputActive && layer == 0 -> listener?.onT9Backspace()
            else -> listener?.onBackspace()
        }
    }

    val t9InputActive: Boolean
        get() = keyboardSettings.t9Mode && !privacyMode && panel != "translator"

    val translatorPanelOpen: Boolean
        get() = panel == "translator"

    fun setBackgroundImage(bitmap: Bitmap?) {
        if (backgroundBitmap !== bitmap) backgroundBitmap?.recycle()
        backgroundBitmap = bitmap
        invalidate()
    }

    fun setLanguage(value: String) {
        if (value in listOf("en", "ru", "uk")) {
            languageCode = value
            rowsForLanguage = RustCore.keyboardRows(value)
            invalidate()
        }
    }

    private fun color(name: String): Int {
        val dark = when (keyboardSettings.mode) {
            "dark" -> true
            "light" -> false
            else -> (resources.configuration.uiMode and 0x30) == 0x20
        }
        if (keyboardSettings.color == "you" && Build.VERSION.SDK_INT >= 31) {
            val resourceName = when (name) {
                "bg" -> if (dark) "system_neutral1_900" else "system_neutral1_50"
                "key" -> if (dark) "system_neutral2_800" else "system_neutral1_10"
                "text" -> if (dark) "system_neutral1_50" else "system_neutral1_900"
                "function" -> if (dark) "system_accent2_700" else "system_accent2_100"
                "functionText" -> if (dark) "system_accent2_100" else "system_accent2_900"
                "accent" -> if (dark) "system_accent1_200" else "system_accent1_600"
                "accentText" -> if (dark) "system_accent1_800" else "system_accent1_0"
                "pressed" -> if (dark) "system_accent1_700" else "system_accent1_200"
                else -> ""
            }
            val id = if (resourceName.isNotEmpty()) resources.getIdentifier(resourceName, "color", "android") else 0
            if (id != 0) return runCatching { context.getColor(id) }.getOrDefault(Color.MAGENTA)
        }
        val hue = when (keyboardSettings.color) {
            "pink" -> 330f
            "red" -> 5f
            "orange" -> 28f
            "green" -> 145f
            "teal" -> 180f
            "blue" -> 215f
            "mono" -> 240f
            else -> 265f
        }
        val saturation = if (keyboardSettings.color == "mono") 0f else 0.72f
        fun hsv(s: Float, v: Float): Int = Color.HSVToColor(floatArrayOf(hue, s * saturation, v))
        return when (name) {
            "bg" -> if (dark) hsv(0.30f, 0.11f) else hsv(0.08f, 0.96f)
            "key" -> if (dark) hsv(0.22f, 0.21f) else hsv(0.04f, 1.0f)
            "text" -> if (dark) Color.rgb(230, 224, 233) else Color.rgb(29, 27, 32)
            "function" -> if (dark) hsv(0.30f, 0.32f) else hsv(0.14f, 0.88f)
            "functionText" -> if (dark) hsv(0.14f, 0.92f) else hsv(0.35f, 0.23f)
            "accent" -> if (dark) hsv(0.46f, 0.96f) else hsv(0.62f, 0.58f)
            "accentText" -> if (dark) hsv(0.50f, 0.19f) else Color.WHITE
            "pressed" -> if (dark) hsv(0.38f, 0.52f) else hsv(0.22f, 0.85f)
            else -> Color.WHITE
        }
    }

    private val nativeFontCache = mutableMapOf<String, Typeface>()

    private fun nativeTypeface(): Typeface {
        val selected = keyboardSettings.font
        if (selected == "system") return Typeface.create("sans-serif", Typeface.NORMAL)
        return nativeFontCache.getOrPut(selected) {
            val familyName = if (selected == "mono") "jetbrains-mono" else selected
            runCatching {
                val latin = Font.Builder(context.assets, "native-fonts/$familyName-latin-500-normal.ttf").build()
                val cyrillic = Font.Builder(context.assets, "native-fonts/$familyName-cyrillic-500-normal.ttf").build()
                val family = FontFamily.Builder(cyrillic).addFont(latin).build()
                Typeface.CustomFallbackBuilder(family)
                    .setStyle(FontStyle(500, FontStyle.FONT_SLANT_UPRIGHT))
                    .build()
            }.getOrElse {
                when (selected) {
                    "nunito" -> Typeface.create("sans-serif-rounded", Typeface.NORMAL)
                    "comfortaa" -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                    "unbounded" -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
                    "mono" -> Typeface.create("monospace", Typeface.NORMAL)
                    "caveat" -> Typeface.create("cursive", Typeface.NORMAL)
                    else -> Typeface.create("sans-serif", Typeface.NORMAL)
                }
            }
        }
    }
    /** Height this keyboard must occupy; never fill the whole screen. */
    var fixedHeightPx: Int = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (fixedHeightPx > 0) fixedHeightPx else (292f * density).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        paint.typeface = nativeTypeface()
        canvas.drawColor(color("bg"))
        backgroundBitmap?.let { bitmap ->
            val scale = max(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            val drawWidth = bitmap.width * scale
            val drawHeight = bitmap.height * scale
            val dst = RectF(
                (width - drawWidth) / 2f, (height - drawHeight) / 2f,
                (width + drawWidth) / 2f, (height + drawHeight) / 2f
            )
            canvas.drawBitmap(bitmap, null, dst, backgroundPaint)
        }
        val pad = 5f * density
        val topHeight = 40f * density
        drawToolbar(canvas, pad, pad, width - pad, pad + topHeight)
        val rowsTop = pad + topHeight + 6f * density   // body gap:6px in main
        val bottom = height - 7f * density
        if (panel == "clipboard" || panel == "emoji" || panel == "settings") {
            hits = emptyList()
            if (panel == "clipboard") drawClipboardPanel(canvas, pad, rowsTop, width - pad, bottom)
            else if (panel == "emoji") drawEmojiPanel(canvas, pad, rowsTop, width - pad, bottom)
            else drawSettingsPanel(canvas, pad, rowsTop, width - pad, bottom)
            if (popupSide != null) drawPopup(canvas)
            return
        }
        panelHits = emptyList()
        var keyboardTop = rowsTop
        if (panel == "translator") {
            drawTranslatorPanel(canvas, pad, rowsTop, width - pad, bottom)
            keyboardTop += translatorPanelHeight + 5f * density
        }
        val rowGap = 7f * density
        val rowHeight = max(1f, (bottom - keyboardTop - rowGap * 3f) / 4f)
        val generated = mutableListOf<Hit>()
        for (row in 0..3) {
            val y = keyboardTop + row * (rowHeight + rowGap)
            drawKeyboardRow(canvas, row, y, rowHeight, generated)
        }
        hits = generated
        if (popupSide != null) drawPopup(canvas)
        drawPreview(canvas)
    }

    /** Letter preview above the finger: main #pv (min 46dp, key*1.35 wide, 58dp high, radius 24, accent fill, 30sp). */
    private fun drawPreview(canvas: Canvas) {
        val text = previewText ?: return
        val r = previewRect ?: return
        if (popupSide != null) return
        val w = max(46f * density, r.width() * 1.35f)
        val left = (r.centerX() - w / 2f).coerceIn(2f * density, max(2f * density, width - w - 2f * density))
        val top = max(0f, r.top - 64f * density)
        val box = RectF(left, top, left + w, top + 58f * density)
        paint.color = color("accent")
        paint.alpha = 255
        canvas.drawRoundRect(box, 24f * density, 24f * density, paint)
        paint.color = color("accentText")
        paint.textSize = 30f * density
        val baseline = box.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(text, box.centerX(), baseline, paint)
    }

    private fun drawToolbar(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val h = bottom - top
        val items = if (panel == "keyboard" && showSuggestions && suggestionPlaceholder) {
            listOf(Triple("suggest:placeholder", "Нет совпадений", "suggest"))
        } else if (panel == "keyboard" && showSuggestions && suggestions.isNotEmpty()) {
            suggestions.mapIndexed { index, value -> Triple("suggest:$index", value, if (index == 0) "suggestBest" else "suggest") }
        } else {
            listOf(
                Triple("toolbar:clipboard", "▤", "toolbar"),
                Triple("toolbar:emoji", "☺", "toolbar"),
                Triple("toolbar:translate", "文", "toolbar"),
                Triple("toolbar:settings", "⚙", "toolbar")
            ).filterNot {
                privacyMode && (it.first == "toolbar:clipboard" || it.first == "toolbar:translate")
            }
        }
        val gapTop = 5f * density
        val result = mutableListOf<Hit>()
        val itemGap = 5f * density
        val itemWidth = (right - left - itemGap * (items.size - 1)) / items.size
        items.forEachIndexed { index, item ->
            val x = left + index * (itemWidth + itemGap)
            val rect = RectF(x, top, x + itemWidth, bottom)
            val fill = when (item.third) {
                "suggestBest" -> color("accent")
                "suggest" -> color("function")
                else -> color("function")
            }
            drawKey(canvas, rect, item.second, fill,
                if (item.third == "suggestBest") color("accentText") else color("functionText"),
                if (item.third.startsWith("suggest")) 13f else 17f,
                item.first == downId && downKind == "toolbar")
            result.add(Hit(item.first, rect, "toolbar"))
        }
        topHits = result
    }

    private fun drawKeyboardRow(canvas: Canvas, row: Int, y: Float, rowHeight: Float, out: MutableList<Hit>) {
        val specs = rowSpecs(row)
        val pad = 5f * density
        val fullWidth = width - pad * 2f
        val totalGap = gap * (specs.size - 1).coerceAtLeast(0)
        val totalWeight = specs.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
        var x = pad
        specs.forEach { key ->
            val w = (fullWidth - totalGap) * key.weight / totalWeight
            val rect = RectF(x, y, x + w, y + rowHeight)
            if (key.type != KeySpec.Type.SPACER) {
                val popped = key.id in poppedIds
                val fill = if (popped) color("accent") else when (key.type) {
                    KeySpec.Type.ACCENT -> color("accent")
                    KeySpec.Type.FUNCTION, KeySpec.Type.SPACE -> color("function")
                    KeySpec.Type.NORMAL -> color("key")
                    KeySpec.Type.SPACER -> color("bg")
                }
                val textColor = if (popped) color("accentText") else when (key.type) {
                    KeySpec.Type.ACCENT -> color("accentText")
                    KeySpec.Type.FUNCTION, KeySpec.Type.SPACE -> color("functionText")
                    else -> color("text")
                }
                val label = when {
                    key.type == KeySpec.Type.SPACE && spaceLabelOverride != null -> spaceLabelOverride!!
                    key.id.startsWith("letter:") && shifted -> key.label.uppercase()
                    else -> key.label
                }
                drawKey(canvas, rect, label, fill, textColor, keyFontSize(key), key.id == downId || key.id in pressedIds, key.type)
                if (key.secondary != null) {
                    paint.color = textColor
                    paint.alpha = 165
                    paint.textSize = 10f * density
                    if (key.id.startsWith("t9:")) {
                        paint.textAlign = Paint.Align.CENTER
                        paint.textSize = 9f * density
                        canvas.drawText(key.secondary, rect.centerX(), rect.bottom - 5f * density, paint)
                    } else if (row == 0) {
                        canvas.drawText(key.secondary, rect.right - 7f * density, rect.top + 11f * density, paint)
                    } else {
                        paint.textAlign = Paint.Align.LEFT
                        canvas.drawText(key.secondary, rect.left + 5f * density, rect.bottom - 3f * density, paint)
                    }
                    paint.textAlign = Paint.Align.CENTER
                    paint.alpha = 255
                }
                out.add(Hit(key.id, rect))
            }
            x += w + gap
        }
    }
    private fun drawClipboardPanel(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val localHits = mutableListOf<Hit>()
        paint.color = color("text")
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 15f * density
        canvas.drawText("Буфер обмена", left + 4f * density, top + 20f * density, paint)
        val clearWidth = 94f * density
        val clearRect = RectF(right - clearWidth, top, right, top + 32f * density)
        paint.color = color("function")
        canvas.drawRoundRect(clearRect, 16f * density, 16f * density, paint)
        paint.color = color("functionText")
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 12f * density
        val clearBaseline = clearRect.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText("Очистить", clearRect.centerX(), clearBaseline, paint)
        localHits.add(Hit("clip:clear", clearRect, "panel"))
        val contentTop = top + 42f * density
        val gapSize = 7f * density
        val cardHeight = 68f * density
        val cardWidth = (right - left - gapSize) / 2f
        val rows = (clipboardItems.size + 1) / 2
        val maxScroll = max(0f, rows * (cardHeight + gapSize) - (bottom - contentTop))
        panelScroll = panelScroll.coerceIn(0f, maxScroll)
        val firstRow = (panelScroll / (cardHeight + gapSize)).toInt()
        val lastRow = min(rows, firstRow + ((bottom - contentTop) / (cardHeight + gapSize)).toInt() + 2)
        for (row in firstRow until lastRow) {
            for (column in 0..1) {
                val index = row * 2 + column
                if (index >= clipboardItems.size) continue
                val x = left + column * (cardWidth + gapSize)
                val y = contentTop + row * (cardHeight + gapSize) - panelScroll
                val rect = RectF(x, y, x + cardWidth, y + cardHeight)
                if (rect.bottom < contentTop || rect.top > bottom) continue
                paint.color = color("key")
                canvas.drawRoundRect(rect, 16f * density, 16f * density, paint)
                val close = RectF(rect.right - 28f * density, rect.top + 4f * density, rect.right - 4f * density, rect.top + 28f * density)
                paint.color = color("function")
                canvas.drawRoundRect(close, 12f * density, 12f * density, paint)
                paint.color = color("functionText")
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 14f * density
                val closeBaseline = close.centerY() - (paint.ascent() + paint.descent()) / 2f
                canvas.drawText("×", close.centerX(), closeBaseline, paint)
                localHits.add(Hit("clip:delete:$index", close, "panel"))
                paint.color = color("text")
                paint.textAlign = Paint.Align.LEFT
                paint.textSize = 12f * density
                val content = clipboardItems[index].replace("\\n", " ").replace("\\r", " ").trim()
                val maxChars = max(8, ((cardWidth - 18f * density) / (7f * density)).toInt())
                val firstLine = content.take(maxChars)
                val secondLine = content.drop(maxChars).take(maxChars)
                canvas.drawText(firstLine, rect.left + 9f * density, rect.top + 31f * density, paint)
                if (secondLine.isNotEmpty()) canvas.drawText(secondLine, rect.left + 9f * density, rect.top + 49f * density, paint)
                localHits.add(Hit("clip:paste:$index", rect, "panel"))
            }
        }
        if (clipboardItems.isEmpty()) {
            paint.color = color("text")
            paint.alpha = 145
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 13f * density
            canvas.drawText("Здесь появится скопированный текст", (left + right) / 2f, (contentTop + bottom) / 2f, paint)
            paint.alpha = 255
        }
        paint.textAlign = Paint.Align.CENTER
        panelHits = localHits
    }
    private fun updateKeyboardSettings(value: NativeKeyboardSettings) {
        keyboardSettings = value.normalized()
        listener?.onSettingsChanged(keyboardSettings)
    }
    private fun drawSettingsPanel(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val localHits = mutableListOf<Hit>()
        val rowGap = 5f * density
        var y = top + 2f * density - panelScroll
        val width = right - left
        fun heading(text: String) {
            paint.color = color("text")
            paint.textAlign = Paint.Align.LEFT
            paint.textSize = 12f * density
            canvas.drawText(text, left + 3f * density, y + 13f * density, paint)
            y += 18f * density
        }
        fun chips(prefix: String, items: List<Pair<String, String>>, selected: (String) -> Boolean, columns: Int) {
            val cellGap = 5f * density
            val cellHeight = 29f * density
            val cellWidth = (width - cellGap * (columns - 1)) / columns
            items.forEachIndexed { index, item ->
                val row = index / columns
                val column = index % columns
                val x = left + column * (cellWidth + cellGap)
                val cy = y + row * (cellHeight + rowGap)
                val rect = RectF(x, cy, x + cellWidth, cy + cellHeight)
                val active = selected(item.first)
                paint.color = if (active) color("accent") else color("function")
                canvas.drawRoundRect(rect, 10f * density, 10f * density, paint)
                paint.color = if (active) color("accentText") else color("functionText")
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 11f * density
                val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
                canvas.drawText(item.second, rect.centerX(), baseline, paint)
                localHits.add(Hit("$prefix:${item.first}", rect, "panel"))
            }
            val rows = (items.size + columns - 1) / columns
            y += rows * (cellHeight + rowGap) + 2f * density
        }
        fun toggleRow(key: String, title: String, enabled: Boolean) {
            val rect = RectF(left, y, right, y + 31f * density)
            paint.color = color("function")
            canvas.drawRoundRect(rect, 11f * density, 11f * density, paint)
            paint.color = color("functionText")
            paint.textAlign = Paint.Align.LEFT
            paint.textSize = 12f * density
            val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(title, rect.left + 10f * density, baseline, paint)
            val sw = RectF(rect.right - 45f * density, rect.top + 6f * density, rect.right - 8f * density, rect.bottom - 6f * density)
            paint.color = if (enabled) color("accent") else color("key")
            canvas.drawRoundRect(sw, 12f * density, 12f * density, paint)
            paint.color = if (enabled) color("accentText") else color("text")
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 10f * density
            val switchText = if (enabled) "ВКЛ" else "ВЫКЛ"
            canvas.drawText(switchText, sw.centerX(), baseline, paint)
            localHits.add(Hit(key, rect, "panel"))
            y += 36f * density
        }
        heading("Стиль")
        chips("settings:style", listOf("m3" to "Expressive", "matte" to "Матовый", "glass" to "Glass"), { it == keyboardSettings.style }, 3)
        heading("Цвет")
        chips("settings:color", listOf("you" to "Система", "violet" to "Фиолет.", "pink" to "Розовый", "red" to "Красный", "orange" to "Оранж.", "green" to "Зелёный", "teal" to "Бирюза", "blue" to "Синий", "mono" to "Моно"), { it == keyboardSettings.color }, 3)
        heading("Тема")
        chips("settings:mode", listOf("auto" to "Авто", "light" to "Светлая", "dark" to "Тёмная"), { it == keyboardSettings.mode }, 3)
        heading("Шрифт")
        chips("settings:font", listOf("system" to "Системный", "nunito" to "Nunito", "comfortaa" to "Comfortaa", "unbounded" to "Unbounded", "mono" to "Mono", "caveat" to "Caveat"), { it == keyboardSettings.font }, 3)
        heading("Языки клавиатуры")
        chips("settings:language", listOf("uk" to "Українська", "ru" to "Русский", "en" to "English"), { it in keyboardSettings.enabledLanguages }, 3)
        heading("Знаки рядом с пробелом")
        val punctuationValues = punctuation.map { it to it }
        val punctuationRows = listOf("left" to punctuationLeft, "right" to punctuationRight)
        punctuationRows.forEach { (side, current) ->
            paint.color = color("text")
            paint.textAlign = Paint.Align.LEFT
            paint.textSize = 10f * density
            canvas.drawText(if (side == "left") "Слева" else "Справа", left + 2f * density, y + 12f * density, paint)
            val cellGap = 3f * density
            val columns = 12
            val cellWidth = (width - cellGap * (columns - 1)) / columns
            val cellHeight = 23f * density
            punctuationValues.forEachIndexed { index, item ->
                val row = index / columns
                val column = index % columns
                val x = left + column * (cellWidth + cellGap)
                val cy = y + 17f * density + row * (cellHeight + 3f * density)
                val rect = RectF(x, cy, x + cellWidth, cy + cellHeight)
                val active = item.first == current
                paint.color = if (active) color("accent") else color("function")
                canvas.drawRoundRect(rect, 7f * density, 7f * density, paint)
                paint.color = if (active) color("accentText") else color("functionText")
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 11f * density
                val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
                canvas.drawText(item.second, rect.centerX(), baseline, paint)
                localHits.add(Hit(if (side == "left") "settings:punctleft:${item.first}" else "settings:punctright:${item.first}", rect, "panel"))
            }
            y += 17f * density + 2 * (cellHeight + 3f * density) + 4f * density
        }
        heading("Ввод")
        toggleRow("settings:suggestions", "Подсказки слов", keyboardSettings.suggestions)
        toggleRow("settings:autocorrect", "Автозамена", keyboardSettings.autocorrect)
        toggleRow("settings:t9", "Режим T9 · цифровая клавиатура", keyboardSettings.t9Mode)
        heading("Фон")
        chips("settings:bg", listOf("pick" to "Выбрать фото", "clear" to "Убрать фон"), { false }, 2)
        val contentHeight = y + panelScroll - top
        panelScroll = panelScroll.coerceIn(0f, max(0f, contentHeight - (bottom - top)))
        panelHits = localHits
    }
    private fun drawTranslatorPanel(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val localHits = mutableListOf<Hit>()
        val chipTop = top + 1f * density
        val chipHeight = 29f * density
        val gapSize = 6f * density
        val chipWidth = (right - left - gapSize * 2f) / 3f
        val chips = listOf(Triple("translator:from", translatorFrom.uppercase(), 0), Triple("translator:swap", "⇄", 1), Triple("translator:to", translatorTo.uppercase(), 2))
        chips.forEach { chip ->
            val x = left + chip.third * (chipWidth + gapSize)
            val rect = RectF(x, chipTop, x + chipWidth, chipTop + chipHeight)
            paint.color = if (chip.third == 1) color("accent") else color("function")
            canvas.drawRoundRect(rect, 14f * density, 14f * density, paint)
            paint.color = if (chip.third == 1) color("accentText") else color("functionText")
            paint.textSize = 13f * density
            paint.textAlign = Paint.Align.CENTER
            val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(chip.second, rect.centerX(), baseline, paint)
            localHits.add(Hit(chip.first, rect, "panel"))
        }
        val fieldTop = chipTop + chipHeight + 6f * density
        val fieldRect = RectF(left, fieldTop, right, fieldTop + 29f * density)
        paint.color = color("key")
        canvas.drawRoundRect(fieldRect, 10f * density, 10f * density, paint)
        paint.color = color("text")
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 12f * density
        val sourceLabel = if (translatorText.isBlank()) "Введите текст для перевода…" else translatorText
        val displaySource = if (sourceLabel.length > 58) sourceLabel.takeLast(55).let { "…$it" } else sourceLabel
        val fieldBaseline = fieldRect.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(displaySource, fieldRect.left + 9f * density, fieldBaseline, paint)
        val outputTop = fieldRect.bottom + 5f * density
        paint.color = color("text")
        paint.textSize = 11f * density
        val output = when (translatorStatus) {
            "load" -> "Загрузка языковой модели…"
            "translate" -> if (translatedText.isBlank()) "Перевод…" else translatedText
            "offline" -> "Модель недоступна офлайн"
            "error" -> "Не удалось перевести"
            else -> if (translatedText.isBlank()) "Перевод появится здесь" else translatedText
        }
        val maxOutputChars = max(12, ((right - left - 12f * density) / (6.2f * density)).toInt())
        output.chunked(maxOutputChars).take(2).forEachIndexed { index, line ->
            canvas.drawText(line, left + 4f * density, outputTop + (index + 1) * 13f * density, paint)
        }
        if (translatedText.isNotBlank()) {
            val insertRect = RectF(right - 73f * density, outputTop + 16f * density, right, outputTop + 38f * density)
            paint.color = color("accent")
            canvas.drawRoundRect(insertRect, 11f * density, 11f * density, paint)
            paint.color = color("accentText")
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 11f * density
            val insertBaseline = insertRect.centerY() - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText("Вставить", insertRect.centerX(), insertBaseline, paint)
            localHits.add(Hit("translator:insert", insertRect, "panel"))
        }
        val clearRect = RectF(right - 27f * density, fieldTop + 2f * density, right - 2f * density, fieldTop + 27f * density)
        paint.color = color("function")
        canvas.drawRoundRect(clearRect, 10f * density, 10f * density, paint)
        paint.color = color("functionText")
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 15f * density
        val clearBaseline = clearRect.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText("×", clearRect.centerX(), clearBaseline, paint)
        localHits.add(Hit("translator:clear", clearRect, "panel"))
        panelHits = localHits
    }
    private fun drawEmojiPanel(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val localHits = mutableListOf<Hit>()
        val tabHeight = 38f * density
        val backWidth = 38f * density
        val tabAreaRight = right - backWidth - 4f * density
        val tabs = listOf(Triple("recent", "🕘", "Недавние")) + emojiCategories.map { Triple(it.id, it.icon, it.title) }
        val tabWidth = (tabAreaRight - left) / tabs.size.coerceAtLeast(1)
        tabs.forEachIndexed { index, tab ->
            val x = left + index * tabWidth
            val rect = RectF(x + 1f * density, top, x + tabWidth - 1f * density, top + tabHeight)
            val selected = selectedEmojiCategory == tab.first
            paint.color = if (selected) color("accent") else color("function")
            canvas.drawRoundRect(rect, 12f * density, 12f * density, paint)
            paint.color = if (selected) color("accentText") else color("functionText")
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 17f * density
            val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(tab.second, rect.centerX(), baseline, paint)
            localHits.add(Hit("emoji:category:${tab.first}", rect, "panel"))
        }
        val backRect = RectF(tabAreaRight + 3f * density, top, right, top + tabHeight)
        paint.color = color("function")
        canvas.drawRoundRect(backRect, 12f * density, 12f * density, paint)
        paint.color = color("functionText")
        paint.textSize = 17f * density
        val backBaseline = backRect.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText("⌫", backRect.centerX(), backBaseline, paint)
        localHits.add(Hit("emoji:backspace", backRect, "panel"))

        val list = if (selectedEmojiCategory == "recent") recentEmojis else
            emojiCategories.firstOrNull { it.id == selectedEmojiCategory }?.emojis.orEmpty()
        val gridTop = top + tabHeight + 7f * density
        val cell = 43f * density
        val columns = 8
        val cellGapX = max(0f, (right - left - columns * cell) / (columns * 2f))
        val cellStep = cell + cellGapX * 2f
        val rowGap = 2f * density
        val rows = (list.size + columns - 1) / columns
        val stepY = cell + rowGap
        val maxScroll = max(0f, rows * stepY - (bottom - gridTop))
        panelScroll = panelScroll.coerceIn(0f, maxScroll)
        val firstRow = (panelScroll / stepY).toInt()
        val lastRow = min(rows, firstRow + ((bottom - gridTop) / stepY).toInt() + 2)
        for (row in firstRow until lastRow) {
            for (column in 0 until columns) {
                val index = row * columns + column
                if (index >= list.size) continue
                val x = left + cellGapX + column * cellStep
                val y = gridTop + row * stepY - panelScroll
                val rect = RectF(x, y, x + cell, y + cell)
                if (rect.bottom < gridTop || rect.top > bottom) continue
                paint.color = color("key")
                canvas.drawRoundRect(rect, 12f * density, 12f * density, paint)
                paint.color = color("text")
                paint.typeface = Typeface.DEFAULT
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = 25f * density
                val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
                canvas.drawText(list[index], rect.centerX(), baseline, paint)
                localHits.add(Hit("emoji:select:$index", rect, "panel"))
            }
        }
        if (list.isEmpty()) {
            paint.color = color("text")
            paint.alpha = 145
            paint.textSize = 13f * density
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("Недавно использованные эмодзи появятся здесь", (left + right) / 2f, (gridTop + bottom) / 2f, paint)
            paint.alpha = 255
        }
        paint.typeface = nativeTypeface()
        panelHits = localHits
    }
    private fun keyFontSize(key: KeySpec): Float = when (key.type) {
        KeySpec.Type.SPACE -> 12f      // main keyboard.html: .space font-size:12px
        KeySpec.Type.FUNCTION -> 15f   // .fn font-size:15px
        else -> 23f                    // .k font-size:23px
    }
    private fun letterRow(row: Int): List<KeySpec> {
        val chars = rowsForLanguage[row]
        val result = mutableListOf<KeySpec>()
        if (row == 2) result.add(KeySpec("shift", "⇧", 1.5f, KeySpec.Type.FUNCTION))
        if (row == 1 && languageCode == "en") result.add(KeySpec("gap:left", "", 0.5f, KeySpec.Type.SPACER))
        chars.forEachIndexed { index, ch ->
            val number = if (row == 0 && index < 10) if (index == 9) "0" else (index + 1).toString() else null
            val alt = if (languageCode == "ru") when (ch) { 'е' -> "ё"; 'ь' -> "ъ"; else -> null } else null
            val secondary = when {
                alt != null && number != null -> "$alt/$number"
                alt != null -> alt
                else -> number
            }
            result.add(KeySpec("letter:$ch", ch.toString(), 1f, KeySpec.Type.NORMAL, secondary))
        }
        if (row == 1 && languageCode == "en") result.add(KeySpec("gap:right", "", 0.5f, KeySpec.Type.SPACER))
        if (row == 2) result.add(KeySpec("bksp", "⌫", 1.5f, KeySpec.Type.FUNCTION))
        return result
    }

    private fun symbolRow(row: Int): List<KeySpec> {
        val rows = RustCore.keyboardSymbolRows(layer)
        val result = mutableListOf<KeySpec>()
        if (row == 2) result.add(KeySpec(if (layer == 1) "layer:2" else "layer:1", if (layer == 1) "=\\<" else "?123", 1.5f, KeySpec.Type.FUNCTION))
        rows[row].forEach { ch -> result.add(KeySpec("symbol:$ch", ch.toString())) }
        if (row == 2) result.add(KeySpec("bksp", "⌫", 1.5f, KeySpec.Type.FUNCTION))
        return result
    }

    private fun bottomRow(): List<KeySpec> {
        if (t9InputActive && layer == 0) {
            return listOf(
                KeySpec("layer:1", "*", 1f, KeySpec.Type.FUNCTION),
                KeySpec("t9:0", "0", 2f, KeySpec.Type.SPACE, languageName(languageCode)),
                KeySpec("bksp", "⌫", 1f, KeySpec.Type.FUNCTION),
                KeySpec("enter", enterLabel, 1f, KeySpec.Type.ACCENT)
            )
        }
        return listOf(
            KeySpec(if (layer == 0) "layer:1" else "layer:0", if (layer == 0) "?123" else "АБВ", 1.5f, KeySpec.Type.FUNCTION),
            KeySpec("punct:left", punctuationLeft, 0.9f, KeySpec.Type.NORMAL),
            KeySpec("space", languageName(languageCode), 4.6f, KeySpec.Type.SPACE),
            KeySpec("punct:right", punctuationRight, 0.9f, KeySpec.Type.NORMAL),
            KeySpec("enter", enterLabel, 1.5f, KeySpec.Type.ACCENT)
        )
    }

    private fun t9Row(row: Int): List<KeySpec> {
        val groups = RustCore.t9Groups(languageCode)
        return (0..2).map { column ->
            val digit = row * 3 + column + 1
            KeySpec("t9:$digit", digit.toString(), 1f, KeySpec.Type.NORMAL, groups[digit - 1])
        }
    }

    private fun languageName(code: String): String = when (code) {
        "ru" -> "Русский"
        "uk" -> "Українська"
        else -> "English"
    }

    private fun drawKey(canvas: Canvas, rect0: RectF, label: String, fill: Int, textColor: Int, textSize: Float, pressed: Boolean, type: KeySpec.Type = KeySpec.Type.NORMAL) {
        var r = when (keyboardSettings.style) {
            "matte" -> 7f * density
            "glass" -> 14f * density
            else -> radius
        }
        // main keyboard.html: .space radius 999, .enter radius 20; .k.down = radius 24 + scale .88
        if (type == KeySpec.Type.SPACE) r = 999f * density
        if (type == KeySpec.Type.ACCENT) r = 20f * density
        var rect = rect0
        if (pressed) {
            if (type != KeySpec.Type.SPACE) r = if (type == KeySpec.Type.ACCENT) 999f * density else 24f * density
            val cx = rect0.centerX(); val cy = rect0.centerY()
            val hw = rect0.width() * 0.88f / 2f; val hh = rect0.height() * 0.88f / 2f
            rect = RectF(cx - hw, cy - hh, cx + hw, cy + hh)
        }
        r = minOf(r, rect.height() / 2f)
        paint.color = if (pressed) color("pressed") else fill
        paint.style = Paint.Style.FILL
        paint.alpha = if (keyboardSettings.style == "glass") 220 else 255
        canvas.drawRoundRect(rect, r, r, paint)
        paint.alpha = 255
        paint.color = textColor
        paint.textSize = textSize * density
        paint.typeface = nativeTypeface()
        val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
        val text = if (label.length > 13) label.take(12) else label
        canvas.drawText(text, rect.centerX(), baseline, paint)
    }

    private fun rowSpecs(row: Int): List<KeySpec> = when {
        row == 3 -> bottomRow()
        layer != 0 -> symbolRow(row)
        t9InputActive -> t9Row(row)
        else -> letterRow(row)
    }

    private fun drawPopup(canvas: Canvas) {
        val anchor = popupAnchor ?: hits.firstOrNull { it.id == downId }?.rect ?: return
        val cell = 34f * density
        val rowGap = 4f * density
        val cols = if (popupOptions.size <= 6) popupOptions.size else 6
        val rows = (popupOptions.size + cols - 1) / cols
        val popupWidth = cols * cell + (cols - 1) * rowGap + 14f * density
        val popupHeight = rows * cell + (rows - 1) * rowGap + 14f * density
        val left = (anchor.centerX() - popupWidth / 2f).coerceIn(4f * density, max(4f * density, width - popupWidth - 4f * density))
        val top = if (anchor.top - popupHeight - 7f * density >= 4f * density) anchor.top - popupHeight - 7f * density
                  else min(height - popupHeight - 4f * density, anchor.bottom + 7f * density)
        val box = RectF(left, top, left + popupWidth, top + popupHeight)
        paint.color = color("function")
        canvas.drawRoundRect(box, 16f * density, 16f * density, paint)
        popupRects = popupOptions.mapIndexed { index, option ->
            val col = index % cols
            val row = index / cols
            val x = left + 7f * density + col * (cell + rowGap)
            val y = top + 7f * density + row * (cell + rowGap)
            val rect = RectF(x, y, x + cell, y + cell)
            val selected = option == pickerSelected
            val drawRect = if (selected) RectF(rect).apply { inset(-cell * 0.03f, -cell * 0.03f) } else rect
            paint.color = if (selected) color("accent") else color("key")
            canvas.drawRoundRect(drawRect, 10f * density, 10f * density, paint)
            paint.color = if (selected) color("accentText") else color("text")
            paint.textSize = 18f * density
            val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(option, rect.centerX(), baseline, paint)
            rect
        }
    }

    private fun handleLongPress() {
        val id = downId ?: return
        if (id.startsWith("punct:")) {
            popupSide = id
            popupOptions = punctuation
        } else if (id.startsWith("letter:")) {
            val ch = id.removePrefix("letter:")
            val alt = if (languageCode == "ru") when (ch) { "е" -> "ё"; "ь" -> "ъ"; else -> null } else null
            val index = letterRow(0).indexOfFirst { it.id == id }
            popupOptions = buildList {
                add(ch)
                if (alt != null) add(alt)
                if (index in 0..9) add(if (index == 9) "0" else (index + 1).toString())
            }
            popupSide = if (popupOptions.isNotEmpty()) "letter" else null
        }
        if (popupSide != null) {
            longPressHandled = true
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            invalidate()
        }
    }

    /**
     * Cancel transient pointer state and repeating callbacks when the IME is hidden.
     * This mirrors the legacy UI's releaseAll() behavior.
     */
    fun releaseAll() {
        keyPointers.values.forEach { cancelTasks(it) }
        keyPointers.clear()
        pressedIds.clear(); poppedIds.clear()
        popupAnchor = null; pickerSelected = null
        previewText = null; previewKeyId = null; previewRect = null
        spaceLabelOverride = null
        legacyActive = false
        handler.removeCallbacks(longPress)
        handler.removeCallbacks(repeatDelete)
        repeatBackspace = false
        downId = null
        downKind = "key"
        pressedRect = null
        popupSide = null
        popupOptions = emptyList()
        popupRects = emptyList()
        cursorMode = false
        languageSwipeHandled = false
        longPressHandled = false
        invalidate()
    }

    override fun onDetachedFromWindow() {
        releaseAll()
        super.onDetachedFromWindow()
    }


    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                legacyActive = false
                val x = event.x
                val y = event.y
                val topHit = topHits.any { it.rect.contains(x, y) }
                val panelOpen = panel == "clipboard" || panel == "emoji" || panel == "translator" || panel == "settings"
                val panelHit = panelOpen && panelHits.any { it.rect.contains(x, y) }
                val keysHidden = panel == "clipboard" || panel == "emoji" || panel == "settings"
                if (topHit || panelHit || keysHidden) {
                    legacyActive = true
                    return legacyTouch(event)
                }
                keyDown(event.getPointerId(0), x, y)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (legacyActive) return true
                val i = event.actionIndex
                keyDown(event.getPointerId(i), event.getX(i), event.getY(i))
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (legacyActive) return legacyTouch(event)
                for (i in 0 until event.pointerCount) keyMove(event.getPointerId(i), event.getX(i), event.getY(i))
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (legacyActive) return true
                val i = event.actionIndex
                keyUp(event.getPointerId(i), cancel = false)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (legacyActive) {
                    legacyActive = false
                    return legacyTouch(event)
                }
                keyUp(event.getPointerId(event.actionIndex), cancel = false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (legacyActive) {
                    legacyActive = false
                    return legacyTouch(event)
                }
                keyPointers.keys.toList().forEach { keyUp(it, cancel = true) }
                return true
            }
        }
        return true
    }

    /** Nearest key like main's nearestKey(): inside a row pick the closest key, between rows only within 40dp. */
    private fun keyHitAt(x: Float, y: Float): Hit? {
        hits.firstOrNull { it.rect.contains(x, y) }?.let { return it }
        val rowHits = hits.filter { y >= it.rect.top && y <= it.rect.bottom }
        val pool = if (rowHits.isNotEmpty()) rowHits else hits
        var best: Hit? = null
        var bestD = if (rowHits.isNotEmpty()) Float.MAX_VALUE else (40f * density) * (40f * density)
        for (h in pool) {
            val dx = max(max(h.rect.left - x, 0f), x - h.rect.right)
            val dy = max(max(h.rect.top - y, 0f), y - h.rect.bottom)
            val d = dx * dx + dy * dy
            if (d < bestD) { bestD = d; best = h }
        }
        return best
    }

    private fun numberFor(id: String): String? {
        if (!id.startsWith("letter:")) return null
        val index = letterRow(0).indexOfFirst { it.id == id }
        return if (index in 0..9) (if (index == 9) "0" else (index + 1).toString()) else null
    }

    private fun altFor(id: String): String? {
        if (!id.startsWith("letter:") || languageCode != "ru") return null
        return when (id.removePrefix("letter:")) { "е" -> "ё"; "ь" -> "ъ"; else -> null }
    }

    private fun hasLongAction(id: String) = numberFor(id) != null || altFor(id) != null

    private fun languageAtOffset(direction: Int): String {
        val list = keyboardSettings.enabledLanguages
        if (list.isEmpty()) return languageCode
        val i = list.indexOf(languageCode).let { if (it < 0) 0 else it }
        return list[((i + direction) % list.size + list.size) % list.size]
    }

    private fun typeShifted(text: String) {
        val formatted = RustCore.consumeKeyboardShift(text)
        applyShiftSnapshot(RustCore.keyboardShiftState())
        inputText(formatted)
    }

    private fun keyDown(pid: Int, x: Float, y: Float) {
        val hit = keyHitAt(x, y) ?: return
        val id = hit.id
        keyPointers.remove(pid)?.let { cancelTasks(it) }
        val p = KeyPointer(id, RectF(hit.rect), x, y, SystemClock.uptimeMillis())
        keyPointers[pid] = p
        pressedIds.add(id)
        if (id.startsWith("letter:") || id.startsWith("symbol:") || id.startsWith("punct:")) {
            val label = when {
                id.startsWith("letter:") -> id.removePrefix("letter:").let { if (shifted) it.uppercase() else it }
                id.startsWith("symbol:") -> id.removePrefix("symbol:")
                else -> if (id.endsWith("left")) punctuationLeft else punctuationRight
            }
            previewText = label
            previewKeyId = id
            previewRect = RectF(hit.rect)
        }
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        when {
            id == "space" -> {
                if (panel != "translator") {
                    val task = Runnable {
                        if (keyPointers.containsValue(p) && !p.swiped) {
                            p.cursorMode = true
                            p.cursorLastX = p.startX
                            poppedIds.add("space")
                            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            invalidate()
                        }
                    }
                    p.cursorTask = task
                    handler.postDelayed(task, 360L)
                }
            }
            id == "bksp" -> {
                inputBackspace()
                val start = Runnable {
                    val tick = object : Runnable {
                        override fun run() {
                            if (!keyPointers.containsValue(p)) return
                            inputBackspace()
                            handler.postDelayed(this, 50L)
                        }
                    }
                    p.repeatTask = tick
                    if (keyPointers.containsValue(p)) handler.post(tick)
                }
                p.longTask = start
                handler.postDelayed(start, 420L)
            }
            id.startsWith("punct:") || hasLongAction(id) -> {
                val task = Runnable { onKeyLongPress(p) }
                p.longTask = task
                handler.postDelayed(task, 390L)
            }
            else -> activate(id)
        }
        invalidate()
    }

    private fun onKeyLongPress(p: KeyPointer) {
        if (!keyPointers.containsValue(p)) return
        p.done = true
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        val id = p.id
        if (id.startsWith("punct:")) {
            p.picker = true
            popupSide = id
            popupOptions = punctuation
            popupAnchor = p.rect
            p.selected = null
            pickerSelected = punctuation.firstOrNull()
        } else {
            val num = numberFor(id)
            val alt = altFor(id)
            poppedIds.add(id)
            if (num != null && alt != null) {
                p.picker = true
                popupSide = "letter"
                popupOptions = listOf(num, if (shifted) alt.uppercase() else alt)
                popupAnchor = p.rect
                p.selected = num
                pickerSelected = num
            } else if (num != null) {
                previewText = num
                typeShifted(num)
            } else if (alt != null) {
                previewText = if (shifted) alt.uppercase() else alt
                typeShifted(alt)
            }
        }
        invalidate()
    }

    private fun keyMove(pid: Int, x: Float, y: Float) {
        val p = keyPointers[pid] ?: return
        if (p.id == "space") {
            p.dx = x - p.startX
            val dy = kotlin.math.abs(y - p.startY)
            val step = 12f * density
            if (p.cursorMode) {
                val delta = x - p.cursorLastX
                if (dy < 34f * density && kotlin.math.abs(delta) >= step) {
                    val steps = min(8, (kotlin.math.abs(delta) / step).toInt())
                    val dir = if (delta > 0) 1 else -1
                    listener?.onMoveCursor(dir, steps)
                    p.cursorLastX += dir * steps * step
                }
            } else if (kotlin.math.abs(p.dx) > 42f * density && dy < 34f * density) {
                p.swiped = true
                p.cursorTask?.let { handler.removeCallbacks(it) }
                poppedIds.add("space")
                spaceLabelOverride = languageName(languageAtOffset(if (p.dx < 0) 1 else -1))
                invalidate()
            }
        }
        if (p.picker) {
            val idx = popupRects.indexOfFirst { it.contains(x, y) }
            p.selected = if (idx >= 0) popupOptions[idx] else null
            pickerSelected = p.selected
            invalidate()
        }
    }

    private fun cancelTasks(p: KeyPointer) {
        p.longTask?.let { handler.removeCallbacks(it) }
        p.cursorTask?.let { handler.removeCallbacks(it) }
        p.repeatTask?.let { handler.removeCallbacks(it) }
    }

    private fun keyUp(pid: Int, cancel: Boolean) {
        val p = keyPointers.remove(pid) ?: return
        cancelTasks(p)
        if (!cancel) {
            when {
                p.picker -> p.selected?.let {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    inputText(it)
                }
                p.id == "space" -> when {
                    p.cursorMode -> Unit
                    p.swiped -> listener?.onLanguageSwitch(if (p.dx < 0) 1 else -1)
                    else -> inputSpace()
                }
                (p.id.startsWith("punct:") || hasLongAction(p.id)) && !p.done -> activate(p.id)
            }
        }
        if (p.picker) {
            popupSide = null
            popupOptions = emptyList()
            popupRects = emptyList()
            popupAnchor = null
            pickerSelected = null
        }
        if (p.id == "space") spaceLabelOverride = null
        val id = p.id
        val elapsed = SystemClock.uptimeMillis() - p.at
        handler.postDelayed({
            if (keyPointers.values.none { it.id == id }) {
                pressedIds.remove(id)
                poppedIds.remove(id)
            }
            invalidate()
        }, max(0L, 90L - elapsed))
        if (previewKeyId == id) {
            handler.postDelayed({
                if (keyPointers.values.none { it.id == id }) { previewText = null; previewKeyId = null; previewRect = null }
                invalidate()
            }, 70L)
        }
        invalidate()
    }

    private fun legacyTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                lastCursorX = event.x
                languageSwipeHandled = false
                cursorMode = false
                longPressHandled = false
                popupSide = null
                val topHit = topHits.firstOrNull { it.rect.contains(event.x, event.y) }
                val panelHit = if (panel == "clipboard" || panel == "emoji" || panel == "translator" || panel == "settings") panelHits.firstOrNull { it.rect.contains(event.x, event.y) } else null
                val keyHit = hits.firstOrNull { it.rect.contains(event.x, event.y) }
                downKind = when { topHit != null -> "toolbar"; panelHit != null -> "panel"; else -> "key" }
                downId = topHit?.id ?: panelHit?.id ?: keyHit?.id
                pressedRect = topHit?.rect ?: panelHit?.rect ?: keyHit?.rect
                panelDownScroll = panelScroll
                panelMoved = false
                if (downId == null) return true
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                if (downId == "bksp") {
                    inputBackspace()
                    handler.postDelayed({
                        if (downId == "bksp") {
                            repeatBackspace = true
                            handler.post(repeatDelete)
                        }
                    }, 420L)
                } else if (downId?.startsWith("punct:") == true || downId?.startsWith("letter:") == true) {
                    handler.postDelayed(longPress, 420L)
                } else if (downId == "space") {
                    handler.postDelayed({
                        if (downId == "space" && !languageSwipeHandled && panel != "translator") cursorMode = true
                    }, 360L)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                if (downKind == "panel") {
                    if (kotlin.math.abs(event.y - downY) > 10f * density) {
                        panelMoved = true
                        panelScroll = panelDownScroll + (downY - event.y)
                        invalidate()
                    }
                    return true
                }
                if (downId == "space") {
                    if (cursorMode && !languageSwipeHandled) {
                        val delta = event.x - lastCursorX
                        val step = 18f * density
                        if (kotlin.math.abs(delta) >= step) {
                            val steps = (kotlin.math.abs(delta) / step).toInt().coerceAtMost(8)
                            listener?.onMoveCursor(if (delta < 0) -1 else 1, steps)
                            lastCursorX = event.x
                        }
                    } else if (kotlin.math.abs(dx) > 30f * density) {
                        languageSwipeHandled = true
                    }
                }
                lastX = event.x
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPress)
                handler.removeCallbacks(repeatDelete)
                repeatBackspace = false
                val id = downId
                val kind = downKind
                val wasPopup = popupSide != null && longPressHandled
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (wasPopup) {
                        val selected = popupRects.indexOfFirst { it.contains(event.x, event.y) }
                        if (selected >= 0) {
                            val value = popupOptions[selected]
                            val side = popupSide
                            when {
                                side == "letter" -> inputText(value)
                                side?.startsWith("punct:") == true -> listener?.onPunctuationChanged(side.removePrefix("punct:"), value)
                            }
                        }
                    } else if (kind == "panel" && id != null && !panelMoved) {
                        when {
                            id.startsWith("settings:style:") -> updateKeyboardSettings(keyboardSettings.copy(style = id.substringAfterLast(":")))
                            id.startsWith("settings:color:") -> updateKeyboardSettings(keyboardSettings.copy(color = id.substringAfterLast(":")))
                            id.startsWith("settings:mode:") -> updateKeyboardSettings(keyboardSettings.copy(mode = id.substringAfterLast(":")))
                            id.startsWith("settings:font:") -> updateKeyboardSettings(keyboardSettings.copy(font = id.substringAfterLast(":")))
                            id.startsWith("settings:language:") -> {
                                val language = id.substringAfterLast(":")
                                val enabled = keyboardSettings.enabledLanguages.toMutableList()
                                if (language in enabled) { if (enabled.size > 1) enabled.remove(language) }
                                else enabled.add(language)
                                updateKeyboardSettings(keyboardSettings.copy(enabledLanguages = enabled))
                                if (languageCode !in keyboardSettings.enabledLanguages) {
                                    setLanguage(keyboardSettings.enabledLanguages.first())
                                    listener?.onLanguageSwitch(0)
                                }
                            }
                            id.startsWith("settings:punctleft:") -> {
                                punctuationLeft = id.removePrefix("settings:punctleft:")
                                listener?.onPunctuationChanged("left", punctuationLeft)
                            }
                            id.startsWith("settings:punctright:") -> {
                                punctuationRight = id.removePrefix("settings:punctright:")
                                listener?.onPunctuationChanged("right", punctuationRight)
                            }
                            id == "settings:suggestions" -> updateKeyboardSettings(keyboardSettings.copy(suggestions = !keyboardSettings.suggestions))
                            id == "settings:autocorrect" -> updateKeyboardSettings(keyboardSettings.copy(autocorrect = !keyboardSettings.autocorrect))
                            id == "settings:t9" -> updateKeyboardSettings(keyboardSettings.copy(t9Mode = !keyboardSettings.t9Mode))
                            id == "settings:bg:pick" -> listener?.onPickBackground()
                            id == "settings:bg:clear" -> listener?.onClearBackground()
                            id == "clip:clear" -> listener?.onClipboardClear()
                            id == "emoji:backspace" -> listener?.onEmojiBackspace()
                            id.startsWith("emoji:category:") -> {
                                selectedEmojiCategory = id.substringAfterLast(":")
                                panelScroll = 0f
                                invalidate()
                            }
                            id.startsWith("emoji:select:") -> {
                                val index = id.substringAfterLast(":").toIntOrNull() ?: -1
                                val items = if (selectedEmojiCategory == "recent") recentEmojis else
                                    emojiCategories.firstOrNull { it.id == selectedEmojiCategory }?.emojis.orEmpty()
                                items.getOrNull(index)?.let { listener?.onEmojiSelected(it) }
                            }
                            id == "translator:from" -> {
                                translatorFrom = nextOtherLanguage(translatorFrom, translatorTo)
                                notifyTranslatorLanguagesChanged()
                            }
                            id == "translator:to" -> {
                                translatorTo = nextOtherLanguage(translatorTo, translatorFrom)
                                notifyTranslatorLanguagesChanged()
                            }
                            id == "translator:swap" -> {
                                val oldFrom = translatorFrom
                                translatorFrom = translatorTo
                                translatorTo = oldFrom
                                notifyTranslatorLanguagesChanged()
                            }
                            id == "translator:clear" -> {
                                translatorText = ""
                                translatedText = ""
                                translatorStatus = "ready"
                                notifyTranslatorChanged()
                            }
                            id == "translator:insert" -> if (translatedText.isNotBlank()) listener?.onTranslationInsert(translatedText)
                            id.startsWith("clip:delete:") -> id.substringAfterLast(":").toIntOrNull()?.let { listener?.onClipboardDelete(it) }
                            id.startsWith("clip:paste:") -> id.substringAfterLast(":").toIntOrNull()?.let { listener?.onClipboardPaste(it) }
                        }
                    } else if (kind == "toolbar" && id != null) {
                        if (id.startsWith("suggest:") && id != "suggest:placeholder") {
                            val index = id.substringAfter(":").toIntOrNull() ?: -1
                            suggestions.getOrNull(index)?.let { listener?.onSuggestion(it) }
                        } else if (id == "suggest:placeholder") {
                            // Informational state only; it is not an insertable suggestion.
                        } else {
                            listener?.onToolbarAction(id.substringAfter(":"))
                        }
                    } else if (id == "space" && !languageSwipeHandled && !cursorMode) {
                        inputSpace()
                    } else if (id == "space" && languageSwipeHandled) {
                        listener?.onLanguageSwitch(if (event.x < downX) 1 else -1)
                    } else if (id != null && !longPressHandled && id != "bksp") {
                        activate(id)
                    }
                }
                downId = null
                pressedRect = null
                popupSide = null
                popupOptions = emptyList()
                popupRects = emptyList()
                invalidate()
                return true
            }
        }
        return true
    }

    private fun activate(id: String) {
        when {
            id == "t9:0" -> listener?.onT9Accept()
            id.startsWith("t9:") -> listener?.onT9Digit(id.removePrefix("t9:"))
            id.startsWith("letter:") -> {
                val ch = id.removePrefix("letter:")
                val formatted = RustCore.consumeKeyboardShift(ch)
                applyShiftSnapshot(RustCore.keyboardShiftState())
                inputText(formatted)
            }
            id.startsWith("symbol:") -> inputText(id.removePrefix("symbol:"))
            id.startsWith("punct:") -> inputText(if (id.endsWith("left")) punctuationLeft else punctuationRight)
            id.startsWith("layer:") -> setLayer(id.substringAfter(":").toIntOrNull() ?: 0)
            id == "shift" -> toggleShift()
            id == "bksp" -> Unit
            id == "space" -> listener?.onSpace()
            id == "enter" -> {
                if (panel == "translator" && translatedText.isNotBlank()) listener?.onTranslationInsert(translatedText)
                else listener?.onEnter()
            }
            else -> Unit
        }
    }
}
