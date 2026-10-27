//! Effective character formatting for text runs.
//!
//! DOCX resolution order is document defaults, then the paragraph style chain,
//! then the run's character style chain, then direct run formatting. ODT reads
//! default styles, named styles and automatic styles from the content and
//! styles parts and applies the paragraph and span style chains the same way.

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ComputedTextStyle {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub bold: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub italic: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub underline: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub strikeout: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub double_strikeout: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub font_size_pt: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub font_family: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub color_rgb: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub highlight_rgb: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub style_name: Option<String>,
}

// A missing declaration inherits; an explicit automatic/transparent value clears.
#[derive(Default)]
struct StyleProperties {
    values: ComputedTextStyle,
    clear_color: bool,
    clear_highlight: bool,
}

use super::package::{OfficeFormat, OfficeResult, TEXT_NS, WORD_NS};
use super::paragraph_style::{self, ComputedParagraphStyle, ParagraphProperties};
use roxmltree::{Document, Node};
use std::collections::{BTreeMap, BTreeSet};

const OFFICE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
pub(super) const STYLE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:style:1.0";
pub(super) const FO_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0";

#[derive(Default)]
pub(super) struct StyleCatalog {
    word_defaults: StyleProperties,
    word_default_paragraph: Option<String>,
    word_default_character: Option<String>,
    word_paragraph_defaults: ParagraphProperties,
    odt_paragraph_defaults: ParagraphProperties,
    odt_default_paragraph: StyleProperties,
    odt_default_text: StyleProperties,
    paragraphs: BTreeMap<String, NamedStyle>,
    characters: BTreeMap<String, NamedStyle>,
    odt_font_faces: BTreeMap<String, String>,
}

struct NamedStyle {
    parent: Option<String>,
    properties: StyleProperties,
    paragraph: ParagraphProperties,
}

impl ComputedTextStyle {
    fn apply(&mut self, properties: &StyleProperties, toggles: bool) {
        let next = &properties.values;
        for (current, value) in [
            (&mut self.bold, next.bold),
            (&mut self.italic, next.italic),
            (&mut self.strikeout, next.strikeout),
            (&mut self.double_strikeout, next.double_strikeout),
        ] {
            if let Some(value) = value {
                if toggles {
                    if value {
                        *current = Some(!(*current).unwrap_or(false));
                    }
                } else {
                    *current = Some(value);
                }
            }
        }
        if let Some(value) = next.underline {
            self.underline = Some(value);
        }
        if let Some(value) = next.font_size_pt {
            self.font_size_pt = Some(value);
        }
        if let Some(value) = &next.font_family {
            self.font_family = Some(value.clone());
        }
        if properties.clear_color {
            self.color_rgb = None;
        } else if let Some(value) = next.color_rgb {
            self.color_rgb = Some(value);
        }
        if properties.clear_highlight {
            self.highlight_rgb = None;
        } else if let Some(value) = next.highlight_rgb {
            self.highlight_rgb = Some(value);
        }
    }
}

impl StyleCatalog {
    pub(super) fn load(
        format: OfficeFormat,
        stylesheet: Option<&str>,
        content: &Document<'_>,
    ) -> OfficeResult<Self> {
        let mut catalog = Self::default();
        if let Some(xml) = stylesheet {
            let styles = Document::parse(xml)?;
            match format {
                OfficeFormat::Docx => catalog.read_word(&styles),
                OfficeFormat::Odt => catalog.read_odt(&styles),
            }
        }
        if format == OfficeFormat::Odt {
            catalog.read_odt(content);
        }
        Ok(catalog)
    }

    fn read_word(&mut self, styles: &Document<'_>) {
        let defaults = styles
            .descendants()
            .find(|node| node.has_tag_name((WORD_NS, "docDefaults")))
            .and_then(|node| {
                node.children()
                    .find(|child| child.has_tag_name((WORD_NS, "rPrDefault")))
            })
            .and_then(|node| {
                node.children()
                    .find(|child| child.has_tag_name((WORD_NS, "rPr")))
            });
        if let Some(rpr) = defaults {
            self.word_defaults = word_properties(rpr);
        }
        self.word_paragraph_defaults = styles
            .descendants()
            .find(|node| node.has_tag_name((WORD_NS, "pPrDefault")))
            .and_then(|node| {
                node.children()
                    .find(|child| child.has_tag_name((WORD_NS, "pPr")))
            })
            .map(paragraph_style::word_properties)
            .unwrap_or_default();

        for style in styles
            .descendants()
            .filter(|node| node.has_tag_name((WORD_NS, "style")))
        {
            let Some(id) = style.attribute((WORD_NS, "styleId")) else {
                continue;
            };
            let (target, default) = match style.attribute((WORD_NS, "type")) {
                Some("paragraph") => (&mut self.paragraphs, &mut self.word_default_paragraph),
                Some("character") => (&mut self.characters, &mut self.word_default_character),
                _ => continue,
            };
            if style.attribute((WORD_NS, "default")).is_some_and(word_on) {
                *default = Some(id.to_owned());
            }
            let parent = style
                .children()
                .find(|child| child.has_tag_name((WORD_NS, "basedOn")))
                .and_then(|child| child.attribute((WORD_NS, "val")))
                .map(str::to_owned);
            let properties = style
                .children()
                .find(|child| child.has_tag_name((WORD_NS, "rPr")))
                .map(word_properties)
                .unwrap_or_default();
            let paragraph = style
                .children()
                .find(|child| child.has_tag_name((WORD_NS, "pPr")))
                .map(paragraph_style::word_properties)
                .unwrap_or_default();
            target.insert(
                id.to_owned(),
                NamedStyle {
                    parent,
                    properties,
                    paragraph,
                },
            );
        }
    }

