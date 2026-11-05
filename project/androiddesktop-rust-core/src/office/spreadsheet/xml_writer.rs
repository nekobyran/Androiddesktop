use super::*;
use std::ops::Range;

struct XmlEdit {
    range: Range<usize>,
    replacement: String,
}

pub(super) fn render_worksheet_xml(
    worksheet: &Worksheet,
    shared_strings: &[String],
) -> SpreadsheetResult<String> {
    if worksheet.updated_cells.is_empty() {
        return dimensions::render(&worksheet.original_xml, &worksheet.dimensions);
    }
    let xml = &worksheet.original_xml;
    let document = Document::parse(xml)?;
    let sheet_data = worksheet_data(&document, &worksheet.name)?;
    let mut rows = BTreeMap::new();
    let mut cells = BTreeMap::new();
    for row in sheet_data
        .children()
        .filter(|node| same_element(*node, sheet_data, "row"))
    {
        let mut inferred_row = None;
        for entry in worksheet_row_cells(row, &worksheet.name) {
            let (address, cell) = entry?;
            inferred_row.get_or_insert(address.row());
            cells.insert(address, cell);
        }
        if let Some(number) = unqualified_attribute(row, "r")
            .and_then(|value| value.parse::<u32>().ok())
            .or(inferred_row)
        {
            rows.insert(number, row);
        }
    }
    let mut edits = Vec::new();
    let mut missing_by_row: BTreeMap<u32, Vec<CellAddress>> = BTreeMap::new();
    for address in &worksheet.updated_cells {
        let blank = Cell {
            value: CellValue::Blank,
            style_index: None,
        };
        let cell = worksheet.cells.get(address).unwrap_or(&blank);
        if let Some(node) = cells.get(address) {
            edits.push(XmlEdit {
                range: node.range(),
                replacement: render_existing_cell(xml, *node, cell, shared_strings)?,
            });
        } else if worksheet.cells.contains_key(address) {
            missing_by_row
                .entry(address.row())
                .or_default()
                .push(*address);
        }
    }

    let mut new_rows: BTreeMap<usize, String> = BTreeMap::new();
    for (row_number, addresses) in missing_by_row {
        if let Some(row) = rows.get(&row_number) {
            let mut insertions: BTreeMap<usize, String> = BTreeMap::new();
            for address in addresses {
                let last_column = CellAddress {
                    row: row_number,
                    column: MAX_COLUMN,
                };
                let position = cells
                    .range(address..=last_column)
                    .next()
                    .map(|(_, node)| node.range().start)
                    .unwrap_or_else(|| content_end(xml, *row));
                insertions
                    .entry(position)
                    .or_default()
                    .push_str(&render_new_cell(
                        xml,
                        *row,
                        address,
                        &worksheet.cells[&address],
                    ));
            }
            insert_children(xml, *row, insertions, &mut edits);
        } else {
            let qname = child_qname(xml, sheet_data, "row");
            let mut row_xml = format!("<{qname} r=\"{row_number}\">");
            for address in addresses {
                row_xml.push_str(&render_new_cell(
                    xml,
                    sheet_data,
                    address,
                    &worksheet.cells[&address],
                ));
            }
            row_xml.push_str(&format!("</{qname}>"));
            let position = rows
                .range((row_number + 1)..)
                .next()
                .map(|(_, node)| node.range().start)
                .unwrap_or_else(|| content_end(xml, sheet_data));
            new_rows.entry(position).or_default().push_str(&row_xml);
        }
    }
    insert_children(xml, sheet_data, new_rows, &mut edits);

    // A replacement at a cell's start runs before an insertion at that same
    // position, so a new preceding column retains its original byte coordinate.
    edits.sort_by(|a, b| {
        b.range
            .start
            .cmp(&a.range.start)
            .then(b.range.end.cmp(&a.range.end))
    });
    let mut edited_until = usize::MAX;
    let mut rendered = xml.clone();
    for edit in edits {
        if edit.range.end > edited_until {
            return Err(SpreadsheetError::InvalidPackage(format!(
                "worksheet {} cell edits overlap",
                worksheet.name
            )));
        }
        edited_until = edit.range.start;
        rendered.replace_range(edit.range, &edit.replacement);
    }
    Document::parse(&rendered)?;
    dimensions::render(&rendered, &worksheet.dimensions)
}

