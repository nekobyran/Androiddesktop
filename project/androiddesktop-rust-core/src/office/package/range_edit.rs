//! Source-level scanning for character-range edits.
//!
//! `read_paragraphs` flattens a paragraph into `runs` plus ordered `inlines`.
//! That model loses the XML anchor of each control and does not expose the byte
//! span of a merged text node, so this module walks the parsed paragraph again
//! and records tokens in the same order the model uses.
//!
//! Scanning and patching are both here: tokens are collected from the parsed
//! paragraph, then only the selected payloads and controls are rewritten.

use super::super::inline::{read_control, read_image, OfficeControl};
use super::{
    document_body, map_paragraph_tag, nearest_paragraph, read_paragraph, read_run, text_xml,
    OfficeError, OfficeFormat, OfficeParagraph, OfficeResult, StyleCatalog,
};
use roxmltree::{Document, Node};
use std::collections::BTreeMap;
use std::ops::Range;

/// Converts a UTF-16 code unit offset into a byte offset in `text`.
///
/// Returns `None` when the offset is past the end or splits a surrogate pair.
/// Nothing is snapped to a neighbour, so callers can reject the whole range.
pub(super) fn utf16_byte(text: &str, offset: usize) -> Option<usize> {
    if offset == 0 {
        return Some(0);
    }
    let mut units = 0usize;
    for (byte, character) in text.char_indices() {
        if units == offset {
            return Some(byte);
        }
        let width = character.len_utf16();
        if units < offset && offset < units + width {
            return None;
        }
        units += width;
    }
    if units == offset {
        Some(text.len())
    } else {
        None
    }
}

/// One ordered source token of a paragraph.
#[derive(Debug, Clone)]
pub(super) enum SourceToken<'a, 'input> {
    /// Editable text. `range` is the raw payload span inside `xml`, which for a
    /// merged run of text/CDATA is wider than `Node::range`.
    Text {
        run: usize,
        range: Range<usize>,
        /// The `w:t` / text node that owns the payload, when one exists.
        anchor: Option<Node<'a, 'input>>,
    },
    /// A tab, break, explicit space and so on, with its element span.
    Control {
        control: OfficeControl,
        node: Node<'a, 'input>,
    },
    /// One embedded picture: an atomic object character backed by its element.
    Image { node: Node<'a, 'input> },
}

impl<'a, 'input> SourceToken<'a, 'input> {
    /// Offset that this token contributes to the paragraph's text length.
    pub(super) fn utf16_len(&self, paragraph: &OfficeParagraph) -> usize {
        match self {
            Self::Text { run, .. } => paragraph.runs()[*run].text().encode_utf16().count(),
            Self::Control { control, .. } => control.count(),
            Self::Image { .. } => 1,
        }
    }

    /// Raw payload span for text, whole-element span for a control.
    pub(super) fn raw_range(&self) -> Range<usize> {
        match self {
            Self::Text { range, .. } => range.clone(),
            Self::Control { node, .. } => node.range(),
            Self::Image { node, .. } => node.range(),
        }
    }
}