    fn read_odt(&mut self, styles: &Document<'_>) {
        for face in styles
            .descendants()
            .filter(|node| node.has_tag_name((STYLE_NS, "font-face")))
        {
            if let (Some(name), Some(family)) = (
                face.attribute((STYLE_NS, "name")),
                face.attribute((
                    "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0",
                    "font-family",
                )),
            ) {
                self.odt_font_faces
                    .insert(name.to_owned(), family.trim_matches(['\'', '"']).to_owned());
            }
        }
        for default in styles
            .descendants()
            .filter(|node| node.has_tag_name((STYLE_NS, "default-style")))
        {
            if default.attribute((STYLE_NS, "family")) == Some("paragraph") {
                if let Some(properties) = default
                    .children()
                    .find(|child| child.has_tag_name((STYLE_NS, "paragraph-properties")))
                {
                    self.odt_paragraph_defaults = paragraph_style::odt_properties(properties);
                }
            }
            let properties = default
                .children()
                .find(|child| child.has_tag_name((STYLE_NS, "text-properties")))
                .map(|node| self.odt_text_properties(node));
            if let Some(properties) = properties {
                match default.attribute((STYLE_NS, "family")) {
                    Some("paragraph") => self.odt_default_paragraph = properties,
                    Some("text") => self.odt_default_text = properties,
                    _ => {}
                }
            }
        }
        for style in styles.descendants().filter(|node| {
            node.has_tag_name((STYLE_NS, "style"))
                && node.ancestors().any(|parent| {
                    parent.has_tag_name((OFFICE_NS, "styles"))
                        || parent.has_tag_name((OFFICE_NS, "automatic-styles"))
                })
        }) {
            let Some(name) = style.attribute((STYLE_NS, "name")) else {
                continue;
            };
            let family = style.attribute((STYLE_NS, "family"));
            if !matches!(family, Some("paragraph" | "text")) {
                continue;
            }
            let parent = style
                .attribute((STYLE_NS, "parent-style-name"))
                .map(str::to_owned);
            let properties = style
                .children()
                .find(|child| child.has_tag_name((STYLE_NS, "text-properties")))
                .map(|node| self.odt_text_properties(node))
                .unwrap_or_default();
            let paragraph = style
                .children()
                .find(|child| child.has_tag_name((STYLE_NS, "paragraph-properties")))
                .map(paragraph_style::odt_properties)
                .unwrap_or_default();
            let target = if family == Some("paragraph") {
                &mut self.paragraphs
            } else {
                &mut self.characters
            };
            target.insert(
                name.to_owned(),
                NamedStyle {
                    parent,
                    properties,
                    paragraph,
                },
            );
        }
    }

    pub(super) fn resolve(
        &self,
        format: OfficeFormat,
        paragraph: Node<'_, '_>,
        token: Node<'_, '_>,
    ) -> ComputedTextStyle {
        match format {
            OfficeFormat::Docx => self.resolve_word(paragraph, token),
            OfficeFormat::Odt => self.resolve_odt(paragraph, token),
        }
    }

    fn odt_text_properties(&self, node: Node<'_, '_>) -> StyleProperties {
        let mut properties = odt_properties(node);
        if node.attribute((FO_NS, "font-family")).is_none() {
            if let Some(family) = node
                .attribute((STYLE_NS, "font-name"))
                .and_then(|name| self.odt_font_faces.get(name))
            {
                properties.values.font_family = Some(family.clone());
            }
        }
        properties
    }

    pub(super) fn font_face_for_family(&self, family: &str) -> Option<&str> {
        self.odt_font_faces
            .iter()
            .find(|(_, value)| value.as_str() == family)
            .map(|(name, _)| name.as_str())
    }

    pub(super) fn has_font_face(&self, name: &str) -> bool {
        self.odt_font_faces.contains_key(name)
    }

    pub(super) fn has_character_style(&self, name: &str) -> bool {
        self.characters.contains_key(name)
    }

    pub(super) fn resolve_paragraph(
        &self,
        format: OfficeFormat,
        paragraph: Node<'_, '_>,
    ) -> ComputedParagraphStyle {
        let mut properties = match format {
            OfficeFormat::Docx => self.word_paragraph_defaults.clone(),
            OfficeFormat::Odt => self.odt_paragraph_defaults.clone(),
        };
        let direct = paragraph
            .children()
            .find(|node| node.has_tag_name((WORD_NS, "pPr")));
        let name = match format {
            OfficeFormat::Docx => direct
                .and_then(|node| {
                    node.children()
                        .find(|child| child.has_tag_name((WORD_NS, "pStyle")))
                })
                .and_then(|node| node.attribute((WORD_NS, "val")))
                .or(self.word_default_paragraph.as_deref()),
            OfficeFormat::Odt => paragraph.attribute((TEXT_NS, "style-name")),
        };
        if let Some(name) = name {
            let mut chain = Vec::new();
            let mut visited = BTreeSet::new();
            let mut current = Some(name);
            while let Some(id) = current {
                if !visited.insert(id) {
                    break;
                }
                let Some(style) = self.paragraphs.get(id) else {
                    break;
                };
                chain.push(&style.paragraph);
                current = style.parent.as_deref();
            }
            for style in chain.into_iter().rev() {
                properties.apply(style);
            }
        }
        if format == OfficeFormat::Docx {
            if let Some(direct) = direct {
                properties.apply(&paragraph_style::word_properties(direct));
            }
        }
        let mut computed = properties.finish(format);
        computed.style_name = name.map(str::to_owned);
        computed
    }

