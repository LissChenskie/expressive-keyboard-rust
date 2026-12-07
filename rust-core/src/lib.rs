mod keyboard;

use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jint, jstring};
use jni::JNIEnv;
use serde::Serialize;
use std::collections::{HashMap, HashSet};
use std::fs;
use std::sync::{Mutex, OnceLock};

/// Return the three letter rows for a language as a JSON string.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardRowsNative(
    mut env: JNIEnv,
    _this: JObject,
    language: JString,
) -> jstring {
    let json = (|| -> Result<String, Box<dyn std::error::Error>> {
        let code: String = env.get_string(&language)?.into();
        let Some(language) = keyboard::Language::from_code(&code) else {
            return Ok("[]".to_owned());
        };
        Ok(serde_json::to_string(&language.rows())?)
    })().unwrap_or_else(|_| "[]".to_owned());
    env.new_string(json).map(|value| value.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Return the requested symbol layer as a JSON array of rows.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardSymbolRowsNative(
    mut env: JNIEnv,
    _this: JObject,
    layer: jint,
) -> jstring {
    let rows = keyboard::symbol_rows(layer.clamp(1, 2) as u8);
    let json = serde_json::to_string(&rows).unwrap_or_else(|_| "[]".to_owned());
    env.new_string(json).map(|value| value.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Return T9 letter groups for the selected language as a JSON array.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_t9GroupsNative(
    mut env: JNIEnv,
    _this: JObject,
    language: JString,
) -> jstring {
    let json = (|| -> Result<String, Box<dyn std::error::Error>> {
        let language: String = env.get_string(&language)?.into();
        Ok(serde_json::to_string(&keyboard::t9_groups(&language))?)
    })().unwrap_or_else(|_| "[]".to_owned());
    env.new_string(json).map(|value| value.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Return the canonical list of punctuation alternatives as JSON.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_punctuationOptionsNative(
    mut env: JNIEnv,
    _this: JObject,
) -> jstring {
    let json = serde_json::to_string(keyboard::punctuation_options())
        .unwrap_or_else(|_| "[]".to_owned());
    env.new_string(json).map(|value| value.into_raw()).unwrap_or(std::ptr::null_mut())
}

/// Select the next enabled language in the requested direction.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_nextLanguageNative(
    mut env: JNIEnv,
    _this: JObject,
    current: JString,
    enabled_json: JString,
    direction: jint,
) -> jstring {
    let code = (|| -> Result<String, Box<dyn std::error::Error>> {
        let current: String = env.get_string(&current)?.into();
        let enabled_json: String = env.get_string(&enabled_json)?.into();
        let Some(language) = keyboard::Language::from_code(&current) else {
            return Ok(current);
        };
        let enabled: Vec<String> = serde_json::from_str(&enabled_json).unwrap_or_default();
        Ok(language.next_enabled_direction(&enabled, direction).code().to_owned())
    })().unwrap_or_else(|_| "uk".to_owned());
    env.new_string(code).map(|value| value.into_raw()).unwrap_or(std::ptr::null_mut())
}

static ACTIVE_T9_SESSION: OnceLock<Mutex<keyboard::T9Session>> = OnceLock::new();

fn t9_session_slot() -> &'static Mutex<keyboard::T9Session> {
    ACTIVE_T9_SESSION.get_or_init(|| Mutex::new(keyboard::T9Session::default()))
}

/// Append one numeric T9 digit and return the updated sequence.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_t9AppendDigitNative(
    mut env: JNIEnv,
    _this: JObject,
    digit: JString,
) -> jstring {
    let result = (|| -> Result<String, Box<dyn std::error::Error>> {
        let digit: String = env.get_string(&digit)?.into();
        let mut session = t9_session_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if digit.chars().count() == 1 {
            if let Some(ch) = digit.chars().next() {
                session.push_digit(ch);
            }
        }
        Ok(session.sequence().to_owned())
    })().unwrap_or_default();
    env.new_string(result)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Remove the last digit from the T9 sequence and return the updated sequence.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_t9BackspaceNative(
    mut env: JNIEnv,
    _this: JObject,
) -> jstring {
    let result = {
        let mut session = t9_session_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        session.backspace();
        session.sequence().to_owned()
    };
    env.new_string(result)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Clear and return the T9 sequence.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_t9ResetNative(
    mut env: JNIEnv,
    _this: JObject,
) -> jstring {
    let result = {
        let mut session = t9_session_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        session.clear();
        session.sequence().to_owned()
    };
    env.new_string(result)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Read the current T9 sequence.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_t9CurrentSequenceNative(
    mut env: JNIEnv,
    _this: JObject,
) -> jstring {
    let result = {
        let session = t9_session_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        session.sequence().to_owned()
    };
    env.new_string(result)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

static ACTIVE_KEYBOARD_UI_STATE: OnceLock<Mutex<keyboard::KeyboardUiState>> = OnceLock::new();

fn keyboard_ui_state_slot() -> &'static Mutex<keyboard::KeyboardUiState> {
    ACTIVE_KEYBOARD_UI_STATE.get_or_init(|| Mutex::new(keyboard::KeyboardUiState::default()))
}

fn keyboard_ui_flags(state: &keyboard::KeyboardUiState) -> jint {
    (if state.shifted() { 1 } else { 0 }) |
        (if state.caps_locked() { 2 } else { 0 })
}

/// Store the active symbol layer in the Rust-owned keyboard UI state.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardUiSetLayerNative(
    _env: JNIEnv,
    _this: JObject,
    layer: jint,
) -> jint {
    let mut state = keyboard_ui_state_slot()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    state.set_layer(layer);
    state.layer() as jint
}

/// Set Shift/Caps Lock explicitly and return the packed state flags.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardUiSetShiftNative(
    _env: JNIEnv,
    _this: JObject,
    shifted: jboolean,
    caps_locked: jboolean,
) -> jint {
    let mut state = keyboard_ui_state_slot()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    state.set_shift(shifted != 0, caps_locked != 0);
    keyboard_ui_flags(&state)
}

/// Apply editor cursor capitalization without overriding a user Caps Lock.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardUiSetAutoCapsNative(
    _env: JNIEnv,
    _this: JObject,
    shifted: jboolean,
) -> jint {
    let mut state = keyboard_ui_state_slot()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    state.set_automatic_caps(shifted != 0);
    keyboard_ui_flags(&state)
}

/// Cycle Shift through off, one-shot Shift, and Caps Lock.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardUiToggleShiftNative(
    _env: JNIEnv,
    _this: JObject,
) -> jint {
    let mut state = keyboard_ui_state_slot()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    state.toggle_shift();
    keyboard_ui_flags(&state)
}

/// Read the current Shift/Caps Lock state as a packed bit field.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardUiShiftFlagsNative(
    _env: JNIEnv,
    _this: JObject,
) -> jint {
    let state = keyboard_ui_state_slot()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    keyboard_ui_flags(&state)
}

/// Apply Shift to text in Rust and consume one-shot Shift atomically.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardUiConsumeShiftNative(
    mut env: JNIEnv,
    _this: JObject,
    text: JString,
) -> jstring {
    let text: String = match env.get_string(&text) {
        Ok(value) => value.into(),
        Err(_) => String::new(),
    };
    let formatted = {
        let mut state = keyboard_ui_state_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.consume_shift(&text)
    };
    env.new_string(formatted)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Update the left/right punctuation key using the Rust-owned canonical catalogue.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardPunctuationSetNative(
    mut env: JNIEnv,
    _this: JObject,
    side: JString,
    value: JString,
) -> jboolean {
    let side: String = match env.get_string(&side) {
        Ok(value) => value.into(),
        Err(_) => return 0,
    };
    let value: String = match env.get_string(&value) {
        Ok(value) => value.into(),
        Err(_) => return 0,
    };
    let mut chars = value.chars();
    let Some(character) = chars.next() else { return 0 };
    if chars.next().is_some() {
        return 0;
    }
    let mut state = keyboard_ui_state_slot()
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    if state.set_punctuation(&side, character) { 1 } else { 0 }
}

/// Read the selected left/right punctuation key from the Rust-owned state.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_keyboardPunctuationGetNative(
    mut env: JNIEnv,
    _this: JObject,
    side: JString,
) -> jstring {
    let side: String = match env.get_string(&side) {
        Ok(value) => value.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let value = {
        let state = keyboard_ui_state_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        state.punctuation(&side).map(|character| character.to_string()).unwrap_or_default()
    };
    env.new_string(value)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn t9_english_mapping_matches_classic_keypad() {
        assert_eq!(t9_code("hello", "en").as_deref(), Some("43556"));
    }

    #[test]
    fn t9_russian_mapping_handles_cyrillic() {
        assert_eq!(t9_code("привет", "ru").as_deref(), Some("564236"));
    }

    #[test]
    fn t9_ukrainian_mapping_handles_cyrillic() {
        assert_eq!(t9_code("привіт", "uk").as_deref(), Some("664247"));
        assert_eq!(t9_code("ґанок", "uk").as_deref(), Some("22565"));
    }

    #[test]
    fn t9_index_ranks_by_word_frequency() {
        let index = build_t9_index(
            r#"hello 100
gekko 50
world 90"#,
            "en",
        );
        let candidates = index.get("43556").unwrap();
        assert_eq!(candidates[0].word, "hello");
        assert_eq!(candidates[1].word, "gekko");
    }

    #[test]
    fn original_autocomplete_keeps_prefix_completions_in_frequency_order() {
        let words = vec!["hell".to_owned(), "hello".to_owned(), "help".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("hell", "en", &words, &ranks);
        assert_eq!(result.list, vec!["hell".to_owned(), "hello".to_owned()]);
        assert_eq!(result.fix, None);
    }

    #[test]
    fn original_autocorrect_fixes_a_missing_letter() {
        let words = vec!["hello".to_owned(), "help".to_owned(), "world".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("helo", "en", &words, &ranks);
        assert_eq!(result.fix.as_deref(), Some("hello"));
        assert_eq!(result.list[0], "hello");
    }

    #[test]
    fn original_autocorrect_weights_adjacent_keyboard_keys() {
        let words = vec!["hello".to_owned(), "world".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("gello", "en", &words, &ranks);
        assert_eq!(result.fix.as_deref(), Some("hello"));
    }

    #[test]
    fn original_autocorrect_recognizes_transposed_letters() {
        let words = vec!["hello".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("hlelo", "en", &words, &ranks);
        assert_eq!(result.fix.as_deref(), Some("hello"));
    }

    #[test]
    fn original_autocorrect_recognizes_an_extra_letter() {
        let words = vec!["hello".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("helllo", "en", &words, &ranks);
        assert_eq!(result.fix.as_deref(), Some("hello"));
    }

    #[test]
    fn original_autocorrect_preserves_initial_capitalization() {
        let words = vec!["hello".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("Helo", "en", &words, &ranks);
        assert_eq!(result.fix.as_deref(), Some("Hello"));
    }

    #[test]
    fn original_english_shortcut_and_case_rules_are_preserved() {
        let words = vec!["hello".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("IM", "en", &words, &ranks);
        assert_eq!(result.fix.as_deref(), Some("I'M"));
        assert_eq!(result.list[0], "I'M");
    }

    #[test]
    fn english_short_forms_are_preloaded_as_safe_completions() {
        let (words, ranks) = build_autocomplete_index("", "en");
        let result = compute_word_suggestions("don", "en", &words, &ranks);
        assert_eq!(result.list, vec!["don".to_owned(), "don't".to_owned()]);
        let contraction = compute_word_suggestions("don't", "en", &words, &ranks);
        assert_eq!(contraction.fix, None);
    }

    #[test]
    fn common_russian_slang_is_not_autocorrected() {
        let result = compute_word_suggestions("щас", "ru", &[], &HashMap::new());
        assert_eq!(result.fix, None);
        assert_eq!(result.list, vec!["щас".to_owned()]);
    }
}


#[derive(Debug, Clone, Serialize)]
struct T9Candidate {
    word: String,
    frequency: i64,
}

type T9Index = HashMap<String, Vec<T9Candidate>>;

struct ActiveDictionary {
    language: String,
    t9_index: T9Index,
    // These words retain the dictionary's frequency order, matching the original
    // keyboard's prefix-completion and typo-correction ranking.
    words: Vec<String>,
    ranks: HashMap<String, usize>,
}

#[derive(Debug, Serialize)]
struct SuggestionPayload {
    input: String,
    list: Vec<String>,
    fix: Option<String>,
}

fn normalize_word(word: &str) -> String {
    word.to_lowercase().replace('ё', "е")
}

fn is_dictionary_word(word: &str) -> bool {
    !word.is_empty()
        && word.chars().all(|ch| ch.is_alphabetic() || ch == '\'' || ch == '’' || ch == '-')
}

const EN_SHORT_WORDS: &str = "don't i'm it's can't that's you're i'll didn't what's let's i've doesn't isn't we're there's won't he's they're she's wasn't couldn't wouldn't haven't you'll aren't i'd shouldn't you've we'll who's here's weren't we've they'll hasn't ain't you'd where's how's he'll she'll they've they'd we'd y'all";

fn build_autocomplete_index(contents: &str, language: &str) -> (Vec<String>, HashMap<String, usize>) {
    let mut words = Vec::new();
    let mut ranks = HashMap::new();
    let mut seen = HashSet::new();

    // The original keyboard puts common English contractions before the main
    // frequency list so they are available as both completions and safe words.
    if language == "en" {
        for word in EN_SHORT_WORDS.split_whitespace() {
            let word = word.to_owned();
            let normalized = normalize_word(&word);
            if seen.insert(normalized.clone()) {
                ranks.insert(normalized, words.len());
                words.push(word);
            }
        }
    }

    for line in contents.lines() {
        let Some(word) = line.split_whitespace().next() else { continue };
        if !is_dictionary_word(word) {
            continue;
        }
        let word = word.to_lowercase();
        let normalized = normalize_word(&word);
        if seen.insert(normalized.clone()) {
            ranks.insert(normalized, words.len());
            words.push(word);
        }
    }

    (words, ranks)
}

fn is_safe_slang(word: &str, language: &str) -> bool {
    let slang = match language {
        "en" => "ok okay lol omg btw idk tbh imo lmao brb ty np pls plz thx ya yea yeah nah gonna wanna gotta bruh fr ngl rn tho cuz ur u gg wyd hbu ikr smh",
        "ru" => "ок окей спс пж пжлст хз кст мб крч кароч норм оч прив пон чел щас лол кек имхо лс тг тгк гс дз инст тикток мем рил кринж вайб изи го ладн нзч сс збс плз ясн",
        "uk" => "ок окей дякую спс будь ласка пж хз кст мб крч норм лол мем вайб го",
        _ => "",
    };
    slang.split_whitespace().any(|item| item == word)
}

fn english_forced_fix(word: &str) -> Option<&'static str> {
    Some(match word {
        "i" => "I",
        "im" => "I'm",
        "ive" => "I've",
        "ill" => "I'll",
        "id" => "I'd",
        "dont" => "don't",
        "cant" => "can't",
        "didnt" => "didn't",
        "doesnt" => "doesn't",
        "isnt" => "isn't",
        "wasnt" => "wasn't",
        "thats" => "that's",
        "whats" => "what's",
        "youre" => "you're",
        "theyre" => "they're",
        "couldnt" => "couldn't",
        "wouldnt" => "wouldn't",
        "shouldnt" => "shouldn't",
        "havent" => "haven't",
        "arent" => "aren't",
        "werent" => "weren't",
        "hasnt" => "hasn't",
        "lets" => "let's",
        "wont" => "won't",
        "theres" => "there's",
        "heres" => "here's",
        _ => return None,
    })
}

fn keyboard_rows(language: &str) -> &'static [&'static str] {
    match language {
        "ru" => &["йцукенгшщзх", "фывапролджэ", "ячсмитьбю"],
        "uk" => &["йцукенгшщзхї", "фівапролджє", "ячсмитьбюґ"],
        _ => &["qwertyuiop", "asdfghjkl", "zxcvbnm"],
    }
}

fn are_adjacent_keys(a: char, b: char, language: &str) -> bool {
    let rows = keyboard_rows(language);
    for (row_index, row) in rows.iter().enumerate() {
        let chars: Vec<char> = row.chars().collect();
        let Some(column) = chars.iter().position(|ch| *ch == a) else { continue };

        if column > 0 && chars[column - 1] == b {
            return true;
        }
        if column + 1 < chars.len() && chars[column + 1] == b {
            return true;
        }

        for other_row in [row_index.checked_sub(1), (row_index + 1 < rows.len()).then_some(row_index + 1)]
            .into_iter()
            .flatten()
        {
            let other: Vec<char> = rows[other_row].chars().collect();
            let start = column.saturating_sub(1);
            let end = (column + 1).min(other.len().saturating_sub(1));
            if start <= end && other[start..=end].contains(&b) {
                return true;
            }
        }
        return false;
    }
    false
}

// Same one-edit rules as the original: missing letters and transpositions are
// strongest, adjacent-key substitutions are preferred over unrelated keys.
// Compare UTF-8 words as Unicode characters without allocating a Vec<char>
// for every dictionary entry visited by the typo scanner.
fn near_one_penalty(a: &[char], b: &str, language: &str) -> f64 {
    let la = a.len();
    let lb = b.chars().count();
    if la.abs_diff(lb) > 1 || a.iter().copied().eq(b.chars()) {
        return 0.0;
    }

    let mut i = 0;
    while i < la && i < lb && b.chars().nth(i) == Some(a[i]) {
        i += 1;
    }

    if la == lb {
        if a[i.saturating_add(1)..].iter().copied().eq(b.chars().skip(i + 1)) {
            if i < la {
                if let Some(other) = b.chars().nth(i) {
                    if are_adjacent_keys(a[i], other, language) {
                        return 2.5;
                    }
                }
            }
            return 5.0;
        }
        if i + 1 < la
            && b.chars().nth(i + 1) == Some(a[i])
            && b.chars().nth(i) == Some(a[i + 1])
            && a[i + 2..].iter().copied().eq(b.chars().skip(i + 2))
        {
            return 1.0;
        }
        return 0.0;
    }

    if la > lb && i < la && a[i + 1..].iter().copied().eq(b.chars().skip(i)) {
        return 3.0;
    }
    if la < lb && i < lb && a[i..].iter().copied().eq(b.chars().skip(i + 1)) {
        return 1.0;
    }
    0.0
}

fn match_case(source: &str, candidate: &str) -> String {
    let all_upper = source.chars().count() > 1
        && source.to_uppercase() == source
        && source.to_lowercase() != source;
    if all_upper {
        return candidate.to_uppercase();
    }
    if source.chars().next().is_some_and(char::is_uppercase) {
        let mut chars = candidate.chars();
        if let Some(first) = chars.next() {
            return first.to_uppercase().collect::<String>() + chars.as_str();
        }
    }
    candidate.to_owned()
}

// Upstream DICT_BAD: profanity is accepted as a valid word but is never offered
// as a completion or a correction (data copied from upstream dict.js).
fn is_bad_candidate(word: &str, language: &str) -> bool {
    use std::sync::OnceLock;
    static EN: OnceLock<HashSet<&'static str>> = OnceLock::new();
    static RU: OnceLock<HashSet<&'static str>> = OnceLock::new();
    let set = match language {
        "en" => EN.get_or_init(|| include_str!("../data/bad_en.txt").split_whitespace().collect()),
        "ru" => RU.get_or_init(|| include_str!("../data/bad_ru.txt").split_whitespace().collect()),
        _ => return !is_dictionary_word(word),
    };
    !is_dictionary_word(word) || set.contains(word)
}

fn compute_word_suggestions(
    input: &str,
    language: &str,
    words: &[String],
    ranks: &HashMap<String, usize>,
) -> SuggestionPayload {
    let mut result = SuggestionPayload {
        input: input.to_owned(),
        list: Vec::new(),
        fix: None,
    };
    if input.trim().is_empty() || !matches!(language, "en" | "ru" | "uk") {
        return result;
    }

    let normalized = normalize_word(input);
    let normalized_chars: Vec<char> = normalized.chars().collect();
    let Some(first_letter) = normalized_chars.first() else { return result };
    if !first_letter.is_alphabetic() {
        return result;
    }

    let rank = ranks.get(&normalized).copied();
    let mut valid = rank.is_some() || is_safe_slang(&normalized, language);

    // Prefix completions stay in the source dictionary's frequency order.
    let mut completions = Vec::with_capacity(3);
    for word in words {
        if completions.len() >= 3 {
            break;
        }
        if word.chars().count() > normalized.chars().count()
            && word.starts_with(&normalized)
            && !is_bad_candidate(word, language)
        {
            completions.push(word.clone());
        }
    }

    let weak = rank.is_some_and(|r| {
        r > 15_000 && !is_bad_candidate(&normalized, language) && !is_safe_slang(&normalized, language)
    });

    let mut fixes: Vec<String> = Vec::new();
    if (rank.is_none() || weak) && normalized_chars.len() >= 2 {
        let mut candidates: Vec<(f64, String)> = Vec::with_capacity(12);
        for (index, word) in words.iter().enumerate() {
            if candidates.len() >= 12 {
                break;
            }
            if word == &normalized || is_bad_candidate(word, language) {
                continue;
            }
            let penalty = near_one_penalty(&normalized_chars, word, language);
            if penalty > 0.0 {
                candidates.push(((index as f64 + 50.0) * penalty, word.clone()));
            }
        }
        candidates.sort_by(|a, b| {
            a.0.total_cmp(&b.0).then_with(|| a.1.cmp(&b.1))
        });
        fixes = candidates.into_iter().take(3).map(|(_, word)| word).collect();

        if weak {
            fixes.retain(|word| {
                ranks.get(&normalize_word(word)).copied().unwrap_or(5_000) * 20 < rank.unwrap_or(0)
            });
            if !fixes.is_empty() {
                valid = false;
            }
        }
    }

    let forced = if language == "en" {
        english_forced_fix(&normalized)
            .filter(|fixed| input != *fixed)
            .map(str::to_owned)
    } else {
        None
    };
    if let Some(fixed) = forced.as_ref() {
        fixes.insert(0, fixed.clone());
        valid = false;
    }

    let fix = if let Some(forced_word) = forced.as_ref() {
        // upstream: the forced form is used as-is, upper-cased only for ALL-CAPS input
        let all_caps = input.chars().count() > 1 && input == input.to_uppercase() && input != input.to_lowercase();
        Some(if all_caps { forced_word.to_uppercase() } else { forced_word.clone() })
    } else if !valid && normalized_chars.len() >= 3 {
        fixes.first().map(|word| match_case(input, word))
    } else {
        None
    };

    let mut raw = Vec::with_capacity(7);
    if valid {
        raw.push(input.to_owned());
        raw.extend(completions);
    } else if !fixes.is_empty() {
        raw.push(fixes[0].clone());
        raw.push(input.to_owned());
        raw.extend(fixes.iter().skip(1).cloned());
        raw.extend(completions);
    } else {
        raw.push(input.to_owned());
        raw.extend(completions);
    }

    let mut seen = HashSet::new();
    for word in raw {
        let candidate = if forced.as_deref() == Some(word.as_str()) {
            fix.clone().unwrap_or_else(|| word.clone())
        } else if word == input {
            input.to_owned()
        } else {
            match_case(input, &word)
        };
        let key = candidate.to_lowercase();
        if seen.insert(key) {
            result.list.push(candidate);
        }
        if result.list.len() == 3 {
            break;
        }
    }
    result.fix = fix;
    result
}

fn t9_digit(ch: char, language: &str) -> Option<char> {
    let c = ch.to_lowercase().next()?;
    let groups: &[(&str, char)] = if language == "ru" {
        &[
            ("абвг", '2'), ("деёжз", '3'), ("ийкл", '4'), ("мноп", '5'),
            ("рсту", '6'), ("фхцч", '7'), ("шщъы", '8'), ("ьэюя", '9'),
        ]
    } else if language == "uk" {
        &[
            ("абвгґ", '2'), ("деєжз", '3'), ("иіїй", '4'), ("клмн", '5'),
            ("опрс", '6'), ("тхуф", '7'), ("цчшщ", '8'), ("ьюя", '9'),
        ]
    } else {
        &[
            ("abc", '2'), ("def", '3'), ("ghi", '4'), ("jkl", '5'),
            ("mno", '6'), ("pqrs", '7'), ("tuv", '8'), ("wxyz", '9'),
        ]
    };
    groups.iter().find_map(|(letters, digit)| letters.contains(c).then_some(*digit))
}

fn t9_code(word: &str, language: &str) -> Option<String> {
    let mut result = String::with_capacity(word.len());
    for ch in word.chars() {
        result.push(t9_digit(ch, language)?);
    }
    (!result.is_empty()).then_some(result)
}

/// Load the frequency-ranked word list and build the classic numeric T9 index.
fn build_t9_index(contents: &str, language: &str) -> T9Index {
    let mut index: T9Index = HashMap::new();
    for line in contents.lines() {
        let mut fields = line.split_whitespace();
        let Some(word) = fields.next() else { continue };
        let Some(count) = fields.next().and_then(|v| v.parse::<i64>().ok()) else { continue };
        if let Some(code) = t9_code(word, language) {
            index.entry(code).or_default().push(T9Candidate {
                word: word.to_owned(),
                frequency: count,
            });
        }
    }
    for candidates in index.values_mut() {
        candidates.sort_by(|a, b| b.frequency.cmp(&a.frequency).then_with(|| a.word.cmp(&b.word)));
        candidates.dedup_by(|a, b| a.word.eq_ignore_ascii_case(&b.word));
        candidates.truncate(12);
    }
    index
}

static ACTIVE_DICTIONARY: OnceLock<Mutex<Option<ActiveDictionary>>> = OnceLock::new();

fn dictionary_slot() -> &'static Mutex<Option<ActiveDictionary>> {
    ACTIVE_DICTIONARY.get_or_init(|| Mutex::new(None))
}

/// Load one language dictionary. Only one language is kept in memory at a time
/// because this keyboard targets low-memory Android devices.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_loadDictionaryNative(
    mut env: JNIEnv,
    _this: JObject,
    language: JString,
    path: JString,
) -> jboolean {
    let loaded = (|| -> Result<bool, Box<dyn std::error::Error>> {
        let language: String = env.get_string(&language)?.into();
        let path: String = env.get_string(&path)?.into();

        if language != "uk" && language != "ru" && language != "en" {
            return Ok(false);
        }

        let contents = fs::read_to_string(&path)?;
        let t9_index = build_t9_index(&contents, &language);
        let (words, ranks) = build_autocomplete_index(&contents, &language);
        let mut active = dictionary_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        *active = Some(ActiveDictionary {
            language,
            t9_index,
            words,
            ranks,
        });
        Ok(true)
    })();

    if matches!(loaded, Ok(true)) { 1 } else { 0 }
}

/// Return word completions and the original keyboard's ranked correction candidate.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_suggestNative(
    mut env: JNIEnv,
    _this: JObject,
    input: JString,
    language: JString,
) -> jstring {
    let json = (|| -> Result<String, Box<dyn std::error::Error>> {
        let input: String = env.get_string(&input)?.into();
        let language: String = env.get_string(&language)?.into();
        let active = dictionary_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let Some(active) = active.as_ref() else {
            return Ok(serde_json::to_string(&SuggestionPayload {
                input: input.clone(),
                list: Vec::new(),
                fix: None,
            })?);
        };
        if active.language != language {
            return Ok(serde_json::to_string(&SuggestionPayload {
                input: input.clone(),
                list: Vec::new(),
                fix: None,
            })?);
        }
        let payload = compute_word_suggestions(&input, &language, &active.words, &active.ranks);
        Ok(serde_json::to_string(&payload)?)
    })().unwrap_or_else(|_| r#"{"input":"","list":[],"fix":null}"#.to_owned());

    env.new_string(json)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Apply precisely the same correction that is marked as best in the suggestions.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_correctNative(
    mut env: JNIEnv,
    _this: JObject,
    input: JString,
    language: JString,
) -> jstring {
    let corrected = (|| -> Result<String, Box<dyn std::error::Error>> {
        let input: String = env.get_string(&input)?.into();
        let language: String = env.get_string(&language)?.into();
        let active = dictionary_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let Some(active) = active.as_ref() else { return Ok(String::new()) };
        if active.language != language {
            return Ok(String::new());
        }
        let result = compute_word_suggestions(&input, &language, &active.words, &active.ranks);
        Ok(result.fix.unwrap_or_default())
    })().unwrap_or_default();

    env.new_string(corrected)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Return T9 candidates for a numeric key sequence (2-9), ordered by frequency.
#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_t9SuggestionsNative(
    mut env: JNIEnv,
    _this: JObject,
    sequence: JString,
    language: JString,
) -> jstring {
    let json = (|| -> Result<String, Box<dyn std::error::Error>> {
        let sequence: String = env.get_string(&sequence)?.into();
        let language: String = env.get_string(&language)?.into();
        if sequence.len() < 2 || !sequence.chars().all(|c| ('2'..='9').contains(&c)) {
            return Ok("[]".to_owned());
        }

        let active = dictionary_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let Some(active) = active.as_ref() else { return Ok("[]".to_owned()) };
        if active.language != language {
            return Ok("[]".to_owned());
        }
        let words: Vec<String> = active
            .t9_index
            .get(&sequence)
            .map(|items| items.iter().take(3).map(|item| item.word.clone()).collect())
            .unwrap_or_default();
        Ok(serde_json::to_string(&words)?)
    })().unwrap_or_else(|_| "[]".to_owned());

    env.new_string(json)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod upstream_differential {
    use super::*;
    use std::path::PathBuf;

    // Expected values were produced by running the *upstream* keyboard.html `computeSug`
    // (NFT-BOBRS/expressive-keyboard @ da58094) under Node with upstream dict.js.
    // The Rust port must reproduce them exactly on the same dictionary data.
    #[test]
    fn suggestions_match_upstream_javascript_on_recorded_cases() {
        let root = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
        let dicts = root.join("../app/src/main/assets/dictionaries");
        let en = build_autocomplete_index(&std::fs::read_to_string(dicts.join("en-upstream.txt")).unwrap(), "en");
        let ru = build_autocomplete_index(&std::fs::read_to_string(dicts.join("ru-upstream.txt")).unwrap(), "ru");
        let cases: Vec<serde_json::Value> = serde_json::from_str(
            &std::fs::read_to_string(root.join("tests/fixtures/upstream_suggestions.json")).unwrap(),
        ).unwrap();
        let mut failures = Vec::new();
        for c in &cases {
            let w = c["w"].as_str().unwrap();
            let lw = w.to_lowercase();
            let lang = if lw.chars().any(|ch| ('а'..='я').contains(&ch) || ch == 'ё') { "ru" } else { "en" };
            let idx = if lang == "en" { &en } else { &ru };
            let r = compute_word_suggestions(w, lang, &idx.0, &idx.1);
            let want_list: Vec<String> = c["list"].as_array().unwrap().iter().map(|x| x.as_str().unwrap().to_owned()).collect();
            let want_fix = c["fix"].as_str().map(str::to_owned);
            if r.list != want_list || r.fix != want_fix {
                failures.push(format!("{w}: want {want_list:?}/{want_fix:?}, got {:?}/{:?}", r.list, r.fix));
            }
        }
        assert!(failures.is_empty(), "{} mismatches:\n{}", failures.len(), failures.join("\n"));
    }
}
