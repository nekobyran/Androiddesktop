use super::media::{MediaCatalog, OFFICE_RELATIONSHIPS_NS};
use super::package::{child_xml, OfficeError, OfficeFormat, OfficeResult, TEXT_NS, WORD_NS};
use roxmltree::Node;

pub(super) const DRAWING_NS: &str = "http://schemas.openxmlformats.org/drawingml/2006/main";
pub(super) const WORD_DRAWING_NS: &str =
    "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing";
pub(super) const ODT_DRAWING_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0";
pub(super) const SVG_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0";
pub(super) const XLINK_NS: &str = "http://www.w3.org/1999/xlink";

/// Text entries reference the existing editable run; controls keep their own properties.
#[derive(Debug, Clone)]
pub enum OfficeInline {
    Text {
        run: usize,
    },
    // Keep ordinary text entries compact rather than storing control properties in every entry.
    Control(Box<OfficeControl>),
    /// A picture occupies one object character; `run` is its own run entry.
    Image {
        run: usize,
        image: usize,
    },
}

/// One embedded or linked picture.
///
/// `resource` is the immutable package part name. Linked pictures have no part,
/// so they stay `resource: None` plus `external`, and never become exportable.
#[derive(Debug, Clone)]
pub struct OfficeImage {
    resource: Option<String>,
    mime: Option<String>,
    width_pt: f64,
    height_pt: f64,
    alt: Option<String>,
    external: Option<String>,
    missing: bool,
    range: std::ops::Range<usize>,
}

impl OfficeImage {
    pub fn resource(&self) -> Option<&str> {
        self.resource.as_deref()
    }

    pub fn mime(&self) -> Option<&str> {
        self.mime.as_deref()
    }

    pub fn width_pt(&self) -> f64 {
        self.width_pt
    }

    pub fn height_pt(&self) -> f64 {
        self.height_pt
    }

    pub fn alt(&self) -> Option<&str> {
        self.alt.as_deref()
    }

    pub fn external(&self) -> Option<&str> {
        self.external.as_deref()
    }

    pub fn missing(&self) -> bool {
        self.missing
    }

    /// Byte span of the native picture element in the XML it was read from.
    pub(super) fn range(&self) -> std::ops::Range<usize> {
        self.range.clone()
    }
}

/// Reads a picture element. Anything unrecognized returns `None`, which keeps
/// the source markup untouched instead of inventing a generic object.
pub(super) fn read_image(
    format: OfficeFormat,
    paragraph: Node<'_, '_>,
    node: Node<'_, '_>,
    media: Option<&MediaCatalog>,
) -> OfficeResult<Option<OfficeImage>> {
    if !node.is_element() {
        return Ok(None);
    }
    match format {
        OfficeFormat::Docx => read_word_image(paragraph, node, media),
        OfficeFormat::Odt => read_odt_image(node, media),
    }
}

