# Native Android UI migration

## Goal

Remove WebView from the shipped application. The final APK must not contain or load HTML, CSS, or JavaScript. Preserve the current keyboard behavior and features during the migration.

## Current architecture (main baseline)

- `KeyboardService.kt` is the Android IME service and currently creates a WebView, loads `assets/keyboard.html`, and exposes a JavaScript bridge.
- `keyboard.html` contains the keyboard UI, styling, interaction handlers, settings panels, suggestion row, clipboard UI, emoji UI, and translator UI.
- `RustCore.kt` exposes the existing Rust dictionary/T9 functions.
- `rust-core` currently implements dictionary loading, ranked completions, correction candidates, and numeric T9 suggestions.
- Google ML Kit Translation is integrated from the Android side and should remain on-device after model download.
- Dictionaries and fonts are bundled assets. Dictionary data must remain available offline.

## Target architecture

- Android `InputMethodService`: owns IME lifecycle, `InputConnection`, editor actions, selection/cursor synchronization, clipboard access, haptics, and Android system integration.
- Native Android keyboard view: renders keys, rows, suggestion strip, toolbars, translator panel, clipboard/emoji panels, and settings. It must not use WebView or embedded web content.
- Rust core: owns keyboard-domain logic that does not require Android framework objects: layout definitions, language/state transitions, key interpretation, suggestion/T9 logic, autocorrection decisions, punctuation behavior, and deterministic configuration transforms.
- Kotlin/Rust boundary: coarse-grained typed calls. Avoid per-frame or per-pixel JNI calls; send state snapshots and user actions.
- Android services/libraries: ML Kit Translation, Android clipboard, preferences, and system IME APIs remain native integrations.

## Non-negotiable invariants

1. Do not remove a feature merely because its current implementation lives in JavaScript.
2. Keep the existing keyboard available until native parity is verified.
3. Do not change T9/autocorrection ranking while moving code unless a separate behavior change is explicitly intended.
4. Preserve English, Russian, and Ukrainian layouts and language switching by swipe on the spacebar.
5. Preserve punctuation key customization and long-press alternatives.
6. Preserve suggestions without changing keyboard row height; suggestion UI replaces toolbar actions as in the current behavior.
7. Preserve translator language pairs, model-download status, offline translation after model download, and insert/swap behavior.
8. Preserve themes, fonts, clipboard history, emoji picker, settings, privacy-field handling, enter-key actions, capitalization, selection, cursor movement, and haptics.
9. Keep ARM64 and ARMv7 builds.
10. No WebView, HTML, CSS, JavaScript assets, JavaScript interfaces, or runtime web assets in the final APK.

## Migration phases

### Phase 0 — Baseline and inventory
- Record the current main commit and successful APK workflow.
- Inventory every callable JavaScript function, DOM event, setting key, and Android bridge method.
- Create behavior fixtures for deterministic Rust-eligible functions.
- Document features that require Android instrumentation/manual IME checks.

### Phase 1 — Extract domain logic
- Move pure JavaScript keyboard logic into Rust modules.
- Prefer deterministic Rust unit tests over blind translation.
- Keep Android-only behavior in the IME service.
- Keep the existing Rust dictionary/T9 implementation and expose typed operations through the existing JNI layer.

### Phase 2 — Native UI shell
- Implement a native Android view hierarchy for keyboard rows, keys, toolbar, and suggestion strip.
- Reproduce current sizing rules for portrait/landscape and translator expansion.
- Connect key taps, long presses, swipes, and haptics to typed service actions.
- Do not switch the production IME to the native view until the basic key-input path is complete.

### Phase 3 — Feature parity
- Port clipboard, emoji, translator, theme/font customization, settings, punctuation alternatives, and all auxiliary panels.
- Verify privacy behavior and editor action/capitalization/selection synchronization.
- Keep UI state in one explicit state model rather than scattered DOM callbacks.

