use super::{
    Cell, CellAddress, CellValue, ComputedValue, OfficeBlock, OfficeError, OfficeFormat,
    OfficeInline, OfficeParagraph, OfficeSelection, OfficeSelectionEdit, OfficeSelectionPoint,
    OfficeSessionDocument, OfficeSessionFormat, OfficeSessions, ParagraphKind, Spreadsheet,
    SpreadsheetError,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::path::Path;
use std::sync::{Arc, Mutex};

pub type BridgeResult<T> = Result<T, String>;

#[derive(Default)]
pub struct OfficeBridge {
    registry: Mutex<Registry>,
}

#[derive(Default)]
struct Registry {
    next_id: i64,
    documents: BTreeMap<i64, Arc<Mutex<OpenedDocument>>>,
}

// Each JNI document owns its existing domain session manager and its own lock.
// The registry lock is never held while parsing, editing, querying or saving.
struct OpenedDocument {
    sessions: OfficeSessions,
    id: u64,
    handle: i64,
}

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "snake_case")]
enum Command {
    ReplaceRunText {
        paragraph: usize,
        run: usize,
        text: String,
    },
    ReplaceTextRange {
        paragraph: usize,
        start_utf16: usize,
        end_utf16: usize,
        text: String,
    },
    ReplaceSelection {
        selection: SelectionInput,
        text: String,
        style: Option<super::TextStylePatch>,
    },
    InsertLineBreak {
        selection: SelectionInput,
    },
    ApplyTextStyle {
        paragraph: usize,
        start_utf16: usize,
        end_utf16: usize,
        style: super::TextStylePatch,
    },
    ApplySelectionStyle {
        selection: SelectionInput,
        style: super::TextStylePatch,
    },
    AppendParagraph {
        text: String,
    },
    InsertParagraphBefore {
        paragraph: usize,
        text: String,
    },
    RemoveParagraph {
        paragraph: usize,
    },
    InsertTable {
        paragraph: usize,
        rows: usize,
        columns: usize,
    },
    AppendTableRow {
        paragraph: usize,
    },
    AppendTableColumn {
        paragraph: usize,
    },
    RemoveTable {
        paragraph: usize,
    },
    InsertImage {
        selection: SelectionInput,
        path: String,
        mime: String,
        width_pt: f64,
        height_pt: f64,
    },
    SetImageSize {
        paragraph: usize,
        offset_utf16: usize,
        width_pt: f64,
        height_pt: f64,
    },
    ExportMedia {
        resource: String,
        path: String,
    },
    SetCell {
        sheet: String,
        reference: String,
        value: InputCell,
    },
    SetCellInput {
        sheet: String,
        reference: String,
        text: String,
    },
    PasteCells {
        sheet: String,
        reference: String,
        text: String,
    },
    ClearCells {
        sheet: String,
        start: String,
        end: String,
    },
    FormatCells {
        sheet: String,
        start: String,
        end: String,
        style: super::spreadsheet::style_edit::StylePatch,
    },
    SetSheetDimensions {
        sheet: String,
        #[serde(default)]
        rows: Vec<super::spreadsheet::dimensions::DimensionPatch>,
        #[serde(default)]
        columns: Vec<super::spreadsheet::dimensions::DimensionPatch>,
    },
    AddSheet {
        name: String,
    },
    RenameSheet {
        sheet: String,
        name: String,
    },
    Undo,
    Redo,
    Save,
    SaveTo {
        path: String,
    },
    SnapshotTo {
        path: String,
    },
    MarkSaved {
        revision: u64,
    },
}

#[derive(Deserialize)]
struct SelectionInput {
    anchor: SelectionPointInput,
    head: SelectionPointInput,
}

#[derive(Deserialize)]
struct SelectionPointInput {
    paragraph: usize,
    offset_utf16: usize,
}

impl From<SelectionInput> for OfficeSelection {
    fn from(value: SelectionInput) -> Self {
        Self {
            anchor: OfficeSelectionPoint {
                paragraph: value.anchor.paragraph,
                offset_utf16: value.anchor.offset_utf16,
            },
            head: OfficeSelectionPoint {
                paragraph: value.head.paragraph,
                offset_utf16: value.head.offset_utf16,
            },
        }
    }
}

#[derive(Deserialize)]
#[serde(tag = "kind", content = "value", rename_all = "snake_case")]
enum InputCell {
    Blank,
    Text(String),
    Number(f64),
    Boolean(bool),
    Formula(String),
}

#[derive(Deserialize)]
#[serde(tag = "query", rename_all = "snake_case")]
enum Query {
    Info,
    Paragraphs {
        offset: usize,
        limit: usize,
    },
    ParagraphText {
        paragraph: usize,
    },
    Structure,
    Sheets,
    SheetDimensions {
        sheet: String,
    },
    ViewportCells {
        sheet: String,
        rows: Vec<super::spreadsheet::dimensions::IndexRange>,
        columns: Vec<super::spreadsheet::dimensions::IndexRange>,
    },
    DimensionContent {
        sheet: String,
        axis: super::spreadsheet::dimensions::Axis,
        start: u32,
        end: u32,
        after: Option<super::spreadsheet::dimensions::Cursor>,
        limit: Option<usize>,
    },
    ClipboardRange {
        sheet: String,
        start: String,
        end: String,
    },
    ComputedCells {
        sheet: String,
        start: String,
        end: String,
    },
    Cells {
        sheet: String,
        start: String,
        end: String,
    },
    Evaluate {
        sheet: String,
        reference: String,
    },
}

impl OfficeBridge {
    pub fn create_text(&self, format: &str) -> BridgeResult<i64> {
        let format = match format {
            "docx" => OfficeFormat::Docx,
            "odt" => OfficeFormat::Odt,
            _ => return Err(format!("unsupported text format: {format}")),
        };
        let mut sessions = OfficeSessions::default();
        let id = sessions
            .create_text(format)
            .map_err(|error| error.to_string())?;
        self.insert(sessions, id)
    }

    pub fn create_workbook(&self, path: &str, sheet: &str) -> BridgeResult<i64> {
        let mut sessions = OfficeSessions::default();
        let id = sessions
            .create_workbook(path, sheet)
            .map_err(|error| error.to_string())?;
        self.insert(sessions, id)
    }

    pub fn open(&self, path: &str) -> BridgeResult<i64> {
        let mut sessions = OfficeSessions::default();
        let id = sessions.open(path).map_err(|error| error.to_string())?;
        self.insert(sessions, id)
    }

    fn insert(&self, sessions: OfficeSessions, id: u64) -> BridgeResult<i64> {
        let mut registry = self.registry.lock().map_err(|error| error.to_string())?;
        registry.next_id += 1;
        let handle = registry.next_id;
        registry.documents.insert(
            handle,
            Arc::new(Mutex::new(OpenedDocument {
                sessions,
                id,
                handle,
            })),
        );
        Ok(handle)
    }

    fn document(&self, id: i64) -> BridgeResult<Arc<Mutex<OpenedDocument>>> {
        self.registry
            .lock()
            .map_err(|error| error.to_string())?
            .documents
            .get(&id)
            .cloned()
            .ok_or_else(|| format!("office document {id} is closed or unknown"))
    }

    pub fn close(&self, id: i64) -> BridgeResult<()> {
        let removed = {
            self.registry
                .lock()
                .map_err(|error| error.to_string())?
                .documents
                .remove(&id)
                .ok_or_else(|| format!("office document {id} is closed or unknown"))?
        };
        drop(removed);
        Ok(())
    }

    /// Mutation replies contain metadata only; clients query visible content separately.
    pub fn execute(&self, id: i64, request: &str) -> BridgeResult<String> {
        let command: Command = serde_json::from_str(request).map_err(|error| error.to_string())?;
        let document = self.document(id)?;
        let mut document = document.lock().map_err(|error| error.to_string())?;
        Ok(document.execute(command)?.to_string())
    }

    pub fn query(&self, id: i64, request: &str) -> BridgeResult<String> {
        let query: Query = serde_json::from_str(request).map_err(|error| error.to_string())?;
        let document = self.document(id)?;
        let document = document.lock().map_err(|error| error.to_string())?;
        Ok(document.query(id, query)?.to_string())
    }
}

impl OpenedDocument {
    fn info(&self, handle: i64) -> BridgeResult<Value> {
        let info = self
            .sessions
            .info(self.id)
            .map_err(|error| error.to_string())?;
        let format = match info.format {
            OfficeSessionFormat::Docx => "docx",
            OfficeSessionFormat::Odt => "odt",
            OfficeSessionFormat::Xlsx => "xlsx",
        };
        let mut result = json!({"id":handle,"format":format,"dirty":info.dirty,"path":info.path,
            "canUndo":info.can_undo,"canRedo":info.can_redo,"revision":info.revision});
        if format == "xlsx" {
            result["caps"] = json!({"open":true,"save":true,"setCell":true,"computedCells":true,
                "setCellInput":true,"paste":true,"clearCells":true,"clipboardRange":true,"addSheet":true,"renameSheet":true,"formatCells":true,
                "undoRedo":true,"resolveStyle":false,"date":false,"errorValue":false,
                "merge":false,"dimensions":true,"columnWidth":true});
        }
        Ok(result)
    }

