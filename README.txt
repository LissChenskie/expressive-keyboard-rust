Expressive Keyboard / PRIMM
============================

Android IME with a Rust text-processing core and an ongoing migration from
the original WebView interface to a native Android keyboard.

Project status
--------------

- The stable production/default input view is still the original WebView.
- The native Canvas-backed keyboard is available as an explicit preview in
  the migration branch.
- Do not treat the preview as feature-parity complete. Device verification
  and comparison against the original keyboard are still pending.
- The production branch (main) is kept unchanged until the migration passes
  the acceptance checklist in docs/native-migration.md.

Architecture target
-------------------

- Kotlin: Android InputMethodService, InputConnection, editor lifecycle,
  system clipboard, haptics, and Android service integrations.
- Native Android View: keyboard rendering, touch interaction, panels,
  animation, and settings UI.
- Rust: platform-independent keyboard-domain logic, layout data, T9,
  dictionary ranking, autocorrection, and text-processing behavior.
- Google ML Kit Translation remains an on-device Android integration.

Build
-----

Open the repository in Android Studio and allow Gradle sync to finish.
The app package is com.lev.expressive (label PRIMM).

Local Rust/Android build prerequisites:
- Rust stable with aarch64-linux-android and armv7-linux-androideabi targets.
- Android NDK 28.2.13676358.
- cargo-ndk.
- JDK 17 and Android SDK platform/build tools 35.

Build the Rust library and APKs:

    cargo install cargo-ndk --locked
    cargo ndk -t arm64-v8a -t armeabi-v7a --platform 29 -o app/src/main/jniLibs build --release --manifest-path rust-core/Cargo.toml
    gradle assembleDebug

GitHub Actions runs Rust unit tests, validates the legacy keyboard script,
builds ARM64 and ARMv7 debug APKs, and uploads preview artifacts for
migration branches.

Migration documentation
-----------------------

- docs/native-migration.md — architecture, phases, acceptance checklist,
  known gaps, and migration progress.
- docs/keyboard-features.md — user-visible keyboard behavior and features.
