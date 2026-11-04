use super::{ComputedValue, SpreadsheetResult};
use roxmltree::{Document, Node};
use std::collections::HashMap;

#[derive(Debug, Clone)]
pub(in crate::office) struct ResolvedStyle {
    pub font_family: String,
    pub font_size_pt: f64,
    pub bold: bool,
    pub italic: bool,
    pub underline: bool,
    pub align: String,
    pub color: Option<String>,
    pub fill: Option<String>,
    pub number_format: String,
}

impl Default for ResolvedStyle {
    fn default() -> Self {
        Self {
            font_family: "Calibri".into(),
            font_size_pt: 11.0,
            bold: false,
            italic: false,
            underline: false,
            align: "general".into(),
            color: None,
            fill: None,
            number_format: "General".into(),
        }
    }
}

#[derive(Debug, Default)]
pub(super) struct Styles {
    entries: Vec<ResolvedStyle>,
    fallback: ResolvedStyle,
}

fn child<'a, 'input>(node: Node<'a, 'input>, name: &str) -> Option<Node<'a, 'input>> {
    node.children()
        .find(|n| n.is_element() && n.tag_name().name() == name)
}
fn enabled(node: Option<Node<'_, '_>>) -> bool {
    node.is_some_and(|n| !matches!(n.attribute("val"), Some("0" | "false" | "off" | "none")))
}
fn index(node: Node<'_, '_>, name: &str) -> usize {
    node.attribute(name)
        .and_then(|v| v.parse().ok())
        .unwrap_or(0)
}
fn builtin_format(id: usize) -> &'static str {
    match id {
        0 => "General",
        1 => "0",
        2 => "0.00",
        3 => "#,##0",
        4 => "#,##0.00",
        9 => "0%",
        10 => "0.00%",
        14 => "m/d/yy",
        15 => "d-mmm-yy",
        16 => "d-mmm",
        17 => "mmm-yy",
        18 => "h:mm AM/PM",
        19 => "h:mm:ss AM/PM",
        20 => "h:mm",
        21 => "h:mm:ss",
        22 => "m/d/yy h:mm",
        49 => "@",
        _ => "General",
    }
}

impl Styles {
    pub(super) fn parse(xml: Option<&str>, theme: Option<&str>) -> SpreadsheetResult<Self> {
        let Some(xml) = xml else {
            return Ok(Self::default());
        };
        let doc = Document::parse(xml)?;
        let root = doc.root_element();
        let colors = theme_colors(theme)?;
        let formats: HashMap<usize, String> = child(root, "numFmts")
            .into_iter()
            .flat_map(|n| n.children())
            .filter(|n| n.is_element() && n.tag_name().name() == "numFmt")
            .filter_map(|n| {
                Some((
                    n.attribute("numFmtId")?.parse().ok()?,
                    n.attribute("formatCode")?.to_owned(),
                ))
            })
            .collect();
        let fonts: Vec<ResolvedStyle> = child(root, "fonts")
            .into_iter()
            .flat_map(|n| n.children())
            .filter(|n| n.is_element() && n.tag_name().name() == "font")
            .map(|n| {
                let mut font = ResolvedStyle::default();
                if let Some(name) = child(n, "name").and_then(|v| v.attribute("val")) {
                    font.font_family = name.to_owned();
                }
                if let Some(size) = child(n, "sz")
                    .and_then(|v| v.attribute("val"))
                    .and_then(|v| v.parse::<f64>().ok())
                {
                    font.font_size_pt = size;
                }
                font.bold = enabled(child(n, "b"));
                font.italic = enabled(child(n, "i"));
                font.underline = enabled(child(n, "u"));
                font.color = child(n, "color").and_then(|v| color(v, &colors));
                font
            })
            .collect();
        let fills: Vec<Option<String>> = child(root, "fills")
            .into_iter()
            .flat_map(|n| n.children())
            .filter(|n| n.is_element() && n.tag_name().name() == "fill")
            .map(|n| {
                child(n, "patternFill")
                    .filter(|v| v.attribute("patternType") == Some("solid"))
                    .and_then(|v| child(v, "fgColor"))
                    .and_then(|v| color(v, &colors))
            })
            .collect();
        let entries = child(root, "cellXfs")
            .into_iter()
            .flat_map(|n| n.children())
            .filter(|n| n.is_element() && n.tag_name().name() == "xf")
            .map(|xf| {
                let mut style = fonts.get(index(xf, "fontId")).cloned().unwrap_or_default();
                style.fill = fills.get(index(xf, "fillId")).cloned().flatten();
                let fmt = index(xf, "numFmtId");
                style.number_format = formats
                    .get(&fmt)
                    .cloned()
                    .unwrap_or_else(|| builtin_format(fmt).to_owned());
                if let Some(align) = child(xf, "alignment").and_then(|n| n.attribute("horizontal"))
                {
                    style.align = align.to_owned();
                }
                style
            })
            .collect();
        Ok(Self {
            entries,
            fallback: ResolvedStyle::default(),
        })
    }
    pub(super) fn count(&self) -> usize {
        self.entries.len()
    }
    pub(super) fn get(&self, index: Option<usize>) -> &ResolvedStyle {
        self.entries
            .get(index.unwrap_or(0))
            .unwrap_or(&self.fallback)
    }
}

