use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::Serialize;

#[derive(Debug, Serialize, PartialEq)]
struct Candidate {
    word: String,
    score: f32,
}

/// Rank a caller-provided candidate list against the current partial word.
/// The function is deliberately dictionary-agnostic: the Android layer owns
/// dictionary/privacy policy; Rust only performs the CPU-heavy ranking.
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

            Some(Candidate {
                word: word.to_owned(),
                score,
            })
        })
        .collect();

    ranked.sort_by(|a, b| {
        b.score
            .total_cmp(&a.score)
            .then_with(|| a.word.to_lowercase().cmp(&b.word.to_lowercase()))
    });
    ranked.dedup_by(|a, b| a.word.eq_ignore_ascii_case(&b.word));
    ranked.truncate(limit);
    ranked
}

#[no_mangle]
pub extern "system" fn Java_com_lev_expressive_RustCore_rankCandidates(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
    candidates_json: JString,
) -> jstring {
    let result = (|| -> Result<String, Box<dyn std::error::Error>> {
        let input: String = env.get_string(&input)?.into();
        let raw: String = env.get_string(&candidates_json)?.into();
        let candidates: Vec<String> = serde_json::from_str(&raw)?;
        Ok(serde_json::to_string(&rank_candidates(&input, &candidates, 5))?)
    })()
    .unwrap_or_else(|_| "[]".to_owned());

    env.new_string(result)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_and_prefix_matches_rank_first() {
        let words = vec![
            "world".to_owned(),
            "hello".to_owned(),
            "help".to_owned(),
            "held".to_owned(),
        ];
        let result = rank_candidates("hel", &words, 3);
        assert_eq!(result[0].word, "hello");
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
}
