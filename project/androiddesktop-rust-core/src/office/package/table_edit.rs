//! Table authoring on the live body XML.
//!
//! Every operation splices a minimal XML fragment, so unknown markup, section
//! properties and existing merges stay byte-identical.

use super::range_edit::{closing_tag_start, paragraph_node};
use super::{map_paragraph_tag, OfficeError, OfficeFormat, OfficeResult, TEXT_NS, WORD_NS};
use roxmltree::{Document, Node};

const TABLE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:table:1.0";
const OFFICE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
const CELL_WIDTH: usize = 2400;

/// One table splice: the new XML plus where the caret and edit report land.
pub(super) struct TableEdit {
    pub(super) xml: String,
    pub(super) caret: usize,
    /// Byte offset of the first paragraph the edit reports as `startParagraph`.
    pub(super) first: usize,
    pub(super) inserted: usize,
    pub(super) removed: usize,
}

/// Inserts a real table before `paragraph`; returns the caret byte offset.
pub(super) fn insert(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
    rows: usize,
    columns: usize,
) -> OfficeResult<TableEdit> {
    let parsed = Document::parse(xml)?;
    let node = paragraph_node(format, &parsed, paragraph)?;
    let position = node.range().start;
    let table = match format {
        OfficeFormat::Docx => word_table(rows, columns),
        OfficeFormat::Odt => odt_table(&next_table_name(&parsed), rows, columns),
    };
    let caret = position
        + table
            .find(paragraph_open(format))
            .expect("table holds a paragraph");
    let mut rendered = xml.to_owned();
    rendered.replace_range(position..position, &table);
    Ok(TableEdit {
        xml: rendered,
        caret,
        first: caret,
        inserted: rows * columns,
        removed: 0,
    })
}

/// Appends one grid row to the table that owns `paragraph`.
pub(super) fn append_row(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
) -> OfficeResult<TableEdit> {
    let parsed = Document::parse(xml)?;
    let node = paragraph_node(format, &parsed, paragraph)?;
    let table = owning_table(format, node)?;
    let columns = grid_columns(format, table)?;
    let position = closing_tag_start(table, xml);
    let row = match format {
        OfficeFormat::Docx => word_row(columns),
        OfficeFormat::Odt => odt_row(columns),
    };
    let caret = position
        + row
            .find(paragraph_open(format))
            .expect("row holds a paragraph");
    let mut rendered = xml.to_owned();
    rendered.replace_range(position..position, &row);
    Ok(TableEdit {
        xml: rendered,
        caret,
        first: caret,
        inserted: columns,
        removed: 0,
    })
}