    fn execute(&mut self, command: Command) -> BridgeResult<Value> {
        match command {
            Command::ReplaceRunText {
                paragraph,
                run,
                text,
            } => {
                self.sessions
                    .replace_run_text(self.id, paragraph, run, text)
                    .map_err(|error| error.to_string())?;
                self.changed_now()
            }
            Command::ReplaceTextRange {
                paragraph,
                start_utf16,
                end_utf16,
                text,
            } => {
                self.sessions
                    .replace_text_range(self.id, paragraph, start_utf16, end_utf16, &text)
                    .map_err(|error| error.to_string())?;
                self.changed_now()
            }
            Command::ReplaceSelection {
                selection,
                text,
                style,
            } => {
                let edit = self
                    .sessions
                    .replace_selection(self.id, &selection.into(), &text, style.as_ref())
                    .map_err(|error| error.to_string())?;
                self.edit_info(edit)
            }
            Command::InsertLineBreak { selection } => {
                let edit = self
                    .sessions
                    .insert_line_break(self.id, &selection.into())
                    .map_err(|error| error.to_string())?;
                self.edit_info(edit)
            }
            Command::AppendParagraph { text } => {
                self.sessions
                    .append_paragraph(self.id, &text)
                    .map_err(|error| error.to_string())?;
                self.changed_now()
            }
            Command::ApplyTextStyle {
                paragraph,
                start_utf16,
                end_utf16,
                style,
            } => self
                .sessions
                .apply_text_style(self.id, paragraph, start_utf16, end_utf16, &style)
                .map_err(|error| error.to_string())
                .and_then(|()| self.changed_now()),
            Command::ApplySelectionStyle { selection, style } => {
                let edit = self
                    .sessions
                    .apply_selection_style(self.id, &selection.into(), &style)
                    .map_err(|error| error.to_string())?;
                self.edit_info(edit)
            }
            Command::InsertParagraphBefore { paragraph, text } => self
                .sessions
                .insert_paragraph_before(self.id, paragraph, &text)
                .map_err(|error| error.to_string())
                .and_then(|()| self.changed_now()),
            Command::RemoveParagraph { paragraph } => {
                self.sessions
                    .remove_paragraph(self.id, paragraph)
                    .map_err(|error| error.to_string())?;
                self.changed_now()
            }
            Command::InsertTable {
                paragraph,
                rows,
                columns,
            } => {
                let edit = self
                    .sessions
                    .insert_table(self.id, paragraph, rows, columns)
                    .map_err(|error| error.to_string())?;
                self.edit_info(edit)
            }
            Command::AppendTableRow { paragraph } => {
                let edit = self
                    .sessions
                    .append_table_row(self.id, paragraph)
                    .map_err(|error| error.to_string())?;
                self.edit_info(edit)
            }
            Command::AppendTableColumn { paragraph } => {
                let edit = self
                    .sessions
                    .append_table_column(self.id, paragraph)
                    .map_err(|error| error.to_string())?;
                self.edit_info(edit)
            }
            Command::RemoveTable { paragraph } => {
                let edit = self
                    .sessions
                    .remove_table(self.id, paragraph)
                    .map_err(|error| error.to_string())?;
                self.edit_info(edit)
            }
            Command::InsertImage {
                selection,
                path,
                mime,
                width_pt,
                height_pt,
            } => {
                let (edit, resource) = self
                    .sessions
                    .insert_image(
                        self.id,
                        &selection.into(),
                        &path,
                        &mime,
                        width_pt,
                        height_pt,
                    )
                    .map_err(|error| error.to_string())?;
                let mut info = self.edit_info(edit)?;
                let object = info
                    .as_object_mut()
                    .ok_or_else(|| "office info is not an object".to_owned())?;
                object.insert("resource".into(), json!(resource));
                object.insert("mime".into(), json!(mime));
                Ok(info)
            }
            Command::SetImageSize {
                paragraph,
                offset_utf16,
                width_pt,
                height_pt,
            } => {
                let edit = self
                    .sessions
                    .set_image_size(self.id, paragraph, offset_utf16, width_pt, height_pt)
                    .map_err(|error| error.to_string())?;
                self.edit_info(edit)
            }
            Command::ExportMedia { resource, path } => {
                let export = self
                    .sessions
                    .export_media(self.id, &resource, Path::new(&path))
                    .map_err(|error| error.to_string())?;
                let mut info = self.changed(false)?;
                let object = info
                    .as_object_mut()
                    .ok_or_else(|| "office info is not an object".to_owned())?;
                object.insert("ok".into(), json!(true));
                object.insert("resource".into(), json!(export.resource));
                object.insert("mime".into(), json!(export.mime));
                object.insert("bytes".into(), json!(export.bytes));
                Ok(info)
            }
            Command::SetCell {
                sheet,
                reference,
                value,
            } => {
                let value = match value {
                    InputCell::Blank => CellValue::Blank,
                    InputCell::Text(value) => CellValue::Text(value),
                    InputCell::Number(value) => CellValue::Number(value),
                    InputCell::Boolean(value) => CellValue::Boolean(value),
                    InputCell::Formula(value) => CellValue::Formula(value),
                };
                self.sessions
                    .set_cell(self.id, &sheet, &reference, value)
                    .map_err(|error| error.to_string())?;
                self.changed(false)
            }
            Command::SetCellInput {
                sheet,
                reference,
                text,
            } => {
                let address = CellAddress::parse(&reference).map_err(|e| e.to_string())?;
                let unchanged_literal = match self.sessions.document(self.id).map_err(|e| e.to_string())? {
                    OfficeSessionDocument::Workbook(book) => book.sheets().iter().find(|item| item.part_name() == sheet)
                        .and_then(|item| item.cell(&reference).ok())
                        .is_some_and(|cell| matches!(cell.value(), CellValue::Date(value) | CellValue::Error(value) if value == &text)),
                    _ => false,
                };
                if !unchanged_literal {
                    let value = parse_cell_input(&text)?;
                    self.sessions
                        .set_cells(self.id, &sheet, vec![(address, value)])
                        .map_err(|e| e.to_string())?;
                }
                let mut result = self.changed(false)?;
                result["address"] = json!(address.to_string());
                Ok(result)
            }
            Command::PasteCells {
                sheet,
                reference,
                text,
            } => {
                let start = CellAddress::parse(&reference).map_err(|e| e.to_string())?;
                let rows = parse_tsv(&text)?;
                let mut values = Vec::new();
                let mut last_row = start.row();
                let mut last_column = start.column();
                for (row, fields) in rows.into_iter().enumerate() {
                    for (column, field) in fields.into_iter().enumerate() {
                        let r = start
                            .row()
                            .checked_add(u32::try_from(row).map_err(|e| e.to_string())?)
                            .ok_or("row overflow")?;
                        let c = start
                            .column()
                            .checked_add(u32::try_from(column).map_err(|e| e.to_string())?)
                            .ok_or("column overflow")?;
                        let address = CellAddress::new(r, c).map_err(|e| e.to_string())?;
                        values.push((address, parse_cell_input(&field)?));
                        if values.len() > 1_000_000 {
                            return Err("range exceeds the supported limit".into());
                        }
                        last_row = last_row.max(r);
                        last_column = last_column.max(c);
                    }
                }
                let count = values.len();
                self.sessions
                    .set_cells(self.id, &sheet, values)
                    .map_err(|e| e.to_string())?;
                let mut result = self.changed(false)?;
                result["cellsWritten"] = json!(count);
                result["start"] = json!(start.to_string());
                result["end"] = json!(CellAddress::new(last_row, last_column)
                    .map_err(|e| e.to_string())?
                    .to_string());
                Ok(result)
            }
            Command::ClearCells { sheet, start, end } => {
                let count = self
                    .sessions
                    .clear_cells(self.id, &sheet, &start, &end)
                    .map_err(|e| e.to_string())?;
                let mut result = self.changed(false)?;
                result["cleared"] = json!(count);
                Ok(result)
            }
            Command::SetSheetDimensions {
                sheet,
                rows,
                columns,
            } => {
                let changed = self
                    .sessions
                    .set_sheet_dimensions(self.id, &sheet, &rows, &columns)
                    .map_err(|e| e.to_string())?;
                let mut result = self.changed(false)?;
                result["changed"] = json!(changed);
                Ok(result)
            }
            Command::FormatCells {
                sheet,
                start,
                end,
                style,
            } => {
                let count = self
                    .sessions
                    .format_cells(self.id, &sheet, &start, &end, &style)
                    .map_err(|e| e.to_string())?;
                let mut result = self.changed(false)?;
                result["styled"] = json!(count);
                Ok(result)
            }
            Command::AddSheet { name } => {
                let part = self
                    .sessions
                    .add_sheet(self.id, &name)
                    .map_err(|e| e.to_string())?;
                self.sheet_result(Some(&part))
            }
            Command::RenameSheet { sheet, name } => {
                self.sessions
                    .rename_sheet(self.id, &sheet, &name)
                    .map_err(|e| e.to_string())?;
                self.sheet_result(None)
            }
            Command::Undo => {
                let sheet = self
                    .sessions
                    .sheet_history(self.id, false)
                    .map_err(|e| e.to_string())?;
                let undone = self
                    .sessions
                    .undo(self.id)
                    .map_err(|error| error.to_string())?;
                if undone && sheet.is_some() {
                    self.sheet_result(None)
                } else {
                    self.changed(undone && self.structural())
                }
            }
            Command::Redo => {
                let sheet = self
                    .sessions
                    .sheet_history(self.id, true)
                    .map_err(|e| e.to_string())?;
                let redone = self
                    .sessions
                    .redo(self.id)
                    .map_err(|error| error.to_string())?;
                if redone {
                    if let Some(active) = sheet {
                        return self.sheet_result(active.as_deref());
                    }
                }
                self.changed(redone && self.structural())
            }
            Command::Save => {
                self.sessions
                    .save(self.id)
                    .map_err(|error| error.to_string())?;
                self.changed(false)
            }
            Command::SaveTo { path } => {
                self.sessions
                    .save_to(self.id, path)
                    .map_err(|error| error.to_string())?;
                self.changed(false)
            }
            Command::SnapshotTo { path } => {
                self.sessions
                    .snapshot_to(self.id, path)
                    .map_err(|error| error.to_string())?;
                self.changed(false)
            }
            Command::MarkSaved { revision } => {
                self.sessions
                    .mark_saved(self.id, revision)
                    .map_err(|error| error.to_string())?;
                self.changed(false)
            }
        }
    }

    fn edit_info(&self, edit: OfficeSelectionEdit) -> BridgeResult<Value> {
        let mut info = self.info(self.handle)?;
        let object = info
            .as_object_mut()
            .ok_or_else(|| "office info is not an object".to_owned())?;
        object.insert("selection".into(), selection_json(&edit.selection));
        object.insert(
            "change".into(),
            json!({
                "structural": self.structural(),
                "startParagraph": edit.change.start_paragraph,
                "removedParagraphs": edit.change.removed_paragraphs,
                "insertedParagraphs": edit.change.inserted_paragraphs,
            }),
        );
        Ok(info)
    }