    fn resolve_word(&self, paragraph: Node<'_, '_>, token: Node<'_, '_>) -> ComputedTextStyle {
        let mut computed = ComputedTextStyle::default();
        computed.apply(&self.word_defaults, false);
        let style = paragraph
            .children()
            .find(|node| node.has_tag_name((WORD_NS, "pPr")))
            .and_then(|properties| {
                properties
                    .children()
                    .find(|node| node.has_tag_name((WORD_NS, "pStyle")))
            })
            .and_then(|node| node.attribute((WORD_NS, "val")))
            .or(self.word_default_paragraph.as_deref());
        if let Some(name) = style {
            self.apply_chain(&mut computed, name, &self.paragraphs, true);
            computed.style_name = Some(name.to_owned());
        }

        let rpr = token
            .ancestors()
            .take_while(|node| *node != paragraph)
            .find(|node| node.has_tag_name((WORD_NS, "r")))
            .and_then(|run| {
                run.children()
                    .find(|node| node.has_tag_name((WORD_NS, "rPr")))
            });
        let character = rpr
            .and_then(|properties| {
                properties
                    .children()
                    .find(|node| node.has_tag_name((WORD_NS, "rStyle")))
            })
            .and_then(|node| node.attribute((WORD_NS, "val")))
            .or(self.word_default_character.as_deref());
        if let Some(name) = character {
            self.apply_chain(&mut computed, name, &self.characters, true);
            computed.style_name = Some(name.to_owned());
        }
        if let Some(properties) = rpr {
            computed.apply(&word_properties(properties), false);
        }
        // Resolve the two independent OOXML toggle properties before exposing
        // their aggregate state to the editor's generic strikeout control.
        if computed.double_strikeout == Some(true) {
            computed.strikeout = Some(true);
        }
        computed
    }

    fn resolve_odt(&self, paragraph: Node<'_, '_>, token: Node<'_, '_>) -> ComputedTextStyle {
        let mut computed = ComputedTextStyle::default();
        computed.apply(&self.odt_default_text, false);
        computed.apply(&self.odt_default_paragraph, false);
        if let Some(name) = paragraph.attribute((TEXT_NS, "style-name")) {
            self.apply_chain(&mut computed, name, &self.paragraphs, false);
            computed.style_name = Some(name.to_owned());
        }
        let outer_to_inner = token
            .ancestors()
            .take_while(|node| *node != paragraph)
            .filter(|node| node.has_tag_name((TEXT_NS, "span")))
            .collect::<Vec<_>>();
        for span in outer_to_inner.into_iter().rev() {
            if let Some(name) = span.attribute((TEXT_NS, "style-name")) {
                self.apply_chain(&mut computed, name, &self.characters, false);
                computed.style_name = Some(name.to_owned());
            }
        }
        computed
    }

    fn apply_chain(
        &self,
        computed: &mut ComputedTextStyle,
        style_id: &str,
        family: &BTreeMap<String, NamedStyle>,
        toggles: bool,
    ) {
        let mut chain = Vec::new();
        let mut visited = BTreeSet::new();
        let mut current = Some(style_id);
        while let Some(id) = current {
            if !visited.insert(id.to_owned()) {
                break;
            }
            let Some(definition) = family.get(id) else {
                break;
            };
            chain.push(&definition.properties);
            current = definition.parent.as_deref();
        }
        for properties in chain.into_iter().rev() {
            computed.apply(properties, toggles);
        }
    }
}

fn word_properties(rpr: Node<'_, '_>) -> StyleProperties {
    let mut style = ComputedTextStyle::default();
    let mut clear_color = false;
    let mut clear_highlight = false;
    for node in rpr.children().filter(|node| node.is_element()) {
        if node.tag_name().namespace() != Some(WORD_NS) {
            continue;
        }
        let value = node.attribute((WORD_NS, "val"));
        match node.tag_name().name() {
            "b" => style.bold = Some(value.is_none_or(word_on)),
            "i" => style.italic = Some(value.is_none_or(word_on)),
            "strike" => style.strikeout = Some(value.is_none_or(word_on)),
            "dstrike" => style.double_strikeout = Some(value.is_none_or(word_on)),
            "u" => style.underline = Some(!matches!(value, Some("none") | Some("0"))),
            "sz" => style.font_size_pt = value.and_then(|v| v.parse::<f64>().ok()).map(|v| v / 2.0),
            "rFonts" => {
                style.font_family = node
                    .attribute((WORD_NS, "ascii"))
                    .or_else(|| node.attribute((WORD_NS, "hAnsi")))
                    .map(str::to_owned);
            }
            "color" => {
                clear_color = value == Some("auto");
                style.color_rgb = value.and_then(rgb);
            }
            "highlight" => {
                clear_highlight = value == Some("none");
                style.highlight_rgb = value.and_then(word_highlight);
            }
            _ => {}
        }
    }
    StyleProperties {
        values: style,
        clear_color,
        clear_highlight,
    }
}

pub(super) fn word_on(value: &str) -> bool {
    !matches!(value, "0" | "false" | "off" | "no")
}

fn rgb(value: &str) -> Option<u32> {
    let digits = value.strip_prefix('#').unwrap_or(value);
    if digits.len() == 6 {
        u32::from_str_radix(digits, 16).ok()
    } else {
        None
    }
}

