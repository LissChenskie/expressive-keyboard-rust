//! Platform-independent keyboard layout and language state.
//!
//! This module is deliberately independent of Android and UI frameworks so it
//! can be called from the native IME without going through a WebView bridge.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Language {
    English,
    Russian,
    Ukrainian,
}

impl Language {
    pub fn from_code(code: &str) -> Option<Self> {
        match code {
            "en" => Some(Self::English),
            "ru" => Some(Self::Russian),
            "uk" => Some(Self::Ukrainian),
            _ => None,
        }
    }

    pub fn code(self) -> &'static str {
        match self {
            Self::English => "en",
            Self::Russian => "ru",
            Self::Ukrainian => "uk",
        }
    }

    pub fn rows(self) -> [&'static str; 3] {
        match self {
            Self::English => ["qwertyuiop", "asdfghjkl", "zxcvbnm"],
            Self::Russian => ["йцукенгшщзх", "фывапролджэ", "ячсмитьбю"],
            Self::Ukrainian => ["йцукенгшщзхї", "фівапролджє", "ячсмитьбюґ"],
        }
    }

    /// Cycle through enabled languages, starting after the currently selected
    /// language. Disabled and unknown language codes are ignored.
    pub fn next_enabled(self, enabled: &[String]) -> Self {
        self.next_enabled_direction(enabled, 1)
    }

    /// Cycle through enabled languages in the original UI order: Ukrainian, Russian, English.
    /// A negative direction moves backwards; a zero direction preserves the current language.
    pub fn next_enabled_direction(self, enabled: &[String], direction: i32) -> Self {
        if direction == 0 { return self; }
        let ordered = [Self::Ukrainian, Self::Russian, Self::English];
        let start = ordered.iter().position(|item| *item == self).unwrap_or(0) as i32;
        let direction = direction.signum();
        for offset in 1..=ordered.len() as i32 {
            let index = (start + offset * direction).rem_euclid(ordered.len() as i32) as usize;
            let candidate = ordered[index];
            if enabled.iter().any(|code| code == candidate.code()) {
                return candidate;
            }
        }
        self
    }
}


#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct T9Session {
    sequence: String,
}

impl T9Session {
    pub fn push_digit(&mut self, digit: char) -> bool {
        if !('2'..='9').contains(&digit) || self.sequence.len() >= 32 {
            return false;
        }
        self.sequence.push(digit);
        true
    }

    pub fn backspace(&mut self) {
        self.sequence.pop();
    }

    pub fn clear(&mut self) {
        self.sequence.clear();
    }

    pub fn sequence(&self) -> &str {
        &self.sequence
    }
}


/// Symbol rows for the two symbol layers (layer 1 or 2).
pub fn symbol_rows(layer: u8) -> [&'static str; 3] {
    if layer == 2 {
        ["~\u{0060}|•√π÷×¶∆", "£€¥^°={}\\", "%©®™✓[]"]
    } else {
        ["1234567890", "@#\u{0024}_&-+()/", "*\"':;!?"]
    }
}