    /// Whether the last edit rebuilt the block tree.
    fn structural(&self) -> bool {
        match self.sessions.document(self.id) {
            Ok(OfficeSessionDocument::Text(document)) => document.structural(),
            _ => false,
        }
    }

    fn changed(&self, structural: bool) -> BridgeResult<Value> {
        let mut info = self.info(self.handle)?;
        let object = info
            .as_object_mut()
            .ok_or_else(|| "office info is not an object".to_owned())?;
        object.insert("change".into(), json!({"structural": structural}));
        Ok(info)
    }

    fn changed_now(&self) -> BridgeResult<Value> {
        self.changed(self.structural())
    }

    fn sheet_result(&self, active: Option<&str>) -> BridgeResult<Value> {
        let mut info = self.changed(false)?;
        info["sheets"] = self.query(self.handle, Query::Sheets)?["sheets"].clone();
        if let Some(part) = active {
            info["activeSheetId"] = json!(part);
        }
        Ok(info)
    }

    fn query(&self, handle: i64, query: Query) -> BridgeResult<Value> {
        if let Query::Info = query {
            return self.info(handle);
        }
        let document = self
            .sessions
            .document(self.id)
            .map_err(|error| error.to_string())?;
        match (query, document) {
            (Query::Paragraphs { offset, limit }, OfficeSessionDocument::Text(document)) => {
                let paragraphs: Vec<_> = document.paragraphs().iter().skip(offset).take(limit).map(|paragraph| {
                    let kind = match paragraph.kind() { ParagraphKind::Paragraph => "paragraph", ParagraphKind::Heading => "heading" };
                    let runs: Vec<_> = paragraph.runs().iter().map(|run| json!({"text":run.text(),"style":run.style_name(),"formattingXml":run.formatting_xml(),"computedStyle":run.computed_style()})).collect();
                    let (utf16_length,inlines)=inline_json(paragraph);
                    json!({"kind":kind,"style":paragraph.style_name(),"formattingXml":paragraph.formatting_xml(),"computedStyle":paragraph.computed_style(),"runs":runs,"inlines":inlines,"utf16Length":utf16_length})
                }).collect();
                Ok(
                    json!({"offset":offset,"total":document.paragraphs().len(),"revision":document.revision(),"paragraphs":paragraphs}),
                )
            }
            (Query::ParagraphText { paragraph }, OfficeSessionDocument::Text(document)) => {
                let content = document
                    .paragraphs()
                    .get(paragraph)
                    .ok_or(OfficeError::ParagraphIndex(paragraph))
                    .map_err(|error| error.to_string())?;
                Ok(
                    json!({"paragraph":paragraph,"revision":document.revision(),"text":content.plain_text(),"utf16Length":content.utf16_len()}),
                )
            }
            (Query::Structure, OfficeSessionDocument::Text(document)) => Ok(json!({
                "revision": document.revision(),
                "blocks": blocks_json(document.structure().blocks()),
            })),
            (Query::Sheets, OfficeSessionDocument::Workbook(book)) => {
                Ok(json!({"sheets":book.sheets().iter().map(|sheet| {
                    let bounds = sheet.cells().map(|(address, _)| address).fold(None::<(u32, u32, u32, u32)>, |bounds, address| {
                        Some(match bounds {
                            None => (address.row(), address.column(), address.row(), address.column()),
                            Some((r1, c1, r2, c2)) => (r1.min(address.row()), c1.min(address.column()), r2.max(address.row()), c2.max(address.column())),
                        })
                    });
                    let used = bounds.map(|(r1, c1, r2, c2)| json!({
                        "start":CellAddress::new(r1, c1).unwrap().to_string(),
                        "end":CellAddress::new(r2, c2).unwrap().to_string()}));
                    json!({"id":sheet.part_name(),"name":sheet.name(),"rowCount":1048576,
                        "columnCount":16384,"usedRange":used})
                }).collect::<Vec<_>>()}))
            }
            (Query::SheetDimensions { sheet }, OfficeSessionDocument::Workbook(book)) => {
                let revision = self
                    .sessions
                    .info(self.id)
                    .map_err(|e| e.to_string())?
                    .revision;
                book.dimensions_json(&sheet, revision)
                    .map_err(|e| e.to_string())
            }
            (
                Query::ViewportCells {
                    sheet,
                    rows,
                    columns,
                },
                OfficeSessionDocument::Workbook(book),
            ) => {
                let revision = self
                    .sessions
                    .info(self.id)
                    .map_err(|e| e.to_string())?
                    .revision;
                let cells = super::spreadsheet::dimensions::viewport(book, &sheet, &rows, &columns)
                    .map_err(|e| e.to_string())?;
                Ok(
                    json!({"revision":revision,"sheet":sheet,"cells":cells.into_iter().map(|cell| computed_json(book,cell)).collect::<Vec<_>>()}),
                )
            }
            (
                Query::DimensionContent {
                    sheet,
                    axis,
                    start,
                    end,
                    after,
                    limit,
                },
                OfficeSessionDocument::Workbook(book),
            ) => {
                let revision = self
                    .sessions
                    .info(self.id)
                    .map_err(|e| e.to_string())?
                    .revision;
                let (cells, next) = super::spreadsheet::dimensions::content(
                    book,
                    &sheet,
                    &axis,
                    start,
                    end,
                    after.as_ref(),
                    limit.unwrap_or(512),
                )
                .map_err(|e| e.to_string())?;
                let next = next.map(|(row, column)| json!({"row":row,"column":column}));
                Ok(
                    json!({"revision":revision,"sheet":sheet,"cells":cells.into_iter().map(|cell| computed_json(book,cell)).collect::<Vec<_>>(),"next":next}),
                )
            }
            (
                Query::ClipboardRange { sheet, start, end },
                OfficeSessionDocument::Workbook(book),
            ) => {
                let first = CellAddress::parse(&start).map_err(|e| e.to_string())?;
                let last = CellAddress::parse(&end).map_err(|e| e.to_string())?;
                if first.row() > last.row() || first.column() > last.column() {
                    return Err("invalid range".into());
                }
                let count = u64::from(last.row() - first.row() + 1)
                    * u64::from(last.column() - first.column() + 1);
                if count > 1_000_000 {
                    return Err("range exceeds the supported limit".into());
                }
                let cells = book
                    .computed_cells(&sheet, &start, &end)
                    .map_err(|e| e.to_string())?;
                let displays: BTreeMap<_, _> = cells
                    .into_iter()
                    .map(|(address, cell, value)| (address, display_result(book, cell, value).0))
                    .collect();
                let mut rows = Vec::new();
                for row in first.row()..=last.row() {
                    let mut fields = Vec::new();
                    for column in first.column()..=last.column() {
                        let address = CellAddress::new(row, column).map_err(|e| e.to_string())?;
                        fields.push(quote_tsv(
                            displays.get(&address).map(String::as_str).unwrap_or(""),
                        ));
                    }
                    rows.push(fields.join("\t"));
                }
                let revision = self
                    .sessions
                    .info(self.id)
                    .map_err(|e| e.to_string())?
                    .revision;
                Ok(json!({"revision":revision,"text":rows.join("\n")}))
            }
            (Query::ComputedCells { sheet, start, end }, OfficeSessionDocument::Workbook(book)) => {
                let revision = self
                    .sessions
                    .info(self.id)
                    .map_err(|error| error.to_string())?
                    .revision;
                let cells: Vec<_> = book
                    .computed_cells(&sheet, &start, &end)
                    .map_err(|error| error.to_string())?
                    .into_iter()
                    .map(|cell| computed_json(book, cell))
                    .collect();
                Ok(json!({"sheet":sheet,"start":start,"end":end,"revision":revision,"cells":cells}))
            }
            (Query::Cells { sheet, start, end }, OfficeSessionDocument::Workbook(book)) => {
                let worksheet = book
                    .sheet(&sheet)
                    .ok_or_else(|| format!("unknown worksheet: {sheet}"))?;
                let cells: Vec<_> = worksheet.cells_in_range(&start, &end).map_err(|error| error.to_string())?.map(|(address, cell)| {
                    let value = match cell.value() {
                        CellValue::Blank => json!({"kind":"blank"}),
                        CellValue::Text(value) => json!({"kind":"text","value":value}),
                        CellValue::Number(value) => json!({"kind":"number","value":value}),
                        CellValue::Boolean(value) => json!({"kind":"boolean","value":value}),
                        CellValue::Formula(value) => json!({"kind":"formula","value":value}),
                        CellValue::Date(value) => json!({"kind":"date","value":value}),
                        CellValue::Error(value) => json!({"kind":"error","value":value}),
                    };
                    json!({"address":address.to_string(),"row":address.row(),"column":address.column(),"style":cell.style_index(),"value":value})
                }).collect();
                Ok(json!({"sheet":sheet,"start":start,"end":end,"cells":cells}))
            }
            (Query::Evaluate { sheet, reference }, OfficeSessionDocument::Workbook(_)) => {
                let value = self
                    .sessions
                    .evaluate_cell(self.id, &sheet, &reference)
                    .map_err(|error| error.to_string())?;
                Ok(match value {
                    ComputedValue::Blank => json!({"kind":"blank"}),
                    ComputedValue::Text(value) => json!({"kind":"text","value":value}),
                    ComputedValue::Number(value) => json!({"kind":"number","value":value}),
                    ComputedValue::Boolean(value) => json!({"kind":"boolean","value":value}),
                    ComputedValue::Date(value) => json!({"kind":"date","value":value}),
                })
            }
            _ => Err("query does not apply to this document format".into()),
        }
    }
}

fn parse_cell_input(text: &str) -> BridgeResult<CellValue> {
    if let Some(value) = text.strip_prefix('\'') {
        return Ok(CellValue::Text(value.to_owned()));
    }
    if text.is_empty() {
        return Ok(CellValue::Blank);
    }
    let trimmed = text.trim();
    if let Some(formula) = trimmed.strip_prefix('=') {
        let formula = formula.trim();
        if formula.is_empty() {
            return Err("formula cannot be empty".into());
        }
        return Ok(CellValue::Formula(formula.to_owned()));
    }
    if trimmed.eq_ignore_ascii_case("true") {
        return Ok(CellValue::Boolean(true));
    }
    if trimmed.eq_ignore_ascii_case("false") {
        return Ok(CellValue::Boolean(false));
    }
    if let Ok(number) = trimmed.parse::<f64>() {
        if !number.is_finite() {
            return Err("number is not finite".into());
        }
        return Ok(CellValue::Number(number));
    }
    Ok(CellValue::Text(text.to_owned()))
}

