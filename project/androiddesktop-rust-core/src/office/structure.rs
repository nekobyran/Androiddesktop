//! Physical block tree of a text document.
//!
//! The tree mirrors the real XML containers: body children, tables, cells,
//! text boxes and other block containers. Paragraphs are referenced by the same
//! index `read_paragraphs` assigns, and every paragraph appears exactly once.
//! Merged cells are normalized into `colSpan`/`rowSpan` on their anchor cell;
//! the covered cells stay in place with their own blocks so no paragraph index
//! is lost.

use super::inline::ODT_DRAWING_NS;
use super::package::{
    document_body, map_paragraph_tag, nearest_paragraph, OfficeError, OfficeFormat, OfficeResult,
    TEXT_NS, WORD_NS,
};
use roxmltree::{Document, Node};
use std::collections::BTreeMap;

const TABLE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:table:1.0";

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct OfficeStructure {
    blocks: Vec<OfficeBlock>,
}

impl OfficeStructure {
    pub fn blocks(&self) -> &[OfficeBlock] {
        &self.blocks
    }

    pub(super) fn retained_bytes(&self) -> usize {
        std::mem::size_of::<Self>() + blocks_bytes(&self.blocks)
    }
}

fn blocks_bytes(blocks: &[OfficeBlock]) -> usize {
    blocks
        .iter()
        .map(|block| match block {
            OfficeBlock::Paragraph { .. } => std::mem::size_of::<OfficeBlock>(),
            OfficeBlock::Table { rows } => {
                std::mem::size_of::<OfficeBlock>()
                    + rows
                        .iter()
                        .map(|row| {
                            std::mem::size_of::<OfficeRow>()
                                + row
                                    .cells
                                    .iter()
                                    .map(|cell| {
                                        std::mem::size_of::<OfficeCell>()
                                            + blocks_bytes(&cell.blocks)
                                    })
                                    .sum::<usize>()
                        })
                        .sum::<usize>()
            }
            OfficeBlock::Container { role, blocks, .. } => {
                std::mem::size_of::<OfficeBlock>() + role.len() + blocks_bytes(blocks)
            }
        })
        .sum()
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OfficeBlock {
    Paragraph {
        paragraph: usize,
    },
    Table {
        rows: Vec<OfficeRow>,
    },
    Container {
        role: &'static str,
        /// Paragraph the container physically lives in; `None` for block
        /// containers that belong to the body or another block element.
        owner: Option<usize>,
        blocks: Vec<OfficeBlock>,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OfficeRow {
    cells: Vec<OfficeCell>,
    repeat_rows: usize,
}

impl OfficeRow {
    pub fn cells(&self) -> &[OfficeCell] {
        &self.cells
    }

    pub fn repeat_rows(&self) -> usize {
        self.repeat_rows
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OfficeCell {
    col_span: usize,
    row_span: usize,
    covered: bool,
    repeat_columns: usize,
    blocks: Vec<OfficeBlock>,
}

impl OfficeCell {
    pub fn col_span(&self) -> usize {
        self.col_span
    }

    pub fn row_span(&self) -> usize {
        self.row_span
    }

    pub fn covered(&self) -> bool {
        self.covered
    }

    pub fn repeat_columns(&self) -> usize {
        self.repeat_columns
    }

    pub fn blocks(&self) -> &[OfficeBlock] {
        &self.blocks
    }
}

/// Builds the block tree once per structural commit.
pub(super) fn build(format: OfficeFormat, parsed: &Document<'_>) -> OfficeResult<OfficeStructure> {
    let body = document_body(format, parsed)?;
    let mut index = BTreeMap::new();
    for (paragraph, node) in body
        .descendants()
        .filter(|node| map_paragraph_tag(format, *node))
        .enumerate()
    {
        index.insert(node.range().start, paragraph);
    }
    let mut blocks = Vec::new();
    match format {
        OfficeFormat::Docx => word_blocks(body, &index, &mut blocks)?,
        OfficeFormat::Odt => odt_blocks(body, &index, &mut blocks)?,
    }
    Ok(OfficeStructure { blocks })
}

fn paragraph_index(index: &BTreeMap<usize, usize>, node: Node<'_, '_>) -> OfficeResult<usize> {
    index.get(&node.range().start).copied().ok_or_else(|| {
        OfficeError::InvalidInline("paragraph is missing from the block tree".into())
    })
}

fn word_blocks(
    container: Node<'_, '_>,
    index: &BTreeMap<usize, usize>,
    blocks: &mut Vec<OfficeBlock>,
) -> OfficeResult<()> {
    for child in container.children().filter(Node::is_element) {
        if child.has_tag_name((WORD_NS, "p")) {
            blocks.push(OfficeBlock::Paragraph {
                paragraph: paragraph_index(index, child)?,
            });
            for content in child.descendants().filter(|node| {
                node.has_tag_name((WORD_NS, "txbxContent"))
                    && nearest_paragraph(OfficeFormat::Docx, *node) == Some(child)
            }) {
                let mut nested = Vec::new();
                word_blocks(content, index, &mut nested)?;
                blocks.push(OfficeBlock::Container {
                    role: "textBox",
                    owner: Some(paragraph_index(index, child)?),
                    blocks: nested,
                });
            }
        } else if child.has_tag_name((WORD_NS, "tbl")) {
            blocks.push(word_table(child, index)?);
        } else if child.has_tag_name((WORD_NS, "sdt")) {
            if let Some(content) = child
                .children()
                .find(|node| node.has_tag_name((WORD_NS, "sdtContent")))
            {
                let mut nested = Vec::new();
                word_blocks(content, index, &mut nested)?;
                blocks.push(OfficeBlock::Container {
                    role: "contentControl",
                    owner: None,
                    blocks: nested,
                });
            }
        } else if child.has_tag_name((WORD_NS, "customXml")) {
            let mut nested = Vec::new();
            word_blocks(child, index, &mut nested)?;
            blocks.push(OfficeBlock::Container {
                role: "customXml",
                owner: None,
                blocks: nested,
            });
        }
    }
    Ok(())
}

fn word_table(table: Node<'_, '_>, index: &BTreeMap<usize, usize>) -> OfficeResult<OfficeBlock> {
    let mut rows: Vec<OfficeRow> = Vec::new();
    // Open vertical merges, keyed by the grid column they started at.
    let mut merges: BTreeMap<usize, (usize, usize)> = BTreeMap::new();
    for row in table
        .children()
        .filter(|node| node.has_tag_name((WORD_NS, "tr")))
    {
        let row_index = rows.len();
        let mut cells = Vec::new();
        let mut column = 0usize;
        for cell in row
            .children()
            .filter(|node| node.has_tag_name((WORD_NS, "tc")))
        {
            let properties = cell
                .children()
                .find(|node| node.has_tag_name((WORD_NS, "tcPr")));
            let attribute = |name: &str| {
                properties
                    .and_then(|node| {
                        node.children()
                            .find(|child| child.has_tag_name((WORD_NS, name)))
                    })
                    .and_then(|node| node.attribute((WORD_NS, "val")))
            };
            let col_span = span_value(attribute("gridSpan"));
            let merge = properties.and_then(|node| {
                node.children()
                    .find(|child| child.has_tag_name((WORD_NS, "vMerge")))
            });
            let covered =
                merge.is_some_and(|node| node.attribute((WORD_NS, "val")) != Some("restart"));
            let mut blocks = Vec::new();
            word_blocks(cell, index, &mut blocks)?;
            cells.push(OfficeCell {
                col_span,
                row_span: 1,
                covered,
                repeat_columns: 1,
                blocks,
            });
            let cell_index = cells.len() - 1;
            if covered {
                if let Some((start_row, start_cell)) = merges.remove(&column) {
                    rows[start_row].cells[start_cell].row_span += 1;
                    merges.insert(column, (start_row, start_cell));
                }
            } else {
                merges.remove(&column);
                merges.insert(column, (row_index, cell_index));
            }
            column += col_span;
        }
        rows.push(OfficeRow {
            cells,
            repeat_rows: 1,
        });
    }
    Ok(OfficeBlock::Table { rows })
}

fn span_value(value: Option<&str>) -> usize {
    value
        .and_then(|value| value.trim().parse::<usize>().ok())
        .filter(|value| *value > 0)
        .unwrap_or(1)
}

fn odt_blocks(
    container: Node<'_, '_>,
    index: &BTreeMap<usize, usize>,
    blocks: &mut Vec<OfficeBlock>,
) -> OfficeResult<()> {
    for child in container.children().filter(Node::is_element) {
        if child.has_tag_name((TEXT_NS, "p")) || child.has_tag_name((TEXT_NS, "h")) {
            blocks.push(OfficeBlock::Paragraph {
                paragraph: paragraph_index(index, child)?,
            });
            for frame in child.descendants().filter(|node| {
                node.has_tag_name((ODT_DRAWING_NS, "frame"))
                    && nearest_paragraph(OfficeFormat::Odt, *node) == Some(child)
            }) {
                if let Some(text_box) = frame
                    .children()
                    .find(|node| node.has_tag_name((ODT_DRAWING_NS, "text-box")))
                {
                    let mut nested = Vec::new();
                    odt_blocks(text_box, index, &mut nested)?;
                    blocks.push(OfficeBlock::Container {
                        role: "textBox",
                        owner: Some(paragraph_index(index, child)?),
                        blocks: nested,
                    });
                }
            }
        } else if child.has_tag_name((TABLE_NS, "table")) {
            blocks.push(odt_table(child, index)?);
        } else if child.has_tag_name((TEXT_NS, "section")) {
            let mut nested = Vec::new();
            odt_blocks(child, index, &mut nested)?;
            blocks.push(OfficeBlock::Container {
                role: "section",
                owner: None,
                blocks: nested,
            });
        } else if child.has_tag_name((TEXT_NS, "list")) {
            let mut nested = Vec::new();
            for item in child
                .children()
                .filter(|node| node.has_tag_name((TEXT_NS, "list-item")))
            {
                let mut item_blocks = Vec::new();
                odt_blocks(item, index, &mut item_blocks)?;
                nested.push(OfficeBlock::Container {
                    role: "listItem",
                    owner: None,
                    blocks: item_blocks,
                });
            }
            blocks.push(OfficeBlock::Container {
                role: "list",
                owner: None,
                blocks: nested,
            });
        }
    }
    Ok(())
}

fn odt_table(table: Node<'_, '_>, index: &BTreeMap<usize, usize>) -> OfficeResult<OfficeBlock> {
    let mut rows = Vec::new();
    for row in table.descendants().filter(|node| {
        node.has_tag_name((TABLE_NS, "table-row"))
            && node
                .ancestors()
                .find(|ancestor| ancestor.has_tag_name((TABLE_NS, "table")))
                == Some(table)
    }) {
        let mut cells = Vec::new();
        for cell in row.children().filter(|node| {
            node.has_tag_name((TABLE_NS, "table-cell"))
                || node.has_tag_name((TABLE_NS, "covered-table-cell"))
        }) {
            let mut blocks = Vec::new();
            odt_blocks(cell, index, &mut blocks)?;
            cells.push(OfficeCell {
                col_span: span_value(cell.attribute((TABLE_NS, "number-columns-spanned"))),
                row_span: span_value(cell.attribute((TABLE_NS, "number-rows-spanned"))),
                covered: cell.has_tag_name((TABLE_NS, "covered-table-cell")),
                repeat_columns: span_value(cell.attribute((TABLE_NS, "number-columns-repeated"))),
                blocks,
            });
        }
        rows.push(OfficeRow {
            cells,
            repeat_rows: span_value(row.attribute((TABLE_NS, "number-rows-repeated"))),
        });
    }
    Ok(OfficeBlock::Table { rows })
}
