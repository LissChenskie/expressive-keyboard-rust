use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jstring};
use jni::JNIEnv;
use serde::Serialize;
use std::collections::{HashMap, HashSet};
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

    #[test]
    fn original_autocomplete_keeps_prefix_completions_in_frequency_order() {
        let words = vec!["hello".to_owned(), "help".to_owned(), "held".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("hel", "en", &words, &ranks);
        assert_eq!(&result.list[..3], &["hel", "hello", "help"]);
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
    fn original_english_shortcut_and_case_rules_are_preserved() {
        let words = vec!["hello".to_owned()];
        let ranks = words.iter().enumerate().map(|(i, w)| (w.clone(), i)).collect();
        let result = compute_word_suggestions("IM", "en", &words, &ranks);
        assert_eq!(result.fix.as_deref(), Some("I'M"));
        assert_eq!(result.list[0], "I'M");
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
    spellcheck: SymSpell<UnicodeStringStrategy>,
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
    !word.is_empty() && word.chars().all(char::is_alphabetic)
}

fn build_autocomplete_index(contents: &str) -> (Vec<String>, HashMap<String, usize>) {
    let mut words = Vec::new();
    let mut ranks = HashMap::new();
    let mut seen = HashSet::new();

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
fn near_one_penalty(a: &str, b: &str, language: &str) -> f64 {
    let a: Vec<char> = a.chars().collect();
    let b: Vec<char> = b.chars().collect();
    let la = a.len();
    let lb = b.len();
    if la.abs_diff(lb) > 1 {
        return 0.0;
    }

    let mut i = 0;
    while i < la && i < lb && a[i] == b[i] {
        i += 1;
    }

    if la == lb {
        if i + 1 <= la && a[i.saturating_add(1)..] == b[i.saturating_add(1)..] {
            if i < la && are_adjacent_keys(a[i], b[i], language) {
                return 2.5;
            }
            return 5.0;
        }
        if i + 1 < la
            && a[i] == b[i + 1]
            && a[i + 1] == b[i]
            && a[i + 2..] == b[i + 2..]
        {
            return 1.0;
        }
        return 0.0;
    }

    if la > lb && i < la && a[i + 1..] == b[i..] {
        return 3.0;
    }
    if la < lb && i < lb && a[i..] == b[i + 1..] {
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

fn is_bad_candidate(word: &str) -> bool {
    !is_dictionary_word(word)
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
    let Some(first_letter) = normalized.chars().next() else { return result };
    if !first_letter.is_alphabetic() {
        return result;
    }

    let rank = ranks.get(&normalized).copied();
    let mut valid = rank.is_some();

    // Prefix completions stay in the source dictionary's frequency order.
    let mut completions = Vec::with_capacity(3);
    for word in words {
        if completions.len() >= 3 {
            break;
        }
        if word.chars().count() > normalized.chars().count()
            && word.starts_with(&normalized)
            && !is_bad_candidate(word)
        {
            completions.push(word.clone());
        }
    }

    let weak = rank.is_some_and(|r| {
        r > 15_000 && !is_bad_candidate(&normalized) && !is_safe_slang(&normalized, language)
    });

    let mut fixes: Vec<String> = Vec::new();
    if (rank.is_none() || weak) && normalized.chars().count() >= 2 {
        let mut candidates: Vec<(f64, String)> = Vec::with_capacity(12);
        for (index, word) in words.iter().enumerate() {
            if candidates.len() >= 12 {
                break;
            }
            if word == &normalized || is_bad_candidate(word) {
                continue;
            }
            let penalty = near_one_penalty(&normalized, word, language);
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
        Some(match_case(input, forced_word))
    } else if !valid && normalized.chars().count() >= 3 {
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
        let (words, ranks) = build_autocomplete_index(&contents);
        let mut dictionary: SymSpell<UnicodeStringStrategy> = SymSpell::default();
        if !dictionary.load_dictionary(&path, 0, 1, " ") {
            return Ok(false);
        }

        let mut active = dictionary_slot()
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        *active = Some(ActiveDictionary {
            language,
            spellcheck: dictionary,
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