/// Rebuilds the ordered token list for one paragraph from the current XML.
///
/// The order matches `OfficeParagraph::inlines`, and `run` indexes match
/// `OfficeParagraph::runs`, including the synthetic empty anchors that
/// `read_paragraphs` adds for empty Word runs and empty ODT paragraphs.
pub(super) fn collect_source_tokens<'a, 'input>(
    format: OfficeFormat,
    paragraph: Node<'a, 'input>,
    xml: &'input str,
    styles: &StyleCatalog,
) -> OfficeResult<Vec<SourceToken<'a, 'input>>> {
    let mut tokens = Vec::new();
    let mut runs = 0usize;
    for node in paragraph.descendants() {
        // Nested paragraphs (text boxes) own their runs and must not leak here.
        if nearest_paragraph(format, node) != Some(paragraph) {
            continue;
        }
        if node.is_text() {
            if read_run(format, paragraph, node, xml, styles).is_some() {
                tokens.push(SourceToken::Text {
                    run: runs,
                    range: text_payload_range(node, xml),
                    anchor: word_text_node(format, node),
                });
                runs += 1;
            }
        } else if format == OfficeFormat::Docx
            && node.has_tag_name((super::WORD_NS, "t"))
            && node.children().all(|child| !child.is_text())
        {
            // Mirrors the zero-width anchor `read_paragraphs` creates for <w:t></w:t>.
            if node
                .ancestors()
                .take_while(|ancestor| *ancestor != paragraph)
                .any(|ancestor| ancestor.has_tag_name((super::WORD_NS, "r")))
            {
                if let Some(position) = super::empty_element_text_start(node, xml) {
                    tokens.push(SourceToken::Text {
                        run: runs,
                        range: position..position,
                        anchor: Some(node),
                    });
                    runs += 1;
                }
            }
        }
        if let Some(control) = read_control(format, paragraph, node, xml)? {
            tokens.push(SourceToken::Control { control, node });
        }
        if let Some(_image) = read_image(format, paragraph, node, None)? {
            // Mirrors the picture run `read_paragraphs` appends.
            tokens.push(SourceToken::Image { node });
            runs += 1;
        }
    }
    if format == OfficeFormat::Odt
        && runs == 0
        && !paragraph.children().any(|child| child.is_element())
    {
        // Mirrors the synthetic empty run for a truly empty <text:p></text:p>.
        // A paragraph that only holds controls keeps those controls; anchoring
        // an empty run at the paragraph start would invert the token order.
        if let Some(position) = super::empty_element_text_start(paragraph, xml) {
            tokens.push(SourceToken::Text {
                run: 0,
                range: position..position,
                anchor: None,
            });
        }
    }
    Ok(tokens)
}

/// The `w:t` element that owns a Word text payload. ODT text has no wrapper.
fn word_text_node<'a, 'input>(
    format: OfficeFormat,
    text: Node<'a, 'input>,
) -> Option<Node<'a, 'input>> {
    match format {
        OfficeFormat::Docx => text.parent(),
        OfficeFormat::Odt => None,
    }
}

/// Byte span of the raw payload behind a text node.
///
/// roxmltree merges adjacent character data and CDATA into one `Text` node but
/// keeps the range of only the first token, so the end must come from the next
/// sibling or from the parent's closing tag.
pub(super) fn text_payload_range(node: Node<'_, '_>, xml: &str) -> Range<usize> {
    let start = node.range().start;
    let end = match node.next_sibling() {
        Some(sibling) => sibling.range().start,
        None => closing_tag_start(node.parent().expect("text node has an element parent"), xml),
    };
    start..end
}

/// Byte position where the parent element's closing tag begins.
pub(super) fn closing_tag_start(element: Node<'_, '_>, xml: &str) -> usize {
    let range = element.range();
    let text = &xml[range.clone()];
    range.start
        + text
            .rfind("</")
            .expect("non-self-closing element has a closing tag")
}

/// Start tag of the enclosing element, ending just after its `>`.
///
/// Used for Word `<w:t>` openings so a preceding comment or sibling text is
/// never pulled into the replacement tag.
pub(super) fn start_tag_range(element: Node<'_, '_>, xml: &str) -> Option<Range<usize>> {
    let end = super::empty_element_text_start(element, xml)?;
    Some(element.range().start..end)
}

/// Confirms a paragraph index resolves to a real paragraph node.
pub(super) fn paragraph_node<'a, 'input>(
    format: OfficeFormat,
    parsed: &'a Document<'input>,
    paragraph: usize,
) -> OfficeResult<Node<'a, 'input>> {
    let body = document_body(format, parsed)?;
    body.descendants()
        .filter(|node| map_paragraph_tag(format, *node))
        .nth(paragraph)
        .ok_or(OfficeError::ParagraphIndex(paragraph))
}

