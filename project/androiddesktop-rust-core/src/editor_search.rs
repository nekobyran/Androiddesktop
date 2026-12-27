//! UTF-16 aware editor search and replacement shared by the Android JNI bridge.
use crate::{jni_command_result, jni_int_array, jni_string_arg};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jintArray, jstring};
use jni::JNIEnv;
use regex::{NoExpand, Regex, RegexBuilder};
use std::sync::OnceLock;

const MODE_NORMAL: i32 = 0;
const MODE_WHOLE_WORD: i32 = 1;
const MODE_REGEX: i32 = 2;
const SELECTION_MISMATCH: &str = "Editor selection does not exactly match a search result";

#[derive(Clone, Copy)]
struct MatchInfo {
    ordinal: i32,
    start: i32,
    end: i32,
}

fn is_word_char(character: char) -> bool {
    static WORD_CHAR: OnceLock<Regex> = OnceLock::new();
    let mut buffer = [0u8; 4];
    let word_char =
        WORD_CHAR.get_or_init(|| Regex::new(r"\A\w\z").expect("word character regex must compile"));
    word_char.is_match(character.encode_utf8(&mut buffer))
}

fn whole_word_pattern(query: &str) -> String {
    let escaped = regex::escape(query);
    let mut pattern = String::with_capacity(escaped.len() + 4);
    if query.chars().next().is_some_and(is_word_char) {
        pattern.push_str(r"\b");
    }
    pattern.push_str(&escaped);
    if query.chars().last().is_some_and(is_word_char) {
        pattern.push_str(r"\b");
    }
    pattern
}

fn compile_pattern(query: &str, ignore_case: bool, mode: i32) -> Result<Regex, String> {
    let pattern = match mode {
        MODE_NORMAL => regex::escape(query),
        MODE_WHOLE_WORD => whole_word_pattern(query),
        MODE_REGEX => query.to_owned(),
        _ => return Err(format!("Unsupported editor search mode: {mode}")),
    };
    let mut builder = RegexBuilder::new(&pattern);
    builder.case_insensitive(ignore_case);
    builder
        .build()
        .map_err(|error| format!("Invalid editor regular expression: {error}"))
}

struct Utf16Cursor<'a> {
    text: &'a str,
    byte: usize,
    utf16: usize,
}

impl<'a> Utf16Cursor<'a> {
    fn new(text: &'a str) -> Self {
        Self {
            text,
            byte: 0,
            utf16: 0,
        }
    }

    fn advance_to(&mut self, byte: usize) -> usize {
        debug_assert!(byte >= self.byte && byte <= self.text.len());
        debug_assert!(self.text.is_char_boundary(byte));
        self.utf16 += self.text[self.byte..byte]
            .chars()
            .map(|character| character.len_utf16())
            .sum::<usize>();
        self.byte = byte;
        self.utf16
    }

    fn advance_match(&mut self, matched: regex::Match<'_>) -> (usize, usize) {
        let start = self.advance_to(matched.start());
        let end = self.advance_to(matched.end());
        (start, end)
    }
}

fn utf16_range_to_bytes(text: &str, start: i32, end: i32) -> Option<(usize, usize)> {
    if start < 0 || end < start {
        return None;
    }
    let start = start as usize;
    let end = end as usize;
    let mut utf16 = 0usize;
    let mut start_byte = (start == 0).then_some(0);
    let mut end_byte = (end == 0).then_some(0);
    if let (Some(start_byte), Some(end_byte)) = (start_byte, end_byte) {
        return Some((start_byte, end_byte));
    }
    for (byte, character) in text.char_indices() {
        utf16 += character.len_utf16();
        let next_byte = byte + character.len_utf8();
        if start_byte.is_none() && utf16 == start {
            start_byte = Some(next_byte);
        }
        if end_byte.is_none() && utf16 == end {
            end_byte = Some(next_byte);
        }
        if let (Some(start_byte), Some(end_byte)) = (start_byte, end_byte) {
            return Some((start_byte, end_byte));
        }
        if utf16 > end {
            return None;
        }
    }
    None
}

