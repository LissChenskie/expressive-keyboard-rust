Expressive Keyboard

1. Открой папку ExpressiveKeyboard в Android Studio (File > Open), дождись конца синхронизации Gradle.
2. На Pixel: Настройки > О телефоне > 7 раз тапни "Номер сборки". Потом Система > Для разработчиков > Отладка по USB.
3. Подключи телефон, нажми зелёную кнопку Run.
4. Откроется приложение Expressive: "Включить" > включи Expressive, потом "Выбрать".

Дизайн клавиатуры: app/src/main/assets/keyboard.html
Глобус: тап = EN/RU, долгое нажатие = другие клавиатуры.
Е и Ь: долгое нажатие = Ё и Ъ. Shift двойным тапом = Caps Lock.


Rust core
---------

Часть вычислительной логики вынесена в native Rust library (JNI). Сейчас Rust-модуль содержит ранжирование списка кандидатов; Android/Kotlin остаётся владельцем IME, UI и политики словаря.

Для локальной сборки native-модуля нужны Rust stable, Android NDK 28.2.13676358 и cargo-ndk:

    cargo install cargo-ndk --locked
    cargo ndk -t arm64-v8a -t armeabi-v7a --platform 29 -o app/src/main/jniLibs build --release --manifest-path rust-core/Cargo.toml
    gradle assembleDebug

GitHub Actions запускает тесты Rust и собирает debug APK для arm64-v8a и armeabi-v7a.

Важно: в текущей версии ещё нет словаря и UI-полосы подсказок, поэтому native ranking API пока является подключённым ядром, но не ускоряет обычный ввод до интеграции подсказок.