/// Replaces a UTF-16 range inside one paragraph without rewriting the paragraph.
///
/// Only the payload spans and control elements inside the selection are
/// patched. Unselected text keeps its run properties, and comments, processing
/// instructions and unmodelled objects stay byte-identical.
pub(super) fn replace(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
    start: usize,
    end: usize,
    text: &str,
    styles: &StyleCatalog,
) -> OfficeResult<String> {
    let parsed = Document::parse(xml)?;
    let node = paragraph_node(format, &parsed, paragraph)?;
    let model = read_paragraph(format, xml, node, styles, None)?;
    let paragraph_model = &model;
    let tokens = collect_source_tokens(format, node, xml, styles)?;

    if start > end {
        return Err(OfficeError::TextRange {
            paragraph,
            start,
            end,
        });
    }
    let total: usize = tokens
        .iter()
        .map(|token| token.utf16_len(paragraph_model))
        .sum();
    if end > total {
        return Err(OfficeError::TextRange {
            paragraph,
            start,
            end,
        });
    }
    if tokens.is_empty() {
        return insert_empty(format, node, xml, text);
    }
    let anchor = anchor_token(&tokens, paragraph_model, paragraph, start, end)?;
    // A no-op still verifies that both offsets land on boundaries first.
    if let SourceToken::Text { run, .. } = &tokens[anchor] {
        let source = paragraph_model.runs()[*run].text();
        let from = cursor_before(&tokens, paragraph_model, anchor);
        for offset in [start, end] {
            if offset >= from
                && offset <= from + source.encode_utf16().count()
                && utf16_byte(source, offset - from).is_none()
            {
                return Err(OfficeError::TextRange {
                    paragraph,
                    start,
                    end,
                });
            }
        }
    }
    if start == end && text.is_empty() {
        return Ok(xml.to_owned());
    }

    let mut patches: BTreeMap<usize, (usize, String)> = BTreeMap::new();
    let mut cursor = 0usize;
    let mut inserted = false;
    let anchor_from = cursor_before(&tokens, paragraph_model, anchor);
    for (index, token) in tokens.iter().enumerate() {
        let length = token.utf16_len(paragraph_model);
        let (from, to) = (cursor, cursor + length);
        cursor = to;
        let overlap_start = start.max(from);
        let overlap_end = end.min(to);
        if overlap_start > overlap_end || (overlap_start == overlap_end && index != anchor) {
            continue;
        }
        let owns_text = index == anchor;
        match token {
            SourceToken::Text { run, .. } => {
                let source = paragraph_model.runs()[*run].text();
                let begin =
                    utf16_byte(source, overlap_start - from).ok_or(OfficeError::TextRange {
                        paragraph,
                        start,
                        end,
                    })?;
                let finish =
                    utf16_byte(source, overlap_end - from).ok_or(OfficeError::TextRange {
                        paragraph,
                        start,
                        end,
                    })?;
                let mut payload = String::with_capacity(finish - begin + text.len());
                payload.push_str(&source[..begin]);
                if owns_text {
                    payload.push_str(text);
                    inserted = true;
                }
                payload.push_str(&source[finish..]);
                let patch = text_payload(format, token, xml, &payload)?;
                patches.insert(token.raw_range().start, (token.raw_range().end, patch));
                if format == OfficeFormat::Docx && needs_preserve_space(&payload) {
                    if let SourceToken::Text {
                        anchor: Some(word), ..
                    } = token
                    {
                        if let Some(opening) = start_tag_range(*word, xml) {
                            let current = &xml[opening.clone()];
                            patches.insert(
                                opening.start,
                                (opening.end, super::word_preserve_space(current)),
                            );
                        }
                    }
                }
            }
            SourceToken::Control { control, node } => {
                let keep_left = overlap_start - from;
                let keep_right = length - (overlap_end - from);
                let patch = control_patch(
                    format,
                    *node,
                    xml,
                    control,
                    (keep_left, keep_right),
                    if owns_text { Some(text) } else { None },
                );
                inserted |= owns_text && !text.is_empty();
                patches.insert(node.range().start, (node.range().end, patch));
            }
            SourceToken::Image { node } => {
                let range = node.range();
                // Deleting the object character removes only the drawing
                // reference; the media part stays in the package.
                let mut patch = if overlap_start < overlap_end {
                    String::new()
                } else {
                    xml[range.clone()].to_owned()
                };
                if owns_text && !text.is_empty() {
                    let elements = inserted_elements(format, text);
                    if start > anchor_from {
                        patch.push_str(&elements);
                    } else {
                        patch.insert_str(0, &elements);
                    }
                }
                inserted |= owns_text && !text.is_empty();
                patches.insert(range.start, (range.end, patch));
            }
        }
    }
    if !inserted && !text.is_empty() {
        return Err(OfficeError::TextRange {
            paragraph,
            start,
            end,
        });
    }
    let mut rendered = xml.to_owned();
    for (begin, (finish, patch)) in patches.into_iter().rev() {
        rendered.replace_range(begin..finish, &patch);
    }
    Ok(rendered)
}