const DEFAULT_THEME: [&str; 12] = [
    "FFFFFF", "000000", "E7E6E6", "44546A", "4472C4", "ED7D31", "A5A5A5", "FFC000", "5B9BD5",
    "70AD47", "0563C1", "954F72",
];
const INDEXED: [&str; 64] = [
    "000000", "FFFFFF", "FF0000", "00FF00", "0000FF", "FFFF00", "FF00FF", "00FFFF", "000000",
    "FFFFFF", "FF0000", "00FF00", "0000FF", "FFFF00", "FF00FF", "00FFFF", "800000", "008000",
    "000080", "808000", "800080", "008080", "C0C0C0", "808080", "9999FF", "993366", "FFFFCC",
    "CCFFFF", "660066", "FF8080", "0066CC", "CCCCFF", "000080", "FF00FF", "FFFF00", "00FFFF",
    "800080", "800000", "008080", "0000FF", "00CCFF", "CCFFFF", "CCFFCC", "FFFF99", "99CCFF",
    "FF99CC", "CC99FF", "FFCC99", "3366FF", "33CCCC", "99CC00", "FFCC00", "FF9900", "FF6600",
    "666699", "969696", "003366", "339966", "003300", "333300", "993300", "993366", "333399",
    "333333",
];
fn theme_colors(xml: Option<&str>) -> SpreadsheetResult<Vec<String>> {
    let mut colors: Vec<String> = DEFAULT_THEME.iter().map(|v| (*v).to_owned()).collect();
    if let Some(xml) = xml {
        let doc = Document::parse(xml)?;
        if let Some(scheme) = doc
            .descendants()
            .find(|n| n.is_element() && n.tag_name().name() == "clrScheme")
        {
            for (i, name) in [
                "lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5",
                "accent6", "hlink", "folHlink",
            ]
            .iter()
            .enumerate()
            {
                if let Some(value) = child(scheme, name)
                    .and_then(|n| n.children().find(|c| c.is_element()))
                    .and_then(|n| n.attribute("lastClr").or_else(|| n.attribute("val")))
                {
                    if value.len() == 6 && value.chars().all(|c| c.is_ascii_hexdigit()) {
                        colors[i] = value.to_owned();
                    }
                }
            }
        }
    }
    Ok(colors)
}
fn color(node: Node<'_, '_>, theme: &[String]) -> Option<String> {
    let raw = if let Some(rgb) = node.attribute("rgb") {
        rgb.get(rgb.len().checked_sub(6)?..)?.to_owned()
    } else if let Some(index) = node
        .attribute("theme")
        .and_then(|v| v.parse::<usize>().ok())
    {
        theme.get(index)?.clone()
    } else {
        INDEXED
            .get(node.attribute("indexed")?.parse::<usize>().ok()?)?
            .to_string()
    };
    if raw.len() != 6 {
        return None;
    }
    let rgb = u32::from_str_radix(&raw, 16).ok()?;
    let mut r = ((rgb >> 16) & 255) as f64 / 255.0;
    let mut g = ((rgb >> 8) & 255) as f64 / 255.0;
    let mut b = (rgb & 255) as f64 / 255.0;
    if let Some(tint) = node.attribute("tint").and_then(|v| v.parse::<f64>().ok()) {
        // ECMA-376 tint changes HSL luminance (calamine style_parser, MIT).
        let max = r.max(g).max(b);
        let min = r.min(g).min(b);
        let delta = max - min;
        let lum = (max + min) / 2.0;
        let sat = if delta == 0.0 {
            0.0
        } else {
            delta / (1.0 - (2.0 * lum - 1.0).abs())
        };
        let hue = if delta == 0.0 {
            0.0
        } else if max == r {
            ((g - b) / delta).rem_euclid(6.0)
        } else if max == g {
            (b - r) / delta + 2.0
        } else {
            (r - g) / delta + 4.0
        };
        let l = if tint < 0.0 {
            lum * (1.0 + tint)
        } else {
            lum * (1.0 - tint) + tint
        }
        .clamp(0.0, 1.0);
        let chroma = (1.0 - (2.0 * l - 1.0).abs()) * sat;
        let x = chroma * (1.0 - (hue.rem_euclid(2.0) - 1.0).abs());
        let (rr, gg, bb) = if hue < 1.0 {
            (chroma, x, 0.0)
        } else if hue < 2.0 {
            (x, chroma, 0.0)
        } else if hue < 3.0 {
            (0.0, chroma, x)
        } else if hue < 4.0 {
            (0.0, x, chroma)
        } else if hue < 5.0 {
            (x, 0.0, chroma)
        } else {
            (chroma, 0.0, x)
        };
        let m = l - chroma / 2.0;
        r = rr + m;
        g = gg + m;
        b = bb + m;
    }
    Some(format!(
        "#{:02X}{:02X}{:02X}",
        (r * 255.0).round() as u8,
        (g * 255.0).round() as u8,
        (b * 255.0).round() as u8
    ))
}

