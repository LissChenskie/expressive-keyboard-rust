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
- [ ] Password/sensitive fields disable predictions and translator behavior as before.
- [ ] Enter/search/send/go/next/done actions work.
- [ ] ARM64 and ARMv7 APKs build successfully.

## Current branch progress

- Added a Canvas-backed native Android keyboard view with letter/symbol layers, shift, key preview/press states, backspace repeat, Enter, spacebar cursor movement, and horizontal language switching.
- Connected typed input, Backspace, Space autocorrection, Enter actions, and word suggestions to the Android IME service and existing Rust autocomplete core.
- Added native preview enable/restore controls in the launcher screen. The preview is opt-in and the old WebView keyboard remains the default.
- Moved authoritative letter-row definitions and directional enabled-language cycling behind Rust JNI functions. Kotlin keeps a conservative fallback if the native library is unavailable.
- The native clipboard panel now displays the existing clip history, supports vertical scrolling, paste, per-item deletion, and clear-all. Emoji, translator, and settings panels are still pending; do not treat preview mode as feature parity.

Next: migrate panels and persisted settings, then port T9 and full autocorrection state, add behavior tests, and only then switch the production IME away from WebView.