/// Token that receives inserted text. An empty selection prefers the token on
/// its left; a non-empty selection uses the first token it overlaps.
fn anchor_token(
    tokens: &[SourceToken<'_, '_>],
    paragraph: &OfficeParagraph,
    paragraph_index: usize,
    start: usize,
    end: usize,
) -> OfficeResult<usize> {
    let mut cursor = 0usize;
    let mut first = None;
    for (index, token) in tokens.iter().enumerate() {
        let length = token.utf16_len(paragraph);
        if start == end && start <= cursor + length {
            return Ok(index);
        }
        if start < cursor + length && end > cursor {
            first.get_or_insert(index);
        }
        cursor += length;
    }
    first.ok_or(OfficeError::TextRange {
        paragraph: paragraph_index,
        start,
        end,
    })
}

fn cursor_before(
    tokens: &[SourceToken<'_, '_>],
    paragraph: &OfficeParagraph,
    index: usize,
) -> usize {
    tokens[..index]
        .iter()
        .map(|token| token.utf16_len(paragraph))
        .sum()
}

/// Word drops leading/trailing spaces unless the `w:t` keeps them explicitly.
fn needs_preserve_space(payload: &str) -> bool {
    payload.chars().next().is_some_and(char::is_whitespace)
        || payload.chars().last().is_some_and(char::is_whitespace)
        || payload.contains('\t')
        || payload.contains('\n')
        || payload.contains('\r')
}

fn text_payload(
    format: OfficeFormat,
    token: &SourceToken<'_, '_>,
    xml: &str,
    payload: &str,
) -> OfficeResult<String> {
    match format {
        OfficeFormat::Docx => {
            let anchor = match token {
                SourceToken::Text {
                    anchor: Some(anchor),
                    ..
                } => *anchor,
                _ => {
                    return Err(OfficeError::InvalidInline(
                        "missing Word text anchor".into(),
                    ))
                }
            };
            let opening = start_tag_range(anchor, xml)
                .map(|range| &xml[range])
                .ok_or_else(|| OfficeError::InvalidInline("missing Word text opening".into()))?;
            Ok(text_xml::word_replacement(payload, opening))
        }
        OfficeFormat::Odt => Ok(text_xml::odt_elements(payload)),
    }
}

fn control_patch(
    format: OfficeFormat,
    node: Node<'_, '_>,
    xml: &str,
    control: &OfficeControl,
    keep: (usize, usize),
    insert: Option<&str>,
) -> String {
    let mut parts = String::new();
    parts.push_str(&control_element(node, xml, control, keep.0));
    if let Some(text) = insert {
        parts.push_str(&inserted_elements(format, text));
    }
    parts.push_str(&control_element(node, xml, control, keep.1));
    parts
}

/// One retained portion of the original control element.
///
/// Word controls are atomic, so a kept portion is the original element. An ODT
/// `text:s` keeps every original attribute and only its `text:c` value changes;
/// a `count` of one with no explicit `c` stays exactly as written.
pub(super) fn control_element(
    node: Node<'_, '_>,
    xml: &str,
    control: &OfficeControl,
    count: usize,
) -> String {
    if count == 0 {
        return String::new();
    }
    let raw = &xml[node.range()];
    if count == control.count() {
        return raw.to_owned();
    }
    // Only an ODT `text:s` can reach here: Word controls are atomic and other
    // ODT controls always model one character.
    if control.kind() != super::super::OfficeControlKind::Space {
        return raw.to_owned();
    }
    let range = node
        .attribute_node((super::TEXT_NS, "c"))
        .expect("only an explicit ODT space count can be split")
        .range_value();
    let begin = range.start - node.range().start;
    let finish = range.end - node.range().start;
    let mut patched = raw.to_owned();
    patched.replace_range(begin..finish, &count.to_string());
    patched
}

