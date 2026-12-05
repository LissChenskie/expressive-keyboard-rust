use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jstring};
use jni::JNIEnv;
use serde::Serialize;
use std::collections::HashMap;
use std::fs;
use std::sync::{Mutex, OnceLock};
use symspell::{SymSpell, UnicodeStringStrategy, Verbosity};

#[derive(Debug, Serialize, PartialEq)]
pub struct Candidate {
    pub word: String,
    pub score: f32,
}

/// Rank a caller-provided candidate list against the current partial word.
/// The Android layer owns dictionary and privacy policy; Rust performs ranking.
pub fn rank_candidates(input: &str, candidates: &[String], limit: usize) -> Vec<Candidate> {
    let needle = input.trim().to_lowercase();
    if needle.is_empty() || limit == 0 {
        return Vec::new();
    }

    let mut ranked: Vec<Candidate> = candidates
        .iter()
        .filter_map(|word| {
            let word = word.trim();
            if word.is_empty() {
                return None;
            }

            let folded = word.to_lowercase();
            let similarity = strsim::normalized_levenshtein(&needle, &folded) as f32;
            let prefix_bonus = if folded.starts_with(&needle) { 0.18 } else { 0.0 };
            let length_penalty = ((folded.chars().count() as isize - needle.chars().count() as isize)
                .unsigned_abs() as f32 * 0.025).min(0.20);
            let score = (similarity + prefix_bonus - length_penalty).clamp(0.0, 1.0);

            Some(Candidate { word: word.to_owned(), score })
        })
        .collect();

    ranked.sort_by(|a, b| {
        b.score.total_cmp(&a.score)
            .then_with(|| a.word.to_lowercase().cmp(&b.word.to_lowercase()))
    });
    ranked.dedup_by(|a, b| a.word.eq_ignore_ascii_case(&b.word));
    ranked.truncate(limit);
    ranked
}

#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_rankCandidatesNative(
    mut env: JNIEnv,
    _this: JObject,
    input: JString,
    candidates_json: JString,
) -> jstring {
    let result = (|| -> Result<String, Box<dyn std::error::Error>> {
        let input: String = env.get_string(&input)?.into();
        let raw: String = env.get_string(&candidates_json)?.into();
        let candidates: Vec<String> = serde_json::from_str(&raw)?;
        Ok(serde_json::to_string(&rank_candidates(&input, &candidates, 5))?)
    })().unwrap_or_else(|_| "[]".to_owned());

    env.new_string(result)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn prefix_matches_rank_ahead_of_unrelated_words() {
        let words = vec!["world".to_owned(), "hello".to_owned(), "help".to_owned(), "held".to_owned()];
        let result = rank_candidates("hel", &words, 3);
        assert_eq!(result.len(), 3);
        assert!(result.iter().all(|candidate| candidate.word.starts_with("hel")));
        assert!(result[0].score >= result[1].score);
    }

    #[test]
    fn typo_is_ranked_without_panicking() {
        let words = vec!["привет".to_owned(), "пока".to_owned(), "приветь".to_owned()];
        let result = rank_candidates("привт", &words, 2);
        assert_eq!(result[0].word, "привет");
    }

    #[test]
    fn empty_input_returns_no_suggestions() {
        assert!(rank_candidates("  ", &["hello".to_owned()], 5).is_empty());
    }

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
}


#[derive(Debug, Serialize)]
struct NativeSuggestion {
    word: String,
    distance: i64,
    frequency: i64,
}

#[derive(Debug, Clone, Serialize)]
struct T9Candidate {
    word: String,
    frequency: i64,
}

type T9Index = HashMap<String, Vec<T9Candidate>>;
type ActiveDictionary = (String, SymSpell<UnicodeStringStrategy>, T9Index);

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
        let mut dictionary: SymSpell<UnicodeStringStrategy> = SymSpell::default();
        if !dictionary.load_dictionary(&path, 0, 1, " ") {
            return Ok(false);
        }

        let mut active = dictionary_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        *active = Some((language, dictionary, t9_index));
        Ok(true)
    })();

    if matches!(loaded, Ok(true)) { 1 } else { 0 }
}

/// Return word completions/corrections for the current token.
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
        let needle = input.trim().to_lowercase();
        if needle.chars().count() < 2 || !needle.chars().all(char::is_alphabetic) {
            return Ok("[]".to_owned());
        }

        let active = dictionary_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let Some((loaded_language, dictionary, _)) = active.as_ref() else {
            return Ok("[]".to_owned());
        };
        if loaded_language != &language {
            return Ok("[]".to_owned());
        }

        let mut matches = dictionary.lookup(&needle, Verbosity::All, 2);
        matches.retain(|item| !item.term.eq_ignore_ascii_case(&needle));
        matches.sort_by(|a, b| {
            a.distance.cmp(&b.distance)
                .then_with(|| b.count.cmp(&a.count))
                .then_with(|| a.term.cmp(&b.term))
        });
        matches.dedup_by(|a, b| a.term.eq_ignore_ascii_case(&b.term));
        let result: Vec<NativeSuggestion> = matches
            .into_iter()
            .take(3)
            .map(|item| NativeSuggestion {
                word: item.term,
                distance: item.distance,
                frequency: item.count,
            })
            .collect();
        Ok(serde_json::to_string(&result)?)
    })().unwrap_or_else(|_| "[]".to_owned());

    env.new_string(json)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

/// Conservative autocorrection: only change an unknown word when SymSpell
/// finds an unambiguous one-edit match. The caller handles editor context.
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
        let needle = input.trim().to_lowercase();
        if needle.chars().count() < 4 || !needle.chars().all(char::is_alphabetic) {
            return Ok(String::new());
        }

        let active = dictionary_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let Some((loaded_language, dictionary, _)) = active.as_ref() else {
            return Ok(String::new());
        };
        if loaded_language != &language {
            return Ok(String::new());
        }

        let mut matches = dictionary.lookup(&needle, Verbosity::Top, 2);
        matches.sort_by(|a, b| {
            a.distance.cmp(&b.distance)
                .then_with(|| b.count.cmp(&a.count))
        });
        let Some(best) = matches.first() else {
            return Ok(String::new());
        };
        if best.distance != 1 || best.term.eq_ignore_ascii_case(&needle) {
            return Ok(String::new());
        }

        let mut result = best.term.clone();
        if input.chars().next().is_some_and(char::is_uppercase) {
            let mut chars = result.chars();
            if let Some(first) = chars.next() {
                result = first.to_uppercase().collect::<String>() + chars.as_str();
            }
        }
        Ok(result)
    })().unwrap_or_default();

    env.new_string(corrected)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}


/// Return T9 candidates for a numeric key sequence (2-9).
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
        let Some((loaded_language, _, index)) = active.as_ref() else {
            return Ok("[]".to_owned());
        };
        if loaded_language != &language {
            return Ok("[]".to_owned());
        }
        let words: Vec<String> = index
            .get(&sequence)
            .map(|items| items.iter().take(3).map(|item| item.word.clone()).collect())
            .unwrap_or_default();
        Ok(serde_json::to_string(&words)?)
    })().unwrap_or_else(|_| "[]".to_owned());

    env.new_string(json)
        .map(|value| value.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

