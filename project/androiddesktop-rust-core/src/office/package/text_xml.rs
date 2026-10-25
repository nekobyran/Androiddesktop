//! Text normalization and native XML serialization for character edits.
//!
//! Callers pass decoded text; these helpers turn it into the smallest native
//! fragment the target format understands. Every generated ODT element carries
//! its own `xmlns:text` so a replacement is valid even when it lands inside a
//! part whose prefix bindings are unusual.

use super::{
    escape_xml, word_preserve_space, OfficeError, OfficeFormat, OfficeResult, TEXT_NS, WORD_NS,
};

/// Normalizes line endings and validates characters for the target format.
///
/// CRLF and lone CR become LF. Word keeps form feed and vertical tab because
/// they serialize as page and column breaks; ODT has no such characters and
/// rejects them. Anything outside XML 1.0 is rejected for both formats.
pub(super) fn normalize(format: OfficeFormat, text: &str) -> OfficeResult<String> {
    let mut normalized = String::with_capacity(text.len());
    let mut characters = text.chars().peekable();
    while let Some(character) = characters.next() {
        let character = match character {
            '\r' => {
                if characters.peek() == Some(&'\n') {
                    characters.next();
                }
                '\n'
            }
            other => other,
        };
        match character {
            '\t' | '\n' => {}
            '\u{b}' | '\u{c}' if format == OfficeFormat::Odt => {
                return Err(OfficeError::InvalidTextCharacter(character));
            }
            '\u{b}' | '\u{c}' => {}
            value if !is_xml_character(value) => {
                return Err(OfficeError::InvalidTextCharacter(value));
            }
            _ => {}
        }
        normalized.push(character);
    }
    Ok(normalized)
}

