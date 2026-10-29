//! Inserts one inline picture element at a paragraph caret and resizes it.
//!
//! A Word picture must sit between runs, so the run that owns the caret text is
//! split at the XML level: the original start tag (any prefix and attributes)
//! opens both halves, and every child keeps its own bytes. ODF text nodes are
//! split in place because `draw:frame` is ordinary inline content.

use super::super::inline::{SVG_NS, WORD_DRAWING_NS};
use super::range_edit::{
    collect_source_tokens, opening_tag, paragraph_node, start_tag_name, start_tag_range,
    utf16_byte, SourceToken,
};
use super::{
    read_paragraph, text_xml, OfficeError, OfficeFormat, OfficeResult, StyleCatalog, DRAWING_NS,
    WORD_NS,
};
use roxmltree::{Document, Node};
use std::ops::Range;

/// Splices `fragment` (raw inline XML) at `offset` inside one paragraph.
pub(super) fn insert(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
    offset: usize,
    fragment: &str,
    styles: &StyleCatalog,
) -> OfficeResult<String> {
    let parsed = Document::parse(xml)?;
    let node = paragraph_node(format, &parsed, paragraph)?;
    let model = read_paragraph(format, xml, node, styles, None)?;
    let tokens = collect_source_tokens(format, node, xml, styles)?;
    let total: usize = tokens.iter().map(|token| token.utf16_len(&model)).sum();
    if offset > total {
        return Err(OfficeError::TextRange {
            paragraph,
            start: offset,
            end: offset,
        });
    }
    if tokens.is_empty() {
        return Ok(expand(xml, node, fragment));
    }

    let mut cursor = 0usize;
    for token in &tokens {
        let length = token.utf16_len(&model);
        let (from, to) = (cursor, cursor + length);
        cursor = to;
        if offset < from || offset > to {
            continue;
        }
        let local = offset - from;
        let (range, replacement) = match token {
            SourceToken::Text { run, range, anchor } => {
                let source = model.runs()[*run].text();
                let Some(byte) = utf16_byte(source, local) else {
                    return Err(OfficeError::TextRange {
                        paragraph,
                        start: offset,
                        end: offset,
                    });
                };
                split_text(
                    format,
                    xml,
                    node,
                    *anchor,
                    TextCaret { source, byte },
                    fragment,
                    range,
                )?
            }
            SourceToken::Control { node: control, .. } => {
                edge(format, node, *control, local, fragment, xml)?
            }
            SourceToken::Image { node: image } => edge(format, node, *image, local, fragment, xml)?,
        };
        let mut rendered = xml.to_owned();
        rendered.replace_range(range, &replacement);
        return Ok(rendered);
    }
    Err(OfficeError::TextRange {
        paragraph,
        start: offset,
        end: offset,
    })
}

struct TextCaret<'a> {
    source: &'a str,
    byte: usize,
}

/// Splits the token that owns the caret into `before`, picture and `after`.
fn split_text(
    format: OfficeFormat,
    xml: &str,
    paragraph: Node<'_, '_>,
    anchor: Option<Node<'_, '_>>,
    caret: TextCaret<'_>,
    fragment: &str,
    payload: &Range<usize>,
) -> OfficeResult<(Range<usize>, String)> {
    let (before, after) = caret.source.split_at(caret.byte);
    match format {
        OfficeFormat::Docx => {
            let word_text = anchor.ok_or_else(|| {
                OfficeError::InvalidInline("Word text has no element anchor".into())
            })?;
            let run = word_text
                .ancestors()
                .take_while(|node| *node != paragraph)
                .find(|node| node.has_tag_name((WORD_NS, "r")))
                .ok_or_else(|| OfficeError::InvalidInline("Word text is outside a run".into()))?;
            let opening = opening_tag(run, xml)
                .ok_or_else(|| OfficeError::InvalidInline("Word run has no start tag".into()))?;
            let name = start_tag_name(&opening).to_owned();
            let text_opening_range = start_tag_range(word_text, xml)
                .ok_or_else(|| OfficeError::InvalidInline("Word text has no start tag".into()))?;
            let text_opening = &xml[text_opening_range];
            let text_range = word_text.range();
            // The tail keeps the same run properties as the head.
            let properties = run
                .children()
                .find(|child| child.has_tag_name((WORD_NS, "rPr")))
                .map(|child| &xml[child.range()])
                .unwrap_or_default();
            let mut left = String::new();
            let mut right = String::new();
            for child in run.children() {
                if child == word_text {
                    if !before.is_empty() {
                        left.push_str(&word_text_element(before, text_opening));
                    }
                    if !after.is_empty() {
                        right.push_str(&word_text_element(after, text_opening));
                    }
                } else if child.range().end <= text_range.start {
                    left.push_str(&xml[child.range()]);
                } else {
                    right.push_str(&xml[child.range()]);
                }
            }
            Ok((
                run.range(),
                format!("{opening}{left}</{name}>{fragment}{opening}{properties}{right}</{name}>"),
            ))
        }
        OfficeFormat::Odt => {
            let mut replacement = text_xml::odt_elements(before);
            replacement.push_str(fragment);
            replacement.push_str(&text_xml::odt_elements(after));
            Ok((payload.clone(), replacement))
        }
    }
}