pub fn editor_search(
    text: &str,
    query: &str,
    ignore_case: bool,
    mode: i32,
    start: i32,
    end: i32,
    direction: i32,
) -> Result<[i32; 4], String> {
    let regex = compile_pattern(query, ignore_case, mode)?;
    let mut cursor = Utf16Cursor::new(text);
    let mut total = 0i32;
    let mut first = None;
    let mut last = None;
    let mut exact = None;
    let mut before_exact = None;
    let mut after_exact = None;
    let mut forward_from_end = None;
    let mut backward_from_start = None;

    for matched in regex.find_iter(text) {
        let (match_start, match_end) = cursor.advance_match(matched);
        total += 1;
        let current = MatchInfo {
            ordinal: total,
            start: match_start as i32,
            end: match_end as i32,
        };
        if exact.is_none() && current.start == start && current.end == end {
            exact = Some(current);
            before_exact = last;
        } else if exact.is_some() && after_exact.is_none() {
            after_exact = Some(current);
        }
        if current.start >= end && forward_from_end.is_none() {
            forward_from_end = Some(current);
        }
        if current.end <= start {
            backward_from_start = Some(current);
        }
        if first.is_none() {
            first = Some(current);
        }
        last = Some(current);
    }

    if total == 0 {
        return Ok([0, 0, -1, -1]);
    }
    if direction == 0 {
        return Ok(match exact {
            Some(current) => [total, current.ordinal, current.start, current.end],
            None => [total, 0, -1, -1],
        });
    }
    let chosen = if direction > 0 {
        if exact.is_some() {
            after_exact.or(first)
        } else {
            forward_from_end.or(first)
        }
    } else if exact.is_some() {
        before_exact.or(last)
    } else {
        backward_from_start.or(last)
    };
    Ok(match chosen {
        Some(current) => [total, current.ordinal, current.start, current.end],
        None => [total, 0, -1, -1],
    })
}