fn computed_json(
    book: &Spreadsheet,
    (address, cell, result): super::spreadsheet::ComputedCell<'_>,
) -> Value {
    let edit = cell_edit_text(cell.value());
    let (display, error, align) = display_result(book, cell, result);
    let style = book.cell_style(cell.style_index());
    json!({"address":address.to_string(),"row":address.row(),"column":address.column(),"display":display,"editText":edit,"styleIndex":cell.style_index(),"error":error,
        "style":{"fontFamily":style.font_family,"fontSizePt":style.font_size_pt,"bold":style.bold,"italic":style.italic,"underline":style.underline,"align":align,"color":style.color,"fill":style.fill,"numberFormat":style.number_format}})
}

fn cell_edit_text(value: &CellValue) -> String {
    match value {
        CellValue::Blank => String::new(),
        CellValue::Text(text) => {
            if !matches!(parse_cell_input(text), Ok(CellValue::Text(ref parsed)) if parsed == text)
            {
                format!("'{text}")
            } else {
                text.clone()
            }
        }
        CellValue::Date(value) | CellValue::Error(value) => value.clone(),
        CellValue::Number(value) => value.to_string(),
        CellValue::Boolean(value) => if *value { "TRUE" } else { "FALSE" }.to_owned(),
        CellValue::Formula(value) => format!("={}", value.trim_start_matches('=')),
    }
}

fn display_result(
    book: &Spreadsheet,
    cell: &Cell,
    result: Result<ComputedValue, SpreadsheetError>,
) -> (String, Option<Value>, String) {
    let style = book.cell_style(cell.style_index());
    let (display, error, general_align) = match result {
        Ok(value) => {
            let align = match &value {
                ComputedValue::Number(_) | ComputedValue::Date(_) => "right",
                ComputedValue::Boolean(_) => "center",
                ComputedValue::Text(_) | ComputedValue::Blank => "left",
            };
            (book.display_value(&value, cell.style_index()), None, align)
        }
        Err(error) => {
            let code = match &error {
                SpreadsheetError::DivisionByZero | SpreadsheetError::NoNumericValues => "#DIV/0!",
                SpreadsheetError::UnknownSheet(_) | SpreadsheetError::InvalidCellReference(_) => {
                    "#REF!"
                }
                SpreadsheetError::UnsupportedFunction(_) => "#NAME?",
                SpreadsheetError::NonFiniteNumber => "#NUM!",
                SpreadsheetError::CellError(code) => code.as_str(),
                _ => "#VALUE!",
            };
            (
                code.to_owned(),
                Some(json!({"code":code,"message":error.to_string()})),
                "center",
            )
        }
    };
    let align = if style.align.eq_ignore_ascii_case("general") {
        general_align
    } else {
        &style.align
    };
    (display, error, align.to_owned())
}

fn quote_tsv(value: &str) -> String {
    if value.contains(['\t', '\r', '\n', '"']) {
        format!("\"{}\"", value.replace('"', "\"\""))
    } else {
        value.to_owned()
    }
}

fn parse_tsv(text: &str) -> BridgeResult<Vec<Vec<String>>> {
    let mut rows = Vec::new();
    let mut row = Vec::new();
    let mut field = String::new();
    let mut chars = text.chars().peekable();
    let mut quoted = false;
    let mut closed = false;
    while let Some(ch) = chars.next() {
        if quoted {
            if ch == '"' {
                if chars.peek() == Some(&'"') {
                    chars.next();
                    field.push('"');
                } else {
                    quoted = false;
                    closed = true;
                }
            } else {
                field.push(ch);
            }
        } else {
            match ch {
                '"' if field.is_empty() && !closed => quoted = true,
                '\t' => {
                    row.push(std::mem::take(&mut field));
                    closed = false;
                }
                '\r' | '\n' => {
                    if ch == '\r' && chars.peek() == Some(&'\n') {
                        chars.next();
                    }
                    row.push(std::mem::take(&mut field));
                    rows.push(std::mem::take(&mut row));
                    closed = false;
                }
                _ if closed || ch == '"' => return Err("invalid quoted TSV field".into()),
                _ => field.push(ch),
            }
        }
    }
    if quoted {
        return Err("unterminated quoted TSV field".into());
    }
    if !row.is_empty() || !field.is_empty() || closed || rows.is_empty() {
        row.push(field);
        rows.push(row);
    }
    Ok(rows)
}

fn selection_json(selection: &OfficeSelection) -> Value {
    json!({
        "anchor": {
            "paragraph": selection.anchor.paragraph,
            "offset_utf16": selection.anchor.offset_utf16,
        },
        "head": {
            "paragraph": selection.head.paragraph,
            "offset_utf16": selection.head.offset_utf16,
        },
        "collapsed": selection.anchor == selection.head,
    })
}

fn inline_json(paragraph: &OfficeParagraph) -> (usize, Vec<Value>) {
    let mut position = 0;
    let inlines=paragraph.inlines().iter().map(|inline| {
        let start=position;
        match inline {
            OfficeInline::Text {run} => {
                position+=paragraph.runs()[*run].text().encode_utf16().count();
                json!({"kind":"text","run":run,"startUtf16":start,"endUtf16":position})
            }
            OfficeInline::Control(control) => {
                position+=control.count();
                json!({"kind":control.kind().as_str(),"count":control.count(),"style":control.style_name(),"formattingXml":control.formatting_xml(),"startUtf16":start,"endUtf16":position})
            }
            OfficeInline::Image { run, image } => {
                let image = &paragraph.images()[*image];
                // One object character: the caret before and after the picture
                // are different offsets.
                position += 1;
                json!({
                    "kind":"image",
                    "run":run,
                    "startUtf16":start,
                    "endUtf16":position,
                    "resource":image.resource(),
                    "mime":image.mime(),
                    "widthPt":image.width_pt(),
                    "heightPt":image.height_pt(),
                    "alt":image.alt(),
                    "external":image.external(),
                    "missing":image.missing(),
                })
            }
        }
    }).collect();
    (position, inlines)
}

fn blocks_json(blocks: &[OfficeBlock]) -> Value {
    Value::Array(blocks.iter().map(block_json).collect())
}