/// One complete `w:t` element that keeps the source start tag.
fn word_text_element(text: &str, opening: &str) -> String {
    let preserve = text.chars().next().is_some_and(char::is_whitespace)
        || text.chars().last().is_some_and(char::is_whitespace);
    let opening = if preserve {
        super::word_preserve_space(opening)
    } else {
        opening.to_owned()
    };
    let name = start_tag_name(&opening).to_owned();
    format!(
        "{opening}{}</{name}>",
        text_xml::word_replacement(text, &opening)
    )
}

/// Splits the run around a control or picture, so the new run element never
/// lands inside another run.
fn edge(
    format: OfficeFormat,
    paragraph: Node<'_, '_>,
    anchor: Node<'_, '_>,
    local: usize,
    fragment: &str,
    xml: &str,
) -> OfficeResult<(Range<usize>, String)> {
    let range = anchor.range();
    if format == OfficeFormat::Odt {
        let at = if local == 0 { range.start } else { range.end };
        return Ok((at..at, fragment.to_owned()));
    }
    let run = anchor
        .ancestors()
        .take_while(|node| *node != paragraph)
        .find(|node| node.has_tag_name((WORD_NS, "r")))
        .ok_or_else(|| OfficeError::InvalidInline("Word inline is outside a run".into()))?;
    let opening = opening_tag(run, xml)
        .ok_or_else(|| OfficeError::InvalidInline("Word run has no start tag".into()))?;
    let name = start_tag_name(&opening).to_owned();
    let properties = run
        .children()
        .find(|child| child.has_tag_name((WORD_NS, "rPr")))
        .map(|child| &xml[child.range()])
        .unwrap_or_default();
    let mut left = String::new();
    let mut right = String::new();
    for child in run.children() {
        if child == anchor {
            // `local == 0` inserts before the element, otherwise after it.
            if local == 0 {
                right.push_str(&xml[child.range()]);
            } else {
                left.push_str(&xml[child.range()]);
            }
        } else if child.range().end <= range.start {
            left.push_str(&xml[child.range()]);
        } else {
            right.push_str(&xml[child.range()]);
        }
    }
    Ok((
        run.range(),
        format!("{opening}{left}</{name}>{fragment}{opening}{properties}{right}</{name}>"),
    ))
}

/// Appends inline content inside an element, expanding a self-closing start tag.
fn expand(xml: &str, element: Node<'_, '_>, content: &str) -> String {
    let range = element.range();
    let raw = &xml[range.clone()];
    let mut rendered = xml.to_owned();
    if raw.trim_end().ends_with("/>") {
        let opening = super::range_edit::opening_tag(element, xml).expect("self-closing start tag");
        let name = super::range_edit::start_tag_name(&opening).to_owned();
        rendered.replace_range(range, &format!("{opening}{content}</{name}>"));
    } else {
        let position = super::range_edit::closing_tag_start(element, xml);
        rendered.replace_range(position..position, content);
    }
    rendered
}

/// Rewrites the native size of one picture element.
///
/// Word keeps the drawing frame size in `wp:extent` and the picture geometry in
/// `pic:spPr/a:xfrm/a:ext`; both must move together while every other transform
/// attribute stays untouched.
pub(super) fn resize(
    format: OfficeFormat,
    xml: &str,
    range: &Range<usize>,
    width_pt: f64,
    height_pt: f64,
) -> OfficeResult<String> {
    let parsed = Document::parse(xml)?;
    let element = parsed
        .descendants()
        .find(|node| node.is_element() && node.range() == *range)
        .ok_or_else(|| OfficeError::Media("picture element is missing".into()))?;
    let mut patches: Vec<(Range<usize>, String)> = Vec::new();
    match format {
        OfficeFormat::Docx => {
            let emu = |points: f64| (points * 12700.0).round() as i64;
            let width = emu(width_pt);
            let height = emu(height_pt);
            let extent = element
                .descendants()
                .find(|node| node.has_tag_name((WORD_DRAWING_NS, "extent")))
                .ok_or_else(|| OfficeError::Media("picture has no wp:extent".into()))?;
            for (name, value) in [("cx", width), ("cy", height)] {
                let attribute = extent
                    .attribute_node(name)
                    .ok_or_else(|| OfficeError::Media(format!("wp:extent has no {name}")))?;
                patches.push((attribute.range_value(), value.to_string()));
            }
            for transform in element
                .descendants()
                .filter(|node| node.has_tag_name((DRAWING_NS, "xfrm")))
            {
                if let Some(extent) = transform
                    .children()
                    .find(|node| node.has_tag_name((DRAWING_NS, "ext")))
                {
                    for (name, value) in [("cx", width), ("cy", height)] {
                        if let Some(attribute) = extent.attribute_node(name) {
                            patches.push((attribute.range_value(), value.to_string()));
                        }
                    }
                }
            }
        }
        OfficeFormat::Odt => {
            for (name, value) in [
                ("width", format!("{width_pt}pt")),
                ("height", format!("{height_pt}pt")),
            ] {
                match element.attribute_node((SVG_NS, name)) {
                    Some(attribute) => patches.push((attribute.range_value(), value)),
                    None => {
                        let opening = start_tag_range(element, xml).ok_or_else(|| {
                            OfficeError::Media("draw:frame has no start tag".into())
                        })?;
                        let at = opening.end - 1;
                        patches.push((at..at, format!(r#" svg:{name}="{value}""#)));
                    }
                }
            }
        }
    }
    patches.sort_unstable_by_key(|(range, _)| std::cmp::Reverse(range.start));
    let mut rendered = xml.to_owned();
    for (range, value) in patches {
        rendered.replace_range(range, &value);
    }
    Ok(rendered)
}