pub(super) fn display(value: &ComputedValue, style: &ResolvedStyle, date1904: bool) -> String {
    match value {
        ComputedValue::Blank => String::new(),
        ComputedValue::Text(text) | ComputedValue::Date(text) => text.clone(),
        ComputedValue::Boolean(value) => if *value { "TRUE" } else { "FALSE" }.to_owned(),
        ComputedValue::Number(number) => format_number(*number, &style.number_format, date1904),
    }
}

fn format_number(number: f64, format: &str, date1904: bool) -> String {
    if matches!(format, "yyyy-mm-dd" | "m/d/yy") {
        if let Some((year, month, day)) = excel_date(number, date1904) {
            return if format == "m/d/yy" {
                format!("{month}/{day}/{:02}", year.rem_euclid(100))
            } else {
                format!("{year:04}-{month:02}-{day:02}")
            };
        }
        return number.to_string();
    }
    if format == "General" || format == "@" {
        return number.to_string();
    }
    let currency = format.starts_with('$');
    let percent = format.ends_with('%');
    if currency && percent {
        return number.to_string();
    }
    let pattern = format.strip_prefix('$').unwrap_or(format);
    let pattern = pattern.strip_suffix('%').unwrap_or(pattern);
    let (integer, decimals) = match pattern.split_once('.') {
        Some((integer, fraction)) if !fraction.is_empty() && fraction.chars().all(|c| c == '0') => {
            (integer, fraction.len())
        }
        Some(_) => return number.to_string(),
        None => (pattern, 0),
    };
    if !matches!(integer, "0" | "#,##0") {
        return number.to_string();
    }
    if decimals > 12 {
        return number.to_string();
    }
    let amount = number.abs() * if percent { 100.0 } else { 1.0 };
    if !amount.is_finite() {
        return number.to_string();
    }
    let formatted = format!("{amount:.decimals$}");
    let (whole, fraction) = formatted.split_once('.').unwrap_or((&formatted, ""));
    let grouped = if integer == "#,##0" {
        let mut out = String::new();
        for (i, c) in whole.chars().rev().enumerate() {
            if i > 0 && i % 3 == 0 {
                out.push(',');
            }
            out.push(c);
        }
        out.chars().rev().collect::<String>()
    } else {
        whole.to_owned()
    };
    format!(
        "{}{}{}{}{}{}",
        if number.is_sign_negative() { "-" } else { "" },
        if currency { "$" } else { "" },
        grouped,
        if decimals > 0 { "." } else { "" },
        fraction,
        if percent { "%" } else { "" }
    )
}

fn excel_date(number: f64, date1904: bool) -> Option<(i32, u32, u32)> {
    let days = number.floor();
    if !(0.0..=2_958_465.0).contains(&days) {
        return None;
    }
    let serial = days as i64;
    if !date1904 && serial == 60 {
        return Some((1900, 2, 29));
    }
    let unix_days = if date1904 {
        serial - 24_107
    } else {
        serial - if serial < 60 { 25_568 } else { 25_569 }
    };
    let z = unix_days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let mut year = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = doy - (153 * mp + 2) / 5 + 1;
    let month = mp + if mp < 10 { 3 } else { -9 };
    year += if month <= 2 { 1 } else { 0 };
    Some((year as i32, month as u32, day as u32))
}
