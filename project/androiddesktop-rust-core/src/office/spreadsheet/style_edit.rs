use super::*;
use serde::Deserialize;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(in crate::office) struct StylePatch {
    pub font_family: Option<String>,
    pub font_size_pt: Option<f64>,
    pub bold: Option<bool>,
    pub italic: Option<bool>,
    pub underline: Option<bool>,
    pub align: Option<String>,
    pub color: Option<String>,
    pub fill: Option<String>,
    pub number_format: Option<String>,
}

impl StylePatch {
    pub fn validate(&self) -> SpreadsheetResult<()> {
        let valid = self
            .font_family
            .as_ref()
            .is_none_or(|s| !s.trim().is_empty() && s.chars().all(|c| !c.is_control()))
            && self
                .font_size_pt
                .is_none_or(|s| s.is_finite() && (1.0..=409.0).contains(&s))
            && self
                .align
                .as_deref()
                .is_none_or(|s| matches!(s, "left" | "center" | "right"))
            && self.number_format.as_deref().is_none_or(|s| {
                matches!(
                    s,
                    "general" | "number" | "currency" | "percent" | "date" | "text"
                )
            })
            && [&self.color, &self.fill].into_iter().all(|v| {
                v.as_ref().is_none_or(|s| {
                    s.len() == 7
                        && s.starts_with('#')
                        && s[1..].bytes().all(|b| b.is_ascii_hexdigit())
                })
            })
            && (self.font_family.is_some()
                || self.font_size_pt.is_some()
                || self.bold.is_some()
                || self.italic.is_some()
                || self.underline.is_some()
                || self.align.is_some()
                || self.color.is_some()
                || self.fill.is_some()
                || self.number_format.is_some());
        if valid {
            Ok(())
        } else {
            Err(SpreadsheetError::InvalidPackage(
                "invalid cell style patch".into(),
            ))
        }
    }

    pub fn matches(&self, s: &styles::ResolvedStyle) -> bool {
        self.font_family
            .as_ref()
            .is_none_or(|v| v == &s.font_family)
            && self.font_size_pt.is_none_or(|v| v == s.font_size_pt)
            && self.bold.is_none_or(|v| v == s.bold)
            && self.italic.is_none_or(|v| v == s.italic)
            && self.underline.is_none_or(|v| v == s.underline)
            && self.align.as_ref().is_none_or(|v| v == &s.align)
            && self
                .color
                .as_ref()
                .is_none_or(|v| s.color.as_ref().is_some_and(|c| c.eq_ignore_ascii_case(v)))
            && self
                .fill
                .as_ref()
                .is_none_or(|v| s.fill.as_ref().is_some_and(|c| c.eq_ignore_ascii_case(v)))
            && self
                .number_format
                .as_deref()
                .is_none_or(|v| format_code(v) == s.number_format)
    }
}

fn format_code(value: &str) -> &'static str {
    match value {
        "number" => "0.00",
        "currency" => "$#,##0.00",
        "percent" => "0.00%",
        "date" => "yyyy-mm-dd",
        "text" => "@",
        _ => "General",
    }
}

fn qname(xml: &str, node: Node<'_, '_>) -> String {
    let name = &xml[node.range().start + 1..];
    name.chars()
        .take_while(|c| !c.is_whitespace() && *c != '>' && *c != '/')
        .collect()
}
fn child_name(xml: &str, node: Node<'_, '_>, local: &str) -> String {
    let name = qname(xml, node);
    name.rsplit_once(':')
        .map_or_else(|| local.to_owned(), |(p, _)| format!("{p}:{local}"))
}
fn element<'a>(parent: Node<'a, 'a>, name: &str) -> Option<Node<'a, 'a>> {
    parent.children().find(|n| {
        n.is_element()
            && n.tag_name().name() == name
            && n.tag_name().namespace() == parent.tag_name().namespace()
    })
}
fn opening_end(xml: &str, node: Node<'_, '_>) -> usize {
    let mut quote = None;
    for (i, b) in xml.as_bytes()[node.range().start..]
        .iter()
        .copied()
        .enumerate()
    {
        match (quote, b) {
            (None, b'\'' | b'"') => quote = Some(b),
            (Some(q), c) if q == c => quote = None,
            (None, b'>') => return node.range().start + i,
            _ => {}
        }
    }
    unreachable!()
}

// Clone an existing element, replacing only named attributes/children; unknown XML remains intact.
fn patched(
    xml: &str,
    node: Node<'_, '_>,
    attrs: &[(&str, String)],
    children: &[(&str, Option<String>)],
) -> String {
    patched_removing(xml, node, attrs, children, &[])
}

