use super::range_edit;
use super::style_edit;
use super::text_xml;
use super::{
    document_body, map_paragraph_tag, OfficeDocument, OfficeError, OfficeFormat, OfficeResult,
    TextStylePatch, WORD_NS,
};
use crate::office::style::StyleCatalog;
use roxmltree::{Document, Node};
use std::collections::BTreeMap;
use std::ops::Range;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OfficeSelectionPoint {
    pub paragraph: usize,
    pub offset_utf16: usize,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OfficeSelection {
    pub anchor: OfficeSelectionPoint,
    pub head: OfficeSelectionPoint,
}

impl OfficeSelection {
    pub fn collapsed(point: OfficeSelectionPoint) -> Self {
        Self {
            anchor: point,
            head: point,
        }
    }

    fn normalized(self) -> (OfficeSelectionPoint, OfficeSelectionPoint) {
        let anchor = (self.anchor.paragraph, self.anchor.offset_utf16);
        let head = (self.head.paragraph, self.head.offset_utf16);
        if anchor <= head {
            (self.anchor, self.head)
        } else {
            (self.head, self.anchor)
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OfficeSelectionChange {
    pub start_paragraph: usize,
    pub removed_paragraphs: usize,
    pub inserted_paragraphs: usize,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OfficeSelectionEdit {
    pub selection: OfficeSelection,
    pub change: OfficeSelectionChange,
}

struct ParagraphParts {
    range: Range<usize>,
    opening: String,
    name: String,
    properties: String,
    body: String,
}

#[derive(Clone, Copy)]
struct StyledRange {
    paragraph: usize,
    start: usize,
    end: usize,
}

impl OfficeDocument {
    /// Replaces one same-container selection as a single model transaction.
    ///
    /// Paragraph boundaries are removed when the replacement has no newline.
    /// Newlines create sibling paragraphs. The first result paragraph keeps the
    /// start paragraph properties and the last keeps the end paragraph
    /// properties. Cross-cell, cross-text-box and non-sibling block selections
    /// are rejected.
    pub fn replace_selection(
        &mut self,
        selection: &OfficeSelection,
        text: &str,
        style: Option<&TextStylePatch>,
    ) -> OfficeResult<OfficeSelectionEdit> {
        self.replace_selection_internal(selection, text, style, true)
    }

    /// Replaces a selection with an inline line break in one transaction.
    ///
    /// Unlike a text replacement containing `\n`, this keeps all content in one
    /// paragraph and emits the format-native inline break control.
    pub fn insert_line_break(
        &mut self,
        selection: &OfficeSelection,
    ) -> OfficeResult<OfficeSelectionEdit> {
        self.replace_selection_internal(selection, "\n", None, false)
    }

    fn replace_selection_internal(
        &mut self,
        selection: &OfficeSelection,
        text: &str,
        style: Option<&TextStylePatch>,
        split_paragraphs: bool,
    ) -> OfficeResult<OfficeSelectionEdit> {
        if let Some(style) = style {
            style.validate(self.format)?;
        }
        let (start, end) = self.validate_selection(selection)?;
        let normalized = text_xml::normalize(self.format, text)?;
        let lines: Vec<&str> = if split_paragraphs {
            normalized.split('\n').collect()
        } else {
            vec![normalized.as_str()]
        };
        let inserted_last_length = lines.last().map_or(0, |line| line.encode_utf16().count());
        let caret = OfficeSelectionPoint {
            paragraph: start.paragraph + lines.len() - 1,
            offset_utf16: if lines.len() == 1 {
                start.offset_utf16 + inserted_last_length
            } else {
                inserted_last_length
            },
        };
        if start.paragraph == end.paragraph
            && lines.len() == 1
            && style.is_none_or(TextStylePatch::is_empty)
        {
            self.replace_text_range(
                start.paragraph,
                start.offset_utf16,
                end.offset_utf16,
                &normalized,
            )?;
            return Ok(OfficeSelectionEdit {
                selection: OfficeSelection::collapsed(caret),
                change: OfficeSelectionChange {
                    start_paragraph: start.paragraph,
                    removed_paragraphs: 1,
                    inserted_paragraphs: 1,
                },
            });
        }
        let (mut xml, caret_offset) = self.prepare_selection_replacement(start, end, &lines)?;
        if let Some(style) = style.filter(|style| !style.is_empty()) {
            let spans = inserted_spans(start, &lines);
            xml = apply_styles(self.format, &xml, &spans, style, &self.styles)?;
        }
        self.commit_structure(xml)?;
        // A split paragraph may hold nested paragraphs (for example a text box)
        // that keep their own global indexes, so the caret paragraph comes from
        // the rebuilt document instead of arithmetic on the line count.
        let caret = match caret_offset {
            Some(offset) => OfficeSelectionPoint {
                paragraph: paragraph_at_offset(self.format, &self.xml, offset)?,
                offset_utf16: caret.offset_utf16,
            },
            None => caret,
        };
        Ok(OfficeSelectionEdit {
            selection: OfficeSelection::collapsed(caret),
            change: OfficeSelectionChange {
                start_paragraph: start.paragraph,
                removed_paragraphs: end.paragraph - start.paragraph + 1,
                inserted_paragraphs: lines.len(),
            },
        })
    }

    /// Applies a character style across a selection as one transaction.
    pub fn apply_selection_style(
        &mut self,
        selection: &OfficeSelection,
        style: &TextStylePatch,
    ) -> OfficeResult<OfficeSelectionEdit> {
        style.validate(self.format)?;
        // Formatting never rewrites block topology, so a read-only selection
        // may cross table cells or a text box and is applied per paragraph.
        let (start, end) = self.validate_points(selection)?;
        let ranges = selected_styles(start, end, |paragraph| {
            self.paragraphs[paragraph].utf16_len()
        });
        let xml = apply_styles(
            self.format,
            &self.rendered_xml(),
            &ranges,
            style,
            &self.styles,
        )?;
        self.commit_structure(xml)?;
        Ok(OfficeSelectionEdit {
            selection: *selection,
            change: OfficeSelectionChange {
                start_paragraph: start.paragraph,
                removed_paragraphs: 0,
                inserted_paragraphs: 0,
            },
        })
    }

    pub(super) fn validate_selection(
        &self,
        selection: &OfficeSelection,
    ) -> OfficeResult<(OfficeSelectionPoint, OfficeSelectionPoint)> {
        let (start, end) = self.validate_points(selection)?;
        if start.paragraph == end.paragraph {
            return Ok((start, end));
        }

        let xml = self.rendered_xml();
        let parsed = Document::parse(&xml)?;
        let body = document_body(self.format, &parsed)?;
        let paragraphs: Vec<_> = body
            .descendants()
            .filter(|node| map_paragraph_tag(self.format, *node))
            .collect();
        let first = *paragraphs
            .get(start.paragraph)
            .ok_or(OfficeError::ParagraphIndex(start.paragraph))?;
        let last = *paragraphs
            .get(end.paragraph)
            .ok_or(OfficeError::ParagraphIndex(end.paragraph))?;
        let parent = first
            .parent_element()
            .ok_or_else(|| OfficeError::InvalidSelection("paragraph has no container".into()))?;
        for (index, paragraph) in paragraphs
            .iter()
            .enumerate()
            .take(end.paragraph + 1)
            .skip(start.paragraph)
        {
            if paragraph.parent_element().map(|node| node.range()) != Some(parent.range()) {
                return Err(OfficeError::InvalidSelection(format!(
                    "paragraph {index} belongs to a nested container"
                )));
            }
        }
        if last.parent_element().map(|node| node.range()) != Some(parent.range()) {
            return Err(OfficeError::InvalidSelection(
                "selection crosses document, table-cell or text-box containers".into(),
            ));
        }
        let children: Vec<_> = parent.children().filter(Node::is_element).collect();
        let first_index = children
            .iter()
            .position(|node| node.range() == first.range())
            .ok_or_else(|| {
                OfficeError::InvalidSelection("start paragraph is not a sibling".into())
            })?;
        let last_index = children
            .iter()
            .position(|node| node.range() == last.range())
            .ok_or_else(|| {
                OfficeError::InvalidSelection("end paragraph is not a sibling".into())
            })?;
        if first_index > last_index
            || children[first_index..=last_index]
                .iter()
                .any(|node| !map_paragraph_tag(self.format, *node))
        {
            return Err(OfficeError::InvalidSelection(
                "selection crosses a non-paragraph block".into(),
            ));
        }
        Ok((start, end))
    }

    /// Bounds-only validation: paragraph indexes and UTF-16 offsets.
    pub(super) fn validate_points(
        &self,
        selection: &OfficeSelection,
    ) -> OfficeResult<(OfficeSelectionPoint, OfficeSelectionPoint)> {
        let (start, end) = selection.normalized();
        for point in [start, end] {
            let paragraph = self
                .paragraphs
                .get(point.paragraph)
                .ok_or(OfficeError::ParagraphIndex(point.paragraph))?;
            if point.offset_utf16 > paragraph.utf16_len() {
                return Err(OfficeError::TextRange {
                    paragraph: point.paragraph,
                    start: point.offset_utf16,
                    end: point.offset_utf16,
                });
            }
        }
        Ok((start, end))
    }

    pub(super) fn prepare_selection_replacement(
        &self,
        start: OfficeSelectionPoint,
        end: OfficeSelectionPoint,
        lines: &[&str],
    ) -> OfficeResult<(String, Option<usize>)> {
        let xml = self.rendered_xml();
        let start_parts = paragraph_parts(self.format, &xml, start.paragraph)?;
        let end_parts = paragraph_parts(self.format, &xml, end.paragraph)?;
        let start_length = self.paragraphs[start.paragraph].utf16_len();

        if start.paragraph == end.paragraph && lines.len() == 1 {
            return range_edit::replace(
                self.format,
                &xml,
                start.paragraph,
                start.offset_utf16,
                end.offset_utf16,
                lines[0],
                &self.styles,
            )
            .map(|rendered| (rendered, None));
        }

        if start.paragraph == end.paragraph {
            let middle_properties = without_section_properties(
                self.format,
                &xml,
                start.paragraph,
                &start_parts.properties,
            )?;
            let left = range_edit::replace(
                self.format,
                &xml,
                start.paragraph,
                start.offset_utf16,
                start_length,
                lines[0],
                &self.styles,
            )?;
            let right = range_edit::replace(
                self.format,
                &xml,
                start.paragraph,
                0,
                end.offset_utf16,
                lines[lines.len() - 1],
                &self.styles,
            )?;
            let mut left_parts = paragraph_parts(self.format, &left, start.paragraph)?;
            let mut right_parts = paragraph_parts(self.format, &right, start.paragraph)?;
            left_parts.properties = middle_properties.clone();
            (left_parts.body, right_parts.body) = partition_unmodelled_split(
                self.format,
                &xml,
                start.paragraph,
                end.offset_utf16,
                &self.paragraphs[start.paragraph],
                &self.styles,
                (left_parts.body, right_parts.body),
            )?;
            let mut sequence = paragraph_with_parts(&left_parts, &left_parts.opening);
            for line in &lines[1..lines.len() - 1] {
                sequence.push_str(&clone_paragraph_with(
                    &left_parts,
                    line,
                    self.format,
                    &middle_properties,
                ));
            }
            let right_opening = strip_identity_attributes(&right_parts.opening);
            let right_fragment = paragraph_with_parts(&right_parts, &right_opening);
            sequence.push_str(&right_fragment);
            let caret = start_parts.range.start + sequence.len() - right_fragment.len();
            return Ok((
                replace_span(&xml, &start_parts.range, &end_parts.range, &sequence),
                Some(caret),
            ));
        }

        let left = range_edit::replace(
            self.format,
            &xml,
            start.paragraph,
            start.offset_utf16,
            start_length,
            lines[0],
            &self.styles,
        )?;
        let right_insertion = if lines.len() == 1 {
            ""
        } else {
            lines[lines.len() - 1]
        };
        let right = range_edit::replace(
            self.format,
            &left,
            end.paragraph,
            0,
            end.offset_utf16,
            right_insertion,
            &self.styles,
        )?;
        let left_parts = paragraph_parts(self.format, &right, start.paragraph)?;
        let right_parts = paragraph_parts(self.format, &right, end.paragraph)?;
        let middle_properties =
            without_section_properties(self.format, &xml, start.paragraph, &left_parts.properties)?;
        let sequence = if lines.len() == 1 {
            let mut merged = left_parts.body;
            merged.push_str(&body_with_local_namespaces(
                self.format,
                &xml,
                end.paragraph,
                &right_parts.body,
            )?);
            format!(
                "{}{}{}</{}>",
                left_parts.opening, left_parts.properties, merged, left_parts.name
            )
        } else {
            let mut sequence = paragraph_from_parts(&left_parts);
            for line in &lines[1..lines.len() - 1] {
                sequence.push_str(&clone_paragraph_with(
                    &left_parts,
                    line,
                    self.format,
                    &middle_properties,
                ));
            }
            sequence
        };
        let right_fragment = (lines.len() > 1).then(|| paragraph_from_parts(&right_parts));
        let mut sequence = sequence;
        if let Some(fragment) = &right_fragment {
            sequence.push_str(fragment);
        }
        let caret = right_fragment
            .map(|fragment| start_parts.range.start + sequence.len() - fragment.len());
        Ok((
            replace_span(&xml, &start_parts.range, &end_parts.range, &sequence),
            caret,
        ))
    }
}

/// Index of the outermost paragraph whose XML span contains `offset`.
///
/// Nested paragraphs (text boxes) start after their host paragraph, so the
/// first containing span in document order is the paragraph the caret belongs
/// to.
pub(super) fn paragraph_at_offset(
    format: OfficeFormat,
    xml: &str,
    offset: usize,
) -> OfficeResult<usize> {
    let parsed = Document::parse(xml)?;
    let body = document_body(format, &parsed)?;
    body.descendants()
        .filter(|node| map_paragraph_tag(format, *node))
        .position(|node| {
            let range = node.range();
            range.start <= offset && offset < range.end
        })
        .ok_or_else(|| {
            OfficeError::InvalidSelection(
                "caret paragraph is missing from the rebuilt document".into(),
            )
        })
}

fn replace_span(xml: &str, start: &Range<usize>, end: &Range<usize>, replacement: &str) -> String {
    let mut output = String::with_capacity(xml.len() + replacement.len());
    output.push_str(&xml[..start.start]);
    output.push_str(replacement);
    output.push_str(&xml[end.end..]);
    output
}

fn paragraph_parts(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
) -> OfficeResult<ParagraphParts> {
    let parsed = Document::parse(xml)?;
    let body = document_body(format, &parsed)?;
    let node = body
        .descendants()
        .filter(|node| map_paragraph_tag(format, *node))
        .nth(paragraph)
        .ok_or(OfficeError::ParagraphIndex(paragraph))?;
    let raw = &xml[node.range()];
    let raw_open_end = node.range().start + raw.find('>').map_or(0, |index| index + 1);
    let properties_node = node
        .children()
        .find(|child| format == OfficeFormat::Docx && child.has_tag_name((WORD_NS, "pPr")));
    let properties = properties_node
        .map(|node| xml[node.range()].to_owned())
        .unwrap_or_default();
    let content_start = properties_node.map_or(raw_open_end, |node| node.range().end);
    let content_end = if super::empty_element_text_start(node, xml).is_some() {
        range_edit::closing_tag_start(node, xml)
    } else {
        content_start
    };
    let opening = range_edit::opening_tag(node, xml).ok_or_else(|| {
        OfficeError::InvalidSelection("paragraph has no parseable opening tag".into())
    })?;
    let name = range_edit::start_tag_name(&opening).to_owned();
    Ok(ParagraphParts {
        range: node.range(),
        opening,
        name,
        properties,
        body: xml[content_start..content_end].to_owned(),
    })
}

fn paragraph_from_parts(parts: &ParagraphParts) -> String {
    paragraph_with_parts(parts, &parts.opening)
}

fn paragraph_with_parts(parts: &ParagraphParts, opening: &str) -> String {
    format!(
        "{}{}{}</{}>",
        opening, parts.properties, parts.body, parts.name
    )
}

fn clone_paragraph_with(
    parts: &ParagraphParts,
    text: &str,
    format: OfficeFormat,
    properties: &str,
) -> String {
    let body = match format {
        OfficeFormat::Docx => format!(
            r#"<w:r xmlns:w="{WORD_NS}">{}</w:r>"#,
            text_xml::word_elements(text)
        ),
        OfficeFormat::Odt => text_xml::odt_elements(text),
    };
    format!(
        "{}{}{}</{}>",
        strip_identity_attributes(&parts.opening),
        properties,
        body,
        parts.name
    )
}

fn without_section_properties(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
    properties: &str,
) -> OfficeResult<String> {
    if format != OfficeFormat::Docx || properties.is_empty() {
        return Ok(properties.to_owned());
    }
    let parsed = Document::parse(xml)?;
    let body = document_body(format, &parsed)?;
    let node = body
        .descendants()
        .filter(|node| map_paragraph_tag(format, *node))
        .nth(paragraph)
        .ok_or(OfficeError::ParagraphIndex(paragraph))?;
    let Some(paragraph_properties) = node
        .children()
        .find(|child| child.has_tag_name((WORD_NS, "pPr")))
    else {
        return Ok(properties.to_owned());
    };
    let Some(section) = paragraph_properties
        .children()
        .find(|child| child.has_tag_name((WORD_NS, "sectPr")))
    else {
        return Ok(properties.to_owned());
    };
    let start = section.range().start - paragraph_properties.range().start;
    let end = section.range().end - paragraph_properties.range().start;
    if end > properties.len() {
        return Err(OfficeError::InvalidSelection(
            "paragraph properties changed while split was prepared".into(),
        ));
    }
    let mut filtered = properties.to_owned();
    filtered.replace_range(start..end, "");
    Ok(filtered)
}

fn partition_unmodelled_split(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
    split_utf16: usize,
    model: &crate::office::OfficeParagraph,
    styles: &StyleCatalog,
    mut bodies: (String, String),
) -> OfficeResult<(String, String)> {
    let parsed = Document::parse(xml)?;
    let body = document_body(format, &parsed)?;
    let node = body
        .descendants()
        .filter(|node| map_paragraph_tag(format, *node))
        .nth(paragraph)
        .ok_or(OfficeError::ParagraphIndex(paragraph))?;
    let tokens = range_edit::collect_source_tokens(format, node, xml, styles)?;
    let mut cursor = 0usize;
    let mut boundary = node.range().end;
    for token in &tokens {
        let length = token.utf16_len(model);
        if split_utf16 < cursor + length {
            boundary = token.raw_range().start;
            break;
        }
        cursor += length;
        if split_utf16 == cursor {
            boundary = token.raw_range().end;
            break;
        }
    }
    for child in node.children().filter(Node::is_element) {
        if tokens
            .iter()
            .any(|token| child.range().contains(&token.raw_range().start))
        {
            continue;
        }
        let raw = &xml[child.range()];
        if child.range().end <= boundary {
            bodies.1 = remove_once(&bodies.1, raw);
        } else {
            bodies.0 = remove_once(&bodies.0, raw);
        }
    }
    Ok(bodies)
}

fn remove_once(value: &str, fragment: &str) -> String {
    value.replacen(fragment, "", 1)
}

fn body_with_local_namespaces(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
    body: &str,
) -> OfficeResult<String> {
    let parsed = Document::parse(xml)?;
    let document_node = document_body(format, &parsed)?;
    let node = document_node
        .descendants()
        .filter(|node| map_paragraph_tag(format, *node))
        .nth(paragraph)
        .ok_or(OfficeError::ParagraphIndex(paragraph))?;
    let namespaces = in_scope_namespaces(node, xml);
    let namespace_attributes = namespaces
        .iter()
        .map(|(name, value)| format!(r#"{name}="{value}""#))
        .collect::<Vec<_>>()
        .join(" ");
    let wrapped =
        format!("<office-selection-root {namespace_attributes}>{body}</office-selection-root>");
    let wrapped_document = Document::parse(&wrapped)?;
    let root = wrapped_document.root_element();
    let mut output = String::new();
    for child in root.children() {
        let raw = &wrapped[child.range()];
        if child.is_element() {
            let opening_length = child_opening_raw_len(child, &wrapped);
            let child_opening = &raw[..opening_length];
            output.push_str(&with_missing_namespaces(child_opening, &namespaces));
            output.push_str(&raw[opening_length..]);
        } else {
            output.push_str(raw);
        }
    }
    Ok(output)
}

fn in_scope_namespaces(node: Node<'_, '_>, xml: &str) -> Vec<(String, String)> {
    let mut namespaces = BTreeMap::new();
    for ancestor in node.ancestors().collect::<Vec<_>>().into_iter().rev() {
        if !ancestor.is_element() {
            continue;
        }
        let Some(opening) = range_edit::opening_tag(ancestor, xml) else {
            continue;
        };
        for (name, value) in start_tag_attributes(&opening) {
            if name == "xmlns" || name.starts_with("xmlns:") {
                namespaces.insert(name, value);
            }
        }
    }
    namespaces.into_iter().collect()
}

fn with_missing_namespaces(opening: &str, namespaces: &[(String, String)]) -> String {
    let existing = start_tag_attributes(opening);
    let mut additions = String::new();
    for (name, value) in namespaces {
        if existing.iter().any(|(candidate, _)| candidate == name) {
            continue;
        }
        additions.push_str(&format!(r#" {name}="{value}""#));
    }
    if additions.is_empty() {
        return opening.to_owned();
    }
    let close = if opening.trim_end().ends_with("/>") {
        opening
            .rfind('/')
            .unwrap_or(opening.len().saturating_sub(1))
    } else {
        opening
            .rfind('>')
            .unwrap_or(opening.len().saturating_sub(1))
    };
    format!("{}{}{}", &opening[..close], additions, &opening[close..])
}

fn child_opening_raw_len(node: Node<'_, '_>, xml: &str) -> usize {
    xml[node.range().start..node.range().end]
        .find('>')
        .map_or(0, |index| index + 1)
}

fn strip_identity_attributes(opening: &str) -> String {
    let attributes = start_tag_attributes(opening);
    let identities = [
        "w14:paraId",
        "w14:textId",
        "w16cid:paraId",
        "w16cid:durableId",
        "xml:id",
    ];
    let mut output = opening.to_owned();
    for (name, value) in attributes.into_iter().rev() {
        if identities.contains(&name.as_str()) {
            output = output.replacen(&format!(r#" {name}="{value}""#), "", 1);
        }
    }
    output
}

fn start_tag_attributes(opening: &str) -> Vec<(String, String)> {
    let bytes = opening.as_bytes();
    let mut index = 1usize;
    while index < bytes.len() && !bytes[index].is_ascii_whitespace() {
        index += 1;
    }
    let mut attributes = Vec::new();
    while index < bytes.len() {
        while index < bytes.len() && bytes[index].is_ascii_whitespace() {
            index += 1;
        }
        if index >= bytes.len() || matches!(bytes[index], b'>' | b'/') {
            break;
        }
        let name_start = index;
        while index < bytes.len()
            && !bytes[index].is_ascii_whitespace()
            && !matches!(bytes[index], b'=' | b'>' | b'/')
        {
            index += 1;
        }
        let name = &opening[name_start..index];
        while index < bytes.len() && bytes[index].is_ascii_whitespace() {
            index += 1;
        }
        if index >= bytes.len() || bytes[index] != b'=' {
            break;
        }
        index += 1;
        while index < bytes.len() && bytes[index].is_ascii_whitespace() {
            index += 1;
        }
        let Some(quote) = bytes
            .get(index)
            .copied()
            .filter(|byte| matches!(byte, b'"' | b'\''))
        else {
            break;
        };
        index += 1;
        let value_start = index;
        while index < bytes.len() && bytes[index] != quote {
            index += 1;
        }
        let value = &opening[value_start..index];
        attributes.push((name.to_owned(), value.to_owned()));
        index = index.saturating_add(1);
    }
    attributes
}

fn selected_styles(
    start: OfficeSelectionPoint,
    end: OfficeSelectionPoint,
    paragraph_len: impl Fn(usize) -> usize,
) -> Vec<StyledRange> {
    if start.paragraph == end.paragraph {
        return (start.offset_utf16 < end.offset_utf16)
            .then_some(StyledRange {
                paragraph: start.paragraph,
                start: start.offset_utf16,
                end: end.offset_utf16,
            })
            .into_iter()
            .collect();
    }
    let mut ranges = Vec::new();
    if start.offset_utf16 < paragraph_len(start.paragraph) {
        ranges.push(StyledRange {
            paragraph: start.paragraph,
            start: start.offset_utf16,
            end: paragraph_len(start.paragraph),
        });
    }
    for paragraph in start.paragraph + 1..end.paragraph {
        let length = paragraph_len(paragraph);
        if length > 0 {
            ranges.push(StyledRange {
                paragraph,
                start: 0,
                end: length,
            });
        }
    }
    if end.offset_utf16 > 0 {
        ranges.push(StyledRange {
            paragraph: end.paragraph,
            start: 0,
            end: end.offset_utf16,
        });
    }
    ranges
}

fn inserted_spans(start: OfficeSelectionPoint, lines: &[&str]) -> Vec<StyledRange> {
    let mut spans = Vec::new();
    let first_len = lines[0].encode_utf16().count();
    if first_len > 0 {
        spans.push(StyledRange {
            paragraph: start.paragraph,
            start: start.offset_utf16,
            end: start.offset_utf16 + first_len,
        });
    }
    for (index, line) in lines[1..].iter().enumerate() {
        let length = line.encode_utf16().count();
        if length > 0 {
            spans.push(StyledRange {
                paragraph: start.paragraph + index + 1,
                start: 0,
                end: length,
            });
        }
    }
    spans
}

fn apply_styles(
    format: OfficeFormat,
    xml: &str,
    ranges: &[StyledRange],
    style: &TextStylePatch,
    styles: &StyleCatalog,
) -> OfficeResult<String> {
    let ranges: Vec<_> = ranges
        .iter()
        .map(|range| (range.paragraph, range.start, range.end))
        .collect();
    style_edit::apply_many(format, xml, &ranges, style, styles)
}

#[cfg(test)]
mod tests {
    use super::super::*;
    use crate::office::{
        OfficeSelection, OfficeSelectionPoint, OfficeSessionDocument, OfficeSessions,
        TextStylePatch,
    };
    use std::fs::File;
    use std::io::{Cursor, Read, Write};
    use tempfile::tempdir;
    use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

    fn fixture(
        path: &std::path::Path,
        format: OfficeFormat,
        xml: &str,
        extra: &[(&str, &[u8])],
    ) -> OfficeResult<()> {
        let package = blank_package(format)?;
        let mut source = ZipArchive::new(Cursor::new(package.as_ref()))?;
        let mut writer = ZipWriter::new(File::create(path)?);
        for index in 0..source.len() {
            let entry = source.by_index(index)?;
            if entry.name() == format.part_name() {
                writer.start_file(entry.name(), SimpleFileOptions::default())?;
                writer.write_all(xml.as_bytes())?;
            } else {
                writer.raw_copy_file(entry)?;
            }
        }
        for (name, bytes) in extra {
            writer.start_file(*name, SimpleFileOptions::default())?;
            writer.write_all(bytes)?;
        }
        writer.finish()?;
        Ok(())
    }

    fn point(paragraph: usize, offset_utf16: usize) -> OfficeSelectionPoint {
        OfficeSelectionPoint {
            paragraph,
            offset_utf16,
        }
    }

    fn selection(
        anchor_paragraph: usize,
        anchor_offset: usize,
        head_paragraph: usize,
        head_offset: usize,
    ) -> OfficeSelection {
        OfficeSelection {
            anchor: point(anchor_paragraph, anchor_offset),
            head: point(head_paragraph, head_offset),
        }
    }

    fn run_with<'a>(paragraph: &'a OfficeParagraph, text: &str) -> &'a OfficeTextRun {
        paragraph
            .runs()
            .iter()
            .find(|run| run.text().contains(text))
            .unwrap_or_else(|| panic!("missing run containing {text:?}"))
    }

    fn read_part(path: &std::path::Path, format: OfficeFormat) -> OfficeResult<String> {
        let mut archive = ZipArchive::new(File::open(path)?)?;
        let mut xml = String::new();
        archive
            .by_name(format.part_name())?
            .read_to_string(&mut xml)?;
        Ok(xml)
    }

    #[test]
    fn selection_reverse_cross_paragraph_replace_is_one_history_entry(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let path = folder.path().join("reverse.docx");
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body>
            <w:p><w:pPr><w:pStyle w:val="Start"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>AB😀C</w:t></w:r></w:p>
            <w:p><w:pPr><w:jc w:val="center"/></w:pPr><w:r><w:rPr><w:i/></w:rPr><w:t>中间</w:t></w:r></w:p>
            <w:p><w:pPr><w:pStyle w:val="End"/></w:pPr><w:r><w:rPr><w:color w:val="FF3300"/></w:rPr><w:t>DE😀FG</w:t></w:r><w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t>尾</w:t></w:r></w:p>
            <w:sectPr/>
            </w:body></w:document>"#
        );
        fixture(&path, OfficeFormat::Docx, &xml, &[])?;
        let mut sessions = OfficeSessions::default();
        let id = sessions.open(&path)?;
        let document_revision = match sessions.document(id)? {
            OfficeSessionDocument::Text(document) => document.revision(),
            _ => unreachable!(),
        };

        let edit = sessions.replace_selection(id, &selection(2, 4, 0, 1), "新😀", None)?;

        assert_eq!(edit.change.start_paragraph, 0);
        assert_eq!(edit.change.removed_paragraphs, 3);
        assert_eq!(edit.change.inserted_paragraphs, 1);
        assert_eq!(edit.selection.anchor, point(0, 4));
        assert_eq!(edit.selection.head, point(0, 4));
        let info = sessions.info(id)?;
        assert_eq!(info.revision, 1);
        assert!(info.can_undo);
        let OfficeSessionDocument::Text(document) = sessions.document(id)? else {
            unreachable!()
        };
        assert_eq!(document.revision(), document_revision + 1);
        assert_eq!(document.paragraphs()[0].plain_text(), "A新😀FG尾");
        assert_eq!(document.paragraphs()[0].style_name(), Some("Start"));
        assert!(run_with(&document.paragraphs()[0], "A")
            .formatting_xml()
            .unwrap_or_default()
            .contains("<w:b"));
        assert!(run_with(&document.paragraphs()[0], "FG")
            .formatting_xml()
            .unwrap_or_default()
            .contains("FF3300"));
        assert!(run_with(&document.paragraphs()[0], "尾")
            .formatting_xml()
            .unwrap_or_default()
            .contains("<w:u"));

        assert!(sessions.undo(id)?);
        assert_eq!(sessions.info(id)?.revision, 2);
        assert_eq!(
            sessions.document(id)?.clone_text_for_test()?,
            vec!["AB😀C", "中间", "DE😀FG尾"]
        );
        assert!(sessions.redo(id)?);
        assert_eq!(sessions.info(id)?.revision, 3);
        assert_eq!(
            sessions.document(id)?.clone_text_for_test()?,
            vec!["A新😀FG尾"]
        );
        Ok(())
    }

    #[test]
    fn selection_odt_cross_paragraph_newlines_preserve_endpoint_spans(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let path = folder.path().join("forward.odt");
        let xml = format!(
            r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text>
            <text:p text:style-name="Body"><text:span text:style-name="Emphasis">AB😀C</text:span></text:p>
            <text:p text:style-name="Middle">中间</text:p>
            <text:p text:style-name="End"><text:span text:style-name="Strong">DE😀FG</text:span><text:span text:style-name="Remain">尾</text:span></text:p>
            </office:text></office:body></office:document-content>"#
        );
        fixture(&path, OfficeFormat::Odt, &xml, &[])?;
        let mut sessions = OfficeSessions::default();
        let id = sessions.open(&path)?;

        let edit = sessions.replace_selection(id, &selection(0, 1, 2, 4), "甲\n乙😀", None)?;

        assert_eq!(
            edit.change,
            crate::office::OfficeSelectionChange {
                start_paragraph: 0,
                removed_paragraphs: 3,
                inserted_paragraphs: 2,
            }
        );
        assert_eq!(edit.selection.anchor, point(1, 3));
        assert_eq!(sessions.info(id)?.revision, 1);
        let OfficeSessionDocument::Text(document) = sessions.document(id)? else {
            unreachable!()
        };
        assert_eq!(
            document
                .paragraphs()
                .iter()
                .map(|paragraph| paragraph.plain_text())
                .collect::<Vec<_>>(),
            vec!["A甲", "乙😀FG尾"]
        );
        assert_eq!(document.paragraphs()[0].style_name(), Some("Body"));
        assert_eq!(document.paragraphs()[1].style_name(), Some("End"));
        assert_eq!(
            run_with(&document.paragraphs()[0], "A甲").style_name(),
            Some("Emphasis")
        );
        assert_eq!(
            run_with(&document.paragraphs()[1], "FG").style_name(),
            Some("Strong")
        );
        assert_eq!(
            run_with(&document.paragraphs()[1], "尾").style_name(),
            Some("Remain")
        );
        Ok(())
    }

    #[test]
    fn selection_docx_collapsed_newline_split_and_boundary_delete_merge_roundtrip(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let path = folder.path().join("split.docx");
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:pPr><w:pStyle w:val="Keep"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>AB</w:t></w:r><w:r><w:rPr><w:i/></w:rPr><w:t>😀CD</w:t></w:r></w:p><w:sectPr/></w:body></w:document>"#
        );
        fixture(&path, OfficeFormat::Docx, &xml, &[])?;
        let mut sessions = OfficeSessions::default();
        let id = sessions.open(&path)?;

        let split = sessions.replace_selection(id, &selection(0, 4, 0, 4), "\n", None)?;
        assert_eq!(
            split.change,
            crate::office::OfficeSelectionChange {
                start_paragraph: 0,
                removed_paragraphs: 1,
                inserted_paragraphs: 2,
            }
        );
        assert_eq!(split.selection.anchor, point(1, 0));
        let OfficeSessionDocument::Text(document) = sessions.document(id)? else {
            unreachable!()
        };
        assert_eq!(document.paragraphs()[0].plain_text(), "AB😀");
        assert_eq!(document.paragraphs()[1].plain_text(), "CD");
        assert!(document
            .paragraphs()
            .iter()
            .all(|paragraph| paragraph.style_name() == Some("Keep")));
        assert!(run_with(&document.paragraphs()[0], "AB")
            .formatting_xml()
            .unwrap_or_default()
            .contains("<w:b"));
        assert!(run_with(&document.paragraphs()[1], "CD")
            .formatting_xml()
            .unwrap_or_default()
            .contains("<w:i"));

        let merge = sessions.replace_selection(id, &selection(1, 0, 0, 4), "", None)?;
        assert_eq!(
            merge.change,
            crate::office::OfficeSelectionChange {
                start_paragraph: 0,
                removed_paragraphs: 2,
                inserted_paragraphs: 1,
            }
        );
        assert_eq!(merge.selection.anchor, point(0, 4));
        assert_eq!(sessions.info(id)?.revision, 2);
        assert!(sessions.undo(id)?);
        assert_eq!(
            sessions.document(id)?.clone_text_for_test()?,
            vec!["AB😀", "CD"]
        );
        assert!(sessions.redo(id)?);
        assert_eq!(
            sessions.document(id)?.clone_text_for_test()?,
            vec!["AB😀CD"]
        );
        Ok(())
    }

    #[test]
    fn selection_style_across_paragraphs_is_one_undo_and_survives_save(
    ) -> Result<(), Box<dyn std::error::Error>> {
        for (format, extension, part) in [
            (OfficeFormat::Docx, "docx", "word/document.xml"),
            (OfficeFormat::Odt, "odt", "content.xml"),
        ] {
            let folder = tempdir()?;
            let path = folder.path().join(format!("style.{extension}"));
            let saved = folder.path().join(format!("saved.{extension}"));
            let xml = match format {
                OfficeFormat::Docx => format!(
                    r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>前A</w:t></w:r></w:p><w:p><w:r><w:rPr><w:i/></w:rPr><w:t>中B</w:t></w:r></w:p><w:p><w:r><w:t>C后</w:t></w:r></w:p><w:sectPr/></w:body></w:document>"#
                ),
                OfficeFormat::Odt => format!(
                    r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p>前A</text:p><text:p><text:span text:style-name="I">中B</text:span></text:p><text:p>C后</text:p></office:text></office:body></office:document-content>"#
                ),
            };
            fixture(&path, format, &xml, &[("custom/keep.bin", b"opaque bytes")])?;
            let mut sessions = OfficeSessions::default();
            let id = sessions.open(&path)?;
            let style = TextStylePatch {
                bold: Some(true),
                ..TextStylePatch::default()
            };
            let edit = sessions.apply_selection_style(id, &selection(0, 1, 2, 1), &style)?;
            assert_eq!(edit.change.removed_paragraphs, 0);
            assert_eq!(sessions.info(id)?.revision, 1);
            {
                let OfficeSessionDocument::Text(document) = sessions.document(id)? else {
                    unreachable!()
                };
                assert_eq!(document.paragraphs()[0].plain_text(), "前A");
                assert!(!run_with(&document.paragraphs()[0], "前")
                    .computed_style()
                    .bold
                    .unwrap_or(false));
                assert!(run_with(&document.paragraphs()[0], "A")
                    .computed_style()
                    .bold
                    .unwrap_or(false));
                assert!(run_with(&document.paragraphs()[1], "中B")
                    .computed_style()
                    .bold
                    .unwrap_or(false));
                assert!(run_with(&document.paragraphs()[2], "C")
                    .computed_style()
                    .bold
                    .unwrap_or(false));
                assert!(!run_with(&document.paragraphs()[2], "后")
                    .computed_style()
                    .bold
                    .unwrap_or(false));
            }
            assert!(sessions.undo(id)?);
            assert_eq!(sessions.info(id)?.revision, 2);
            assert!(sessions.redo(id)?);
            assert_eq!(sessions.info(id)?.revision, 3);
            sessions.save_to(id, &saved)?;
            drop(sessions);
            let reopened = OfficeDocument::open(&saved)?;
            assert!(run_with(&reopened.paragraphs()[1], "中B")
                .computed_style()
                .bold
                .unwrap_or(false));
            let mut archive = ZipArchive::new(File::open(&saved)?)?;
            let mut unknown = Vec::new();
            archive
                .by_name("custom/keep.bin")?
                .read_to_end(&mut unknown)?;
            assert_eq!(unknown, b"opaque bytes");
            let mut main = String::new();
            archive.by_name(part)?.read_to_string(&mut main)?;
            assert!(main.contains("<w:b") || main.contains("font-weight=\"bold\""));
        }
        Ok(())
    }

    #[test]
    fn snapshot_export_and_mark_saved_keep_path_and_revision_checkpoint(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let path = folder.path().join("working.docx");
        let export = folder.path().join("export.docx");
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>AB</w:t></w:r></w:p></w:body></w:document>"#
        );
        fixture(&path, OfficeFormat::Docx, &xml, &[])?;
        let mut sessions = OfficeSessions::default();
        let id = sessions.open(&path)?;

        let edit = sessions.replace_selection(id, &selection(0, 1, 0, 1), "X", None)?;
        assert_eq!(edit.selection.anchor, point(0, 2));
        let edited = sessions.info(id)?.clone();
        assert_eq!(edited.revision, 1);
        assert!(edited.dirty);

        sessions.snapshot_to(id, &export)?;
        let exported_while_dirty = sessions.info(id)?.clone();
        assert_eq!(exported_while_dirty.path, edited.path);
        assert_eq!(exported_while_dirty.revision, edited.revision);
        assert!(exported_while_dirty.dirty);
        let reopened_export = OfficeDocument::open(&export)?;
        assert_eq!(reopened_export.paragraphs()[0].plain_text(), "AXB");

        sessions.mark_saved(id, edited.revision)?;
        let marked = sessions.info(id)?.clone();
        assert_eq!(marked.path, edited.path);
        assert_eq!(marked.revision, edited.revision);
        assert!(!marked.dirty);

        sessions.replace_selection(id, &selection(0, 3, 0, 3), "Y", None)?;
        assert_eq!(sessions.info(id)?.revision, 2);
        assert!(sessions.mark_saved(id, edited.revision).is_err());
        assert!(sessions.info(id)?.dirty);
        assert_eq!(
            OfficeDocument::open(&path)?.paragraphs()[0].plain_text(),
            "AB"
        );
        Ok(())
    }

    #[test]
    fn selection_rejects_cross_cell_edit_without_dirtying() -> OfficeResult<()> {
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:tbl><w:tr><w:tc><w:p><w:r><w:t>甲</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>乙</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>"#
        );
        let mut document = {
            let folder = tempdir()?;
            let path = folder.path().join("cells.docx");
            fixture(&path, OfficeFormat::Docx, &xml, &[])?;
            OfficeDocument::open(path)?
        };
        let revision = document.revision();
        assert!(document
            .replace_selection(&selection(0, 0, 1, 1), "跨格", None)
            .is_err());
        assert_eq!(document.revision(), revision);
        assert_eq!(document.paragraphs()[0].plain_text(), "甲");
        assert_eq!(document.paragraphs()[1].plain_text(), "乙");
        Ok(())
    }

    #[test]
    fn selection_rejects_body_range_that_crosses_nested_textbox_paragraph() -> OfficeResult<()> {
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><w:body><w:p><w:r><w:t>正文A</w:t></w:r><w:r><w:drawing><wp:inline><a:graphic><a:graphicData><w:txbxContent><w:p><w:r><w:t>框内</w:t></w:r></w:p></w:txbxContent></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p><w:p><w:r><w:t>正文B</w:t></w:r></w:p><w:sectPr/></w:body></w:document>"#
        );
        let mut document = {
            let folder = tempdir()?;
            let path = folder.path().join("textbox.docx");
            fixture(&path, OfficeFormat::Docx, &xml, &[])?;
            OfficeDocument::open(path)?
        };
        assert_eq!(document.paragraphs().len(), 3);
        let revision = document.revision();
        assert!(document
            .replace_selection(&selection(0, 1, 2, 1), "跨框", None)
            .is_err());
        assert_eq!(document.revision(), revision);
        assert_eq!(
            document
                .paragraphs()
                .iter()
                .map(OfficeParagraph::plain_text)
                .collect::<Vec<_>>(),
            vec!["正文A", "框内", "正文B"]
        );
        Ok(())
    }

    #[test]
    fn selection_split_keeps_unmodelled_object_once_and_does_not_clone_identity() -> OfficeResult<()>
    {
        let folder = tempdir()?;
        let path = folder.path().join("objects.docx");
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}" xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"><w:body><w:p w14:paraId="11111111"><w:r><w:t>AB</w:t></w:r><w:bookmarkStart w:id="7" w:name="keep"/><w:drawing><wp:inline><wp:docPr id="3" name="keep"/></wp:inline></w:drawing><w:bookmarkEnd w:id="7"/><w:r><w:t>CD</w:t></w:r></w:p><w:sectPr/></w:body></w:document>"#
        );
        fixture(&path, OfficeFormat::Docx, &xml, &[])?;
        let mut document = OfficeDocument::open(path)?;
        let revision = document.revision();
        document.replace_selection(&selection(0, 2, 0, 2), "\n", None)?;
        assert_eq!(document.revision(), revision + 1);
        assert_eq!(document.paragraphs()[0].plain_text(), "AB");
        assert_eq!(document.paragraphs()[1].plain_text(), "CD");
        let saved = folder.path().join("objects-saved.docx");
        document.save_to(&saved)?;
        let saved_xml = read_part(&saved, OfficeFormat::Docx)?;
        assert_eq!(saved_xml.matches("<w:drawing>").count(), 1);
        assert_eq!(saved_xml.matches("<w:bookmarkStart").count(), 1);
        assert_eq!(saved_xml.matches("<w:bookmarkEnd").count(), 1);
        assert_eq!(saved_xml.matches(r#"w14:paraId="11111111""#).count(), 1);
        Ok(())
    }

    #[test]
    fn selection_split_keeps_section_properties_only_on_tail_paragraph() -> OfficeResult<()> {
        let folder = tempdir()?;
        let path = folder.path().join("section.docx");
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}" xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml"><w:body><w:p w14:paraId="22222222"><w:pPr><w:pStyle w:val="Keep"/><w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>AB</w:t></w:r><w:r><w:rPr><w:i/></w:rPr><w:t>CD</w:t></w:r></w:p></w:body></w:document>"#
        );
        fixture(&path, OfficeFormat::Docx, &xml, &[])?;
        let mut document = OfficeDocument::open(path)?;
        document.replace_selection(&selection(0, 2, 0, 2), "\n", None)?;
        assert_eq!(document.paragraphs()[0].plain_text(), "AB");
        assert_eq!(document.paragraphs()[1].plain_text(), "CD");
        assert_eq!(document.paragraphs()[0].style_name(), Some("Keep"));
        assert_eq!(document.paragraphs()[1].style_name(), Some("Keep"));
        assert!(run_with(&document.paragraphs()[0], "AB")
            .formatting_xml()
            .unwrap_or_default()
            .contains("<w:b"));
        assert!(run_with(&document.paragraphs()[1], "CD")
            .formatting_xml()
            .unwrap_or_default()
            .contains("<w:i"));
        let saved = folder.path().join("section-saved.docx");
        document.save_to(&saved)?;
        let rendered = read_part(&saved, OfficeFormat::Docx)?;
        assert_eq!(rendered.matches("<w:sectPr>").count(), 1);
        assert_eq!(rendered.matches(r#"w14:paraId="22222222""#).count(), 1);
        let paragraphs = rendered.split("</w:p>").collect::<Vec<_>>();
        assert!(!paragraphs[0].contains("<w:sectPr>"));
        assert!(paragraphs[1].contains("<w:sectPr>"));
        Ok(())
    }

    #[test]
    fn selection_merge_imports_endpoint_namespace_declarations_once() -> OfficeResult<()> {
        for (format, extension) in [(OfficeFormat::Docx, "docx"), (OfficeFormat::Odt, "odt")] {
            let xml = match format {
                OfficeFormat::Docx => format!(
                    r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p xmlns:local="urn:example:one"><w:r><w:t>AB</w:t></w:r><local:start/></w:p><w:p xmlns:local="urn:example:two"><w:r><w:t>CD</w:t></w:r><local:end/></w:p><w:sectPr/></w:body></w:document>"#
                ),
                OfficeFormat::Odt => format!(
                    r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p xmlns:local="urn:example:one">AB<local:start/></text:p><text:p xmlns:local="urn:example:two"><text:span>CD</text:span><local:end/></text:p></office:text></office:body></office:document-content>"#
                ),
            };
            let folder = tempdir()?;
            let path = folder.path().join(format!("namespace.{extension}"));
            fixture(&path, format, &xml, &[])?;
            let mut document = OfficeDocument::open(path)?;
            document.replace_selection(&selection(0, 1, 1, 1), "", None)?;
            let saved = folder.path().join(format!("namespace-saved.{extension}"));
            document.save_to(&saved)?;
            let rendered = read_part(&saved, format)?;
            assert_eq!(rendered.matches("local:start").count(), 1);
            assert_eq!(rendered.matches("local:end").count(), 1);
            assert!(rendered.contains(r#"xmlns:local="urn:example:one""#));
            assert!(rendered.contains(r#"xmlns:local="urn:example:two""#));
            assert_eq!(document.paragraphs()[0].plain_text(), "AD");
        }
        Ok(())
    }

    #[test]
    fn selection_unstyled_same_paragraph_uses_run_fast_path_and_advances_caret() -> OfficeResult<()>
    {
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>ABCDEF</w:t></w:r></w:p><w:p><w:r><w:t>untouched</w:t></w:r></w:p><w:sectPr/></w:body></w:document>"#
        );
        let mut document = {
            let folder = tempdir()?;
            let path = folder.path().join("fast.docx");
            fixture(&path, OfficeFormat::Docx, &xml, &[])?;
            OfficeDocument::open(path)?
        };
        let untouched_runs = document.paragraphs()[1].runs().as_ptr();
        let revision = document.revision();
        let edit = document.replace_selection(&selection(0, 5, 0, 5), "ABC", None)?;
        assert_eq!(edit.selection.anchor, point(0, 8));
        assert_eq!(document.revision(), revision + 1);
        assert_eq!(document.paragraphs()[0].plain_text(), "ABCDEABCF");
        assert_eq!(document.paragraphs()[1].runs().as_ptr(), untouched_runs);
        Ok(())
    }

    #[test]
    fn selection_inserts_one_inline_line_break_across_paragraphs(
    ) -> Result<(), Box<dyn std::error::Error>> {
        for (format, extension) in [(OfficeFormat::Docx, "docx"), (OfficeFormat::Odt, "odt")] {
            let xml = match format {
                OfficeFormat::Docx => format!(
                    r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>AB</w:t></w:r></w:p><w:p><w:r><w:t>CD</w:t></w:r></w:p><w:sectPr/></w:body></w:document>"#
                ),
                OfficeFormat::Odt => format!(
                    r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p>AB</text:p><text:p>CD</text:p></office:text></office:body></office:document-content>"#
                ),
            };
            let folder = tempdir()?;
            let path = folder.path().join(format!("line-break.{extension}"));
            let saved = folder.path().join(format!("line-break-saved.{extension}"));
            fixture(&path, format, &xml, &[])?;
            let mut sessions = OfficeSessions::default();
            let id = sessions.open(&path)?;
            let edit = sessions.insert_line_break(id, &selection(0, 1, 1, 1))?;
            assert_eq!(
                edit.change,
                crate::office::OfficeSelectionChange {
                    start_paragraph: 0,
                    removed_paragraphs: 2,
                    inserted_paragraphs: 1,
                }
            );
            assert_eq!(edit.selection.anchor, point(0, 2));
            assert_eq!(sessions.info(id)?.revision, 1);
            assert_eq!(sessions.document(id)?.clone_text_for_test()?, vec!["A\nD"]);
            sessions.save_to(id, &saved)?;
            let rendered = read_part(&saved, format)?;
            assert!(
                match format {
                    OfficeFormat::Docx => rendered.matches("<w:br").count(),
                    OfficeFormat::Odt => rendered.matches("<text:line-break").count(),
                } == 1
            );
            assert!(sessions.undo(id)?);
            assert_eq!(
                sessions.document(id)?.clone_text_for_test()?,
                vec!["AB", "CD"]
            );
            assert_eq!(sessions.info(id)?.revision, 2);
        }
        Ok(())
    }

    #[test]
    fn selection_style_2000_paragraphs_reports_transaction_duration(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let path = folder.path().join("style-2000.docx");
        let paragraphs = (0..2000)
            .map(|index| format!(r#"<w:p><w:r><w:t>{index}</w:t></w:r></w:p>"#))
            .collect::<String>();
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body>{paragraphs}</w:body></w:document>"#
        );
        fixture(&path, OfficeFormat::Docx, &xml, &[])?;
        let mut sessions = OfficeSessions::default();
        let id = sessions.open(&path)?;
        let style = TextStylePatch {
            bold: Some(true),
            ..TextStylePatch::default()
        };
        let selection = selection(0, 0, 1999, sessions.document(id)?.text_len_for_test(1999)?);
        let started = std::time::Instant::now();
        let edit = sessions.apply_selection_style(id, &selection, &style)?;
        let elapsed = started.elapsed();
        eprintln!("SELF_OFFICE_STYLE_2000_MS={}", elapsed.as_millis());
        assert_eq!(edit.change.start_paragraph, 0);
        assert_eq!(sessions.info(id)?.revision, 1);
        assert!(sessions.document(id)?.text_formats_are_bold_for_test()?);
        Ok(())
    }

    trait SessionDocumentText {
        fn clone_text_for_test(&self) -> OfficeResult<Vec<String>>;
        fn text_len_for_test(&self, paragraph: usize) -> OfficeResult<usize>;
        fn text_formats_are_bold_for_test(&self) -> OfficeResult<bool>;
    }

    impl SessionDocumentText for OfficeSessionDocument {
        fn clone_text_for_test(&self) -> OfficeResult<Vec<String>> {
            match self {
                OfficeSessionDocument::Text(document) => Ok(document
                    .paragraphs()
                    .iter()
                    .map(OfficeParagraph::plain_text)
                    .collect()),
                _ => Err(OfficeError::UnsupportedFormat),
            }
        }

        fn text_len_for_test(&self, paragraph: usize) -> OfficeResult<usize> {
            match self {
                OfficeSessionDocument::Text(document) => document
                    .paragraphs()
                    .get(paragraph)
                    .map(OfficeParagraph::utf16_len)
                    .ok_or(OfficeError::ParagraphIndex(paragraph)),
                _ => Err(OfficeError::UnsupportedFormat),
            }
        }

        fn text_formats_are_bold_for_test(&self) -> OfficeResult<bool> {
            match self {
                OfficeSessionDocument::Text(document) => {
                    Ok(document.paragraphs().iter().all(|paragraph| {
                        paragraph
                            .runs()
                            .iter()
                            .all(|run| run.computed_style().bold == Some(true))
                    }))
                }
                _ => Err(OfficeError::UnsupportedFormat),
            }
        }
    }
}