### Phase 4 — Cutover and removal
- Switch `onCreateInputView()` to the native view.
- Remove WebView imports, JavaScript bridge, `evaluateJavascript` calls, and `keyboard.html`.
- Remove unused web assets and dependencies only after references are gone.
- Add a CI check that fails if the final app source/assets contain WebView or HTML/JS/CSS runtime files.

### Phase 5 — Verification
- Run Rust unit tests and Android debug builds for ARM64 and ARMv7.
- Compare behavior against the baseline for each migrated feature.
- Verify installation and IME activation on Android 11/API 30, including the Galaxy A51 target.
- Do not claim device verification unless it was actually performed.

## Acceptance checklist

- [ ] No WebView class or WebView dependency in the app.
- [ ] No `keyboard.html`, JavaScript, or CSS runtime assets packaged in the APK.
- [ ] Keyboard opens as a native Android IME.
- [ ] Letter, symbol, and numeric layouts work in English/Russian/Ukrainian.
- [ ] T9, completions, autocorrection, undo-correction, and capitalization match baseline behavior.
- [ ] Swipe language switching and cursor movement work.
- [ ] Punctuation keys, customization, and long-press alternatives work.
- [ ] Suggestions do not shrink keyboard rows.
- [ ] Clipboard history and insertion work.
- [ ] Emoji panel and insertion work.
- [ ] Translator works for all supported language directions and inserts output.
- [ ] Themes, fonts, and settings persist across restarts.
- [ ] Password/sensitive fields disable predictions and translator behavior; clipboard history is hidden and not collected while restricted editors are active.
- [ ] Enter/search/send/go/next/done actions work.
- [ ] ARM64 and ARMv7 APKs build successfully.

## Current branch progress

Implemented on the migration branch:

- Added a Canvas-backed native Android keyboard preview with English/Russian/Ukrainian letter rows, both symbol layers, shift/caps lock, Backspace repeat, Enter actions, spacebar cursor movement, and directional language swipe.
- Moved authoritative letter rows, symbol rows, T9 letter groups, punctuation catalog, enabled-language cycling, and T9 digit-sequence state into the Rust core, exposed through JNI.
- Connected native input to Android `InputConnection`, the existing Rust dictionary/autocorrection/T9 implementation, T9 user learning, and suggestion display.
- Added native clipboard history with scrolling, paste, per-item deletion, and clear-all.
- Added a native emoji picker backed by a JSON data catalogue, with categories, scrolling, recent emoji history, insertion, and Backspace.
- Added a native translator panel using the existing on-device Google ML Kit integration, including language selection/swap, debounced translation, model status, result insertion, and translator height management.
- Added native theme/settings controls for style, color preset, light/dark mode, font selection, enabled languages, punctuation keys, suggestions, autocorrection, and T9.
- Added custom background image loading and background removal in the native view.
- Added a compatibility bridge that imports existing WebView local-storage settings into `SharedPreferences` while the old UI is still available.
- Added native privacy-mode enforcement: on editor changes, sensitive fields close clipboard/translator panels, clear their transient content, hide restricted toolbar actions, reject clipboard callbacks, and stop clipboard-history capture. Closing the translator invalidates pending ML Kit callbacks.
- Added a reversible launcher option for the native preview. WebView remains the default production input view; `main` has not been changed.
- Migration-branch CI publishes preview APKs as workflow artifacts instead of making formal GitHub Releases.

Known gaps before cutover:

- The original WOFF2 font subsets are now converted to TTF during CI and loaded natively as Latin/Cyrillic fallback font families. This path still needs runtime verification on Android 11 devices.
- Visual and interaction parity still needs comparison against the original keyboard, including all editor types, gesture edge cases, large font scales, and landscape layout.
- No physical-device verification has been performed. In particular, installation and IME behavior on Android 11 / Galaxy A51 must still be checked.
- The production APK still contains the legacy WebView, `keyboard.html`, and its old assets. They will only be removed after the acceptance checklist passes.

Next: validate the latest ARM64 and ARMv7 preview build, close remaining parity gaps (especially exact fonts and layout behavior), then add a CI guard that rejects WebView/HTML/JS/CSS in the final APK before switching the default IME.