fn inserted_elements(format: OfficeFormat, text: &str) -> String {
    match format {
        OfficeFormat::Docx => text_xml::word_elements(text),
        OfficeFormat::Odt => text_xml::odt_elements(text),
    }
}

fn insert_empty(
    format: OfficeFormat,
    paragraph: Node<'_, '_>,
    xml: &str,
    text: &str,
) -> OfficeResult<String> {
    if text.is_empty() {
        return Ok(xml.to_owned());
    }
    let own = |node: &Node<'_, '_>| nearest_paragraph(format, *node) == Some(paragraph);
    match format {
        OfficeFormat::Docx => {
            if let Some(word_text) = paragraph.descendants().filter(own).find(|node| {
                node.has_tag_name((super::WORD_NS, "t"))
                    && node.children().all(|child| !child.is_text())
            }) {
                let opening = opening_tag(word_text, xml).ok_or_else(|| {
                    OfficeError::InvalidInline("Word text has no start tag".into())
                })?;
                return Ok(expand_element(
                    xml,
                    word_text,
                    &text_xml::word_replacement(text, &opening),
                ));
            }
            if let Some(word_run) = paragraph
                .descendants()
                .filter(own)
                .find(|node| node.has_tag_name((super::WORD_NS, "r")))
            {
                return Ok(expand_element(
                    xml,
                    word_run,
                    &text_xml::word_elements(text),
                ));
            }
            Ok(expand_element(
                xml,
                paragraph,
                &format!(
                    r#"<w:r xmlns:w="{}">{}</w:r>"#,
                    super::WORD_NS,
                    text_xml::word_elements(text)
                ),
            ))
        }
        OfficeFormat::Odt => {
            let container = paragraph
                .descendants()
                .filter(own)
                .find(|node| {
                    node.has_tag_name((super::TEXT_NS, "span"))
                        && super::odt_inline_context(*node, paragraph)
                })
                .unwrap_or(paragraph);
            Ok(expand_element(
                xml,
                container,
                &text_xml::odt_elements(text),
            ))
        }
    }
}

/// Appends content inside an element, expanding a self-closing start tag.
fn expand_element(xml: &str, element: Node<'_, '_>, content: &str) -> String {
    let range = element.range();
    let raw = &xml[range.clone()];
    let mut rendered = xml.to_owned();
    if raw.trim_end().ends_with("/>") {
        let opening = opening_tag(element, xml).expect("self-closing element has a start tag");
        let name = start_tag_name(&opening);
        rendered.replace_range(range, &format!("{opening}{content}</{name}>"));
    } else {
        let position = closing_tag_start(element, xml);
        rendered.replace_range(position..position, content);
    }
    rendered
}

/// Start tag normalized to end with `>` and no self-closing slash, so it can be
/// reopened verbatim after a native control element.
pub(super) fn opening_tag(element: Node<'_, '_>, xml: &str) -> Option<String> {
    if let Some(end) = super::empty_element_text_start(element, xml) {
        return Some(xml[element.range().start..end].to_owned());
    }
    let range = element.range();
    let raw = &xml[range.clone()];
    let bytes = raw.as_bytes();
    let mut quoted = None;
    for (index, byte) in bytes.iter().enumerate() {
        match (*byte, quoted) {
            (b'\'' | b'"', None) => quoted = Some(*byte),
            (value, Some(quote)) if value == quote => quoted = None,
            (b'>', None) => {
                let opening = raw[..index].trim_end();
                let opening = opening.strip_suffix('/').unwrap_or(opening).trim_end();
                return Some(format!("{opening}>"));
            }
            _ => {}
        }
    }
    None
}

/// QName exactly as written in a start tag.
pub(super) fn start_tag_name(raw: &str) -> &str {
    raw[1..]
        .split(|character: char| character.is_whitespace() || character == '/' || character == '>')
        .next()
        .unwrap_or_default()
}