fn patched_removing(
    xml: &str,
    node: Node<'_, '_>,
    attrs: &[(&str, String)],
    children: &[(&str, Option<String>)],
    remove_attrs: &[&str],
) -> String {
    let start = node.range().start;
    let open_end = opening_end(xml, node);
    let empty = xml.as_bytes()[open_end - 1] == b'/';
    let mut edits: Vec<(std::ops::Range<usize>, String)> = Vec::new();
    for attr in node
        .attributes()
        .filter(|a| a.namespace().is_none() && remove_attrs.contains(&a.name()))
    {
        edits.push((attr.range(), String::new()));
    }
    let mut added_attrs = String::new();
    for (name, value) in attrs {
        let replacement = format!("{name}=\"{}\"", escape_xml(value));
        if let Some(attr) = node
            .attributes()
            .find(|a| a.namespace().is_none() && a.name() == *name)
        {
            edits.push((attr.range(), replacement));
        } else {
            added_attrs.push(' ');
            added_attrs.push_str(&replacement);
        }
    }
    if !added_attrs.is_empty() {
        edits.push((
            (open_end - usize::from(empty))..(open_end - usize::from(empty)),
            added_attrs,
        ));
    }
    let mut additions = String::new();
    for (name, value) in children {
        if let Some(existing) = node.children().find(|n| {
            n.is_element()
                && n.tag_name().name() == *name
                && n.tag_name().namespace() == node.tag_name().namespace()
        }) {
            edits.push((existing.range(), value.clone().unwrap_or_default()));
        } else if let Some(value) = value {
            additions.push_str(value);
        }
    }
    if !additions.is_empty() {
        if empty {
            edits.push((
                (open_end - 1)..(open_end + 1),
                format!(">{additions}</{}>", qname(xml, node)),
            ));
        } else {
            let next = node
                .children()
                .find(|n| {
                    n.is_element()
                        && n.tag_name().namespace() == node.tag_name().namespace()
                        && ((node.tag_name().name() == "xf"
                            && children.iter().any(|(name, _)| *name == "alignment")
                            && matches!(n.tag_name().name(), "protection" | "extLst"))
                            || (node.tag_name().name() == "fill"
                                && children.iter().any(|(name, _)| *name == "patternFill")
                                && matches!(n.tag_name().name(), "gradientFill" | "extLst")))
                })
                .map(|n| n.range().start);
            let pos =
                next.unwrap_or_else(|| node.range().start + xml[node.range()].rfind("</").unwrap());
            edits.push((pos..pos, additions));
        }
    }
    edits.sort_by(|a, b| b.0.start.cmp(&a.0.start).then(b.0.end.cmp(&a.0.end)));
    let mut result = xml[node.range()].to_owned();
    for (range, text) in edits {
        result.replace_range(range.start - start..range.end - start, &text);
    }
    result
}

fn append_entry(xml: &mut String, collection: &str, entry: String) -> SpreadsheetResult<usize> {
    let doc = Document::parse(xml)?;
    let root = doc.root_element();
    let list = element(root, collection).ok_or_else(|| {
        SpreadsheetError::InvalidPackage(format!("missing {collection} in styles"))
    })?;
    let entry_name = match collection {
        "fonts" => "font",
        "fills" => "fill",
        "cellXfs" => "xf",
        "numFmts" => "numFmt",
        _ => unreachable!(),
    };
    let nodes: Vec<_> = list
        .children()
        .filter(|n| {
            n.is_element()
                && n.tag_name().namespace() == list.tag_name().namespace()
                && n.tag_name().name() == entry_name
        })
        .collect();
    if let Some(index) = nodes.iter().position(|n| xml[n.range()] == entry) {
        return Ok(index);
    }
    let index = nodes.len();
    let list_name = qname(xml, list);
    let end = opening_end(xml, list);
    let empty = xml.as_bytes()[end - 1] == b'/';
    let count = (index + 1).to_string();
    let extension = element(list, "extLst");
    let children = extension
        .map(|n| vec![("extLst", Some(format!("{entry}{}", &xml[n.range()])))])
        .unwrap_or_default();
    let mut output = patched(xml, list, &[("count", count)], &children);
    if extension.is_none() {
        if empty {
            let pos = output.rfind("/>").unwrap();
            output.replace_range(pos.., &format!(">{entry}</{list_name}>"));
        } else {
            let pos = output.rfind("</").unwrap();
            output.insert_str(pos, &entry);
        }
    }
    let range = list.range();
    drop(doc);
    xml.replace_range(range, &output);
    Ok(index)
}

