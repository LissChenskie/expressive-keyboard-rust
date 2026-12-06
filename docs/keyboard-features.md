# Keyboard features

## Language selection
- Enable or disable Ukrainian, English and Russian under Settings → Languages.
- Swipe left or right across the space bar to cycle through enabled languages.
- The selected language is remembered.

## Punctuation
- The left and right keys beside the space bar each have an independently configurable character.
- Tap a punctuation key to insert its current character.
- Hold it and drag to a symbol in the picker to insert a different character.

## Number shortcuts
- In QWERTY mode, hold one of the first ten keys in the top letter row to enter 1–9 or 0 on the tenth key.

## Autocorrection and suggestions
- English, Russian and Ukrainian frequency dictionaries are bundled locally.
- Prefix completions and typo candidates are ranked in the Rust core using the original keyboard's frequency-order, neighboring-key, missing-letter, transposition and case-preservation rules.
- The best correction is highlighted and is the same candidate applied when Space is pressed.
- Tapping any suggestion replaces the current word and appends a space.
- Backspace immediately after an automatic correction restores the original spelling. The same word is not auto-corrected again until the user edits it.
- Suggestions and autocorrection have separate settings.
- Prediction is disabled in password, email, URL, numeric and no-suggestions fields.
- In the native preview, clipboard history and translation are also hidden in restricted fields. Clipboard history capture is paused there, and an open translator/clipboard panel is closed when the editor becomes restricted.

## T9 mode
- Enable Settings → T9 to switch from QWERTY to a 12-key keypad.
- Press 2–9 to build a numeric word sequence; the top word candidates are ranked by dictionary frequency.
- Tap a candidate to insert it, or press 0/Space to accept the first candidate and add a space.
- Repeatedly choosing a non-first candidate for the same sequence teaches it locally after three corrections.
- Backspace edits the current digit sequence before deleting text.

## Translator
- The translator is powered by Google Translate using Google ML Kit's on-device Translation API. See [Google Cloud Translation](https://cloud.google.com/translate).
- Tap the translation icon in the top row to open the translator.
- The source language follows the active keyboard language: English, Russian or Ukrainian. Choose either of the other two as the target, or swap source and target. All six language directions are supported.
- Type normally; a translation appears automatically. Press Enter or tap the result to insert the translated text into the current app.
- The first use of a language model needs an internet connection to download it. Once downloaded, translation runs on-device and can work offline.
- Results are marked as Google Translate output. Translations are provided as-is; Google does not warrant their accuracy, reliability or suitability for a particular purpose.
- The translator is unavailable in sensitive fields such as passwords.

## Performance
- Matte and Glass styles keep translucent gradients and highlights but do not apply a backdrop blur to every key.
- Animated blurred background blobs were replaced with static radial gradients to reduce per-frame rendering work.
