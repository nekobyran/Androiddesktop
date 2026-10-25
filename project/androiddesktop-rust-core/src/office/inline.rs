use super::package::{child_xml, OfficeError, OfficeFormat, OfficeResult, TEXT_NS, WORD_NS};
use roxmltree::Node;

/// Text entries reference the existing editable run; controls keep their own properties.
#[derive(Debug, Clone)]
pub enum OfficeInline {
    Text { run: usize },
    // Keep ordinary text entries compact rather than storing control properties in every entry.
    Control(Box<OfficeControl>),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OfficeControlKind {
    Space,
    Tab,
    LineBreak,
    PageBreak,
    ColumnBreak,
    NoBreakHyphen,
    SoftHyphen,
}

impl OfficeControlKind {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Space => "space",
            Self::Tab => "tab",
            Self::LineBreak => "line_break",
            Self::PageBreak => "page_break",
            Self::ColumnBreak => "column_break",
            Self::NoBreakHyphen => "no_break_hyphen",
            Self::SoftHyphen => "soft_hyphen",
        }
    }

    pub(super) fn character(self) -> char {
        match self {
            Self::Space => ' ',
            Self::Tab => '\t',
            Self::LineBreak => '\n',
            Self::PageBreak => '\u{c}',
            Self::ColumnBreak => '\u{b}',
            Self::NoBreakHyphen => '\u{2011}',
            Self::SoftHyphen => '\u{ad}',
        }
    }
}

#[derive(Debug, Clone)]
pub struct OfficeControl {
    kind: OfficeControlKind,
    count: usize,
    style_name: Option<String>,
    formatting_xml: Option<String>,
}

impl OfficeControl {
    pub fn kind(&self) -> OfficeControlKind {
        self.kind
    }
    pub fn count(&self) -> usize {
        self.count
    }
    pub fn style_name(&self) -> Option<&str> {
        self.style_name.as_deref()
    }
    pub fn formatting_xml(&self) -> Option<&str> {
        self.formatting_xml.as_deref()
    }
}

pub(super) fn read_control(
    format: OfficeFormat,
    paragraph: Node<'_, '_>,
    node: Node<'_, '_>,
    xml: &str,
) -> OfficeResult<Option<OfficeControl>> {
    if !node.is_element() {
        return Ok(None);
    }
    let (kind, count, style_name, formatting_xml) = match format {
        OfficeFormat::Docx => {
            if node.tag_name().namespace() != Some(WORD_NS)
                || !matches!(
                    node.tag_name().name(),
                    "tab" | "ptab" | "cr" | "br" | "noBreakHyphen" | "softHyphen"
                )
            {
                return Ok(None);
            }
            let Some(run) = node
                .ancestors()
                .take_while(|ancestor| *ancestor != paragraph)
                .find(|ancestor| ancestor.has_tag_name((WORD_NS, "r")))
            else {
                return Ok(None);
            };
            let kind = match node.tag_name().name() {
                "tab" | "ptab" => OfficeControlKind::Tab,
                "cr" => OfficeControlKind::LineBreak,
                "noBreakHyphen" => OfficeControlKind::NoBreakHyphen,
                "softHyphen" => OfficeControlKind::SoftHyphen,
                "br" => match node.attribute((WORD_NS, "type")) {
                    None | Some("textWrapping") => OfficeControlKind::LineBreak,
                    Some("page") => OfficeControlKind::PageBreak,
                    Some("column") => OfficeControlKind::ColumnBreak,
                    Some(kind) => {
                        return Err(OfficeError::InvalidInline(format!(
                            "unknown Word break type: {kind}"
                        )))
                    }
                },
                _ => return Ok(None),
            };
            (kind, 1, None, child_xml(run, WORD_NS, "rPr", xml))
        }
        OfficeFormat::Odt => {
            if node.tag_name().namespace() != Some(TEXT_NS) {
                return Ok(None);
            }
            let (kind, count) = match node.tag_name().name() {
                "tab" => (OfficeControlKind::Tab, 1),
                "line-break" => (OfficeControlKind::LineBreak, 1),
                "s" => {
                    let count = match node.attribute((TEXT_NS, "c")) {
                        None => 1,
                        Some(value) => value
                            .trim()
                            .parse::<usize>()
                            .ok()
                            .filter(|count| *count > 0)
                            .ok_or_else(|| {
                                OfficeError::InvalidInline(format!(
                                    "invalid ODF space count: {value}"
                                ))
                            })?,
                    };
                    (OfficeControlKind::Space, count)
                }
                _ => return Ok(None),
            };
            if !odt_inline_context(node, paragraph) {
                return Ok(None);
            }
            let style_name = odt_span_style(node, paragraph);
            (kind, count, style_name, None)
        }
    };
    Ok(Some(OfficeControl {
        kind,
        count,
        style_name,
        formatting_xml,
    }))
}

/// ODT body inline content must be reached through text-namespace elements only.
/// Annotation and other foreign-object metadata carry prose in `dc:creator` and
/// similar elements; such controls are not document body content.
pub(super) fn odt_inline_context(node: Node<'_, '_>, paragraph: Node<'_, '_>) -> bool {
    node.ancestors()
        .take_while(|ancestor| *ancestor != paragraph)
        .filter(|ancestor| ancestor.is_element())
        .all(|ancestor| ancestor.tag_name().namespace() == Some(TEXT_NS))
}

pub(super) fn odt_span_style(node: Node<'_, '_>, paragraph: Node<'_, '_>) -> Option<String> {
    node.ancestors()
        .take_while(|ancestor| *ancestor != paragraph)
        .filter(|ancestor| ancestor.has_tag_name((TEXT_NS, "span")))
        .find_map(|span| span.attribute((TEXT_NS, "style-name")))
        .map(str::to_owned)
}