/// Appends one grid column to the table that owns `paragraph`.
pub(super) fn append_column(
    format: OfficeFormat,
    xml: &str,
    paragraph: usize,
) -> OfficeResult<TableEdit> {
    let parsed = Document::parse(xml)?;
    let node = paragraph_node(format, &parsed, paragraph)?;
    let table = owning_table(format, node)?;
    let mut patches: Vec<(usize, String)> = Vec::new();
    match format {
        OfficeFormat::Docx => {
            if let Some(grid) = table
                .children()
                .find(|child| child.has_tag_name((WORD_NS, "tblGrid")))
            {
                patches.push((
                    closing_tag_start(grid, xml),
                    format!(r#"<w:gridCol w:w="{CELL_WIDTH}"/>"#),
                ));
            }
            for row in table
                .children()
                .filter(|child| child.has_tag_name((WORD_NS, "tr")))
            {
                patches.push((closing_tag_start(row, xml), word_cell()));
            }
        }
        OfficeFormat::Odt => {
            let position = table
                .children()
                .rfind(|child| child.has_tag_name((TABLE_NS, "table-column")))
                .map_or_else(
                    || {
                        table
                            .children()
                            .find(|child| child.is_element())
                            .map_or(table.range().start, |child| child.range().start)
                    },
                    |child| child.range().end,
                );
            patches.push((position, "<table:table-column/>".to_owned()));
            for row in table.descendants().filter(|child| {
                child.has_tag_name((TABLE_NS, "table-row"))
                    && child
                        .ancestors()
                        .find(|ancestor| ancestor.has_tag_name((TABLE_NS, "table")))
                        == Some(table)
            }) {
                patches.push((closing_tag_start(row, xml), odt_cell()));
            }
        }
    }
    patches.sort_unstable_by_key(|(position, _)| *position);
    let mut rendered = xml.to_owned();
    let mut shift = 0usize;
    let mut caret = None;
    let mut inserted = 0usize;
    for (position, patch) in patches {
        let at = position + shift;
        if let Some(offset) = patch.find(paragraph_open(format)) {
            if caret.is_none() {
                caret = Some(at + offset);
            }
            inserted += 1;
        }
        rendered.replace_range(at..at, &patch);
        shift += patch.len();
    }
    let caret = caret.ok_or_else(|| OfficeError::InvalidSelection("table has no rows".into()))?;
    Ok(TableEdit {
        xml: rendered,
        caret,
        first: caret,
        inserted,
        removed: 0,
    })
}

/// Removes the table that owns `paragraph`, leaving its container editable.
pub(super) fn remove(format: OfficeFormat, xml: &str, paragraph: usize) -> OfficeResult<TableEdit> {
    let parsed = Document::parse(xml)?;
    let node = paragraph_node(format, &parsed, paragraph)?;
    let table = owning_table(format, node)?;
    let range = table.range();
    let parent = table
        .parent_element()
        .ok_or_else(|| OfficeError::InvalidSelection("table has no container".into()))?;
    let remaining = parent
        .children()
        .any(|child| child.is_element() && child != table && map_paragraph_tag(format, child));
    let removed = table
        .descendants()
        .filter(|child| map_paragraph_tag(format, *child))
        .count();
    let (replacement, caret_in_replacement) = if remaining {
        (String::new(), None)
    } else {
        let fragment = empty_paragraph(format);
        let offset = fragment.find(paragraph_open(format)).unwrap_or(0) + 1;
        (fragment, Some(offset))
    };
    let first = table
        .descendants()
        .find(|child| map_paragraph_tag(format, *child))
        .map(|child| child.range().start)
        .ok_or_else(|| OfficeError::InvalidSelection("table has no paragraph".into()))?;
    let next_start = table
        .next_sibling_element()
        .map(|sibling| sibling.range().start);
    let previous_end = prev_paragraph_end(format, table);
    let caret = match (caret_in_replacement, next_start) {
        (Some(offset), _) => range.start + offset,
        (None, Some(next)) => next - range.len() + replacement.len(),
        (None, None) => previous_end.ok_or_else(|| {
            OfficeError::InvalidSelection("table container has no editable paragraph".into())
        })?,
    };
    let mut rendered = xml.to_owned();
    rendered.replace_range(range.clone(), &replacement);
    Ok(TableEdit {
        xml: rendered,
        caret,
        first,
        inserted: 0,
        removed,
    })
}

fn prev_paragraph_end(format: OfficeFormat, table: Node<'_, '_>) -> Option<usize> {
    let mut previous = table.prev_sibling_element();
    while let Some(node) = previous {
        if map_paragraph_tag(format, node) {
            return Some(node.range().end.saturating_sub(1));
        }
        previous = node.prev_sibling_element();
    }
    None
}

fn owning_table<'a, 'input>(
    format: OfficeFormat,
    node: Node<'a, 'input>,
) -> OfficeResult<Node<'a, 'input>> {
    let name = match format {
        OfficeFormat::Docx => (WORD_NS, "tbl"),
        OfficeFormat::Odt => (TABLE_NS, "table"),
    };
    node.ancestors()
        .find(|ancestor| ancestor.has_tag_name(name))
        .ok_or_else(|| OfficeError::InvalidSelection("paragraph is not inside a table".into()))
}

fn grid_columns(format: OfficeFormat, table: Node<'_, '_>) -> OfficeResult<usize> {
    match format {
        OfficeFormat::Docx => {
            let grid = table
                .children()
                .find(|child| child.has_tag_name((WORD_NS, "tblGrid")))
                .ok_or_else(|| OfficeError::InvalidSelection("table has no grid".into()))?;
            let columns = grid
                .children()
                .filter(|child| child.has_tag_name((WORD_NS, "gridCol")))
                .count();
            (columns > 0)
                .then_some(columns)
                .ok_or_else(|| OfficeError::InvalidSelection("table grid is empty".into()))
        }
        OfficeFormat::Odt => {
            let columns: usize = table
                .children()
                .filter(|child| child.has_tag_name((TABLE_NS, "table-column")))
                .map(|column| repeat(column.attribute((TABLE_NS, "number-columns-repeated"))))
                .sum();
            if columns > 0 {
                return Ok(columns);
            }
            let widest = table
                .descendants()
                .filter(|child| {
                    child.has_tag_name((TABLE_NS, "table-row"))
                        && child
                            .ancestors()
                            .find(|ancestor| ancestor.has_tag_name((TABLE_NS, "table")))
                            == Some(table)
                })
                .map(|row| {
                    row.children()
                        .filter(|cell| {
                            cell.has_tag_name((TABLE_NS, "table-cell"))
                                || cell.has_tag_name((TABLE_NS, "covered-table-cell"))
                        })
                        .map(|cell| {
                            span(cell.attribute((TABLE_NS, "number-columns-spanned")))
                                * repeat(cell.attribute((TABLE_NS, "number-columns-repeated")))
                        })
                        .sum::<usize>()
                })
                .max()
                .unwrap_or(0);
            (widest > 0)
                .then_some(widest)
                .ok_or_else(|| OfficeError::InvalidSelection("table grid is empty".into()))
        }
    }
}

fn span(value: Option<&str>) -> usize {
    value
        .and_then(|value| value.trim().parse::<usize>().ok())
        .filter(|value| *value > 0)
        .unwrap_or(1)
}

fn repeat(value: Option<&str>) -> usize {
    span(value)
}

fn paragraph_open(format: OfficeFormat) -> &'static str {
    match format {
        OfficeFormat::Docx => "<w:p",
        OfficeFormat::Odt => "<text:p",
    }
}