/// The secondary letter groups printed below digits in T9 mode.
pub fn t9_groups(language: &str) -> [&'static str; 9] {
    match language {
        "ru" => [".,?!", "АБВГ", "ДЕЁЖЗ", "ИЙКЛ", "МНОП", "РСТУ", "ФХЦЧ", "ШЩЪЫ", "ЬЭЮЯ"],
        "uk" => [".,?!", "АБВГҐ", "ДЕЄЖЗ", "ИІЇЙ", "КЛМН", "ОПРС", "ТХУФ", "ЦЧШЩ", "ЬЮЯ"],
        _ => [".,?!", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ"],
    }
}

pub fn punctuation_options() -> &'static [&'static str] {
    &[",", ".", "?", "!", ";", ":", "…", "—", "-", "(", ")", "[", "]", "<", ">", "\"", "'", "@", "#", "$", "%", "&", "/"]
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LayoutMode {
    Letters,
    Symbols,
    T9,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KeyAction {
    Insert(char),
    Backspace,
    Space,
    Enter,
    SwitchToSymbols,
    SwitchToLetters,
    SwitchLanguage,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PunctuationConfig {
    pub left: char,
    pub right: char,
}

impl Default for PunctuationConfig {
    fn default() -> Self {
        Self { left: ',', right: '.' }
    }
}

impl PunctuationConfig {
    pub fn set_left(&mut self, value: char) {
        self.left = value;
    }

    pub fn set_right(&mut self, value: char) {
        self.right = value;
    }
}

/// UI state whose transitions are independent of Android and rendering.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub struct KeyboardUiState {
    layer: u8,
    shifted: bool,
    caps_locked: bool,
    punctuation: PunctuationConfig,
}

impl KeyboardUiState {
    pub fn layer(&self) -> u8 {
        self.layer
    }

    pub fn set_layer(&mut self, layer: i32) {
        self.layer = layer.clamp(0, 2) as u8;
    }

    pub fn shifted(&self) -> bool {
        self.shifted
    }

    pub fn caps_locked(&self) -> bool {
        self.caps_locked
    }

    pub fn set_shift(&mut self, shifted: bool, caps_locked: bool) {
        self.shifted = shifted;
        self.caps_locked = shifted && caps_locked;
    }

    /// Apply editor-derived capitalization without overriding a user Caps Lock.
    pub fn set_automatic_caps(&mut self, shifted: bool) {
        if !self.caps_locked {
            self.shifted = shifted;
        }
    }

    /// Cycle through off -> one-shot Shift -> Caps Lock -> off.
    pub fn toggle_shift(&mut self) {
        match (self.shifted, self.caps_locked) {
            (false, _) => self.set_shift(true, false),
            (true, false) => self.set_shift(true, true),
            (true, true) => self.set_shift(false, false),
        }
    }

    /// Read one of the two user-configurable punctuation keys.
    pub fn punctuation(&self, side: &str) -> Option<char> {
        match side {
            "left" => Some(self.punctuation.left),
            "right" => Some(self.punctuation.right),
            _ => None,
        }
    }

    /// Update a punctuation key only when the character exists in the canonical catalogue.
    pub fn set_punctuation(&mut self, side: &str, value: char) -> bool {
        let supported = punctuation_options()
            .iter()
            .any(|option| option.chars().count() == 1 && option.chars().next() == Some(value));
        if !supported {
            return false;
        }
        match side {
            "left" => self.punctuation.left = value,
            "right" => self.punctuation.right = value,
            _ => return false,
        }
        true
    }

    /// Format text using the current Shift state and consume one-shot Shift.
    /// Unicode uppercase expansion is preserved (for example, ß -> SS).
    pub fn consume_shift(&mut self, text: &str) -> String {
        if !self.shifted {
            return text.to_owned();
        }
        let formatted = text.chars().flat_map(char::to_uppercase).collect();
        if !self.caps_locked {
            self.shifted = false;
        }
        formatted
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn enabled(codes: &[&str]) -> Vec<String> {
        codes.iter().map(|code| (*code).to_owned()).collect()
    }



    #[test]
    fn keyboard_ui_state_cycles_shift_and_caps_lock() {
        let mut state = KeyboardUiState::default();

        state.toggle_shift();
        assert!(state.shifted());
        assert!(!state.caps_locked());

        assert_eq!(state.consume_shift("hello"), "HELLO");
        assert!(!state.shifted());

        state.toggle_shift();
        state.toggle_shift();
        assert!(state.shifted());
        assert!(state.caps_locked());

        state.set_automatic_caps(false);
        assert!(state.shifted(), "editor capitalization must not clear Caps Lock");
        assert_eq!(state.consume_shift("straße"), "STRASSE");
        assert!(state.shifted(), "Caps Lock must remain active after typing");

        state.toggle_shift();
        assert!(!state.shifted());
        assert!(!state.caps_locked());
    }

    #[test]
    fn keyboard_ui_state_clamps_symbol_layers() {
        let mut state = KeyboardUiState::default();
        for (requested, expected) in [(-1, 0), (0, 0), (1, 1), (2, 2), (3, 2)] {
            state.set_layer(requested);
            assert_eq!(state.layer(), expected);
        }
    }

    #[test]
    fn keyboard_ui_state_owns_and_validates_punctuation_keys() {
        let mut state = KeyboardUiState::default();
        assert_eq!(state.punctuation("left"), Some(','));
        assert_eq!(state.punctuation("right"), Some('.'));
        assert!(state.set_punctuation("left", '…'));
        assert_eq!(state.punctuation("left"), Some('…'));
        assert!(!state.set_punctuation("right", 'ё'));
        assert_eq!(state.punctuation("right"), Some('.'));
        assert!(!state.set_punctuation("unknown", '?'));
        assert_eq!(state.punctuation("unknown"), None);
    }

    #[test]
    fn keyboard_ui_state_auto_caps_updates_only_unlocked_shift() {
        let mut state = KeyboardUiState::default();
        state.set_automatic_caps(true);
        assert!(state.shifted());
        assert!(!state.caps_locked());

        state.set_shift(true, true);
        state.set_automatic_caps(false);
        assert!(state.shifted());
        assert!(state.caps_locked());

        state.set_shift(false, false);
        assert!(!state.shifted());
        assert!(!state.caps_locked());
    }

    #[test]
    fn symbol_layers_match_the_keyboard_catalog() {
        assert_eq!(symbol_rows(1), ["1234567890", "@#\u{0024}_&-+()/", "*\"':;!?"]);
        assert_eq!(symbol_rows(2), ["~\u{0060}|•√π÷×¶∆", "£€¥^°={}\\", "%©®™✓[]"]);
    }

    #[test]
    fn t9_groups_match_each_supported_language() {
        assert_eq!(t9_groups("en")[1], "ABC");
        assert_eq!(t9_groups("ru")[2], "ДЕЁЖЗ");
        assert_eq!(t9_groups("uk")[1], "АБВГҐ");
    }

    #[test]
    fn punctuation_catalog_contains_angle_brackets_and_quotes() {
        let options = punctuation_options();
        assert!(options.contains(&"<"));
        assert!(options.contains(&">"));
        assert!(options.contains(&"\""));
        assert!(options.contains(&"'"));
    }

    #[test]
    fn t9_session_accepts_only_numeric_word_digits() {
        let mut session = T9Session::default();
        assert!(session.push_digit('4'));
        assert!(session.push_digit('3'));
        assert!(!session.push_digit('1'));
        assert!(!session.push_digit('0'));
        assert_eq!(session.sequence(), "43");
    }

    #[test]
    fn t9_session_backspace_and_clear() {
        let mut session = T9Session::default();
        for digit in "43556".chars() { session.push_digit(digit); }
        session.backspace();
        assert_eq!(session.sequence(), "4355");
        session.clear();
        assert!(session.sequence().is_empty());
    }

    #[test]
    fn t9_session_has_a_bounded_sequence() {
        let mut session = T9Session::default();
        for _ in 0..32 { assert!(session.push_digit('2')); }
        assert!(!session.push_digit('3'));
        assert_eq!(session.sequence().len(), 32);
    }

    #[test]
    fn language_codes_round_trip() {
        for code in ["en", "ru", "uk"] {
            assert_eq!(Language::from_code(code).unwrap().code(), code);
        }
        assert_eq!(Language::from_code("de"), None);
    }

    #[test]
    fn layouts_keep_original_letter_rows() {
        assert_eq!(Language::English.rows(), ["qwertyuiop", "asdfghjkl", "zxcvbnm"]);
        assert_eq!(Language::Russian.rows(), ["йцукенгшщзх", "фывапролджэ", "ячсмитьбю"]);
        assert_eq!(Language::Ukrainian.rows(), ["йцукенгшщзхї", "фівапролджє", "ячсмитьбюґ"]);
    }

    #[test]
    fn language_cycle_skips_disabled_languages() {
        assert_eq!(
            Language::English.next_enabled(&enabled(&["en", "uk"])),
            Language::Ukrainian
        );
        assert_eq!(
            Language::Ukrainian.next_enabled(&enabled(&["en", "uk"])),
            Language::English
        );
    }

    #[test]
    fn language_cycle_moves_backward_in_original_order() {
        assert_eq!(
            Language::Ukrainian.next_enabled_direction(&enabled(&["uk", "ru", "en"]), -1),
            Language::English
        );
        assert_eq!(
            Language::English.next_enabled_direction(&enabled(&["uk", "ru", "en"]), -1),
            Language::Russian
        );
    }
    #[test]
    fn language_cycle_keeps_current_when_none_are_enabled() {
        assert_eq!(
            Language::Russian.next_enabled(&enabled(&[])),
            Language::Russian
        );
    }

    #[test]
    fn punctuation_defaults_and_customization_are_independent() {
        let mut punctuation = PunctuationConfig::default();
        assert_eq!((punctuation.left, punctuation.right), (',', '.'));
        punctuation.set_left('!');
        assert_eq!((punctuation.left, punctuation.right), ('!', '.'));
        punctuation.set_right('?');
        assert_eq!((punctuation.left, punctuation.right), ('!', '?'));
    }
}