fn word_highlight(name: &str) -> Option<u32> {
    match name {
        "black" => Some(0x000000),
        "blue" => Some(0x0000FF),
        "cyan" => Some(0x00FFFF),
        "green" => Some(0x00FF00),
        "magenta" => Some(0xFF00FF),
        "red" => Some(0xFF0000),
        "yellow" => Some(0xFFFF00),
        "white" => Some(0xFFFFFF),
        "darkBlue" => Some(0x000080),
        "darkCyan" => Some(0x008080),
        "darkGreen" => Some(0x008000),
        "darkMagenta" => Some(0x800080),
        "darkRed" => Some(0x800000),
        "darkYellow" => Some(0x808000),
        "darkGray" => Some(0x808080),
        "lightGray" => Some(0xC0C0C0),
        _ => None,
    }
}

fn odt_properties(properties: Node<'_, '_>) -> StyleProperties {
    let mut computed = ComputedTextStyle::default();
    let mut clear_highlight = false;
    for (target, style_name, type_name) in [
        (
            &mut computed.underline,
            "text-underline-style",
            "text-underline-type",
        ),
        (
            &mut computed.strikeout,
            "text-line-through-style",
            "text-line-through-type",
        ),
    ] {
        let line_style = properties.attribute((STYLE_NS, style_name));
        let line_type = properties.attribute((STYLE_NS, type_name));
        *target = if line_style == Some("none") || line_type == Some("none") {
            Some(false)
        } else {
            line_style.map(|_| true)
        };
    }
    for attribute in properties.attributes() {
        let value = attribute.value();
        match (attribute.namespace(), attribute.name()) {
            (Some(FO_NS), "font-weight") => {
                computed.bold = match value {
                    "bold" | "bolder" => Some(true),
                    "normal" | "lighter" => Some(false),
                    _ => value.parse::<u16>().ok().map(|weight| weight >= 600),
                };
            }
            (Some(FO_NS), "font-style") => {
                computed.italic = match value {
                    "italic" | "oblique" => Some(true),
                    "normal" => Some(false),
                    _ => None,
                };
            }
            (Some(FO_NS), "font-size") => computed.font_size_pt = odt_font_size(value),
            (Some(FO_NS), "font-family") => {
                computed.font_family = Some(
                    value
                        .trim_matches(|character| character == '\'' || character == '"')
                        .to_owned(),
                );
            }
            (Some(STYLE_NS), "font-name") if computed.font_family.is_none() => {
                computed.font_family = Some(value.to_owned());
            }
            (Some(FO_NS), "color") => computed.color_rgb = rgb(value),
            (Some(FO_NS), "background-color") | (Some(STYLE_NS), "text-background-color") => {
                clear_highlight = value == "transparent";
                computed.highlight_rgb = rgb(value);
            }
            _ => {}
        }
    }
    StyleProperties {
        values: computed,
        clear_color: false,
        clear_highlight,
    }
}

