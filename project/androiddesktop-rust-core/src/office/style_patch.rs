//! Character style patch requested by a client edit.
//!
//! The patch only carries the properties a caller explicitly asked to change:
//! `None` means "leave the existing value alone". It renders the Word `w:rPr`
//! children and the ODT `style:text-properties` payload used by
//! `package::style_edit`.

use super::package::{escape_xml, OfficeError, OfficeFormat, OfficeResult};
use super::style::ComputedTextStyle;
use serde::Deserialize;

const WORD_NS: &str = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
const STYLE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:style:1.0";
const FO_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0";

#[derive(Debug, Clone, Default, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct TextStylePatch {
    pub bold: Option<bool>,
    pub italic: Option<bool>,
    pub underline: Option<bool>,
    pub strikeout: Option<bool>,
    pub font_size_pt: Option<f64>,
    pub font_family: Option<String>,
    pub color_rgb: Option<u32>,
}

impl TextStylePatch {
    /// Rejects values that cannot be written into either format.
    pub(in crate::office) fn validate(&self, format: OfficeFormat) -> OfficeResult<()> {
        if let Some(size) = self.font_size_pt {
            if !size.is_finite() || size <= 0.0 {
                return Err(OfficeError::InvalidTextStyle(format!(
                    "font size must be a positive finite number, got {size}"
                )));
            }
            if format == OfficeFormat::Docx {
                let half_points = size * 2.0;
                if half_points.fract() != 0.0 || half_points > f64::from(u32::MAX) {
                    return Err(OfficeError::InvalidTextStyle(format!(
                        "DOCX font size must be a whole number of half-points, got {size}pt"
                    )));
                }
            }
        }
        if let Some(color) = self.color_rgb {
            if color > 0x00FF_FFFF {
                return Err(OfficeError::InvalidTextStyle(format!(
                    "colour must fit in 24 bits, got {color:#08X}"
                )));
            }
        }
        if let Some(family) = &self.font_family {
            if family.trim().is_empty() {
                return Err(OfficeError::InvalidTextStyle(
                    "font family must not be blank".into(),
                ));
            }
            if family.chars().any(|character| {
                character < '\u{20}' || matches!(character, '\u{FFFE}' | '\u{FFFF}')
            }) {
                return Err(OfficeError::InvalidTextStyle(
                    "font family contains an XML control character".into(),
                ));
            }
        }
        Ok(())
    }

    pub(in crate::office) fn is_empty(&self) -> bool {
        self.bold.is_none()
            && self.italic.is_none()
            && self.underline.is_none()
            && self.strikeout.is_none()
            && self.font_size_pt.is_none()
            && self.font_family.is_none()
            && self.color_rgb.is_none()
    }

    /// Whether the requested properties already match `current`.
    ///
    /// A missing boolean in `current` counts as false; properties the patch
    /// does not mention are never compared.
    pub(in crate::office) fn matches(&self, current: &ComputedTextStyle) -> bool {
        let bool_matches = |requested: Option<bool>, actual: Option<bool>| {
            requested.is_none_or(|value| value == actual.unwrap_or(false))
        };
        bool_matches(self.bold, current.bold)
            && bool_matches(self.italic, current.italic)
            && bool_matches(self.underline, current.underline)
            && bool_matches(self.strikeout, current.strikeout)
            && self
                .font_size_pt
                .is_none_or(|value| current.font_size_pt == Some(value))
            && self
                .font_family
                .as_ref()
                .is_none_or(|value| current.font_family.as_deref() == Some(value.as_str()))
            && self
                .color_rgb
                .is_none_or(|value| current.color_rgb == Some(value))
    }

