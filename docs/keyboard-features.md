# Keyboard features

## Language selection
- Enable or disable English and Russian under Settings → Languages.
- Swipe left or right across the space bar to cycle through enabled languages.
- The selected language is remembered.

## Punctuation
- The left and right keys beside the space bar each have an independently configurable character.
- Tap a punctuation key to insert its current character.
- Hold it and drag to a symbol in the picker to insert a different character.

## Number shortcuts
- In QWERTY mode, hold one of the first ten keys in the top letter row to enter its corresponding digit (1–10).

## Autocorrection and suggestions
- English and Russian frequency dictionaries are bundled locally.
- Suggestions are computed on-device with the Rust SymSpell implementation.
- Tapping a suggestion replaces the current word.
- Space accepts a conservative one-edit correction when a unique best dictionary result is available.
- Suggestions and autocorrection are disabled for password fields and editors that prohibit suggestions.

## T9 mode
- Enable Settings → T9 to switch from QWERTY to a 12-key keypad.
- Press 2–9 to build a numeric word sequence; the top word candidates are ranked by dictionary frequency.
- Tap a candidate to insert it, or press 0/Space to accept the first candidate and add a space.
- Backspace edits the current digit sequence before deleting text.

## Performance
- Matte and Glass styles keep translucent gradients and highlights but do not apply a backdrop blur to every key.
- Animated blurred background blobs were replaced with static radial gradients to reduce per-frame rendering work.