pub(super) fn append_root(xml: &str, entry: &str) -> SpreadsheetResult<String> {
    let doc = Document::parse(xml)?;
    let root = doc.root_element();
    let end = opening_end(xml, root);
    let mut result = xml.to_owned();
    if xml.as_bytes()[end - 1] == b'/' {
        result.replace_range(
            end - 1..end + 1,
            &format!(">{entry}</{}>", qname(xml, root)),
        );
    } else {
        let position = root.range().start + xml[root.range()].rfind("</").unwrap();
        result.insert_str(position, entry);
    }
    Ok(result)
}

pub(super) fn root_child_name(xml: &str, local: &str) -> SpreadsheetResult<String> {
    let doc = Document::parse(xml)?;
    Ok(child_name(xml, doc.root_element(), local))
}

pub(super) fn apply(
    xml: &mut String,
    original: usize,
    patch: &StylePatch,
) -> SpreadsheetResult<usize> {
    if matches!(patch.number_format.as_deref(), Some("currency" | "date")) {
        let doc = Document::parse(xml)?;
        let root = doc.root_element();
        if element(root, "numFmts").is_none() {
            let position = element(root, "fonts")
                .map(|n| n.range().start)
                .ok_or_else(|| SpreadsheetError::InvalidPackage("missing fonts".into()))?;
            let name = child_name(xml, root, "numFmts");
            drop(doc);
            xml.insert_str(position, &format!("<{name} count=\"0\"/>"));
        }
    }
    let doc = Document::parse(xml)?;
    let root = doc.root_element();
    let xfs = element(root, "cellXfs")
        .ok_or_else(|| SpreadsheetError::InvalidPackage("missing cellXfs".into()))?;
    let xf = xfs
        .children()
        .filter(|n| {
            n.is_element()
                && n.tag_name().namespace() == xfs.tag_name().namespace()
                && n.tag_name().name() == "xf"
        })
        .nth(original)
        .ok_or_else(|| SpreadsheetError::InvalidPackage("missing cell style".into()))?;
    let mut xf_attrs: Vec<(&str, String)> = Vec::new();
    let mut xf_children: Vec<(&str, Option<String>)> = Vec::new();
    let font_changed = patch.font_family.is_some()
        || patch.font_size_pt.is_some()
        || patch.bold.is_some()
        || patch.italic.is_some()
        || patch.underline.is_some()
        || patch.color.is_some();
    let font = if font_changed {
        let fonts = element(root, "fonts")
            .ok_or_else(|| SpreadsheetError::InvalidPackage("missing fonts".into()))?;
        let index = xf
            .attribute("fontId")
            .and_then(|v| v.parse().ok())
            .unwrap_or(0);
        let font = fonts
            .children()
            .filter(|n| {
                n.is_element()
                    && n.tag_name().namespace() == fonts.tag_name().namespace()
                    && n.tag_name().name() == "font"
            })
            .nth(index)
            .ok_or_else(|| SpreadsheetError::InvalidPackage("missing font".into()))?;
        let mut changes: Vec<(&str, Option<String>)> = Vec::new();
        let val_child = |name: &str, value: String| -> String {
            element(font, name)
                .map(|n| patched(xml, n, &[("val", value.clone())], &[]))
                .unwrap_or_else(|| {
                    format!(
                        "<{} val=\"{}\"/>",
                        child_name(xml, font, name),
                        escape_xml(&value)
                    )
                })
        };
        if let Some(v) = &patch.font_family {
            changes.push(("name", Some(val_child("name", v.clone()))));
            if element(font, "scheme").is_some() {
                changes.push(("scheme", Some(val_child("scheme", "none".into()))));
            }
        }
        if let Some(v) = patch.font_size_pt {
            changes.push(("sz", Some(val_child("sz", v.to_string()))));
        }
        for (name, value) in [
            ("b", patch.bold),
            ("i", patch.italic),
            ("u", patch.underline),
        ] {
            if let Some(v) = value {
                if v || element(font, name).is_some() {
                    let val = if name == "u" {
                        if v {
                            "single"
                        } else {
                            "none"
                        }
                    } else if v {
                        "1"
                    } else {
                        "0"
                    };
                    changes.push((name, Some(val_child(name, val.into()))));
                }
            }
        }
        if let Some(v) = &patch.color {
            let value = format!("FF{}", v[1..].to_uppercase());
            let color = element(font, "color")
                .map(|n| {
                    patched_removing(
                        xml,
                        n,
                        &[("rgb", value.clone())],
                        &[],
                        &["theme", "indexed", "auto", "tint"],
                    )
                })
                .unwrap_or_else(|| {
                    format!("<{} rgb=\"{value}\"/>", child_name(xml, font, "color"))
                });
            changes.push(("color", Some(color)));
        }
        Some(patched(xml, font, &[], &changes))
    } else {
        None
    };
    let fill = if let Some(v) = &patch.fill {
        let fills = element(root, "fills")
            .ok_or_else(|| SpreadsheetError::InvalidPackage("missing fills".into()))?;
        let index = xf
            .attribute("fillId")
            .and_then(|v| v.parse().ok())
            .unwrap_or(0);
        let old = fills
            .children()
            .filter(|n| {
                n.is_element()
                    && n.tag_name().namespace() == fills.tag_name().namespace()
                    && n.tag_name().name() == "fill"
            })
            .nth(index)
            .ok_or_else(|| SpreadsheetError::InvalidPackage("missing fill".into()))?;
        let p = child_name(xml, old, "patternFill");
        let c = child_name(xml, old, "fgColor");
        let rgb = format!("FF{}", v[1..].to_uppercase());
        let pattern = if let Some(existing) = element(old, "patternFill") {
            let fg = element(existing, "fgColor")
                .map(|n| {
                    patched_removing(
                        xml,
                        n,
                        &[("rgb", rgb.clone())],
                        &[],
                        &["theme", "indexed", "auto", "tint"],
                    )
                })
                .unwrap_or_else(|| format!("<{c} rgb=\"{rgb}\"/>"));
            patched(
                xml,
                existing,
                &[("patternType", "solid".into())],
                &[("fgColor", Some(fg)), ("bgColor", None)],
            )
        } else {
            format!("<{p} patternType=\"solid\"><{c} rgb=\"{rgb}\"/></{p}>")
        };
        Some(patched(
            xml,
            old,
            &[],
            &[("patternFill", Some(pattern)), ("gradientFill", None)],
        ))
    } else {
        None
    };
    if let Some(v) = &patch.align {
        let alignment = element(xf, "alignment");
        let value = alignment
            .map(|n| patched(xml, n, &[("horizontal", v.clone())], &[]))
            .unwrap_or_else(|| {
                format!("<{} horizontal=\"{v}\"/>", child_name(xml, xf, "alignment"))
            });
        xf_attrs.push(("applyAlignment", "1".into()));
        xf_children.push(("alignment", Some(value)));
    }
    let xf_range = xf.range();
    let source = xml.clone();
    drop(doc);
    if let Some(font) = font {
        let index = append_entry(xml, "fonts", font)?;
        xf_attrs.push(("fontId", index.to_string()));
        xf_attrs.push(("applyFont", "1".into()));
    }
    if let Some(fill) = fill {
        let index = append_entry(xml, "fills", fill)?;
        xf_attrs.push(("fillId", index.to_string()));
        xf_attrs.push(("applyFill", "1".into()));
    }
    if let Some(fmt) = patch.number_format.as_deref() {
        let code = format_code(fmt);
        let id = match fmt {
            "general" => 0,
            "number" => 2,
            "percent" => 10,
            "text" => 49,
            _ => {
                let doc = Document::parse(xml)?;
                let root = doc.root_element();
                let list = element(root, "numFmts")
                    .ok_or_else(|| SpreadsheetError::InvalidPackage("missing numFmts".into()))?;
                let nodes: Vec<_> = list
                    .children()
                    .filter(|n| {
                        n.is_element()
                            && n.tag_name().namespace() == list.tag_name().namespace()
                            && n.tag_name().name() == "numFmt"
                    })
                    .collect();
                let existing = nodes
                    .iter()
                    .find(|n| n.attribute("formatCode") == Some(code))
                    .and_then(|n| n.attribute("numFmtId"))
                    .and_then(|s| s.parse::<usize>().ok());
                let next = nodes
                    .iter()
                    .filter_map(|n| n.attribute("numFmtId")?.parse::<usize>().ok())
                    .max()
                    .unwrap_or(163)
                    .max(163)
                    + 1;
                let name = child_name(xml, list, "numFmt");
                drop(doc);
                if let Some(id) = existing {
                    id
                } else {
                    append_entry(
                        xml,
                        "numFmts",
                        format!(
                            "<{name} numFmtId=\"{next}\" formatCode=\"{}\"/>",
                            escape_xml(code)
                        ),
                    )?;
                    next
                }
            }
        };
        xf_attrs.push(("numFmtId", id.to_string()));
        xf_attrs.push(("applyNumberFormat", "1".into()));
    }
    let original_doc = Document::parse(&source)?;
    let original_xf = original_doc
        .descendants()
        .find(|n| n.range() == xf_range)
        .unwrap();
    let new_xf = patched(&source, original_xf, &xf_attrs, &xf_children);
    append_entry(xml, "cellXfs", new_xf)
}
