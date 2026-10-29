//! Character-range text styling for DOCX and ODT paragraphs.
//!
//! Ranges are UTF-16 offsets and may cross text and control tokens. Applying a
//! style preserves unselected text and its formatting. Untouched markup keeps
//! its source bytes; Word rebuilds only the touched native runs.
//!

use super::range_edit::{collect_source_tokens, paragraph_node, utf16_byte, SourceToken};
use super::{
    document_body, map_paragraph_tag, read_paragraph, OfficeError, OfficeFormat, OfficeResult,
    StyleCatalog, TextStylePatch,
};
use roxmltree::Document;
use std::ops::Range;

mod odt;
mod word;

/// Applies `patch` to UTF-16 range `start..end` of one paragraph.
pub(super) fn apply(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
    start: usize,
    end: usize,
    patch: &TextStylePatch,
    styles: &StyleCatalog,
) -> OfficeResult<String> {
    if start > end {
        return Err(OfficeError::TextRange {
            paragraph,
            start,
            end,
        });
    }
    let parsed = Document::parse(xml)?;
    let node = paragraph_node(format, &parsed, paragraph)?;
    let model = read_paragraph(format, xml, node, styles, None)?;
    let paragraph_model = &model;
    let tokens = collect_source_tokens(format, node, xml, styles)?;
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
    for offset in [start, end] {
        check_boundary(&tokens, paragraph_model, paragraph, offset)?;
    }

    if start == end || patch.is_empty() {
        return Ok(xml.to_owned());
    }

    let segments = stylable(select_segments(
        &tokens,
        paragraph_model,
        start,
        end,
        paragraph,
    )?);
    if segments.is_empty() {
        return Ok(xml.to_owned());
    }
    if segments.iter().all(|segment| match segment.token {
        SourceToken::Text { run, .. } => {
            patch.matches(paragraph_model.runs()[*run].computed_style())
        }
        SourceToken::Control { node: control, .. } => {
            patch.matches(&styles.resolve(format, node, *control))
        }
        SourceToken::Image { .. } => true,
    }) {
        return Ok(xml.to_owned());
    }
    match format {
        OfficeFormat::Docx => word::rewrite(xml, &segments, patch),
        OfficeFormat::Odt => odt::rewrite(parsed.root_element(), xml, &segments, patch, styles),
    }
}

/// Applies one style patch to several paragraph ranges after a single parse.
pub(super) fn apply_many(
    format: OfficeFormat,
    xml: &str,
    ranges: &[(usize, usize, usize)],
    patch: &TextStylePatch,
    styles: &StyleCatalog,
) -> OfficeResult<String> {
    if ranges.is_empty() || patch.is_empty() {
        return Ok(xml.to_owned());
    }
    let parsed = Document::parse(xml)?;
    let body = document_body(format, &parsed)?;
    let paragraphs: Vec<_> = body
        .descendants()
        .filter(|node| map_paragraph_tag(format, *node))
        .collect();
    let root = parsed.root_element();
    let mut edits = Vec::new();
    let mut odt_style: Option<String> = None;
    for &(paragraph, start, end) in ranges {
        if start > end {
            return Err(OfficeError::TextRange {
                paragraph,
                start,
                end,
            });
        }
        let node = *paragraphs
            .get(paragraph)
            .ok_or(OfficeError::ParagraphIndex(paragraph))?;
        let model = read_paragraph(format, xml, node, styles, None)?;
        let tokens = collect_source_tokens(format, node, xml, styles)?;
        let total: usize = tokens.iter().map(|token| token.utf16_len(&model)).sum();
        if end > total {
            return Err(OfficeError::TextRange {
                paragraph,
                start,
                end,
            });
        }
        for offset in [start, end] {
            check_boundary(&tokens, &model, paragraph, offset)?;
        }
        if start == end {
            continue;
        }
        let segments = stylable(select_segments(&tokens, &model, start, end, paragraph)?);
        if segments.is_empty() {
            continue;
        }
        if segments.iter().all(|segment| match segment.token {
            SourceToken::Text { run, .. } => patch.matches(model.runs()[*run].computed_style()),
            SourceToken::Control { node: control, .. } => {
                patch.matches(&styles.resolve(format, node, *control))
            }
            SourceToken::Image { .. } => true,
        }) {
            continue;
        }
        match format {
            OfficeFormat::Docx => edits.extend(word::edits(xml, &segments, patch)?),
            OfficeFormat::Odt => {
                let style = match &odt_style {
                    Some(style) => style.clone(),
                    None => {
                        let style = odt::style_name(root, xml, patch, styles, &mut edits)?;
                        odt_style = Some(style.clone());
                        style
                    }
                };
                edits.extend(odt::fragment_edits(xml, &segments, &style));
            }
        }
    }
    apply_edits(xml, edits)
}