fn word_cell() -> String {
    format!(
        r#"<w:tc><w:tcPr><w:tcW w:w="{CELL_WIDTH}" w:type="dxa"/></w:tcPr><w:p><w:r><w:t></w:t></w:r></w:p></w:tc>"#
    )
}

fn odt_cell() -> String {
    r#"<table:table-cell office:value-type="string"><text:p></text:p></table:table-cell>"#
        .to_owned()
}

fn word_row(columns: usize) -> String {
    let mut row = String::from("<w:tr>");
    for _ in 0..columns {
        row.push_str(&word_cell());
    }
    row.push_str("</w:tr>");
    row
}

fn odt_row(columns: usize) -> String {
    let mut row = String::from("<table:table-row>");
    for _ in 0..columns {
        row.push_str(&odt_cell());
    }
    row.push_str("</table:table-row>");
    row
}

fn word_table(rows: usize, columns: usize) -> String {
    let mut grid = String::new();
    for _ in 0..columns {
        grid.push_str(&format!(r#"<w:gridCol w:w="{CELL_WIDTH}"/>"#));
    }
    let mut body = String::new();
    for _ in 0..rows {
        body.push_str(&word_row(columns));
    }
    format!(
        r#"<w:tbl xmlns:w="{WORD_NS}"><w:tblPr><w:tblW w:w="0" w:type="auto"/><w:tblBorders><w:top w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:left w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:bottom w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:right w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:insideH w:val="single" w:sz="4" w:space="0" w:color="auto"/><w:insideV w:val="single" w:sz="4" w:space="0" w:color="auto"/></w:tblBorders></w:tblPr><w:tblGrid>{grid}</w:tblGrid>{body}</w:tbl>"#
    )
}

fn odt_table(name: &str, rows: usize, columns: usize) -> String {
    let mut body = String::new();
    for _ in 0..rows {
        body.push_str(&odt_row(columns));
    }
    format!(
        r#"<table:table xmlns:table="{TABLE_NS}" xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}" table:name="{name}"><table:table-column table:number-columns-repeated="{columns}"/>{body}</table:table>"#
    )
}

fn empty_paragraph(format: OfficeFormat) -> String {
    match format {
        OfficeFormat::Docx => {
            format!(r#"<w:p xmlns:w="{WORD_NS}"><w:r><w:t></w:t></w:r></w:p>"#)
        }
        OfficeFormat::Odt => format!(r#"<text:p xmlns:text="{TEXT_NS}"></text:p>"#),
    }
}

/// ODF requires unique table names.
fn next_table_name(parsed: &Document<'_>) -> String {
    let mut used = 0usize;
    for table in parsed
        .descendants()
        .filter(|node| node.has_tag_name((TABLE_NS, "table")))
    {
        if let Some(name) = table.attribute((TABLE_NS, "name")) {
            if let Some(rest) = name.strip_prefix("Table") {
                if let Ok(number) = rest.parse::<usize>() {
                    used = used.max(number);
                }
            }
        }
    }
    format!("Table{}", used + 1)
}