/// Serializes normalized text as ODT inline elements.
///
/// Spaces become `text:s`, tabs `text:tab` and line feeds `text:line-break`;
/// every element declares `xmlns:text` itself.
pub(super) fn odt_elements(text: &str) -> String {
    let mut output = String::with_capacity(text.len());
    let mut spaces = 0usize;
    for character in text.chars() {
        if character == ' ' {
            spaces += 1;
            continue;
        }
        append_odt_spaces(&mut output, spaces);
        spaces = 0;
        match character {
            '\t' => output.push_str(&format!(r#"<text:tab xmlns:text="{TEXT_NS}"/>"#)),
            '\n' => output.push_str(&format!(r#"<text:line-break xmlns:text="{TEXT_NS}"/>"#)),
            // A preserved carriage return is not a line feed; XML parsers would
            // fold a raw CR into LF, so keep it as a character reference.
            '\r' => output.push_str("&#13;"),
            '&' => output.push_str("&amp;"),
            '<' => output.push_str("&lt;"),
            '>' => output.push_str("&gt;"),
            _ => output.push(character),
        }
    }
    append_odt_spaces(&mut output, spaces);
    output
}

fn append_odt_spaces(output: &mut String, count: usize) {
    match count {
        0 => {}
        1 => output.push_str(&format!(r#"<text:s xmlns:text="{TEXT_NS}"/>"#)),
        count => output.push_str(&format!(
            r#"<text:s xmlns:text="{TEXT_NS}" text:c="{count}"/>"#
        )),
    }
}

fn is_xml_character(character: char) -> bool {
    matches!(
        character,
        '\u{9}' | '\u{a}' | '\u{d}' | '\u{20}'..='\u{d7ff}' | '\u{e000}'..='\u{fffd}'
            | '\u{10000}'..='\u{10ffff}'
    )
}

/// Serializes normalized text as the content of the original Word `w:t`.
///
/// Plain text stays a plain escaped payload. A tab, line feed, form feed or
/// vertical tab closes the original `w:t`, emits its native control element and
/// reopens the same tag with its attributes intact, so comments, processing
/// instructions and run properties outside the payload survive untouched.
pub(super) fn word_replacement(text: &str, opening: &str) -> String {
    let name = opening_name(opening);
    let mut output = String::with_capacity(text.len() + 64);
    let mut segment = String::new();
    for character in text.chars() {
        let control = match character {
            '\t' => Some(format!(r#"<w:tab xmlns:w="{WORD_NS}"/>"#)),
            '\n' => Some(format!(r#"<w:br xmlns:w="{WORD_NS}"/>"#)),
            '\u{c}' => Some(format!(r#"<w:br xmlns:w="{WORD_NS}" w:type="page"/>"#)),
            '\u{b}' => Some(format!(r#"<w:br xmlns:w="{WORD_NS}" w:type="column"/>"#)),
            _ => None,
        };
        match control {
            Some(element) => {
                if !segment.is_empty() {
                    output.push_str(&escape_word_segment(&segment));
                    segment.clear();
                }
                output.push_str(&format!("</{name}>"));
                output.push_str(&element);
                output.push_str(&word_preserve_space(opening));
            }
            None => segment.push(character),
        }
    }
    if !segment.is_empty() {
        output.push_str(&escape_word_segment(&segment));
    }
    output
}

/// Wraps `word_replacement` in a complete, self-contained `w:t` element.
///
/// Used when a replacement must create a new text node, for example a control
/// token or an empty run anchor.
pub(super) fn word_elements(text: &str) -> String {
    let opening = format!(r#"<w:t xmlns:w="{WORD_NS}" xml:space="preserve">"#);
    let content = word_replacement(text, &opening);
    format!("{opening}{content}</w:t>")
}

/// QName of the start tag, for example `w:t` in `<w:t xml:space="preserve">`.
fn opening_name(opening: &str) -> String {
    let start = usize::from(opening.starts_with('<'));
    opening[start..]
        .split(|character: char| character.is_whitespace() || character == '/' || character == '>')
        .next()
        .expect("word text opening has a name")
        .to_owned()
}

/// Escapes a Word text segment, keeping a preserved CR as a character
/// reference so XML newline normalization cannot turn it into LF.
fn escape_word_segment(text: &str) -> String {
    let mut escaped = escape_xml(text);
    if escaped.contains('\r') {
        escaped = escaped.replace('\r', "&#13;");
    }
    escaped
}

#[cfg(test)]
mod tests {
    use super::*;
    use roxmltree::Document;

    fn wrap(prefix: &str, opening: &str, content: &str) -> String {
        format!(r#"<q:r xmlns:q="{WORD_NS}">{opening}{content}</{prefix}></q:r>"#)
    }

    #[test]
    fn range_word_spacing_attribute_with_whitespace_and_quoted_decoy() {
        let opening = r#"<q:t xmlns:q="http://schemas.openxmlformats.org/wordprocessingml/2006/main" data="xml:space=" xml:space = 'default'>"#;
        let content = word_replacement("\t \n", opening);
        let xml = wrap("q:t", opening, &content);
        let parsed = Document::parse(&xml).expect("replacement must stay well formed");

        let document = parsed.root_element();
        let text_nodes: Vec<_> = document
            .descendants()
            .filter(|node| node.has_tag_name((WORD_NS, "t")))
            .collect();
        assert!(
            text_nodes
                .iter()
                .all(|node| node.attribute("data") == Some("xml:space=")),
            "the decoy attribute value must survive: {xml}"
        );
        assert!(
            text_nodes
                .iter()
                .skip(1)
                .all(|node| node.attribute((roxmltree::NS_XML_URI, "space")) == Some("preserve")),
            "every reopened w:t must preserve space: {xml}"
        );
        assert_eq!(
            document
                .descendants()
                .filter(|node| node.has_tag_name((WORD_NS, "tab")))
                .count(),
            1
        );
        assert_eq!(
            document
                .descendants()
                .filter(|node| node.has_tag_name((WORD_NS, "br")))
                .count(),
            1
        );
    }

    #[test]
    fn range_word_consecutive_controls_never_nest_text_elements() {
        let opening = format!(r#"<w:t xmlns:w="{WORD_NS}" xml:space="preserve">"#);
        let content = word_replacement("\t\n\u{c}\u{b}", &opening);
        let xml = wrap("w:t", &opening, &content);
        let parsed = Document::parse(&xml).expect("controls must not nest w:t");
        let texts: Vec<_> = parsed
            .root_element()
            .descendants()
            .filter(|node| node.has_tag_name((WORD_NS, "t")))
            .collect();
        assert_eq!(texts.len(), 5, "one w:t per control plus the tail");
        assert!(
            texts.iter().all(|node| node
                .descendants()
                .skip(1)
                .all(|inner| !inner.has_tag_name((WORD_NS, "t")))),
            "no w:t may be nested inside another w:t: {xml}"
        );
    }
}