fn read_word_image(
    paragraph: Node<'_, '_>,
    node: Node<'_, '_>,
    media: Option<&MediaCatalog>,
) -> OfficeResult<Option<OfficeImage>> {
    if !node.has_tag_name((WORD_NS, "drawing")) {
        return Ok(None);
    }
    if !node
        .ancestors()
        .take_while(|ancestor| *ancestor != paragraph)
        .any(|ancestor| ancestor.has_tag_name((WORD_NS, "r")))
    {
        return Ok(None);
    }
    let Some(blip) = node
        .descendants()
        .find(|entry| entry.has_tag_name((DRAWING_NS, "blip")))
    else {
        return Ok(None);
    };
    let embed = blip.attribute((OFFICE_RELATIONSHIPS_NS, "embed"));
    let link = blip.attribute((OFFICE_RELATIONSHIPS_NS, "link"));
    if embed.is_none() && link.is_none() {
        return Ok(None);
    }
    let entry = embed
        .or(link)
        .and_then(|id| media.and_then(|catalog| catalog.relation(id)));
    let extent = node
        .descendants()
        .find(|element| element.has_tag_name((WORD_DRAWING_NS, "extent")));
    let emu_to_pt = |value: Option<&str>| {
        value
            .and_then(|value| value.trim().parse::<f64>().ok())
            .map(|emu| emu / 12700.0)
            .unwrap_or(0.0)
    };
    let properties = node
        .descendants()
        .find(|element| element.has_tag_name((WORD_DRAWING_NS, "docPr")));
    let alt = properties
        .and_then(|element| element.attribute("descr"))
        .or_else(|| properties.and_then(|element| element.attribute("title")))
        .map(str::to_owned);
    let external = entry
        .filter(|entry| entry.external)
        .map(|entry| entry.resource.clone());
    Ok(Some(OfficeImage {
        resource: entry
            .filter(|entry| !entry.external)
            .map(|entry| entry.resource.clone()),
        mime: entry.and_then(|entry| entry.mime.clone()),
        width_pt: emu_to_pt(extent.and_then(|element| element.attribute("cx"))),
        height_pt: emu_to_pt(extent.and_then(|element| element.attribute("cy"))),
        alt,
        missing: embed.is_some() && media.is_some() && entry.is_none(),
        external,
        range: node.range(),
    }))
}

fn read_odt_image(
    node: Node<'_, '_>,
    media: Option<&MediaCatalog>,
) -> OfficeResult<Option<OfficeImage>> {
    if !node.has_tag_name((ODT_DRAWING_NS, "frame")) {
        return Ok(None);
    }
    let image = node.descendants().find(|entry| {
        entry.has_tag_name((ODT_DRAWING_NS, "image"))
            && entry
                .ancestors()
                .find(|ancestor| ancestor.has_tag_name((ODT_DRAWING_NS, "frame")))
                == Some(node)
    });
    let Some(image) = image else {
        return Ok(None);
    };
    let href = image.attribute((XLINK_NS, "href")).unwrap_or_default();
    if href.is_empty() {
        return Ok(None);
    }
    let linked = ["http:", "https:", "file:", "ftp:"]
        .iter()
        .any(|scheme| href.to_ascii_lowercase().starts_with(scheme));
    let entry = if linked {
        None
    } else {
        media.and_then(|catalog| catalog.href(href).ok().flatten())
    };
    let text = |name: &str| {
        node.children()
            .find(|child| child.has_tag_name((SVG_NS, name)))
            .and_then(|child| child.text())
            .map(str::to_owned)
    };
    Ok(Some(OfficeImage {
        resource: entry.map(|entry| entry.resource.clone()),
        mime: entry
            .and_then(|entry| entry.mime.clone())
            .or_else(|| (!linked).then(|| super::media::mime_for(href)).flatten()),
        width_pt: length_pt(node.attribute((SVG_NS, "width"))),
        height_pt: length_pt(node.attribute((SVG_NS, "height"))),
        alt: text("title").or_else(|| text("desc")),
        missing: !linked && media.is_some() && entry.is_none(),
        external: linked.then(|| href.to_owned()),
        range: node.range(),
    }))
}

/// ODF lengths carry a unit suffix; drawing sizes are reported in points.
fn length_pt(value: Option<&str>) -> f64 {
    let Some(value) = value else {
        return 0.0;
    };
    let value = value.trim();
    let split = value
        .find(|character: char| !character.is_ascii_digit() && character != '.' && character != '-')
        .unwrap_or(value.len());
    let (number, unit) = value.split_at(split);
    let Ok(number) = number.parse::<f64>() else {
        return 0.0;
    };
    let points = match unit.trim() {
        "cm" => number * 72.0 / 2.54,
        "mm" => number * 72.0 / 25.4,
        "in" => number * 72.0,
        "pt" => number,
        "pc" => number * 12.0,
        "px" => number * 0.75,
        _ => return 0.0,
    };
    (points * 100.0).round() / 100.0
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