/// A token slice installed by the selection; `from..to` is token-local UTF-16.
struct Segment<'a, 'input> {
    token: &'a SourceToken<'a, 'input>,
    from: usize,
    to: usize,
    source: Option<&'a str>,
}

/// Pictures keep their own formatting; a styled selection only rewrites text.
fn stylable<'a, 'input>(segments: Vec<Segment<'a, 'input>>) -> Vec<Segment<'a, 'input>> {
    segments
        .into_iter()
        .filter(|segment| !matches!(segment.token, SourceToken::Image { .. }))
        .collect()
}

/// Rejects an offset that splits a surrogate pair inside a text token.
fn check_boundary(
    tokens: &[SourceToken<'_, '_>],
    paragraph: &super::OfficeParagraph,
    paragraph_index: usize,
    offset: usize,
) -> OfficeResult<()> {
    let mut cursor = 0usize;
    for token in tokens {
        let length = token.utf16_len(paragraph);
        if offset > cursor && offset < cursor + length {
            if let SourceToken::Text { run, .. } = token {
                if utf16_byte(paragraph.runs()[*run].text(), offset - cursor).is_none() {
                    return Err(OfficeError::TextRange {
                        paragraph: paragraph_index,
                        start: offset,
                        end: offset,
                    });
                }
            }
            return Ok(());
        }
        cursor += length;
    }
    Ok(())
}

fn select_segments<'a, 'input>(
    tokens: &'a [SourceToken<'a, 'input>],
    paragraph: &'a super::OfficeParagraph,
    start: usize,
    end: usize,
    paragraph_index: usize,
) -> OfficeResult<Vec<Segment<'a, 'input>>> {
    let mut segments = Vec::new();
    let mut cursor = 0usize;
    for token in tokens {
        let length = token.utf16_len(paragraph);
        let (token_start, token_end) = (cursor, cursor + length);
        cursor = token_end;
        let from = start.max(token_start);
        let to = end.min(token_end);
        if from < to {
            segments.push(Segment {
                token,
                from: from - token_start,
                to: to - token_start,
                source: match token {
                    SourceToken::Text { run, .. } => Some(paragraph.runs()[*run].text()),
                    SourceToken::Control { .. } => None,
                    SourceToken::Image { .. } => None,
                },
            });
        }
    }
    if segments.is_empty() {
        return Err(OfficeError::TextRange {
            paragraph: paragraph_index,
            start,
            end,
        });
    }
    Ok(segments)
}

struct Piece {
    styled: bool,
    xml: String,
}

fn append_piece(pieces: &mut Vec<Piece>, styled: bool, xml: String) {
    if xml.is_empty() {
        return;
    }
    if let Some(last) = pieces.last_mut().filter(|piece| piece.styled == styled) {
        last.xml.push_str(&xml);
    } else {
        pieces.push(Piece { styled, xml });
    }
}

fn text_pieces(segment: &Segment<'_, '_>) -> Vec<Piece> {
    let source = segment.source.expect("text segment owns decoded text");
    let from = utf16_byte(source, segment.from).expect("selection boundary was checked");
    let to = utf16_byte(source, segment.to).expect("selection boundary was checked");
    let mut pieces = Vec::new();
    for (styled, text) in [
        (false, &source[..from]),
        (true, &source[from..to]),
        (false, &source[to..]),
    ] {
        append_piece(
            &mut pieces,
            styled,
            super::escape_xml(text).replace('\r', "&#13;"),
        );
    }
    pieces
}

type XmlEdit = (Range<usize>, String);

fn add_insertion(edits: &mut Vec<XmlEdit>, position: usize, value: String) {
    if let Some((_, content)) = edits
        .iter_mut()
        .find(|(range, _)| range.start == position && range.is_empty())
    {
        content.push_str(&value);
    } else {
        edits.push((position..position, value));
    }
}

fn apply_edits(xml: &str, mut edits: Vec<XmlEdit>) -> OfficeResult<String> {
    edits.sort_by_key(|(range, _)| (range.start, range.end));
    let mut output = String::with_capacity(
        xml.len()
            + edits
                .iter()
                .map(|(range, value)| value.len().saturating_sub(range.len()))
                .sum::<usize>(),
    );
    let mut cursor = 0usize;
    for (range, value) in edits {
        if range.start < cursor {
            return Err(OfficeError::InvalidInline(
                "overlapping style edits are not supported".into(),
            ));
        }
        output.push_str(&xml[cursor..range.start]);
        output.push_str(&value);
        cursor = range.end;
    }
    output.push_str(&xml[cursor..]);
    Ok(output)
}