    /// Word `w:rPr` children for exactly the requested properties.
    ///
    /// Every element carries `xmlns:w` so it stays valid wherever it is
    /// inserted, including a document that only declares Word prefixes locally.
    pub(in crate::office) fn word_elements(&self) -> String {
        let mut xml = String::new();
        if let Some(bold) = self.bold {
            push_word_flag(&mut xml, "b", bold);
            push_word_flag(&mut xml, "bCs", bold);
        }
        if let Some(italic) = self.italic {
            push_word_flag(&mut xml, "i", italic);
            push_word_flag(&mut xml, "iCs", italic);
        }
        if let Some(underline) = self.underline {
            xml.push_str(&format!(
                r#"<w:u xmlns:w="{WORD_NS}" w:val="{}"/>"#,
                if underline { "single" } else { "none" }
            ));
        }
        if let Some(strikeout) = self.strikeout {
            push_word_flag(&mut xml, "strike", strikeout);
            push_word_flag(&mut xml, "dstrike", false);
        }
        if let Some(size) = self.font_size_pt {
            let half_points = (size * 2.0).round() as u64;
            xml.push_str(&format!(
                r#"<w:sz xmlns:w="{WORD_NS}" w:val="{half_points}"/><w:szCs xmlns:w="{WORD_NS}" w:val="{half_points}"/>"#
            ));
        }
        if let Some(family) = &self.font_family {
            let family = escape_xml(family);
            xml.push_str(&format!(
                r#"<w:rFonts xmlns:w="{WORD_NS}" w:ascii="{family}" w:eastAsia="{family}" w:hAnsi="{family}" w:cs="{family}"/>"#
            ));
        }
        if let Some(color) = self.color_rgb {
            xml.push_str(&format!(
                r#"<w:color xmlns:w="{WORD_NS}" w:val="{color:06X}"/>"#
            ));
        }
        xml
    }

    /// Whether an existing direct `w:rPr` child must be dropped before the new
    /// Word properties are appended.
    pub(in crate::office) fn word_replaces(&self, local: &str) -> bool {
        match local {
            "b" | "bCs" => self.bold.is_some(),
            "i" | "iCs" => self.italic.is_some(),
            "u" => self.underline.is_some(),
            "strike" | "dstrike" => self.strikeout.is_some(),
            "sz" | "szCs" => self.font_size_pt.is_some(),
            "rFonts" => self.font_family.is_some(),
            "color" => self.color_rgb.is_some(),
            _ => false,
        }
    }

    /// ODT `style:text-properties` element, self-contained with namespaces.
    pub(in crate::office) fn odt_properties_xml(&self) -> String {
        let mut xml =
            format!(r#"<style:text-properties xmlns:style="{STYLE_NS}" xmlns:fo="{FO_NS}""#);
        if let Some(bold) = self.bold {
            xml.push_str(&format!(
                r#" fo:font-weight="{0}" style:font-weight-asian="{0}" style:font-weight-complex="{0}""#,
                if bold { "bold" } else { "normal" },
            ));
        }
        if let Some(italic) = self.italic {
            xml.push_str(&format!(
                r#" fo:font-style="{0}" style:font-style-asian="{0}" style:font-style-complex="{0}""#,
                if italic { "italic" } else { "normal" }
            ));
        }
        if let Some(size) = self.font_size_pt {
            xml.push_str(&format!(r#" fo:font-size="{size}pt" style:font-size-asian="{size}pt" style:font-size-complex="{size}pt""#));
        }
        if let Some(family) = &self.font_family {
            xml.push_str(&format!(r#" fo:font-family="{}""#, escape_xml(family)));
        }
        if let Some(color) = self.color_rgb {
            xml.push_str(&format!(r##" fo:color="#{color:06X}""##));
        }
        if let Some(underline) = self.underline {
            xml.push_str(&format!(
                r#" style:text-underline-style="{}""#,
                if underline { "solid" } else { "none" }
            ));
        }
        if let Some(strikeout) = self.strikeout {
            xml.push_str(&format!(
                r#" style:text-line-through-style="{}""#,
                if strikeout { "solid" } else { "none" }
            ));
        }
        xml.push_str("/>");
        xml
    }
}

fn push_word_flag(xml: &mut String, name: &str, value: bool) {
    xml.push_str(&format!(
        r#"<w:{name} xmlns:w="{WORD_NS}" w:val="{}"/>"#,
        if value { "1" } else { "0" }
    ));
}