// Input XML has already been parsed. Only an unquoted '>' terminates a tag.
fn opening_end(xml: &str, node: Node<'_, '_>) -> usize {
    let mut quote = None;
    for (offset, byte) in xml.as_bytes()[node.range().start..]
        .iter()
        .copied()
        .enumerate()
    {
        match (quote, byte) {
            (None, b'\'' | b'"') => quote = Some(byte),
            (Some(delimiter), byte) if byte == delimiter => quote = None,
            (None, b'>') => return node.range().start + offset + 1,
            _ => {}
        }
    }
    unreachable!("parsed XML element has an opening tag")
}

fn raw_qname<'a>(xml: &'a str, node: Node<'_, '_>) -> &'a str {
    let start = node.range().start + 1;
    let length = xml.as_bytes()[start..]
        .iter()
        .take_while(|byte| !byte.is_ascii_whitespace() && !matches!(**byte, b'/' | b'>'))
        .count();
    &xml[start..start + length]
}

fn child_qname(xml: &str, parent: Node<'_, '_>, local: &str) -> String {
    let qname = raw_qname(xml, parent);
    match qname.rsplit_once(':') {
        Some((prefix, _)) => format!("{prefix}:{local}"),
        None => local.to_string(),
    }
}

fn self_closing(xml: &str, node: Node<'_, '_>) -> bool {
    xml.as_bytes()[opening_end(xml, node) - 2] == b'/'
}

fn closing_start(xml: &str, node: Node<'_, '_>) -> usize {
    node.range().start
        + xml[node.range()]
            .rfind("</")
            .expect("parsed nonempty XML element has a closing tag")
}

fn content_end(xml: &str, node: Node<'_, '_>) -> usize {
    node.children()
        .find(|child| same_element(*child, node, "extLst"))
        .map(|child| child.range().start)
        .unwrap_or_else(|| {
            if self_closing(xml, node) {
                opening_end(xml, node) - 2
            } else {
                closing_start(xml, node)
            }
        })
}

fn insert_children(
    xml: &str,
    parent: Node<'_, '_>,
    insertions: BTreeMap<usize, String>,
    edits: &mut Vec<XmlEdit>,
) {
    if insertions.is_empty() {
        return;
    }
    if self_closing(xml, parent) {
        let opening = &xml[parent.range().start..opening_end(xml, parent) - 2];
        edits.push(XmlEdit {
            range: parent.range(),
            replacement: format!(
                "{opening}>{}</{}>",
                insertions.into_values().collect::<String>(),
                raw_qname(xml, parent)
            ),
        });
    } else {
        edits.extend(
            insertions
                .into_iter()
                .map(|(position, replacement)| XmlEdit {
                    range: position..position,
                    replacement,
                }),
        );
    }
}