fn block_json(block: &OfficeBlock) -> Value {
    match block {
        OfficeBlock::Paragraph { paragraph } => json!({"kind":"paragraph","paragraph":paragraph}),
        OfficeBlock::Table { rows } => json!({
            "kind": "table",
            "rows": rows.iter().map(|row| {
                let mut value = json!({
                    "cells": row.cells().iter().map(|cell| {
                        let mut cell_json = json!({
                            "colSpan": cell.col_span(),
                            "rowSpan": cell.row_span(),
                            "blocks": blocks_json(cell.blocks()),
                        });
                        if cell.covered() {
                            cell_json["covered"] = json!(true);
                        }
                        if cell.repeat_columns() > 1 {
                            cell_json["repeatColumns"] = json!(cell.repeat_columns());
                        }
                        cell_json
                    }).collect::<Vec<_>>(),
                });
                if row.repeat_rows() > 1 {
                    value["repeatRows"] = json!(row.repeat_rows());
                }
                value
            }).collect::<Vec<_>>(),
        }),
        OfficeBlock::Container {
            role,
            owner,
            blocks,
        } => {
            let mut value = json!({
                "kind": "container",
                "role": role,
                "blocks": blocks_json(blocks),
            });
            if let Some(owner) = owner {
                value["ownerParagraph"] = json!(owner);
            }
            value
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{json, Value};
    use std::fs;
    use std::sync::{mpsc, Arc};
    use std::time::Duration;
    use tempfile::tempdir;

    fn read(bridge: &OfficeBridge, id: i64, request: Value) -> Value {
        serde_json::from_str(&bridge.query(id, &request.to_string()).unwrap()).unwrap()
    }

    #[test]
    fn bridge_paragraph_style_survives_edit_save_and_reopen() {
        use crate::office::{OfficeDocument, OfficeFormat};
        use std::io::{Cursor, Write};
        use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

        for (format, extension, part, content, stylesheet) in [
            (
                OfficeFormat::Docx,
                "docx",
                "word/document.xml",
                r#"<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:pPr><w:pStyle w:val="Body"/><w:jc w:val="center"/><w:keepNext w:val="0"/></w:pPr><w:r><w:t>Original</w:t></w:r></w:p></w:body></w:document>"#,
                r#"<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:style w:type="paragraph" w:styleId="Body"><w:pPr><w:ind w:left="720"/><w:spacing w:after="80" w:line="360"/><w:keepNext/></w:pPr></w:style></w:styles>"#,
            ),
            (
                OfficeFormat::Odt,
                "odt",
                "content.xml",
                r#"<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:text><text:p text:style-name="Body">Original</text:p></office:text></office:body></office:document-content>"#,
                r#"<office:document-styles xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0" xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0"><office:styles><style:style style:name="Body" style:family="paragraph"><style:paragraph-properties fo:text-align="center" fo:margin-left="36pt" fo:margin-bottom="4pt" fo:line-height="150%" fo:keep-with-next="auto"/></style:style></office:styles></office:document-styles>"#,
            ),
        ] {
            let folder = tempdir().unwrap();
            let template = folder.path().join(format!("template.{extension}"));
            let path = folder.path().join(format!("paragraph.{extension}"));
            let saved = folder.path().join(format!("saved.{extension}"));
            OfficeDocument::create(format)
                .unwrap()
                .save_to(&template)
                .unwrap();
            let mut source = ZipArchive::new(Cursor::new(fs::read(template).unwrap())).unwrap();
            let mut output = ZipWriter::new(fs::File::create(&path).unwrap());
            let style_part = if format == OfficeFormat::Docx {
                "word/styles.xml"
            } else {
                "styles.xml"
            };
            for index in 0..source.len() {
                let entry = source.by_index(index).unwrap();
                let replacement = if entry.name() == part {
                    Some(content)
                } else if entry.name() == style_part {
                    Some(stylesheet)
                } else {
                    None
                };
                if let Some(xml) = replacement {
                    output
                        .start_file(entry.name(), SimpleFileOptions::default())
                        .unwrap();
                    output.write_all(xml.as_bytes()).unwrap();
                } else {
                    output.raw_copy_file(entry).unwrap();
                }
            }
            output.finish().unwrap();
            let bridge = OfficeBridge::default();
            let id = bridge.open(path.to_str().unwrap()).unwrap();
            let initial: Value =
                serde_json::from_str(&bridge.execute(id, r#"{"action":"undo"}"#).unwrap()).unwrap();
            assert_eq!(initial["canUndo"], false);
            assert_eq!(initial["canRedo"], false);
            assert_eq!(initial["revision"], 0);
            let query = json!({"query":"paragraphs","offset":0,"limit":1});
            let style = read(&bridge, id, query.clone())["paragraphs"][0]["computedStyle"].clone();
            assert_eq!(style["alignment"], "center", "{extension}");
            assert_eq!(style["indentLeft"], json!({"kind":"points","value":36.0}));
            assert_eq!(style["spaceAfter"], json!({"kind":"points","value":4.0}));
            assert_eq!(style["lineSpacing"], json!({"kind":"multiple","value":1.5}));
            assert_eq!(style["keepWithNext"], false);
            assert_eq!(style["styleName"], "Body");
            assert!(style.get("bidi").is_none());
            bridge
                .execute(
                    id,
                    r#"{"action":"replace_run_text","paragraph":0,"run":0,"text":"猫😀"}"#,
                )
                .unwrap();
            assert_eq!(
                read(&bridge, id, query.clone())["paragraphs"][0]["computedStyle"],
                style
            );
            bridge
                .execute(id, &json!({"action":"save_to","path":saved}).to_string())
                .unwrap();
            let undone: Value =
                serde_json::from_str(&bridge.execute(id, r#"{"action":"undo"}"#).unwrap()).unwrap();
            assert_eq!(undone["dirty"], true);
            assert_eq!(undone["canRedo"], true);
            assert_eq!(
                read(&bridge, id, query.clone())["paragraphs"][0]["runs"][0]["text"],
                "Original"
            );
            assert_eq!(
                read(&bridge, id, query.clone())["paragraphs"][0]["computedStyle"],
                style
            );
            let redone: Value =
                serde_json::from_str(&bridge.execute(id, r#"{"action":"redo"}"#).unwrap()).unwrap();
            assert_eq!(redone["dirty"], false);
            assert_eq!(redone["canUndo"], true);
            assert!(redone["revision"].as_u64().unwrap() > undone["revision"].as_u64().unwrap());
            bridge.close(id).unwrap();
            let reopened = bridge.open(saved.to_str().unwrap()).unwrap();
            let page = read(&bridge, reopened, query);
            assert_eq!(page["paragraphs"][0]["computedStyle"], style);
            assert_eq!(page["paragraphs"][0]["runs"][0]["text"], "猫😀");
        }
    }

    #[test]
    fn bridge_docx_computed_style_query_survives_run_edit() {
        use std::io::Write;
        use zip::{write::SimpleFileOptions, ZipWriter};

        let folder = tempdir().unwrap();
        let path = folder.path().join("computed.docx");
        let mut archive = ZipWriter::new(fs::File::create(&path).unwrap());
        let options = SimpleFileOptions::default();
        for (name, xml) in [
            (
                "[Content_Types].xml",
                r#"<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>"#,
            ),
            (
                "_rels/.rels",
                r#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"#,
            ),
            (
                "word/document.xml",
                r#"<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:pPr><w:pStyle w:val="Body"/></w:pPr><w:r><w:rPr><w:rStyle w:val="Emph"/><w:b w:val="0"/></w:rPr><w:t>Original</w:t></w:r></w:p></w:body></w:document>"#,
            ),
            (
                "word/styles.xml",
                r#"<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:style w:type="paragraph" w:styleId="Body"><w:rPr><w:b/><w:sz w:val="24"/></w:rPr></w:style><w:style w:type="character" w:styleId="Emph"><w:rPr><w:color w:val="FF3300"/></w:rPr></w:style></w:styles>"#,
            ),
            (
                "word/_rels/document.xml.rels",
                r#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>"#,
            ),
        ] {
            archive.start_file(name, options).unwrap();
            archive.write_all(xml.as_bytes()).unwrap();
        }
        archive.finish().unwrap();

        let bridge = OfficeBridge::default();
        let id = bridge.open(path.to_str().unwrap()).unwrap();
        let query = json!({"query":"paragraphs","offset":0,"limit":1});
        let before = read(&bridge, id, query.clone());
        let run = &before["paragraphs"][0]["runs"][0];
        assert_eq!(run["text"], "Original");
        let style = run["computedStyle"].clone();
        assert_eq!(style["bold"], false);
        assert_eq!(style["fontSizePt"], 12.0);
        assert_eq!(style["colorRgb"], 0xFF3300);
        assert_eq!(style["styleName"], "Emph");
        assert!(style.get("italic").is_none());

        bridge
            .execute(
                id,
                r#"{"action":"replace_run_text","paragraph":0,"run":0,"text":"Changed"}"#,
            )
            .unwrap();
        let after = read(&bridge, id, query);
        assert_eq!(after["paragraphs"][0]["runs"][0]["text"], "Changed");
        assert_eq!(after["paragraphs"][0]["runs"][0]["computedStyle"], style);
    }

    #[test]
    fn bridge_workbook_undo_restores_original_cell_markup_after_save() {
        use crate::office::Spreadsheet;
        use std::io::{Read, Write};
        use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

        let folder = tempdir().unwrap();
        let template = folder.path().join("template.xlsx");
        let path = folder.path().join("rich.xlsx");
        Spreadsheet::create(&template, "Sheet1").unwrap();
        {
            let mut source = ZipArchive::new(fs::File::open(template).unwrap()).unwrap();
            let mut output = ZipWriter::new(fs::File::create(&path).unwrap());
            for index in 0..source.len() {
                let entry = source.by_index(index).unwrap();
                if entry.name() == "xl/worksheets/sheet1.xml" {
                    output
                        .start_file(entry.name(), SimpleFileOptions::default())
                        .unwrap();
                    output.write_all(br#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" s="0" cm="2" vm="3"><v>7</v></c></row></sheetData></worksheet>"#).unwrap();
                } else {
                    output.raw_copy_file(entry).unwrap();
                }
            }
            output
                .start_file("custom/vendor.bin", SimpleFileOptions::default())
                .unwrap();
            output.write_all(b"unknown payload").unwrap();
            output.finish().unwrap();
        }
        let bridge = OfficeBridge::default();
        let id = bridge.open(path.to_str().unwrap()).unwrap();
        bridge.execute(id, r#"{"action":"set_cell","sheet":"Sheet1","reference":"A1","value":{"kind":"number","value":9}}"#).unwrap();
        bridge.execute(id, r#"{"action":"save"}"#).unwrap();
        bridge.execute(id, r#"{"action":"undo"}"#).unwrap();
        bridge.execute(id, r#"{"action":"save"}"#).unwrap();
        let mut archive = ZipArchive::new(fs::File::open(&path).unwrap()).unwrap();
        let mut xml = String::new();
        archive
            .by_name("xl/worksheets/sheet1.xml")
            .unwrap()
            .read_to_string(&mut xml)
            .unwrap();
        assert!(xml.contains(r#"cm="2" vm="3""#));
        assert!(xml.contains("<v>7</v>"));
        let mut vendor = Vec::new();
        archive
            .by_name("custom/vendor.bin")
            .unwrap()
            .read_to_end(&mut vendor)
            .unwrap();
        assert_eq!(vendor, b"unknown payload");
        assert!(bridge.execute(id, r#"{"action":"set_cell","sheet":"Missing","reference":"A1","value":{"kind":"number","value":4}}"#).is_err());
        let info = read(&bridge, id, json!({"query":"info"}));
        assert_eq!(info["canRedo"], true);
        assert_eq!(info["dirty"], false);
        bridge.execute(id, r#"{"action":"redo"}"#).unwrap();
        let cells = read(
            &bridge,
            id,
            json!({"query":"cells","sheet":"Sheet1","start":"A1","end":"A1"}),
        );
        assert_eq!(cells["cells"][0]["style"], 0);
        assert_eq!(cells["cells"][0]["value"]["value"], 9.0);
    }

    #[test]
    fn bridge_text_roundtrip_and_native_metadata() {
        let bridge = OfficeBridge::default();
        let folder = tempdir().unwrap();
        let path = folder.path().join("编辑.docx");
        let id = bridge.create_text("docx").unwrap();
        let state: Value = serde_json::from_str(
            &bridge
                .execute(
                    id,
                    r#"{"action":"replace_run_text","paragraph":0,"run":0,"text":"猫 & Ω"}"#,
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(state["dirty"], true);
        bridge
            .execute(id, &json!({"action":"save_to","path":path}).to_string())
            .unwrap();
        assert_eq!(read(&bridge, id, json!({"query":"info"}))["dirty"], false);
        bridge.close(id).unwrap();
        assert!(bridge.query(id, r#"{"query":"info"}"#).is_err());
        let reopened = bridge.open(path.to_str().unwrap()).unwrap();
        assert!(reopened > id);
        let page = read(
            &bridge,
            reopened,
            json!({"query":"paragraphs","offset":0,"limit":1}),
        );
        assert_eq!(page["total"], 1);
        assert_eq!(page["paragraphs"][0]["runs"][0]["text"], "猫 & Ω");
    }

    #[test]
    fn bridge_inline_queries_preserve_controls_and_utf16_run_positions() {
        for format in ["docx", "odt"] {
            let bridge = OfficeBridge::default();
            let id = bridge.create_text(format).unwrap();
            bridge
                .execute(
                    id,
                    &json!({"action":"append_paragraph","text":"A😀\t B\nC"}).to_string(),
                )
                .unwrap();
            let page = read(
                &bridge,
                id,
                json!({"query":"paragraphs","offset":1,"limit":1}),
            );
            let paragraph = &page["paragraphs"][0];
            assert_eq!(paragraph["utf16Length"], 8);
            assert_eq!(
                paragraph["inlines"][0],
                json!({"kind":"text","run":0,"startUtf16":0,"endUtf16":3})
            );
            assert_eq!(paragraph["inlines"][1]["kind"], "tab");
            assert_eq!(paragraph["inlines"][1]["startUtf16"], 3);
            assert_eq!(paragraph["inlines"][1]["endUtf16"], 4);
            let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":1}));
            assert_eq!(text["text"], "A😀\t B\nC");
            assert_eq!(text["utf16Length"], 8);
            bridge
                .execute(
                    id,
                    r#"{"action":"replace_run_text","paragraph":1,"run":0,"text":"Z"}"#,
                )
                .unwrap();
            let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":1}));
            assert_eq!(text["text"], "Z\t B\nC");
            assert_eq!(text["utf16Length"], 6);
            assert!(bridge
                .query(id, r#"{"query":"paragraph_text","paragraph":999}"#)
                .is_err());
        }
    }

    #[test]
    fn bridge_documents_are_independent_and_queries_are_paged() {
        let bridge = OfficeBridge::default();
        let first = bridge.create_text("odt").unwrap();
        let second = bridge.create_text("odt").unwrap();
        for text in ["第二段", "第三段"] {
            bridge
                .execute(
                    first,
                    &json!({"action":"append_paragraph","text":text}).to_string(),
                )
                .unwrap();
        }
        bridge
            .execute(
                first,
                r#"{"action":"insert_paragraph_before","paragraph":1,"text":"前插"}"#,
            )
            .unwrap();
        bridge
            .execute(first, r#"{"action":"remove_paragraph","paragraph":0}"#)
            .unwrap();
        let page = read(
            &bridge,
            first,
            json!({"query":"paragraphs","offset":1,"limit":1}),
        );
        assert_eq!(page["total"], 3);
        assert_eq!(page["paragraphs"].as_array().unwrap().len(), 1);
        assert_eq!(page["paragraphs"][0]["runs"][0]["text"], "第二段");
        assert_eq!(
            read(&bridge, second, json!({"query":"info"}))["dirty"],
            false
        );
        assert!(read(
            &bridge,
            first,
            json!({"query":"paragraphs","offset":100,"limit":1})
        )["paragraphs"]
            .as_array()
            .unwrap()
            .is_empty());
    }

    #[test]
    fn test_xlsx_next_sheets_return_stable_metadata() {
        let folder = tempdir().unwrap();
        let path = folder.path().join("book.xlsx");
        let bridge = OfficeBridge::default();
        let id = bridge
            .create_workbook(path.to_str().unwrap(), "Sheet1")
            .unwrap();

        {
            let sheets = read(&bridge, id, json!({"query": "sheets"}));
            let sheet = &sheets["sheets"][0];
            assert_eq!(sheet["id"], "xl/worksheets/sheet1.xml");
            assert_eq!(sheet["name"], "Sheet1");
            assert_eq!(sheet["rowCount"], json!(1_048_576));
            assert_eq!(sheet["columnCount"], json!(16_384));
            assert!(sheet.get("usedRange").is_some());
            assert!(sheet["usedRange"].is_null());
        }

        for (reference, value) in [
            ("A1", json!({"kind": "number", "value": 12})),
            ("C10", json!({"kind": "text", "value": "outside"})),
        ] {
            bridge
                .execute(
                    id,
                    &json!({
                        "action": "set_cell",
                        "sheet": "Sheet1",
                        "reference": reference,
                        "value": value
                    })
                    .to_string(),
                )
                .unwrap();
        }

        let sheets = read(&bridge, id, json!({"query": "sheets"}));
        assert_eq!(
            sheets["sheets"][0]["usedRange"],
            json!({"start": "A1", "end": "C10"})
        );
    }

    #[test]
    fn test_xlsx_next_computed_viewport_is_sparse_and_keeps_formula_edit_text() {
        let folder = tempdir().unwrap();
        let path = folder.path().join("book.xlsx");
        let bridge = OfficeBridge::default();
        let id = bridge
            .create_workbook(path.to_str().unwrap(), "Sheet1")
            .unwrap();

        for (reference, value) in [
            ("A1", json!({"kind": "number", "value": 12})),
            ("B2", json!({"kind": "formula", "value": "A1*2"})),
            ("D20", json!({"kind": "text", "value": "outside"})),
        ] {
            bridge
                .execute(
                    id,
                    &json!({
                        "action": "set_cell",
                        "sheet": "Sheet1",
                        "reference": reference,
                        "value": value
                    })
                    .to_string(),
                )
                .unwrap();
        }

        let info = read(&bridge, id, json!({"query": "info"}));
        let computed = read(
            &bridge,
            id,
            json!({
                "query": "computed_cells",
                "sheet": "xl/worksheets/sheet1.xml",
                "start": "A1",
                "end": "C3"
            }),
        );
        assert_eq!(computed["revision"], info["revision"]);
        let cells = computed["cells"].as_array().unwrap();
        assert_eq!(cells.len(), 2);
        let a1 = cells.iter().find(|cell| cell["address"] == "A1").unwrap();
        let b2 = cells.iter().find(|cell| cell["address"] == "B2").unwrap();
        assert_eq!(a1["display"], "12");
        assert_eq!(b2["display"], "24");
        assert_eq!(b2["editText"], "=A1*2");
        for cell in [a1, b2] {
            let style = cell["style"]
                .as_object()
                .expect("computed style must be a resolved object");
            for field in [
                "fontFamily",
                "fontSizePt",
                "bold",
                "italic",
                "underline",
                "align",
                "color",
                "fill",
                "numberFormat",
            ] {
                assert!(style.contains_key(field), "missing style field: {field}");
            }
        }
    }

    #[test]
    fn test_xlsx_next_computed_viewport_isolates_division_error() {
        let folder = tempdir().unwrap();
        let path = folder.path().join("book.xlsx");
        let bridge = OfficeBridge::default();
        let id = bridge
            .create_workbook(path.to_str().unwrap(), "Sheet1")
            .unwrap();

        for (reference, value) in [
            ("A1", json!({"kind": "formula", "value": "1/0"})),
            ("B1", json!({"kind": "number", "value": 7})),
            ("C1", json!({"kind": "formula", "value": "A1"})),
            ("D1", json!({"kind": "formula", "value": "B1*2"})),
            ("E1", json!({"kind": "formula", "value": "1e309"})),
            ("F1", json!({"kind": "formula", "value": "1e308*1e308"})),
        ] {
            bridge
                .execute(
                    id,
                    &json!({
                        "action": "set_cell",
                        "sheet": "Sheet1",
                        "reference": reference,
                        "value": value
                    })
                    .to_string(),
                )
                .unwrap();
        }

        let computed = read(
            &bridge,
            id,
            json!({
                "query": "computed_cells",
                "sheet": "xl/worksheets/sheet1.xml",
                "start": "A1",
                "end": "F1"
            }),
        );
        let cells = computed["cells"].as_array().unwrap();
        assert_eq!(cells.len(), 6);
        let a1 = cells.iter().find(|cell| cell["address"] == "A1").unwrap();
        let b1 = cells.iter().find(|cell| cell["address"] == "B1").unwrap();
        assert_eq!(a1["error"]["code"], "#DIV/0!");
        assert_eq!(a1["display"], "#DIV/0!");
        assert_eq!(b1["display"], "7");
        assert!(b1.get("error").is_none_or(Value::is_null));
        let c1 = cells.iter().find(|cell| cell["address"] == "C1").unwrap();
        let d1 = cells.iter().find(|cell| cell["address"] == "D1").unwrap();
        assert_eq!(c1["error"]["code"], "#DIV/0!");
        assert_eq!(d1["display"], "14");
        for address in ["E1", "F1"] {
            let cell = cells
                .iter()
                .find(|cell| cell["address"] == address)
                .unwrap();
            assert_eq!(cell["display"], "#NUM!");
            assert_eq!(cell["error"]["code"], "#NUM!");
        }
    }

    #[test]
    fn test_xlsx_bulk_set_cell_input_types_and_edit_text() {
        let folder = tempdir().unwrap();
        let path = folder.path().join("input.xlsx");
        let bridge = OfficeBridge::default();
        let id = bridge
            .create_workbook(path.to_str().unwrap(), "Sheet1")
            .unwrap();
        let sheet = "xl/worksheets/sheet1.xml";
        for (reference, text) in [
            ("A1", "12.5"),
            ("B1", "TRUE"),
            ("C1", "=A1*2"),
            ("D1", "'123"),
            ("E1", "'=A1"),
            ("F1", "'TRUE"),
        ] {
            bridge.execute(id, &json!({"action":"set_cell_input", "sheet":sheet, "reference":reference, "text":text}).to_string()).unwrap();
        }
        let cells = read(
            &bridge,
            id,
            json!({"query":"cells", "sheet":"Sheet1", "start":"A1", "end":"F1"}),
        );
        assert_eq!(
            cells["cells"][0]["value"],
            json!({"kind":"number", "value":12.5})
        );
        assert_eq!(
            cells["cells"][1]["value"],
            json!({"kind":"boolean", "value":true})
        );
        assert_eq!(
            cells["cells"][2]["value"],
            json!({"kind":"formula", "value":"A1*2"})
        );
        assert_eq!(
            cells["cells"][3]["value"],
            json!({"kind":"text", "value":"123"})
        );
        assert_eq!(
            cells["cells"][4]["value"],
            json!({"kind":"text", "value":"=A1"})
        );
        assert_eq!(
            cells["cells"][5]["value"],
            json!({"kind":"text", "value":"TRUE"})
        );
        let computed = read(
            &bridge,
            id,
            json!({"query":"computed_cells", "sheet":sheet, "start":"A1", "end":"F1"}),
        );
        let values = computed["cells"].as_array().unwrap();
        assert_eq!(values[0]["display"], "12.5");
        assert_eq!(values[1]["display"], "TRUE");
        assert_eq!(values[2]["display"], "25");
        assert_eq!(values[2]["editText"], "=A1*2");
        assert_eq!(values[3]["editText"], "'123");
        assert_eq!(values[4]["editText"], "'=A1");
        assert_eq!(values[5]["editText"], "'TRUE");
    }

    #[test]
    fn test_xlsx_bulk_paste_is_atomic_and_survives_undo_redo_save() {
        let folder = tempdir().unwrap();
        let path = folder.path().join("paste.xlsx");
        let bridge = OfficeBridge::default();
        let id = bridge
            .create_workbook(path.to_str().unwrap(), "Sheet1")
            .unwrap();
        let sheet = "xl/worksheets/sheet1.xml";
        bridge.execute(id, &json!({"action":"set_cell", "sheet":"Sheet1", "reference":"Z1", "value":{"kind":"text", "value":"outside"}}).to_string()).unwrap();
        let before = read(&bridge, id, json!({"query":"info"}))["revision"]
            .as_u64()
            .unwrap();
        let pasted: Value = serde_json::from_str(&bridge.execute(id, &json!({"action":"paste_cells", "sheet":sheet, "reference":"A1", "text":"2\t3\n=A1+B1\t4"}).to_string()).unwrap()).unwrap();
        assert_eq!(pasted["revision"], before + 1);
        assert_eq!(pasted["cellsWritten"], 4);
        assert_eq!(pasted["start"], "A1");
        assert_eq!(pasted["end"], "B2");
        let computed = read(
            &bridge,
            id,
            json!({"query":"computed_cells", "sheet":sheet, "start":"A1", "end":"B2"}),
        );
        assert_eq!(computed["cells"][2]["display"], "5");
        bridge.execute(id, r#"{"action":"undo"}"#).unwrap();
        let empty = read(
            &bridge,
            id,
            json!({"query":"cells", "sheet":"Sheet1", "start":"A1", "end":"B2"}),
        );
        assert!(empty["cells"].as_array().unwrap().is_empty());
        bridge.execute(id, r#"{"action":"redo"}"#).unwrap();
        let restored = read(
            &bridge,
            id,
            json!({"query":"computed_cells", "sheet":sheet, "start":"A1", "end":"B2"}),
        );
        assert_eq!(restored["cells"][2]["display"], "5");
        let before_failure = read(&bridge, id, json!({"query":"info"}))["revision"]
            .as_u64()
            .unwrap();
        assert!(bridge.execute(id, &json!({"action":"paste_cells", "sheet":sheet, "reference":"XFD1048576", "text":"1\t2"}).to_string()).is_err());
        assert_eq!(
            read(&bridge, id, json!({"query":"info"}))["revision"],
            before_failure
        );
        let boundary = read(
            &bridge,
            id,
            json!({"query":"cells", "sheet":"Sheet1", "start":"XFD1048576", "end":"XFD1048576"}),
        );
        assert!(boundary["cells"].as_array().unwrap().is_empty());
        let unchanged = read(
            &bridge,
            id,
            json!({"query":"computed_cells", "sheet":sheet, "start":"A1", "end":"B2"}),
        );
        assert_eq!(unchanged["cells"], restored["cells"]);
        let outside_before_save = read(
            &bridge,
            id,
            json!({"query":"cells", "sheet":"Sheet1", "start":"Z1", "end":"Z1"}),
        );
        assert_eq!(outside_before_save["cells"][0]["value"]["value"], "outside");
        bridge.execute(id, &json!({"action":"paste_cells", "sheet":sheet, "reference":"D1", "text":"\"tab\tinside\"\t\"line\ninside\"\n\"say \"\"hi\"\"\"\tplain"}).to_string()).unwrap();
        bridge.execute(id, r#"{"action":"save"}"#).unwrap();
        bridge.close(id).unwrap();
        let reopened = bridge.open(path.to_str().unwrap()).unwrap();
        let quoted = read(
            &bridge,
            reopened,
            json!({"query":"cells", "sheet":"Sheet1", "start":"D1", "end":"E2"}),
        );
        assert_eq!(quoted["cells"][0]["value"]["value"], "tab\tinside");
        assert_eq!(quoted["cells"][1]["value"]["value"], "line\ninside");
        assert_eq!(quoted["cells"][2]["value"]["value"], "say \"hi\"");
        let after = read(
            &bridge,
            reopened,
            json!({"query":"computed_cells", "sheet":sheet, "start":"A1", "end":"B2"}),
        );
        assert_eq!(after["cells"][2]["display"], "5");
        let outside = read(
            &bridge,
            reopened,
            json!({"query":"cells", "sheet":"Sheet1", "start":"Z1", "end":"Z1"}),
        );
        assert_eq!(outside["cells"][0]["value"]["value"], "outside");
    }

    #[test]
    fn test_xlsx_bulk_clear_undo_and_clipboard_tsv_roundtrip() {
        let folder = tempdir().unwrap();
        let path = folder.path().join("clipboard.xlsx");
        let bridge = OfficeBridge::default();
        let id = bridge
            .create_workbook(path.to_str().unwrap(), "Sheet1")
            .unwrap();
        let sheet = "xl/worksheets/sheet1.xml";
        for (reference, value) in [
            ("A1", "tab\tinside"),
            ("B1", "line\ninside"),
            ("A2", "say \"hi\""),
            ("B2", "plain"),
        ] {
            bridge.execute(id, &json!({"action":"set_cell", "sheet":"Sheet1", "reference":reference, "value":{"kind":"text", "value":value}}).to_string()).unwrap();
        }
        let before = read(&bridge, id, json!({"query":"info"}))["revision"]
            .as_u64()
            .unwrap();
        let clipboard = read(
            &bridge,
            id,
            json!({"query":"clipboard_range", "sheet":sheet, "start":"A1", "end":"B2"}),
        );
        assert_eq!(clipboard["revision"], before);
        assert_eq!(
            clipboard["text"],
            "\"tab\tinside\"\t\"line\ninside\"\n\"say \"\"hi\"\"\"\tplain"
        );
        let cleared: Value = serde_json::from_str(
            &bridge
                .execute(
                    id,
                    &json!({"action":"clear_cells", "sheet":sheet, "start":"A1", "end":"B2"})
                        .to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(cleared["revision"], before + 1);
        assert_eq!(cleared["cleared"], 4);
        let empty = read(
            &bridge,
            id,
            json!({"query":"cells", "sheet":"Sheet1", "start":"A1", "end":"B2"}),
        );
        assert!(empty["cells"].as_array().unwrap().is_empty());
        bridge.execute(id, r#"{"action":"undo"}"#).unwrap();
        let restored = read(
            &bridge,
            id,
            json!({"query":"clipboard_range", "sheet":sheet, "start":"A1", "end":"B2"}),
        );
        assert_eq!(restored["text"], clipboard["text"]);
        bridge.execute(id, &json!({"action":"paste_cells", "sheet":sheet, "reference":"D4", "text":clipboard["text"]}).to_string()).unwrap();
        let copied = read(
            &bridge,
            id,
            json!({"query":"clipboard_range", "sheet":sheet, "start":"D4", "end":"E5"}),
        );
        assert_eq!(copied["text"], clipboard["text"]);
    }

    #[test]
    fn bridge_workbook_cells_viewport_and_formulas_roundtrip() {
        let folder = tempdir().unwrap();
        let path = folder.path().join("book.xlsx");
        let bridge = OfficeBridge::default();
        let id = bridge
            .create_workbook(path.to_str().unwrap(), "Sheet1")
            .unwrap();
        for (reference, value) in [
            ("A1", json!({"kind":"number","value":12})),
            ("B1", json!({"kind":"formula","value":"A1*2"})),
            ("C20", json!({"kind":"text","value":"outside"})),
        ] {
            bridge.execute(id,&json!({"action":"set_cell","sheet":"Sheet1","reference":reference,"value":value}).to_string()).unwrap();
        }
        let cells = read(
            &bridge,
            id,
            json!({"query":"cells","sheet":"Sheet1","start":"A1","end":"B2"}),
        );
        assert_eq!(cells["cells"].as_array().unwrap().len(), 2);
        let value = read(
            &bridge,
            id,
            json!({"query":"evaluate","sheet":"Sheet1","reference":"B1"}),
        );
        assert_eq!(value, json!({"kind":"number","value":24.0}));
        bridge.execute(id, r#"{"action":"save"}"#).unwrap();
        bridge.close(id).unwrap();
        let reopened = bridge.open(path.to_str().unwrap()).unwrap();
        assert_eq!(
            read(&bridge, reopened, json!({"query":"sheets"}))["sheets"][0],
            json!({"id":"xl/worksheets/sheet1.xml","name":"Sheet1","rowCount":1048576,
                "columnCount":16384,"usedRange":{"start":"A1","end":"C20"}})
        );
        bridge.execute(reopened,r#"{"action":"set_cell","sheet":"Sheet1","reference":"A1","value":{"kind":"blank"}}"#).unwrap();
        let cleared = read(
            &bridge,
            reopened,
            json!({"query":"cells","sheet":"Sheet1","start":"A1","end":"B2"}),
        );
        assert_eq!(cleared["cells"].as_array().unwrap().len(), 2);
        assert_eq!(cleared["cells"][0]["address"], "A1");
        assert_eq!(cleared["cells"][0]["value"], json!({"kind":"blank"}));
        assert_eq!(
            cleared["cells"][1]["value"],
            json!({"kind":"formula","value":"A1*2"})
        );
        for (start, end) in [("B2", "A1"), ("A2", "B1"), ("A0", "B2")] {
            assert!(bridge
                .query(
                    reopened,
                    &json!({"query":"cells","sheet":"Sheet1","start":start,"end":end}).to_string()
                )
                .is_err());
        }
        bridge.execute(reopened, r#"{"action":"save"}"#).unwrap();
        bridge.close(reopened).unwrap();
        let reopened = bridge.open(path.to_str().unwrap()).unwrap();
        let saved = read(
            &bridge,
            reopened,
            json!({"query":"cells","sheet":"Sheet1","start":"A1","end":"B2"}),
        );
        assert_eq!(saved["cells"].as_array().unwrap().len(), 1);
        assert_eq!(saved["cells"][0]["address"], "B1");
        assert_eq!(
            read(
                &bridge,
                reopened,
                json!({"query":"cells","sheet":"Sheet1","start":"C20","end":"C20"})
            )["cells"][0]["value"]["value"],
            "outside"
        );
        let original = fs::read(&path).unwrap();
        assert!(bridge
            .create_workbook(path.to_str().unwrap(), "Other")
            .is_err());
        assert_eq!(fs::read(path).unwrap(), original);
    }

    #[test]
    fn bridge_errors_do_not_dirty_or_close_another_document() {
        let bridge = OfficeBridge::default();
        let id = bridge.create_text("docx").unwrap();
        for request in [
            r#"{"action":"unknown"}"#,
            r#"{"action":"remove_paragraph","paragraph":99}"#,
            r#"{"action":"save"}"#,
            "broken",
        ] {
            assert!(bridge.execute(id, request).is_err());
            assert_eq!(read(&bridge, id, json!({"query":"info"}))["dirty"], false);
        }
        assert!(bridge.create_text("pptx").is_err());
        assert!(bridge.close(0).is_err());
        assert_eq!(read(&bridge, id, json!({"query":"info"}))["format"], "docx");
    }

    #[test]
    fn bridge_document_lock_does_not_hold_the_registry_or_other_documents() {
        let bridge = Arc::new(OfficeBridge::default());
        let first = bridge.create_text("docx").unwrap();
        let second = bridge.create_text("odt").unwrap();
        let document = bridge.document(first).unwrap();
        let held = document.lock().unwrap();
        let worker = Arc::clone(&bridge);
        let (sent, received) = mpsc::channel();
        let thread = std::thread::spawn(move || {
            sent.send(worker.query(second, r#"{"query":"info"}"#))
                .unwrap();
        });
        let result = received.recv_timeout(Duration::from_secs(2));
        drop(held);
        thread.join().unwrap();
        assert!(result.unwrap().is_ok());
    }

    #[test]
    fn bridge_close_releases_registry_ownership_with_inflight_reference() {
        let bridge = OfficeBridge::default();
        let id = bridge.create_text("docx").unwrap();
        let document = bridge.document(id).unwrap();
        assert_eq!(Arc::strong_count(&document), 2);
        bridge.close(id).unwrap();
        assert_eq!(Arc::strong_count(&document), 1);
        assert!(bridge.document(id).is_err());
        assert!(bridge.create_text("docx").unwrap() > id);
    }

    #[test]
    fn bridge_range_replace_and_errors_keep_state() {
        let bridge = OfficeBridge::default();
        let folder = tempdir().unwrap();
        for format in ["docx", "odt"] {
            let path = folder.path().join(format!("range.{format}"));
            let id = bridge.create_text(format).unwrap();
            bridge
                .execute(
                    id,
                    &json!({"action":"append_paragraph","text":"A😀\tB"}).to_string(),
                )
                .unwrap();
            let state: Value = serde_json::from_str(
                &bridge
                    .execute(
                        id,
                        &json!({"action":"replace_text_range","paragraph":1,"start_utf16":1,"end_utf16":3,"text":"猫"})
                            .to_string(),
                    )
                    .unwrap(),
            )
            .unwrap();
            assert_eq!(state["dirty"], true);
            let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":1}));
            assert_eq!(text["text"], "A猫\tB");
            assert_eq!(text["utf16Length"], 4);
            bridge
                .execute(id, &json!({"action":"save_to","path":path}).to_string())
                .unwrap();
            assert_eq!(read(&bridge, id, json!({"query":"info"}))["dirty"], false);
            let reopened = bridge.open(path.to_str().unwrap()).unwrap();
            let reopened_text = read(
                &bridge,
                reopened,
                json!({"query":"paragraph_text","paragraph":1}),
            );
            assert_eq!(reopened_text["text"], "A猫\tB");
            bridge.close(reopened).unwrap();
            bridge.close(id).unwrap();
        }

        let fresh = bridge.create_text("docx").unwrap();
        bridge
            .execute(
                fresh,
                &json!({"action":"append_paragraph","text":"A😀\tB"}).to_string(),
            )
            .unwrap();
        let fresh_path = folder.path().join("fresh.docx");
        bridge
            .execute(
                fresh,
                &json!({"action":"save_to","path":fresh_path}).to_string(),
            )
            .unwrap();
        let before = read(
            &bridge,
            fresh,
            json!({"query":"paragraph_text","paragraph":1}),
        );
        let revision = before["revision"].as_u64().unwrap();
        assert_eq!(
            read(&bridge, fresh, json!({"query":"info"}))["dirty"],
            false
        );
        assert!(bridge
            .execute(
                fresh,
                &json!({"action":"replace_text_range","paragraph":1,"start_utf16":1,"end_utf16":2,"text":"x"})
                    .to_string(),
            )
            .is_err());
        assert_eq!(
            read(&bridge, fresh, json!({"query":"info"}))["dirty"],
            false
        );
        let after = read(
            &bridge,
            fresh,
            json!({"query":"paragraph_text","paragraph":1}),
        );
        assert_eq!(after["revision"].as_u64().unwrap(), revision);
        assert_eq!(after["text"], "A😀\tB");
        bridge.close(fresh).unwrap();
    }

    #[test]
    fn bridge_selection_contract_snapshot_and_mark_saved_are_atomic() {
        let bridge = OfficeBridge::default();
        let folder = tempdir().unwrap();
        let export = folder.path().join("selection-export.docx");
        let id = bridge.create_text("docx").unwrap();
        for text in ["AB", "中间", "CD"] {
            bridge
                .execute(
                    id,
                    &json!({"action":"append_paragraph","text":text}).to_string(),
                )
                .unwrap();
        }
        let base_revision = read(&bridge, id, json!({"query":"info"}))["revision"]
            .as_u64()
            .unwrap();
        let replaced: Value = serde_json::from_str(
            &bridge
                .execute(
                    id,
                    &json!({
                        "action":"replace_selection",
                        "selection":{
                            "anchor":{"paragraph":2,"offset_utf16":1},
                            "head":{"paragraph":3,"offset_utf16":1}
                        },
                        "text":"新😀",
                        "style":{"bold":true}
                    })
                    .to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(
            replaced["selection"],
            json!({
                "anchor":{"paragraph":2,"offset_utf16":4},
                "head":{"paragraph":2,"offset_utf16":4},
                "collapsed":true
            })
        );
        assert_eq!(
            replaced["change"],
            json!({
                "structural": true,
                "startParagraph":2,
                "removedParagraphs":2,
                "insertedParagraphs":1
            })
        );
        assert_eq!(replaced["revision"], base_revision + 1);
        assert_eq!(replaced["dirty"], true);
        assert_eq!(
            read(&bridge, id, json!({"query":"paragraph_text","paragraph":2}))["text"],
            "中新😀D"
        );

        let styled: Value = serde_json::from_str(
            &bridge
                .execute(
                    id,
                    &json!({
                        "action":"apply_selection_style",
                        "selection":{
                            "anchor":{"paragraph":1,"offset_utf16":0},
                            "head":{"paragraph":2,"offset_utf16":2}
                        },
                        "style":{"italic":true}
                    })
                    .to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(styled["revision"], base_revision + 2);
        assert_eq!(
            styled["selection"],
            json!({
                "anchor":{"paragraph":1,"offset_utf16":0},
                "head":{"paragraph":2,"offset_utf16":2},
                "collapsed":false
            })
        );

        let exported: Value = serde_json::from_str(
            &bridge
                .execute(
                    id,
                    &json!({"action":"snapshot_to","path":export}).to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(exported["revision"], base_revision + 2);
        assert_eq!(exported["path"], Value::Null);
        assert_eq!(exported["dirty"], true);
        let reopened = bridge.open(export.to_str().unwrap()).unwrap();
        assert_eq!(
            read(
                &bridge,
                reopened,
                json!({"query":"paragraph_text","paragraph":2})
            )["text"],
            "中新😀D"
        );

        let marked: Value = serde_json::from_str(
            &bridge
                .execute(
                    id,
                    &json!({"action":"mark_saved","revision":base_revision + 2}).to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(marked["path"], Value::Null);
        assert_eq!(marked["revision"], base_revision + 2);
        assert_eq!(marked["dirty"], false);
        assert!(bridge
            .execute(id, r#"{"action":"mark_saved","revision":1}"#)
            .is_err());
    }

    #[test]
    fn bridge_insert_line_break_is_one_selection_transaction() {
        let bridge = OfficeBridge::default();
        let id = bridge.create_text("docx").unwrap();
        for text in ["AB", "CD"] {
            bridge
                .execute(
                    id,
                    &json!({"action":"append_paragraph","text":text}).to_string(),
                )
                .unwrap();
        }
        let before = read(&bridge, id, json!({"query":"info"}))["revision"]
            .as_u64()
            .unwrap();
        let result: Value = serde_json::from_str(
            &bridge
                .execute(
                    id,
                    &json!({
                        "action":"insert_line_break",
                        "selection":{
                            "anchor":{"paragraph":1,"offset_utf16":1},
                            "head":{"paragraph":2,"offset_utf16":1}
                        }
                    })
                    .to_string(),
                )
                .unwrap(),
        )
        .unwrap();
        assert_eq!(result["revision"], before + 1);
        assert_eq!(
            result["selection"],
            json!({
                "anchor":{"paragraph":1,"offset_utf16":2},
                "head":{"paragraph":1,"offset_utf16":2},
                "collapsed":true
            })
        );
        assert_eq!(
            result["change"],
            json!({
                "structural": true,
                "startParagraph":1,
                "removedParagraphs":2,
                "insertedParagraphs":1
            })
        );
        assert_eq!(
            read(&bridge, id, json!({"query":"paragraph_text","paragraph":1}))["text"],
            "A\nD"
        );
    }
}

#[cfg(test)]
mod text_style_tests;

#[cfg(test)]
mod structure_tests;

#[cfg(test)]
mod authoring_tests;