pub fn editor_replacement(
    text: &str,
    query: &str,
    ignore_case: bool,
    mode: i32,
    start: i32,
    end: i32,
    replacement: &str,
    all: bool,
) -> Result<String, String> {
    let regex = compile_pattern(query, ignore_case, mode)?;
    if all {
        let replaced = if mode == MODE_REGEX {
            regex.replace_all(text, replacement)
        } else {
            regex.replace_all(text, NoExpand(replacement))
        };
        return Ok(replaced.into_owned());
    }

    let Some((selection_start, selection_end)) = utf16_range_to_bytes(text, start, end) else {
        return Err(SELECTION_MISMATCH.to_owned());
    };
    let captures = regex
        .captures_at(text, selection_start)
        .ok_or_else(|| SELECTION_MISMATCH.to_owned())?;
    let Some(whole) = captures.get(0) else {
        return Err(SELECTION_MISMATCH.to_owned());
    };
    if whole.start() != selection_start || whole.end() != selection_end {
        return Err(SELECTION_MISMATCH.to_owned());
    }
    if mode != MODE_REGEX {
        return Ok(replacement.to_owned());
    }
    let mut output = String::new();
    captures.expand(replacement, &mut output);
    Ok(output)
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_editorSearch(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    query: JString,
    ignore_case: jboolean,
    mode: jint,
    start: jint,
    end: jint,
    direction: jint,
) -> jintArray {
    let result = (|| {
        let text = jni_string_arg(&mut env, &text, "editor search text")?;
        let query = jni_string_arg(&mut env, &query, "editor search query")?;
        editor_search(&text, &query, ignore_case != 0, mode, start, end, direction)
    })();
    match result {
        Ok(values) => jni_int_array(&mut env, &values, "Editor search"),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_DesktopCoreNative_editorReplacement(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    query: JString,
    ignore_case: jboolean,
    mode: jint,
    start: jint,
    end: jint,
    replacement: JString,
    all: jboolean,
) -> jstring {
    let result = (|| {
        let text = jni_string_arg(&mut env, &text, "editor replacement text")?;
        let query = jni_string_arg(&mut env, &query, "editor replacement query")?;
        let replacement = jni_string_arg(&mut env, &replacement, "editor replacement value")?;
        editor_replacement(
            &text,
            &query,
            ignore_case != 0,
            mode,
            start,
            end,
            &replacement,
            all != 0,
        )
    })();
    jni_command_result(&mut env, result, "Editor replacement")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn searches_utf16_ranges_and_cycles_matches() {
        let text = "猫😺a猫😺";
        assert_eq!(
            editor_search(text, "😺", false, MODE_NORMAL, 1, 3, 0).unwrap(),
            [2, 1, 1, 3]
        );
        assert_eq!(
            editor_search(text, "😺", false, MODE_NORMAL, 1, 3, 1).unwrap(),
            [2, 2, 5, 7]
        );
        assert_eq!(
            editor_search(text, "😺", false, MODE_NORMAL, 5, 7, 1).unwrap(),
            [2, 1, 1, 3]
        );
        assert_eq!(
            editor_search(text, "😺", false, MODE_NORMAL, 3, 4, 0).unwrap(),
            [2, 0, -1, -1]
        );
        assert_eq!(
            editor_search(text, "😺", false, MODE_NORMAL, 3, 4, 1).unwrap(),
            [2, 2, 5, 7]
        );
        assert_eq!(
            editor_search(text, "😺", false, MODE_NORMAL, 3, 4, -1).unwrap(),
            [2, 1, 1, 3]
        );
        assert_eq!(
            editor_search(text, "x", false, MODE_NORMAL, 0, 0, 1).unwrap(),
            [0, 0, -1, -1]
        );
    }

    #[test]
    fn matches_literal_case_and_whole_words() {
        let text = "cat scatter CAT cat_猫猫";
        assert_eq!(
            editor_search(text, "Cat", true, MODE_NORMAL, 0, 0, 1).unwrap(),
            [4, 1, 0, 3]
        );
        assert_eq!(
            editor_search(text, "Cat", true, MODE_WHOLE_WORD, 0, 3, 1).unwrap(),
            [2, 2, 12, 15]
        );
        assert_eq!(
            editor_replacement(text, "Cat", true, MODE_WHOLE_WORD, 0, 0, "[$1]", true).unwrap(),
            "[$1] scatter [$1] cat_猫猫"
        );
    }

    #[test]
    fn advances_zero_width_matches_and_expands_regex_replacement() {
        assert_eq!(
            editor_search("😺a", "x*", false, MODE_REGEX, 0, 0, 1).unwrap(),
            [3, 2, 2, 2]
        );
        assert_eq!(
            editor_search("😺a", "x*", false, MODE_REGEX, 2, 2, 1).unwrap(),
            [3, 3, 3, 3]
        );
        assert_eq!(
            editor_search("😺a", "x*", false, MODE_REGEX, 3, 3, 1).unwrap(),
            [3, 1, 0, 0]
        );
        assert_eq!(
            editor_search("😺a", "x*", false, MODE_REGEX, 2, 2, -1).unwrap(),
            [3, 1, 0, 0]
        );
        assert!(editor_search("ab", "(", false, MODE_REGEX, 0, 0, 1).is_err());
        assert_eq!(
            editor_replacement(
                "x😺12 y",
                r"(😺)(\d+)",
                false,
                MODE_REGEX,
                1,
                5,
                "$2$1",
                false
            )
            .unwrap(),
            "12😺"
        );
        assert!(editor_replacement(
            "x😺12 y",
            r"(😺)(\d+)",
            false,
            MODE_REGEX,
            0,
            5,
            "$2$1",
            false
        )
        .is_err());
        assert_eq!(
            editor_replacement("a😺b", "😺", false, MODE_NORMAL, 1, 3, "$1", false).unwrap(),
            "$1"
        );
        assert_eq!(
            editor_replacement(
                "猫12-😺34",
                r"(猫|😺)(\d+)",
                false,
                MODE_REGEX,
                0,
                0,
                "$2:$1",
                true
            )
            .unwrap(),
            "12:猫-34:😺"
        );
    }
}
