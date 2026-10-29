//! Source-preserving Word run splitting for character selections.
use super::super::range_edit::{self, SourceToken};
use super::{append_piece, text_pieces, OfficeResult, Piece, Segment, TextStylePatch};
use crate::office::package::{empty_element_text_start, word_preserve_space, OfficeError, WORD_NS};
use roxmltree::Node;
use std::collections::BTreeMap;

struct RunGroup<'a, 'input, 's> {
    node: Node<'a, 'input>,
    segments: Vec<&'s Segment<'a, 'input>>,
}

pub(super) fn rewrite(
    xml: &str,
    segments: &[Segment<'_, '_>],
    patch: &TextStylePatch,
) -> OfficeResult<String> {
    super::apply_edits(xml, edits(xml, segments, patch)?)
}

pub(super) fn edits(
    xml: &str,
    segments: &[Segment<'_, '_>],
    patch: &TextStylePatch,
) -> OfficeResult<Vec<super::XmlEdit>> {
    let mut groups: BTreeMap<usize, RunGroup<'_, '_, '_>> = BTreeMap::new();
    for segment in segments {
        let node = native_run(segment.token)?;
        groups
            .entry(node.range().start)
            .or_insert_with(|| RunGroup {
                node,
                segments: Vec::new(),
            })
            .segments
            .push(segment);
    }
    let mut edits = Vec::new();
    for group in groups.into_values() {
        edits.push((group.node.range(), rebuild_run(&group, xml, patch)));
    }
    Ok(edits)
}

fn native_run<'a, 'input>(token: &SourceToken<'a, 'input>) -> OfficeResult<Node<'a, 'input>> {
    let anchor = match token {
        SourceToken::Text {
            anchor: Some(node), ..
        }
        | SourceToken::Control { node, .. } => *node,
        SourceToken::Text { anchor: None, .. } => {
            return Err(OfficeError::InvalidInline(
                "Word text has no native anchor".into(),
            ))
        }
        SourceToken::Image { .. } => {
            return Err(OfficeError::InvalidInline(
                "pictures keep their own formatting".into(),
            ))
        }
    };
    anchor
        .parent_element()
        .filter(|node| node.has_tag_name((WORD_NS, "r")))
        .ok_or_else(|| {
            OfficeError::InvalidInline("Word styled token must be a direct run child".into())
        })
}

fn rebuild_run(group: &RunGroup<'_, '_, '_>, xml: &str, patch: &TextStylePatch) -> String {
    let run = group.node;
    let opening = range_edit::opening_tag(run, xml).expect("parsed Word run has an opening");
    let qname = range_edit::start_tag_name(&opening);
    let rpr = run
        .children()
        .find(|node| node.has_tag_name((WORD_NS, "rPr")));
    let normal = rpr.map(|node| &xml[node.range()]).unwrap_or_default();
    let styled = styled_rpr(patch, rpr, xml);
    let mut children: BTreeMap<usize, Vec<_>> = BTreeMap::new();
    for segment in &group.segments {
        let anchor = match segment.token {
            SourceToken::Text {
                anchor: Some(node), ..
            }
            | SourceToken::Control { node, .. } => *node,
            _ => unreachable!("native_run already checked the anchor"),
        };
        children
            .entry(anchor.range().start)
            .or_default()
            .push(*segment);
    }
    let mut pieces = Vec::new();
    for child in run.children() {
        if Some(child) == rpr {
            continue;
        }
        if let Some(owned) = children.get(&child.range().start) {
            if child.has_tag_name((WORD_NS, "t")) {
                emit_text(child, xml, owned, &mut pieces);
            } else {
                append_piece(&mut pieces, true, xml[child.range()].to_owned());
            }
        } else {
            let range = if child.is_text() {
                range_edit::text_payload_range(child, xml)
            } else {
                child.range()
            };
            append_piece(&mut pieces, false, xml[range].to_owned());
        }
    }
    let mut output = String::new();
    for piece in pieces {
        if piece.xml.trim().is_empty() {
            output.push_str(&piece.xml);
        } else {
            let properties = if piece.styled {
                styled.as_str()
            } else {
                normal
            };
            output.push_str(&format!("{opening}{properties}{}</{qname}>", piece.xml));
        }
    }
    output
}

fn emit_text(
    text: Node<'_, '_>,
    xml: &str,
    segments: &[&Segment<'_, '_>],
    output: &mut Vec<Piece>,
) {
    let opening = range_edit::opening_tag(text, xml).expect("selected Word text has an opening");
    let opening = word_preserve_space(&opening);
    let qname = range_edit::start_tag_name(&opening);
    let mut payloads = Vec::new();
    let mut cursor =
        empty_element_text_start(text, xml).expect("selected text is not self-closing");
    for segment in segments {
        let range = segment.token.raw_range();
        append_piece(&mut payloads, false, xml[cursor..range.start].to_owned());
        for piece in text_pieces(segment) {
            append_piece(&mut payloads, piece.styled, piece.xml);
        }
        cursor = range.end;
    }
    append_piece(
        &mut payloads,
        false,
        xml[cursor..range_edit::closing_tag_start(text, xml)].to_owned(),
    );
    for piece in payloads {
        append_piece(
            output,
            piece.styled,
            format!("{opening}{}</{qname}>", piece.xml),
        );
    }
}

fn styled_rpr(patch: &TextStylePatch, rpr: Option<Node<'_, '_>>, xml: &str) -> String {
    let values = patch.word_elements();
    let Some(node) = rpr else {
        return format!(r#"<w:rPr xmlns:w="{WORD_NS}">{values}</w:rPr>"#);
    };
    let opening = range_edit::opening_tag(node, xml).expect("parsed properties have an opening");
    let qname = range_edit::start_tag_name(&opening);
    let Some(mut cursor) = empty_element_text_start(node, xml) else {
        return format!("{opening}{values}</{qname}>");
    };
    let closing = range_edit::closing_tag_start(node, xml);
    let mut body = String::new();
    let mut inserted = false;
    for child in node.children().filter(Node::is_element) {
        let native = child.tag_name().namespace() == Some(WORD_NS);
        let replaced = native && patch.word_replaces(child.tag_name().name());
        let revision = native && child.tag_name().name() == "rPrChange" && !inserted;
        if replaced || revision {
            body.push_str(&xml[cursor..child.range().start]);
            if revision {
                body.push_str(&values);
                inserted = true;
            }
            cursor = if replaced {
                child.range().end
            } else {
                child.range().start
            };
        }
    }
    body.push_str(&xml[cursor..closing]);
    if !inserted {
        body.push_str(&values);
    }
    format!("{opening}{body}{}", &xml[closing..node.range().end])
}
