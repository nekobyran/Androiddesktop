//! Cascaded paragraph properties. Measurements remain independent of display density.

use super::package::{OfficeFormat, WORD_NS};
use super::style::{word_on, FO_NS, STYLE_NS};
use roxmltree::Node;
use serde::Serialize;

#[derive(Debug, Clone, Copy, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", tag = "kind", content = "value")]
pub enum ParagraphLength {
    Points(f64),
    Percent(f64),
    Characters(f64),
    Lines(f64),
    Auto,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize)]
#[serde(rename_all = "camelCase", tag = "kind", content = "value")]
pub enum ParagraphLineSpacing {
    Normal,
    Multiple(f64),
    Exactly(f64),
    AtLeast(f64),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum ParagraphAlignment {
    Left,
    Right,
    Start,
    End,
    Center,
    Justify,
    Distributed,
    ThaiDistributed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub enum ParagraphBreak {
    Auto,
    Page,
    Column,
    EvenPage,
    OddPage,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ComputedParagraphStyle {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub alignment: Option<ParagraphAlignment>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub indent_left: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub indent_right: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub indent_start: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub indent_end: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub first_line_indent: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub space_before: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub space_after: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub line_spacing: Option<ParagraphLineSpacing>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub minimum_line_height: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub extra_line_spacing: Option<ParagraphLength>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub keep_with_next: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub keep_together: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub widow_control: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub widows: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub orphans: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub break_before: Option<ParagraphBreak>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub break_after: Option<ParagraphBreak>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub bidi: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub contextual_spacing: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub style_name: Option<String>,
}

#[derive(Clone, Copy)]
enum WordLineRule {
    Auto,
    Exactly,
    AtLeast,
}

#[derive(Clone, Default)]
pub(super) struct ParagraphProperties {
    values: ComputedParagraphStyle,
    // Word line and lineRule inherit separately; their units depend on the final rule.
    word_line: Option<f64>,
    word_line_rule: Option<WordLineRule>,
    before_auto: Option<bool>,
    after_auto: Option<bool>,
}

impl ParagraphProperties {
    pub(super) fn apply(&mut self, next: &Self) {
        macro_rules! apply_values {
            ($($field:ident),* $(,)?) => {$(
                if let Some(value) = next.values.$field { self.values.$field = Some(value); }
            )*};
        }
        apply_values!(
            alignment,
            indent_left,
            indent_right,
            indent_start,
            indent_end,
            first_line_indent,
            space_before,
            space_after,
            line_spacing,
            minimum_line_height,
            extra_line_spacing,
            keep_with_next,
            keep_together,
            widow_control,
            widows,
            orphans,
            break_before,
            break_after,
            bidi,
            contextual_spacing
        );
        self.word_line = next.word_line.or(self.word_line);
        self.word_line_rule = next.word_line_rule.or(self.word_line_rule);
        self.before_auto = next.before_auto.or(self.before_auto);
        self.after_auto = next.after_auto.or(self.after_auto);
    }

    pub(super) fn finish(&self, format: OfficeFormat) -> ComputedParagraphStyle {
        let mut computed = self.values.clone();
        if format == OfficeFormat::Docx {
            if let Some(line) = self.word_line {
                computed.line_spacing =
                    Some(match self.word_line_rule.unwrap_or(WordLineRule::Auto) {
                        WordLineRule::Auto => ParagraphLineSpacing::Multiple(line / 240.0),
                        WordLineRule::Exactly => ParagraphLineSpacing::Exactly(line / 20.0),
                        WordLineRule::AtLeast => ParagraphLineSpacing::AtLeast(line / 20.0),
                    });
            }
            if self.before_auto == Some(true) {
                computed.space_before = Some(ParagraphLength::Auto);
            }
            if self.after_auto == Some(true) {
                computed.space_after = Some(ParagraphLength::Auto);
            }
        }
        computed
    }
}

fn number(node: Node<'_, '_>, namespace: &str, attribute: &str) -> Option<f64> {
    node.attribute((namespace, attribute))?.parse().ok()
}

fn word_indent(node: Node<'_, '_>, points: &str, characters: &str) -> Option<ParagraphLength> {
    number(node, WORD_NS, characters)
        .map(|value| ParagraphLength::Characters(value / 100.0))
        .or_else(|| {
            number(node, WORD_NS, points).map(|value| ParagraphLength::Points(value / 20.0))
        })
}

fn word_flag(node: Node<'_, '_>) -> bool {
    node.attribute((WORD_NS, "val")).is_none_or(word_on)
}

pub(super) fn word_properties(node: Node<'_, '_>) -> ParagraphProperties {
    let mut properties = ParagraphProperties::default();
    for child in node
        .children()
        .filter(|child| child.tag_name().namespace() == Some(WORD_NS))
    {
        let value = child.attribute((WORD_NS, "val"));
        match child.tag_name().name() {
            "jc" => {
                properties.values.alignment = value.and_then(|value| match value {
                    "left" => Some(ParagraphAlignment::Left),
                    "right" => Some(ParagraphAlignment::Right),
                    "start" => Some(ParagraphAlignment::Start),
                    "end" => Some(ParagraphAlignment::End),
                    "center" => Some(ParagraphAlignment::Center),
                    "both" => Some(ParagraphAlignment::Justify),
                    "distribute" => Some(ParagraphAlignment::Distributed),
                    "thaiDistribute" => Some(ParagraphAlignment::ThaiDistributed),
                    _ => None,
                })
            }
            "ind" => {
                properties.values.indent_left = word_indent(child, "left", "leftChars");
                properties.values.indent_right = word_indent(child, "right", "rightChars");
                properties.values.indent_start = word_indent(child, "start", "startChars");
                properties.values.indent_end = word_indent(child, "end", "endChars");
                properties.values.first_line_indent = number(child, WORD_NS, "hangingChars")
                    .map(|value| ParagraphLength::Characters(-value / 100.0))
                    .or_else(|| {
                        number(child, WORD_NS, "hanging")
                            .map(|value| ParagraphLength::Points(-value / 20.0))
                    })
                    .or_else(|| word_indent(child, "firstLine", "firstLineChars"));
            }
            "spacing" => {
                properties.values.space_before = number(child, WORD_NS, "beforeLines")
                    .map(|value| ParagraphLength::Lines(value / 100.0))
                    .or_else(|| {
                        number(child, WORD_NS, "before")
                            .map(|value| ParagraphLength::Points(value / 20.0))
                    });
                properties.values.space_after = number(child, WORD_NS, "afterLines")
                    .map(|value| ParagraphLength::Lines(value / 100.0))
                    .or_else(|| {
                        number(child, WORD_NS, "after")
                            .map(|value| ParagraphLength::Points(value / 20.0))
                    });
                properties.word_line = number(child, WORD_NS, "line");
                properties.word_line_rule =
                    child
                        .attribute((WORD_NS, "lineRule"))
                        .and_then(|rule| match rule {
                            "auto" => Some(WordLineRule::Auto),
                            "exact" => Some(WordLineRule::Exactly),
                            "atLeast" => Some(WordLineRule::AtLeast),
                            _ => None,
                        });
                properties.before_auto =
                    child.attribute((WORD_NS, "beforeAutospacing")).map(word_on);
                properties.after_auto = child.attribute((WORD_NS, "afterAutospacing")).map(word_on);
            }
            "keepNext" => properties.values.keep_with_next = Some(word_flag(child)),
            "keepLines" => properties.values.keep_together = Some(word_flag(child)),
            "widowControl" => properties.values.widow_control = Some(word_flag(child)),
            "pageBreakBefore" => {
                properties.values.break_before = Some(if word_flag(child) {
                    ParagraphBreak::Page
                } else {
                    ParagraphBreak::Auto
                })
            }
            "bidi" => properties.values.bidi = Some(word_flag(child)),
            "contextualSpacing" => properties.values.contextual_spacing = Some(word_flag(child)),
            _ => {}
        }
    }
    properties
}

fn length(value: &str) -> Option<ParagraphLength> {
    if let Some(percent) = value.strip_suffix('%') {
        return percent.parse().ok().map(ParagraphLength::Percent);
    }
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
                .parse::<f64>()
                .ok()
                .map(|amount| ParagraphLength::Points(amount * multiplier));
        }
    }
    None
}

fn keep(value: &str) -> Option<bool> {
    match value {
        "always" => Some(true),
        "auto" => Some(false),
        _ => None,
    }
}

fn page_break(value: &str) -> Option<ParagraphBreak> {
    match value {
        "auto" => Some(ParagraphBreak::Auto),
        "page" => Some(ParagraphBreak::Page),
        "column" => Some(ParagraphBreak::Column),
        "even-page" => Some(ParagraphBreak::EvenPage),
        "odd-page" => Some(ParagraphBreak::OddPage),
        _ => None,
    }
}

pub(super) fn odt_properties(node: Node<'_, '_>) -> ParagraphProperties {
    let mut properties = ParagraphProperties::default();
    let values = &mut properties.values;
    values.alignment = node
        .attribute((FO_NS, "text-align"))
        .and_then(|value| match value {
            "left" => Some(ParagraphAlignment::Left),
            "right" => Some(ParagraphAlignment::Right),
            "start" => Some(ParagraphAlignment::Start),
            "end" => Some(ParagraphAlignment::End),
            "center" => Some(ParagraphAlignment::Center),
            "justify" => Some(ParagraphAlignment::Justify),
            _ => None,
        });
    let margin = node.attribute((FO_NS, "margin")).and_then(length);
    values.indent_left = node
        .attribute((FO_NS, "margin-left"))
        .and_then(length)
        .or(margin);
    values.indent_right = node
        .attribute((FO_NS, "margin-right"))
        .and_then(length)
        .or(margin);
    values.space_before = node
        .attribute((FO_NS, "margin-top"))
        .and_then(length)
        .or(margin);
    values.space_after = node
        .attribute((FO_NS, "margin-bottom"))
        .and_then(length)
        .or(margin);
    values.first_line_indent = node.attribute((FO_NS, "text-indent")).and_then(length);
    values.line_spacing = node.attribute((FO_NS, "line-height")).and_then(|value| {
        if value == "normal" {
            return Some(ParagraphLineSpacing::Normal);
        }
        match length(value)? {
            ParagraphLength::Percent(value) => Some(ParagraphLineSpacing::Multiple(value / 100.0)),
            ParagraphLength::Points(value) => Some(ParagraphLineSpacing::Exactly(value)),
            _ => None,
        }
    });
    values.minimum_line_height = node
        .attribute((STYLE_NS, "line-height-at-least"))
        .and_then(length);
    values.extra_line_spacing = node.attribute((STYLE_NS, "line-spacing")).and_then(length);
    values.keep_with_next = node.attribute((FO_NS, "keep-with-next")).and_then(keep);
    values.keep_together = node.attribute((FO_NS, "keep-together")).and_then(keep);
    values.break_before = node.attribute((FO_NS, "break-before")).and_then(page_break);
    values.break_after = node.attribute((FO_NS, "break-after")).and_then(page_break);
    values.widows = node
        .attribute((FO_NS, "widows"))
        .and_then(|value| value.parse().ok());
    values.orphans = node
        .attribute((FO_NS, "orphans"))
        .and_then(|value| value.parse().ok());
    properties
}