fn render_existing_cell(
    xml: &str,
    node: Node<'_, '_>,
    cell: &Cell,
    shared_strings: &[String],
) -> SpreadsheetResult<String> {
    let start = node.range().start;
    let end = opening_end(xml, node);
    let empty = self_closing(xml, node);
    let mut opening = xml[start..end - if empty { 2 } else { 1 }].to_string();
    let original_value = parse_cell_value(&node, shared_strings, "cell")?;
    let style_attribute = node
        .attributes()
        .find(|attribute| attribute.namespace().is_none() && attribute.name() == "s");
    if original_value == cell.value {
        let mut original = xml[node.range()].to_owned();
        if let Some(attribute) = style_attribute {
            let range = attribute.range();
            original.replace_range(
                range.start - start..range.end - start,
                &cell
                    .style_index
                    .map(|s| format!("s=\"{s}\""))
                    .unwrap_or_default(),
            );
        } else if let Some(style) = cell.style_index {
            original.insert_str(
                end - start - if empty { 2 } else { 1 },
                &format!(" s=\"{style}\""),
            );
        }
        return Ok(original);
    }
    let (kind, payload) = render_value(xml, node, &cell.value);
    let kind_attribute = node
        .attributes()
        .find(|attribute| attribute.namespace().is_none() && attribute.name() == "t");
    let mut replacements = Vec::new();
    if let Some(attribute) = kind_attribute {
        let range = attribute.range();
        replacements.push((
            range.start - start..range.end - start,
            kind.map(|kind| format!("t=\"{kind}\"")).unwrap_or_default(),
        ));
    } else if let Some(kind) = kind {
        opening.push_str(&format!(" t=\"{kind}\""));
    }
    if let Some(attribute) = style_attribute {
        let range = attribute.range();
        replacements.push((
            range.start - start..range.end - start,
            cell.style_index
                .map(|s| format!("s=\"{s}\""))
                .unwrap_or_default(),
        ));
    } else if let Some(style) = cell.style_index {
        opening.push_str(&format!(" s=\"{style}\""));
    }
    replacements.sort_by_key(|item| std::cmp::Reverse(item.0.start));
    for (range, value) in replacements {
        opening.replace_range(range, &value);
    }
    if empty {
        return Ok(if payload.is_empty() {
            format!("{opening}/>")
        } else {
            format!("{opening}>{payload}</{}>", raw_qname(xml, node))
        });
    }

    let closing = closing_start(xml, node);
    let mut body = String::new();
    let mut cursor = end;
    let mut inserted = false;
    for child in node.children().filter(Node::is_element) {
        let is_value = child.tag_name().namespace() == node.tag_name().namespace()
            && matches!(child.tag_name().name(), "f" | "v" | "is");
        if is_value || (!inserted && same_element(child, node, "extLst")) {
            body.push_str(&xml[cursor..child.range().start]);
            if !inserted {
                body.push_str(&payload);
                inserted = true;
            }
            cursor = if is_value {
                child.range().end
            } else {
                child.range().start
            };
        }
    }
    body.push_str(&xml[cursor..closing]);
    if !inserted {
        body.insert_str(0, &payload);
    }
    Ok(format!(
        "{opening}>{body}{}",
        &xml[closing..node.range().end]
    ))
}

fn render_new_cell(xml: &str, parent: Node<'_, '_>, address: CellAddress, cell: &Cell) -> String {
    let qname = child_qname(xml, parent, "c");
    let mut opening = format!("<{qname} r=\"{address}\"");
    if let Some(style) = cell.style_index {
        opening.push_str(&format!(" s=\"{style}\""));
    }
    let (kind, payload) = render_value(xml, parent, &cell.value);
    if let Some(kind) = kind {
        opening.push_str(&format!(" t=\"{kind}\""));
    }
    if payload.is_empty() {
        format!("{opening}/>")
    } else {
        format!("{opening}>{payload}</{qname}>")
    }
}

fn render_value(
    xml: &str,
    context: Node<'_, '_>,
    value: &CellValue,
) -> (Option<&'static str>, String) {
    let value_tag = child_qname(xml, context, "v");
    match value {
        CellValue::Blank => (None, String::new()),
        CellValue::Text(text) => {
            let inline = child_qname(xml, context, "is");
            let text_tag = child_qname(xml, context, "t");
            (
                Some("inlineStr"),
                format!(
                    "<{inline}><{text_tag} xml:space=\"preserve\">{}</{text_tag}></{inline}>",
                    escape_xml(text)
                ),
            )
        }
        CellValue::Number(number) => (None, format!("<{value_tag}>{number}</{value_tag}>")),
        CellValue::Date(value) => (
            Some("d"),
            format!("<{value_tag}>{}</{value_tag}>", escape_xml(value)),
        ),
        CellValue::Error(value) => (
            Some("e"),
            format!("<{value_tag}>{}</{value_tag}>", escape_xml(value)),
        ),
        CellValue::Boolean(value) => (
            Some("b"),
            format!("<{value_tag}>{}</{value_tag}>", u8::from(*value)),
        ),
        CellValue::Formula(formula) => {
            let formula_tag = child_qname(xml, context, "f");
            (
                None,
                format!("<{formula_tag}>{}</{formula_tag}>", escape_xml(formula)),
            )
        }
    }
}