fn odt_font_size(value: &str) -> Option<f64> {
    for (unit, multiplier) in [
        ("pt", 1.0),
        ("pc", 12.0),
        ("in", 72.0),
        ("cm", 72.0 / 2.54),
        ("mm", 72.0 / 25.4),
        ("px", 0.75),
    ] {
        if let Some(amount) = value.strip_suffix(unit) {
            return amount
                .trim()
                .parse::<f64>()
                .ok()
                .map(|size| size * multiplier);
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::super::{OfficeDocument, OfficeFormat};
    use super::ComputedTextStyle;
    use std::fs;
    use std::io::Write;
    use tempfile::tempdir;
    use zip::{write::SimpleFileOptions, CompressionMethod, ZipWriter};

    const WORD_NS: &str = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    const OFFICE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
    const TEXT_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";
    const STYLE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:style:1.0";
    const FO_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0";

    #[test]
    fn test_paragraph_style_docx_cascade_keeps_individual_properties() {
        let document = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:pPr><w:pStyle w:val="Body"/><w:jc w:val="center"/><w:spacing w:before="0"/><w:ind w:hanging="240"/></w:pPr><w:r><w:t>Body</w:t></w:r></w:p></w:body></w:document>"#
        );
        let styles = format!(
            r#"<w:styles xmlns:w="{WORD_NS}"><w:docDefaults><w:pPrDefault><w:pPr><w:spacing w:after="80"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:styleId="Base"><w:pPr><w:ind w:left="720" w:right="360"/><w:jc w:val="both"/></w:pPr></w:style><w:style w:type="paragraph" w:styleId="Body"><w:basedOn w:val="Base"/></w:style></w:styles>"#
        );
        let (_folder, path) = docx(&document, &styles);
        let opened = OfficeDocument::open(path).unwrap();
        let value = serde_json::to_value(opened.computed_paragraph_style(0).unwrap()).unwrap();
        assert_eq!(value["alignment"], "center");
        assert_eq!(value["styleName"], "Body");
        for (key, expected) in [
            ("indentLeft", 36.0),
            ("indentRight", 18.0),
            ("firstLineIndent", -12.0),
            ("spaceBefore", 0.0),
            ("spaceAfter", 4.0),
        ] {
            assert_eq!(value[key]["kind"], "points", "{key}");
            assert_eq!(value[key]["value"].as_f64(), Some(expected), "{key}");
        }
    }

    #[test]
    fn test_paragraph_style_docx_line_rule_merges_before_unit_conversion() {
        for (direct, kind, expected) in [
            (r#"w:line="360" w:lineRule="auto""#, "multiple", 1.5),
            (r#"w:line="400" w:lineRule="exact""#, "exactly", 20.0),
            (r#"w:line="240" w:lineRule="atLeast""#, "atLeast", 12.0),
            (r#"w:lineRule="exact""#, "exactly", 24.0),
        ] {
            let document = format!(
                r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:pPr><w:pStyle w:val="Body"/><w:spacing {direct}/><w:keepNext w:val="0"/><w:keepLines w:val="false"/><w:widowControl w:val="off"/><w:pageBreakBefore/></w:pPr><w:r><w:t>Line</w:t></w:r></w:p></w:body></w:document>"#
            );
            let styles = format!(
                r#"<w:styles xmlns:w="{WORD_NS}"><w:style w:type="paragraph" w:styleId="Body"><w:pPr><w:spacing w:line="480" w:lineRule="auto"/><w:keepNext/><w:keepLines/><w:widowControl/></w:pPr></w:style></w:styles>"#
            );
            let (_folder, path) = docx(&document, &styles);
            let opened = OfficeDocument::open(path).unwrap();
            let value = serde_json::to_value(opened.computed_paragraph_style(0).unwrap()).unwrap();
            assert_eq!(value["lineSpacing"]["kind"], kind);
            assert_eq!(value["lineSpacing"]["value"].as_f64(), Some(expected));
            for key in ["keepWithNext", "keepTogether", "widowControl"] {
                assert_eq!(value[key], false, "{key}");
            }
            assert_eq!(value["breakBefore"], "page");
        }
    }

    #[test]
    fn test_paragraph_style_odt_keeps_relative_lengths_and_named_inheritance() {
        let content = format!(
            r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}" xmlns:style="{STYLE_NS}" xmlns:fo="{FO_NS}"><office:automatic-styles><style:style style:name="P1" style:family="paragraph" style:parent-style-name="Body"><style:paragraph-properties fo:text-align="center" fo:margin-top="0cm" fo:keep-with-next="auto" fo:line-height="150%" fo:text-indent="-5%" fo:margin-right="10%"/></style:style></office:automatic-styles><office:body><office:text><text:p text:style-name="P1">Body</text:p></office:text></office:body></office:document-content>"#
        );
        let styles = format!(
            r#"<office:document-styles xmlns:office="{OFFICE_NS}" xmlns:style="{STYLE_NS}" xmlns:fo="{FO_NS}"><office:styles><style:default-style style:family="paragraph"><style:paragraph-properties fo:margin-bottom="4pt"/></style:default-style><style:style style:name="Body" style:family="paragraph"><style:paragraph-properties fo:margin-left="1cm" fo:keep-with-next="always"/></style:style></office:styles></office:document-styles>"#
        );
        let (_folder, path) = odt(&content, &styles);
        let opened = OfficeDocument::open(path).unwrap();
        let value = serde_json::to_value(opened.computed_paragraph_style(0).unwrap()).unwrap();
        assert_eq!(value["alignment"], "center");
        assert_eq!(value["styleName"], "P1");
        assert!((value["indentLeft"]["value"].as_f64().unwrap() - 72.0 / 2.54).abs() < 1e-9);
        assert_eq!(value["indentLeft"]["kind"], "points");
        assert_eq!(value["indentRight"]["kind"], "percent");
        assert_eq!(value["indentRight"]["value"].as_f64(), Some(10.0));
        assert_eq!(value["firstLineIndent"]["kind"], "percent");
        assert_eq!(value["firstLineIndent"]["value"].as_f64(), Some(-5.0));
        assert_eq!(value["spaceBefore"]["value"].as_f64(), Some(0.0));
        assert_eq!(value["spaceAfter"]["value"].as_f64(), Some(4.0));
        assert_eq!(value["keepWithNext"], false);
        assert_eq!(value["lineSpacing"]["kind"], "multiple");
        assert_eq!(value["lineSpacing"]["value"].as_f64(), Some(1.5));
    }

    #[test]
    fn test_paragraph_style_empty_default_and_structural_edit_survive_save() {
        let document = format!(
            r#"<q:document xmlns:q="{WORD_NS}"><q:body><q:p/><q:p><q:pPr><q:pStyle q:val="Body"/></q:pPr><q:r><q:t>Body</q:t></q:r></q:p></q:body></q:document>"#
        );
        let styles = format!(
            r#"<s:styles xmlns:s="{WORD_NS}"><s:style s:type="paragraph" s:default="1" s:styleId="Normal"><s:pPr><s:jc s:val="right"/><s:ind s:left="200" s:leftChars="150"/></s:pPr></s:style><s:style s:type="paragraph" s:styleId="Body"><s:basedOn s:val="Normal"/><s:pPr><s:jc s:val="center"/></s:pPr></s:style></s:styles>"#
        );
        let (folder, path) = docx(&document, &styles);
        let mut opened = OfficeDocument::open(path).unwrap();
        assert!(opened.paragraphs()[0].runs().is_empty());
        let empty = serde_json::to_value(opened.computed_paragraph_style(0).unwrap()).unwrap();
        assert_eq!(empty["alignment"], "right");
        assert_eq!(empty["styleName"], "Normal");
        assert_eq!(empty["indentLeft"]["kind"], "characters");
        assert_eq!(empty["indentLeft"]["value"].as_f64(), Some(1.5));
        let before = serde_json::to_value(opened.computed_paragraph_style(1).unwrap()).unwrap();
        assert_eq!(before["alignment"], "center");
        opened.insert_paragraph_before(1, "Inserted").unwrap();
        assert_eq!(
            serde_json::to_value(opened.computed_paragraph_style(2).unwrap()).unwrap(),
            before
        );
        let saved = folder.path().join("saved.docx");
        opened.save_to(&saved).unwrap();
        let reopened = OfficeDocument::open(saved).unwrap();
        assert_eq!(
            serde_json::to_value(reopened.computed_paragraph_style(0).unwrap()).unwrap(),
            empty
        );
        assert_eq!(
            serde_json::to_value(reopened.computed_paragraph_style(2).unwrap()).unwrap(),
            before
        );
    }

    #[test]
    fn test_style_explicit_colors_clear_inherited_values() {
        let document = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:rPr><w:color w:val="auto"/><w:highlight w:val="none"/></w:rPr><w:t>Automatic</w:t></w:r></w:p></w:body></w:document>"#
        );
        let styles = format!(
            r#"<w:styles xmlns:w="{WORD_NS}"><w:docDefaults><w:rPrDefault><w:rPr><w:color w:val="FF0000"/><w:highlight w:val="yellow"/></w:rPr></w:rPrDefault></w:docDefaults></w:styles>"#
        );
        let (_folder, path) = docx(&document, &styles);
        let word = OfficeDocument::open(&path).unwrap();
        let computed = word.computed_style(0, 0).unwrap();
        assert_eq!(computed.color_rgb, None);
        assert_eq!(computed.highlight_rgb, None);

        let content = format!(
            r##"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:style="{STYLE_NS}" xmlns:text="{TEXT_NS}" xmlns:fo="{FO_NS}"><office:automatic-styles><style:style style:name="Clear" style:family="text"><style:text-properties fo:background-color="transparent"/></style:style></office:automatic-styles><office:body><office:text><text:p><text:span text:style-name="Clear">Transparent</text:span></text:p></office:text></office:body></office:document-content>"##
        );
        let styles = format!(
            r##"<office:document-styles xmlns:office="{OFFICE_NS}" xmlns:style="{STYLE_NS}" xmlns:fo="{FO_NS}"><office:styles><style:default-style style:family="paragraph"><style:text-properties fo:color="#003366" fo:background-color="#FFFF00"/></style:default-style></office:styles></office:document-styles>"##
        );
        let (_folder, path) = odt(&content, &styles);
        let odt = OfficeDocument::open(&path).unwrap();
        let computed = odt.computed_style(0, 0).unwrap();
        assert_eq!(computed.color_rgb, Some(0x003366));
        assert_eq!(computed.highlight_rgb, None);
    }

    #[test]
    fn test_style_odt_decoration_does_not_depend_on_attribute_order() {
        for properties in [
            r#"style:text-underline-style="none" style:text-underline-type="single" style:text-line-through-style="none" style:text-line-through-type="single""#,
            r#"style:text-line-through-type="single" style:text-line-through-style="none" style:text-underline-type="single" style:text-underline-style="none""#,
        ] {
            let content = format!(
                r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:style="{STYLE_NS}" xmlns:text="{TEXT_NS}"><office:automatic-styles><style:style style:name="Outer" style:family="text"><style:text-properties style:text-underline-style="solid" style:text-line-through-style="solid"/></style:style><style:style style:name="Clear" style:family="text"><style:text-properties {properties}/></style:style></office:automatic-styles><office:body><office:text><text:p><text:span text:style-name="Outer">Outer<text:span text:style-name="Clear">Inner</text:span></text:span></text:p></office:text></office:body></office:document-content>"#
            );
            let styles = format!(r#"<office:document-styles xmlns:office="{OFFICE_NS}"/>"#);
            let (_folder, path) = odt(&content, &styles);
            let opened = OfficeDocument::open(&path).unwrap();
            let outer = opened.computed_style(0, 0).unwrap();
            assert_eq!(outer.underline, Some(true));
            assert_eq!(outer.strikeout, Some(true));
            let inner = opened.computed_style(0, 1).unwrap();
            assert_eq!(inner.underline, Some(false), "{properties}");
            assert_eq!(inner.strikeout, Some(false), "{properties}");
        }
    }

    const CONTENT_TYPES: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>"#;

    const ROOT_RELS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"#;

    const DOCUMENT_RELS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"#;

    fn write_zip(path: &std::path::Path, parts: &[(&str, &str)]) {
        let file = fs::File::create(path).unwrap();
        let mut zip = ZipWriter::new(file);
        let deflate = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        for (name, body) in parts {
            zip.start_file(*name, deflate).unwrap();
            zip.write_all(body.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
    }

    fn docx(document: &str, styles: &str) -> (tempfile::TempDir, std::path::PathBuf) {
        let folder = tempdir().unwrap();
        let path = folder.path().join("styles.docx");
        write_zip(
            &path,
            &[
                ("[Content_Types].xml", CONTENT_TYPES),
                ("_rels/.rels", ROOT_RELS),
                ("word/document.xml", document),
                ("word/styles.xml", styles),
                ("word/_rels/document.xml.rels", DOCUMENT_RELS),
            ],
        );
        (folder, path)
    }

    fn odt(content: &str, styles: &str) -> (tempfile::TempDir, std::path::PathBuf) {
        let folder = tempdir().unwrap();
        let path = folder.path().join("styles.odt");
        let file = fs::File::create(&path).unwrap();
        let mut zip = ZipWriter::new(file);
        zip.start_file(
            "mimetype",
            SimpleFileOptions::default().compression_method(CompressionMethod::Stored),
        )
        .unwrap();
        zip.write_all(b"application/vnd.oasis.opendocument.text")
            .unwrap();
        let deflate = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        for (name, body) in [
            ("content.xml", content),
            ("styles.xml", styles),
            (
                "META-INF/manifest.xml",
                r#"<?xml version="1.0" encoding="UTF-8"?>
<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">
  <manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text"/>
  <manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>
  <manifest:file-entry manifest:full-path="styles.xml" manifest:media-type="text/xml"/>
</manifest:manifest>"#,
            ),
        ] {
            zip.start_file(name, deflate).unwrap();
            zip.write_all(body.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
        (folder, path)
    }

    #[test]
    fn test_computed_style_docx_defaults_style_chain_and_direct_false() {
        let document = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:pPr><w:pStyle w:val="Strong"/></w:pPr><w:r><w:rPr><w:b w:val="0"/></w:rPr><w:t>粗</w:t></w:r></w:p></w:body></w:document>"#
        );
        let styles = format!(
            r#"<w:styles xmlns:w="{WORD_NS}">
  <w:docDefaults><w:rPrDefault><w:rPr><w:b/><w:sz w:val="22"/><w:rFonts w:ascii="Default Font"/></w:rPr></w:rPrDefault></w:docDefaults>
  <w:style w:type="paragraph" w:styleId="Base"><w:name w:val="Base"/><w:rPr><w:i/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Strong"><w:name w:val="Strong"/><w:basedOn w:val="Base"/></w:style>
</w:styles>"#
        );
        let (_folder, path) = docx(&document, &styles);
        let opened = OfficeDocument::open(&path).unwrap();

        let style = opened.computed_style(0, 0).unwrap();
        assert_eq!(
            style,
            ComputedTextStyle {
                bold: Some(false),
                italic: Some(true),
                font_size_pt: Some(11.0),
                font_family: Some("Default Font".into()),
                style_name: Some("Strong".into()),
                ..ComputedTextStyle::default()
            }
        );
    }

    #[test]
    fn test_computed_style_docx_character_style_overrides_paragraph_style() {
        let document = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:pPr><w:pStyle w:val="Body"/></w:pPr><w:r><w:rPr><w:rStyle w:val="Emph"/></w:rPr><w:t>强调</w:t></w:r></w:p></w:body></w:document>"#
        );
        let styles = format!(
            r#"<w:styles xmlns:w="{WORD_NS}">
  <w:style w:type="paragraph" w:styleId="Body"><w:name w:val="Body"/><w:rPr><w:b/><w:sz w:val="24"/></w:rPr></w:style>
  <w:style w:type="character" w:styleId="Emph"><w:name w:val="Emph"/><w:rPr><w:u w:val="single"/><w:color w:val="FF3300"/></w:rPr></w:style>
</w:styles>"#
        );
        let (_folder, path) = docx(&document, &styles);
        let opened = OfficeDocument::open(&path).unwrap();

        let style = opened.computed_style(0, 0).unwrap();
        assert_eq!(style.bold, Some(true));
        assert_eq!(style.underline, Some(true));
        assert_eq!(style.color_rgb, Some(0xFF3300));
        assert_eq!(style.font_size_pt, Some(12.0));
        assert_eq!(style.style_name.as_deref(), Some("Emph"));
    }

    #[test]
    fn test_computed_style_odt_default_named_automatic_and_span() {
        let content = format!(
            r##"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}" xmlns:style="{STYLE_NS}" xmlns:fo="{FO_NS}">
  <office:automatic-styles>
    <style:style style:name="P1" style:family="paragraph" style:parent-style-name="Body"><style:text-properties fo:font-style="italic"/></style:style>
    <style:style style:name="Emph" style:family="text"><style:text-properties fo:color="#003366"/></style:style>
    <style:style style:name="Plain" style:family="text"><style:text-properties fo:font-weight="normal"/></style:style>
  </office:automatic-styles>
  <office:body><office:text><text:p text:style-name="P1"><text:span text:style-name="Emph">强调</text:span></text:p>
  <text:p text:style-name="P1"><text:span text:style-name="Plain">正常</text:span></text:p></office:text></office:body>
</office:document-content>"##
        );
        let styles = format!(
            r#"<office:document-styles xmlns:office="{OFFICE_NS}" xmlns:style="{STYLE_NS}" xmlns:fo="{FO_NS}">
  <office:styles>
    <style:default-style style:family="paragraph"><style:text-properties fo:font-size="11pt" fo:font-family="ODT Default"/></style:default-style>
    <style:style style:name="Body" style:family="paragraph"><style:text-properties fo:font-weight="bold"/></style:style>
  </office:styles>
</office:document-styles>"#
        );
        let (_folder, path) = odt(&content, &styles);
        let opened = OfficeDocument::open(&path).unwrap();

        let style = opened.computed_style(0, 0).unwrap();
        assert_eq!(style.bold, Some(true));
        assert_eq!(style.italic, Some(true));
        assert_eq!(style.font_size_pt, Some(11.0));
        assert_eq!(style.font_family.as_deref(), Some("ODT Default"));
        assert_eq!(style.color_rgb, Some(0x003366));

        let plain = opened.computed_style(1, 0).unwrap();
        assert_eq!(plain.bold, Some(false));
        assert_eq!(plain.italic, Some(true));
    }

    #[test]
    fn test_computed_style_docx_basedon_bold_toggles_but_direct_rpr_overrides() {
        let document = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body>
  <w:p><w:pPr><w:pStyle w:val="Child"/></w:pPr><w:r><w:t>切换</w:t></w:r></w:p>
  <w:p><w:pPr><w:pStyle w:val="Child"/></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t>直接</w:t></w:r></w:p>
</w:body></w:document>"#
        );
        let styles = format!(
            r#"<w:styles xmlns:w="{WORD_NS}">
  <w:style w:type="paragraph" w:styleId="Base"><w:name w:val="Base"/><w:rPr><w:b/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Child"><w:name w:val="Child"/><w:basedOn w:val="Base"/><w:rPr><w:b/></w:rPr></w:style>
</w:styles>"#
        );
        let (_folder, path) = docx(&document, &styles);
        let opened = OfficeDocument::open(&path).unwrap();

        // Two style-level w:b entries toggle each other off in an OOXML chain.
        let toggled = opened.computed_style(0, 0).unwrap();
        assert_eq!(toggled.bold, Some(false));

        // A direct run property is an override, never another toggle.
        let direct = opened.computed_style(1, 0).unwrap();
        assert_eq!(direct.bold, Some(true));
    }

    #[test]
    fn test_computed_style_uses_namespace_uris_not_prefixes() {
        let document = format!(
            r#"<q:document xmlns:q="{WORD_NS}"><q:body><q:p><q:pPr><q:pStyle q:val="Title"/></q:pPr><q:r><q:t>标题</q:t></q:r></q:p></q:body></q:document>"#
        );
        let styles = format!(
            r#"<s:styles xmlns:s="{WORD_NS}"><s:style s:type="paragraph" s:styleId="Title"><s:name s:val="Title"/><s:rPr><s:b/><s:sz s:val="32"/></s:rPr></s:style></s:styles>"#
        );
        let (_folder, path) = docx(&document, &styles);
        let opened = OfficeDocument::open(&path).unwrap();

        let style = opened.computed_style(0, 0).unwrap();
        assert_eq!(style.bold, Some(true));
        assert_eq!(style.font_size_pt, Some(16.0));
        assert_eq!(style.style_name.as_deref(), Some("Title"));
        assert_eq!(OfficeFormat::Docx, opened.format());
    }

    #[test]
    fn test_computed_style_docx_default_paragraph_style_and_empty_run() {
        let document = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:rPr><w:color w:val="003366"/></w:rPr><w:t></w:t></w:r></w:p></w:body></w:document>"#
        );
        let styles = format!(
            r#"<w:styles xmlns:w="{WORD_NS}">
  <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:rPr><w:b/><w:sz w:val="24"/><w:rFonts w:ascii="Default Paragraph"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Unused"><w:name w:val="Unused"/><w:rPr><w:i/><w:sz w:val="40"/></w:rPr></w:style>
</w:styles>"#
        );
        let (_folder, path) = docx(&document, &styles);
        let opened = OfficeDocument::open(&path).unwrap();

        let style = opened.computed_style(0, 0).unwrap();
        assert_eq!(style.bold, Some(true));
        assert_eq!(style.italic, None);
        assert_eq!(style.font_size_pt, Some(12.0));
        assert_eq!(style.font_family.as_deref(), Some("Default Paragraph"));
        assert_eq!(style.color_rgb, Some(0x003366));
        assert_eq!(style.style_name.as_deref(), Some("Normal"));
    }

    #[test]
    fn test_computed_style_odt_nested_spans_merge_outer_to_inner() {
        let content = format!(
            r##"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}" xmlns:style="{STYLE_NS}" xmlns:fo="{FO_NS}">
  <office:automatic-styles>
    <style:style style:name="Outer" style:family="text"><style:text-properties fo:font-weight="bold" fo:font-size="18pt"/></style:style>
    <style:style style:name="Inner" style:family="text"><style:text-properties fo:color="#003366"/></style:style>
  </office:automatic-styles>
  <office:body><office:text><text:p><text:span text:style-name="Outer">外<text:span text:style-name="Inner">内</text:span></text:span></text:p></office:text></office:body>
</office:document-content>"##
        );
        let styles = format!(
            r#"<office:document-styles xmlns:office="{OFFICE_NS}" xmlns:style="{STYLE_NS}" xmlns:fo="{FO_NS}">
  <office:styles><style:default-style style:family="paragraph"><style:text-properties fo:font-size="11pt"/></style:default-style></office:styles>
</office:document-styles>"#
        );
        let (_folder, path) = odt(&content, &styles);
        let opened = OfficeDocument::open(&path).unwrap();

        let outer = opened.computed_style(0, 0).unwrap();
        assert_eq!(outer.bold, Some(true));
        assert_eq!(outer.color_rgb, None);
        assert_eq!(outer.font_size_pt, Some(18.0));

        let inner = opened.computed_style(0, 1).unwrap();
        assert_eq!(inner.bold, Some(true));
        assert_eq!(inner.color_rgb, Some(0x003366));
        assert_eq!(inner.font_size_pt, Some(18.0));
    }

    #[test]
    fn test_computed_style_survives_text_edit_and_paragraph_insert() {
        let document = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body>
  <w:p><w:pPr><w:pStyle w:val="Body"/></w:pPr><w:r><w:rPr><w:rStyle w:val="Emph"/></w:rPr><w:t>原文</w:t></w:r></w:p>
</w:body></w:document>"#
        );
        let styles = format!(
            r#"<w:styles xmlns:w="{WORD_NS}">
  <w:style w:type="paragraph" w:styleId="Body"><w:name w:val="Body"/><w:rPr><w:sz w:val="24"/></w:rPr></w:style>
  <w:style w:type="character" w:styleId="Emph"><w:name w:val="Emph"/><w:rPr><w:b/><w:color w:val="FF3300"/></w:rPr></w:style>
</w:styles>"#
        );
        let (_folder, path) = docx(&document, &styles);
        let mut opened = OfficeDocument::open(&path).unwrap();
        let before = opened.computed_style(0, 0).unwrap();
        assert_eq!(before.bold, Some(true));
        assert_eq!(before.font_size_pt, Some(12.0));

        opened.replace_run_text(0, 0, "改后文本").unwrap();
        let after_edit = opened.computed_style(0, 0).unwrap();
        assert_eq!(after_edit, before);

        opened.insert_paragraph_before(0, "插入").unwrap();
        let inserted = opened.computed_style(0, 0).unwrap();
        assert_eq!(inserted.bold, None);
        assert_eq!(inserted.style_name, None);

        let shifted = opened.computed_style(1, 0).unwrap();
        assert_eq!(shifted, before);
    }
}
