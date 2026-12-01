use super::history::{Change, History};
use super::{
    CellAddress, CellValue, ComputedValue, OfficeDocument, OfficeError, OfficeFormat,
    OfficeMediaExport, OfficeResult, OfficeSelection, OfficeSelectionEdit, Spreadsheet,
    SpreadsheetError, TextStylePatch,
};
use std::collections::BTreeMap;
use std::error::Error;
use std::fmt;
use std::path::{Path, PathBuf};

#[cfg(test)]
mod history_tests;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OfficeSessionFormat {
    Docx,
    Odt,
    Xlsx,
}

impl OfficeSessionFormat {
    fn from_path(path: &Path) -> Option<Self> {
        let extension = path.extension()?.to_str()?;
        if extension.eq_ignore_ascii_case("docx") {
            Some(Self::Docx)
        } else if extension.eq_ignore_ascii_case("odt") {
            Some(Self::Odt)
        } else if extension.eq_ignore_ascii_case("xlsx") {
            Some(Self::Xlsx)
        } else {
            None
        }
    }
}

#[derive(Debug)]
pub enum OfficeSessionError {
    UnknownSession(u64),
    PathRequired(u64),
    WrongDocumentKind(u64),
    UnsupportedFormat(PathBuf),
    WrongOutputFormat {
        expected: OfficeSessionFormat,
        path: PathBuf,
    },
    StaleRevision {
        expected: u64,
        actual: u64,
    },
    Text(OfficeError),
    Workbook(SpreadsheetError),
}

impl fmt::Display for OfficeSessionError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::UnknownSession(id) => {
                write!(formatter, "office session {id} is closed or unknown")
            }
            Self::PathRequired(id) => write!(formatter, "office session {id} needs a save path"),
            Self::WrongDocumentKind(id) => {
                write!(formatter, "operation does not apply to office session {id}")
            }
            Self::UnsupportedFormat(path) => {
                write!(formatter, "unsupported office format: {}", path.display())
            }
            Self::WrongOutputFormat { expected, path } => write!(
                formatter,
                "save path {} must use {expected:?} format",
                path.display()
            ),
            Self::StaleRevision { expected, actual } => write!(
                formatter,
                "cannot mark saved revision {expected}: current revision is {actual}"
            ),
            Self::Text(error) => error.fmt(formatter),
            Self::Workbook(error) => error.fmt(formatter),
        }
    }
}

impl Error for OfficeSessionError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::Text(error) => Some(error),
            Self::Workbook(error) => Some(error),
            _ => None,
        }
    }
}

impl From<OfficeError> for OfficeSessionError {
    fn from(error: OfficeError) -> Self {
        Self::Text(error)
    }
}

impl From<SpreadsheetError> for OfficeSessionError {
    fn from(error: SpreadsheetError) -> Self {
        Self::Workbook(error)
    }
}

pub type OfficeSessionResult<T> = Result<T, OfficeSessionError>;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OfficeSessionInfo {
    pub id: u64,
    pub format: OfficeSessionFormat,
    pub path: Option<PathBuf>,
    pub dirty: bool,
    pub can_undo: bool,
    pub can_redo: bool,
    pub revision: u64,
}

pub enum OfficeSessionDocument {
    Text(Box<OfficeDocument>),
    Workbook(Spreadsheet),
}

struct Session {
    info: OfficeSessionInfo,
    document: OfficeSessionDocument,
    history: History,
}

impl Session {
    fn sync_history(&mut self) {
        self.info.dirty = self.history.dirty();
        self.info.can_undo = self.history.can_undo();
        self.info.can_redo = self.history.can_redo();
        self.info.revision = self.history.revision();
    }
}

/// Each window/tab owns a session ID. Mutable models remain inside this owner so
/// successful edits and saves update the unsaved state together.
#[derive(Default)]
pub struct OfficeSessions {
    next_id: u64,
    sessions: BTreeMap<u64, Session>,
}

impl OfficeSessions {
    pub fn len(&self) -> usize {
        self.sessions.len()
    }

    pub fn is_empty(&self) -> bool {
        self.sessions.is_empty()
    }

    pub fn info(&self, id: u64) -> OfficeSessionResult<&OfficeSessionInfo> {
        Ok(&self.session(id)?.info)
    }

    pub fn document(&self, id: u64) -> OfficeSessionResult<&OfficeSessionDocument> {
        Ok(&self.session(id)?.document)
    }

    pub fn create_text(&mut self, format: OfficeFormat) -> OfficeSessionResult<u64> {
        let document = OfficeDocument::create(format)?;
        let format = match format {
            OfficeFormat::Docx => OfficeSessionFormat::Docx,
            OfficeFormat::Odt => OfficeSessionFormat::Odt,
        };
        Ok(self.insert(
            OfficeSessionDocument::Text(Box::new(document)),
            format,
            None,
        ))
    }

    /// Workbook creation materializes a new file and never replaces an existing one.
    pub fn create_workbook(
        &mut self,
        path: impl AsRef<Path>,
        sheet: &str,
    ) -> OfficeSessionResult<u64> {
        let path = path.as_ref();
        require_output_format(OfficeSessionFormat::Xlsx, path)?;
        let document = Spreadsheet::create(path, sheet)?;
        Ok(self.insert(
            OfficeSessionDocument::Workbook(document),
            OfficeSessionFormat::Xlsx,
            Some(path.into()),
        ))
    }

    pub fn open(&mut self, path: impl AsRef<Path>) -> OfficeSessionResult<u64> {
        let path = path.as_ref();
        let format = OfficeSessionFormat::from_path(path)
            .ok_or_else(|| OfficeSessionError::UnsupportedFormat(path.into()))?;
        let document = match format {
            OfficeSessionFormat::Xlsx => OfficeSessionDocument::Workbook(Spreadsheet::open(path)?),
            _ => OfficeSessionDocument::Text(Box::new(OfficeDocument::open(path)?)),
        };
        Ok(self.insert(document, format, Some(path.into())))
    }

    pub fn replace_run_text(
        &mut self,
        id: u64,
        paragraph: usize,
        run: usize,
        text: impl Into<String>,
    ) -> OfficeSessionResult<()> {
        self.edit_text(id, |document| {
            document.replace_run_text(paragraph, run, text)
        })
    }

    pub fn replace_text_range(
        &mut self,
        id: u64,
        paragraph: usize,
        start_utf16: usize,
        end_utf16: usize,
        text: &str,
    ) -> OfficeSessionResult<()> {
        self.edit_text(id, |document| {
            document.replace_text_range(paragraph, start_utf16, end_utf16, text)
        })
    }

    pub fn replace_selection(
        &mut self,
        id: u64,
        selection: &OfficeSelection,
        text: &str,
        style: Option<&TextStylePatch>,
    ) -> OfficeSessionResult<OfficeSelectionEdit> {
        self.edit_text(id, |document| {
            document.replace_selection(selection, text, style)
        })
    }

    pub fn insert_line_break(
        &mut self,
        id: u64,
        selection: &OfficeSelection,
    ) -> OfficeSessionResult<OfficeSelectionEdit> {
        self.edit_text(id, |document| document.insert_line_break(selection))
    }

    pub fn apply_text_style(
        &mut self,
        id: u64,
        paragraph: usize,
        start: usize,
        end: usize,
        style: &super::TextStylePatch,
    ) -> OfficeSessionResult<()> {
        self.edit_text(id, |document| {
            document.apply_text_style(paragraph, start, end, style)
        })
    }

    pub fn apply_selection_style(
        &mut self,
        id: u64,
        selection: &OfficeSelection,
        style: &TextStylePatch,
    ) -> OfficeSessionResult<OfficeSelectionEdit> {
        self.edit_text(id, |document| {
            document.apply_selection_style(selection, style)
        })
    }

    pub fn append_paragraph(&mut self, id: u64, text: &str) -> OfficeSessionResult<usize> {
        self.edit_text(id, |document| document.append_paragraph(text))
    }

    pub fn insert_paragraph_before(
        &mut self,
        id: u64,
        paragraph: usize,
        text: &str,
    ) -> OfficeSessionResult<()> {
        self.edit_text(id, |document| {
            document.insert_paragraph_before(paragraph, text)
        })
    }

    pub fn remove_paragraph(&mut self, id: u64, paragraph: usize) -> OfficeSessionResult<()> {
        self.edit_text(id, |document| document.remove_paragraph(paragraph))
    }

    pub fn insert_table(
        &mut self,
        id: u64,
        paragraph: usize,
        rows: usize,
        columns: usize,
    ) -> OfficeSessionResult<OfficeSelectionEdit> {
        self.edit_text(id, |document| {
            document.insert_table(paragraph, rows, columns)
        })
    }

    pub fn append_table_row(
        &mut self,
        id: u64,
        paragraph: usize,
    ) -> OfficeSessionResult<OfficeSelectionEdit> {
        self.edit_text(id, |document| document.append_table_row(paragraph))
    }

    pub fn append_table_column(
        &mut self,
        id: u64,
        paragraph: usize,
    ) -> OfficeSessionResult<OfficeSelectionEdit> {
        self.edit_text(id, |document| document.append_table_column(paragraph))
    }

    pub fn remove_table(
        &mut self,
        id: u64,
        paragraph: usize,
    ) -> OfficeSessionResult<OfficeSelectionEdit> {
        self.edit_text(id, |document| document.remove_table(paragraph))
    }

    /// Embeds a picture and reports the immutable part name it created.
    pub fn insert_image(
        &mut self,
        id: u64,
        selection: &OfficeSelection,
        path: impl AsRef<Path>,
        mime: &str,
        width_pt: f64,
        height_pt: f64,
    ) -> OfficeSessionResult<(OfficeSelectionEdit, String)> {
        self.edit_text(id, |document| {
            let (edit, resource) =
                document.insert_image(selection, path, mime, width_pt, height_pt)?;
            Ok((edit, resource))
        })
    }

    pub fn set_image_size(
        &mut self,
        id: u64,
        paragraph: usize,
        offset_utf16: usize,
        width_pt: f64,
        height_pt: f64,
    ) -> OfficeSessionResult<OfficeSelectionEdit> {
        self.edit_text(id, |document| {
            document.set_image_size(paragraph, offset_utf16, width_pt, height_pt)
        })
    }

    /// Writes one referenced picture part; document state and history are untouched.
    pub fn export_media(
        &self,
        id: u64,
        resource: &str,
        path: impl AsRef<Path>,
    ) -> OfficeSessionResult<OfficeMediaExport> {
        let session = self.session(id)?;
        let OfficeSessionDocument::Text(document) = &session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        document.export_media(resource, path).map_err(Into::into)
    }

    /// Whether the last text edit changed the block tree.
    pub fn structural(&self, id: u64) -> OfficeSessionResult<bool> {
        let session = self.session(id)?;
        match &session.document {
            OfficeSessionDocument::Text(document) => Ok(document.structural()),
            OfficeSessionDocument::Workbook(_) => Ok(false),
        }
    }

    fn edit_text<T>(
        &mut self,
        id: u64,
        edit: impl FnOnce(&mut OfficeDocument) -> OfficeResult<T>,
    ) -> OfficeSessionResult<T> {
        let session = self.session_mut(id)?;
        let OfficeSessionDocument::Text(document) = &mut session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        let (value, change) = document.recorded_edit(edit)?;
        if let Some(change) = change {
            session.history.record(Change::Text(change));
        }
        session.sync_history();
        Ok(value)
    }

    pub fn set_cell(
        &mut self,
        id: u64,
        sheet: &str,
        reference: &str,
        value: CellValue,
    ) -> OfficeSessionResult<()> {
        let session = self.session_mut(id)?;
        let OfficeSessionDocument::Workbook(book) = &mut session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        let before = book.checkpoint_cell(sheet, reference)?;
        match value {
            CellValue::Blank => book.clear_cell(sheet, reference)?,
            CellValue::Text(text) => book.set_text(sheet, reference, text)?,
            CellValue::Number(number) => book.set_number(sheet, reference, number)?,
            CellValue::Boolean(boolean) => book.set_boolean(sheet, reference, boolean)?,
            CellValue::Formula(formula) => book.set_formula(sheet, reference, &formula)?,
            value @ (CellValue::Date(_) | CellValue::Error(_)) => {
                book.set_cell_value(sheet, reference, value)?
            }
        }
        let after = book.checkpoint_cell(sheet, reference)?;
        if before != after {
            session.history.record(Change::Cells {
                sheet: book.part_for_name(sheet)?,
                cells: vec![super::spreadsheet::CellDelta {
                    address: CellAddress::parse(reference)?,
                    before,
                    after,
                }],
            });
        }
        session.sync_history();
        Ok(())
    }

    pub(super) fn set_cells(
        &mut self,
        id: u64,
        part: &str,
        values: Vec<(CellAddress, CellValue)>,
    ) -> OfficeSessionResult<()> {
        let session = self.session_mut(id)?;
        let OfficeSessionDocument::Workbook(book) = &mut session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        let cells = book.apply_cells(part, values)?;
        if !cells.is_empty() {
            session.history.record(Change::Cells {
                sheet: part.to_owned(),
                cells,
            });
        }
        session.sync_history();
        Ok(())
    }

    pub(super) fn format_cells(
        &mut self,
        id: u64,
        part: &str,
        start: &str,
        end: &str,
        style: &super::spreadsheet::style_edit::StylePatch,
    ) -> OfficeSessionResult<usize> {
        let session = self.session_mut(id)?;
        let OfficeSessionDocument::Workbook(book) = &mut session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        let cells = book.format_cells(part, start, end, style)?;
        let count = cells.len();
        if !cells.is_empty() {
            session.history.record(Change::Cells {
                sheet: part.to_owned(),
                cells,
            });
        }
        session.sync_history();
        Ok(count)
    }

    pub(super) fn set_sheet_dimensions(
        &mut self,
        id: u64,
        part: &str,
        rows: &[super::spreadsheet::dimensions::DimensionPatch],
        columns: &[super::spreadsheet::dimensions::DimensionPatch],
    ) -> OfficeSessionResult<bool> {
        let session = self.session_mut(id)?;
        let OfficeSessionDocument::Workbook(book) = &mut session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        let delta = book.set_dimensions(part, rows, columns)?;
        let changed = delta.is_some();
        if let Some(delta) = delta {
            session.history.record(Change::Dimensions {
                sheet: part.to_owned(),
                delta,
            });
        }
        session.sync_history();
        Ok(changed)
    }

    pub(super) fn add_sheet(&mut self, id: u64, name: &str) -> OfficeSessionResult<String> {
        let session = self.session_mut(id)?;
        let OfficeSessionDocument::Workbook(book) = &mut session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        let (part, delta) = book.add_sheet(name)?;
        session.history.record(Change::Sheets { delta });
        session.sync_history();
        Ok(part)
    }
    pub(super) fn rename_sheet(
        &mut self,
        id: u64,
        part: &str,
        name: &str,
    ) -> OfficeSessionResult<()> {
        let session = self.session_mut(id)?;
        let OfficeSessionDocument::Workbook(book) = &mut session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        if let Some(delta) = book.rename_sheet(part, name)? {
            session.history.record(Change::Sheets { delta });
        }
        session.sync_history();
        Ok(())
    }
    pub(super) fn sheet_history(
        &self,
        id: u64,
        forward: bool,
    ) -> OfficeSessionResult<Option<Option<String>>> {
        let history = &self.session(id)?.history;
        let change = if forward {
            history.redo_change()
        } else {
            history.undo_change()
        };
        Ok(match change {
            Some(Change::Sheets { delta }) => Some(if forward {
                delta.added_part().map(str::to_owned)
            } else {
                None
            }),
            _ => None,
        })
    }

    pub(super) fn clear_cells(
        &mut self,
        id: u64,
        part: &str,
        start: &str,
        end: &str,
    ) -> OfficeSessionResult<usize> {
        let session = self.session_mut(id)?;
        let OfficeSessionDocument::Workbook(book) = &mut session.document else {
            return Err(OfficeSessionError::WrongDocumentKind(id));
        };
        let values = book.clear_values(part, start, end)?;
        let cells = book.apply_cells(part, values)?;
        let count = cells.len();
        if !cells.is_empty() {
            session.history.record(Change::Cells {
                sheet: part.to_owned(),
                cells,
            });
        }
        session.sync_history();
        Ok(count)
    }

    pub fn undo(&mut self, id: u64) -> OfficeSessionResult<bool> {
        self.restore_history(id, false)
    }
    pub fn redo(&mut self, id: u64) -> OfficeSessionResult<bool> {
        self.restore_history(id, true)
    }

    fn restore_history(&mut self, id: u64, forward: bool) -> OfficeSessionResult<bool> {
        let session = self.session_mut(id)?;
        let change = if forward {
            session.history.redo_change()
        } else {
            session.history.undo_change()
        };
        let Some(change) = change else {
            return Ok(false);
        };
        match (change, &mut session.document) {
            (Change::Text(change), OfficeSessionDocument::Text(document)) => {
                document.restore_change(change, forward)?
            }
            (Change::Cells { sheet, cells }, OfficeSessionDocument::Workbook(book)) => {
                book.restore_cells(sheet, cells, forward)?;
            }
            (Change::Dimensions { sheet, delta }, OfficeSessionDocument::Workbook(book)) => {
                book.restore_dimensions(sheet, delta, forward)?;
            }
            (Change::Sheets { delta }, OfficeSessionDocument::Workbook(book)) => {
                delta.restore(book, forward)?;
            }
            _ => return Err(OfficeSessionError::WrongDocumentKind(id)),
        }
        if forward {
            session.history.commit_redo();
        } else {
            session.history.commit_undo();
        }
        session.sync_history();
        Ok(true)
    }

    pub fn evaluate_cell(
        &self,
        id: u64,
        sheet: &str,
        reference: &str,
    ) -> OfficeSessionResult<ComputedValue> {
        match self.document(id)? {
            OfficeSessionDocument::Workbook(book) => Ok(book.evaluate_cell(sheet, reference)?),
            _ => Err(OfficeSessionError::WrongDocumentKind(id)),
        }
    }

    pub fn save(&mut self, id: u64) -> OfficeSessionResult<()> {
        let path = self
            .info(id)?
            .path
            .clone()
            .ok_or(OfficeSessionError::PathRequired(id))?;
        self.save_to(id, path)
    }

    /// The stored path and unsaved state change only after the model completes its save.
    pub fn save_to(&mut self, id: u64, path: impl AsRef<Path>) -> OfficeSessionResult<()> {
        let path = path.as_ref();
        let session = self.session_mut(id)?;
        require_output_format(session.info.format, path)?;
        match &session.document {
            OfficeSessionDocument::Text(document) => document.save_to(path)?,
            OfficeSessionDocument::Workbook(book) => book.save_to(path)?,
        }
        session.info.path = Some(path.into());
        session.history.saved();
        session.sync_history();
        Ok(())
    }

    /// Writes the current model to an external target without moving the
    /// session path or confirming the current revision as saved.
    pub fn snapshot_to(&self, id: u64, path: impl AsRef<Path>) -> OfficeSessionResult<()> {
        let path = path.as_ref();
        let session = self.session(id)?;
        require_output_format(session.info.format, path)?;
        match &session.document {
            OfficeSessionDocument::Text(document) => {
                document.snapshot().write_to(path)?;
            }
            OfficeSessionDocument::Workbook(book) => book.save_to(path)?,
        }
        Ok(())
    }

    /// Confirms that a previously exported revision has reached its external
    /// destination. The session path remains its original working copy.
    pub fn mark_saved(&mut self, id: u64, revision: u64) -> OfficeSessionResult<()> {
        let session = self.session_mut(id)?;
        if session.info.revision != revision {
            return Err(OfficeSessionError::StaleRevision {
                expected: revision,
                actual: session.info.revision,
            });
        }
        session.history.saved();
        session.sync_history();
        Ok(())
    }

    /// Callers decide whether to save or discard before closing an edited session.
    pub fn close(&mut self, id: u64) -> OfficeSessionResult<()> {
        self.sessions
            .remove(&id)
            .ok_or(OfficeSessionError::UnknownSession(id))?;
        Ok(())
    }

    fn insert(
        &mut self,
        document: OfficeSessionDocument,
        format: OfficeSessionFormat,
        path: Option<PathBuf>,
    ) -> u64 {
        self.next_id += 1;
        let id = self.next_id;
        self.sessions.insert(
            id,
            Session {
                info: OfficeSessionInfo {
                    id,
                    format,
                    path,
                    dirty: false,
                    can_undo: false,
                    can_redo: false,
                    revision: 0,
                },
                document,
                history: History::default(),
            },
        );
        id
    }

    fn session(&self, id: u64) -> OfficeSessionResult<&Session> {
        self.sessions
            .get(&id)
            .ok_or(OfficeSessionError::UnknownSession(id))
    }

    fn session_mut(&mut self, id: u64) -> OfficeSessionResult<&mut Session> {
        self.sessions
            .get_mut(&id)
            .ok_or(OfficeSessionError::UnknownSession(id))
    }
}

fn require_output_format(expected: OfficeSessionFormat, path: &Path) -> OfficeSessionResult<()> {
    if OfficeSessionFormat::from_path(path) != Some(expected) {
        return Err(OfficeSessionError::WrongOutputFormat {
            expected,
            path: path.into(),
        });
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::io::Read;
    use tempfile::tempdir;
    use zip::ZipArchive;

    #[test]
    fn test_paragraph_session_dirty_save_failure_and_independence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let mut sessions = OfficeSessions::default();
        for (format, extension) in [(OfficeFormat::Docx, "docx"), (OfficeFormat::Odt, "odt")] {
            let id = sessions.create_text(format)?;
            let other = sessions.create_text(format)?;
            assert_eq!(sessions.append_paragraph(id, "追加")?, 1);
            sessions.insert_paragraph_before(id, 1, "前插")?;
            sessions.remove_paragraph(id, 0)?;
            assert!(sessions.info(id)?.dirty);
            assert!(!sessions.info(other)?.dirty);
            let path = folder.path().join(format!("session.{extension}"));
            sessions.save_to(id, &path)?;
            assert!(!sessions.info(id)?.dirty);
            assert!(sessions.remove_paragraph(id, 99).is_err());
            assert!(sessions.append_paragraph(id, "invalid\0").is_err());
            assert!(!sessions.info(id)?.dirty);
            let reopened = OfficeDocument::open(&path)?;
            assert_eq!(reopened.paragraphs().len(), 2);
            assert_eq!(reopened.paragraphs()[0].runs()[0].text(), "前插");
            assert_eq!(reopened.paragraphs()[1].runs()[0].text(), "追加");
            sessions.append_paragraph(id, "未保存")?;
            assert!(sessions
                .save_to(id, folder.path().join(format!("missing/new.{extension}")))
                .is_err());
            assert!(sessions.info(id)?.dirty);
            assert_eq!(sessions.info(id)?.path.as_deref(), Some(path.as_path()));
            assert_eq!(OfficeDocument::open(path)?.paragraphs().len(), 2);
            sessions.close(id)?;
            assert!(sessions.append_paragraph(id, "closed").is_err());
        }
        let workbook = sessions.create_workbook(folder.path().join("book.xlsx"), "Sheet1")?;
        assert!(matches!(
            sessions.append_paragraph(workbook, "wrong kind"),
            Err(OfficeSessionError::WrongDocumentKind(_))
        ));
        assert!(!sessions.info(workbook)?.dirty);
        Ok(())
    }

    #[test]
    fn test_text_sessions_isolate_edits_and_do_not_reuse_closed_ids(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let mut sessions = OfficeSessions::default();
        let docx = sessions.create_text(OfficeFormat::Docx)?;
        let odt = sessions.create_text(OfficeFormat::Odt)?;
        assert_ne!(docx, odt);
        assert_eq!(sessions.len(), 2);
        assert!(!sessions.info(docx)?.dirty);
        assert!(sessions.info(docx)?.path.is_none());
        sessions.replace_run_text(docx, 0, 0, "文档一 <&>")?;
        sessions.replace_run_text(odt, 0, 0, "文档二 Ω")?;
        assert!(sessions.info(docx)?.dirty);
        assert!(matches!(
            sessions.save(docx),
            Err(OfficeSessionError::PathRequired(_))
        ));
        assert!(sessions.info(docx)?.dirty);
        let a = folder.path().join("one.DOCX");
        let b = folder.path().join("two.odt");
        sessions.save_to(docx, &a)?;
        sessions.save_to(odt, &b)?;
        assert_eq!(sessions.info(docx)?.path.as_deref(), Some(a.as_path()));
        assert!(!sessions.info(docx)?.dirty);
        assert_eq!(
            OfficeDocument::open(&a)?.paragraphs()[0].runs()[0].text(),
            "文档一 <&>"
        );
        assert_eq!(
            OfficeDocument::open(&b)?.paragraphs()[0].plain_text(),
            "文档二 Ω"
        );
        let mut archive = ZipArchive::new(fs::File::open(&b)?)?;
        let mut saved_odt = String::new();
        archive
            .by_name("content.xml")?
            .read_to_string(&mut saved_odt)?;
        let saved_content = roxmltree::Document::parse(&saved_odt)?;
        let text_ns = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";
        assert_eq!(
            saved_content
                .descendants()
                .filter(|node| node.has_tag_name((text_ns, "s")))
                .count(),
            1,
            "the single edited ODT space must persist as one text:s element"
        );
        sessions.replace_run_text(docx, 0, 0, "修改一")?;
        sessions.save(docx)?;
        sessions.close(docx)?;
        assert!(matches!(
            sessions.document(docx),
            Err(OfficeSessionError::UnknownSession(_))
        ));
        let reopened = sessions.open(&a)?;
        assert!(reopened > docx && reopened > odt);
        match sessions.document(reopened)? {
            OfficeSessionDocument::Text(document) => {
                assert_eq!(document.paragraphs()[0].runs()[0].text(), "修改一")
            }
            _ => panic!("expected text document"),
        }
        assert_eq!(sessions.info(reopened)?.format, OfficeSessionFormat::Docx);
        assert!(!sessions.info(reopened)?.dirty);
        sessions.close(odt)?;
        sessions.close(reopened)?;
        assert!(sessions.is_empty());
        Ok(())
    }

    #[test]
    fn test_workbook_sessions_edit_calculate_save_and_reopen(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let path = folder.path().join("budget.xlsx");
        let mut sessions = OfficeSessions::default();
        let id = sessions.create_workbook(&path, "预算")?;
        assert!(path.is_file());
        assert!(!sessions.info(id)?.dirty);
        assert!(sessions.replace_run_text(id, 0, 0, "wrong kind").is_err());
        assert!(!sessions.info(id)?.dirty);
        sessions.set_cell(id, "预算", "A1", CellValue::Number(12.5))?;
        sessions.set_cell(id, "预算", "A2", CellValue::Number(7.5))?;
        sessions.set_cell(id, "预算", "B1", CellValue::Text("收入".into()))?;
        sessions.set_cell(id, "预算", "B2", CellValue::Boolean(true))?;
        sessions.set_cell(id, "预算", "C1", CellValue::Formula("SUM(A1:A2)*2".into()))?;
        assert_eq!(
            sessions.evaluate_cell(id, "预算", "C1")?,
            ComputedValue::Number(40.0)
        );
        assert!(sessions.info(id)?.dirty);
        sessions.save(id)?;
        let original = fs::read(&path)?;
        assert!(sessions.create_workbook(&path, "覆盖").is_err());
        assert_eq!(fs::read(&path)?, original);
        assert_eq!(sessions.len(), 1);
        sessions.close(id)?;
        let opened = sessions.open(&path)?;
        assert_eq!(sessions.info(opened)?.format, OfficeSessionFormat::Xlsx);
        assert_eq!(
            sessions.evaluate_cell(opened, "预算", "C1")?,
            ComputedValue::Number(40.0)
        );
        assert!(sessions
            .set_cell(opened, "预算", "A0", CellValue::Number(1.0))
            .is_err());
        assert!(!sessions.info(opened)?.dirty);
        assert!(sessions
            .set_cell(opened, "预算", "A1", CellValue::Number(f64::NAN))
            .is_err());
        assert!(!sessions.info(opened)?.dirty);
        assert!(sessions
            .set_cell(opened, "预算", "C1", CellValue::Formula("".into()))
            .is_err());
        assert!(!sessions.info(opened)?.dirty);
        sessions.set_cell(opened, "预算", "A2", CellValue::Number(10.0))?;
        sessions.set_cell(opened, "预算", "B1", CellValue::Blank)?;
        let copy = folder.path().join("copy.xlsx");
        sessions.save_to(opened, &copy)?;
        assert_eq!(sessions.info(opened)?.path.as_deref(), Some(copy.as_path()));
        assert_eq!(
            Spreadsheet::open(&copy)?.evaluate_cell("预算", "C1")?,
            ComputedValue::Number(45.0)
        );
        assert_eq!(
            Spreadsheet::open(&copy)?.evaluate_cell("预算", "B1")?,
            ComputedValue::Blank
        );
        assert_eq!(
            Spreadsheet::open(&path)?.evaluate_cell("预算", "C1")?,
            ComputedValue::Number(40.0)
        );
        Ok(())
    }

    #[test]
    fn test_failed_saves_preserve_session_state_and_existing_files(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let mut sessions = OfficeSessions::default();
        let id = sessions.create_text(OfficeFormat::Docx)?;
        let original = folder.path().join("original.docx");
        sessions.save_to(id, &original)?;
        let original_bytes = fs::read(&original)?;
        sessions.replace_run_text(id, 0, 0, "未保存内容")?;
        let wrong = folder.path().join("wrong.odt");
        fs::write(&wrong, b"existing file")?;
        assert!(matches!(
            sessions.save_to(id, &wrong),
            Err(OfficeSessionError::WrongOutputFormat { .. })
        ));
        assert_eq!(fs::read(&wrong)?, b"existing file");
        let missing_parent = folder.path().join("missing/unsaved.docx");
        assert!(sessions.save_to(id, &missing_parent).is_err());
        let directory = folder.path().join("directory.docx");
        fs::create_dir(&directory)?;
        assert!(sessions.save_to(id, &directory).is_err());
        assert!(sessions.info(id)?.dirty);
        assert_eq!(sessions.info(id)?.path.as_deref(), Some(original.as_path()));
        assert_eq!(fs::read(&original)?, original_bytes);
        sessions.save(id)?;
        assert!(!sessions.info(id)?.dirty);
        assert_eq!(
            OfficeDocument::open(&original)?.paragraphs()[0].runs()[0].text(),
            "未保存内容"
        );
        let book_path = folder.path().join("book.xlsx");
        let book = sessions.create_workbook(&book_path, "Sheet1")?;
        let book_bytes = fs::read(&book_path)?;
        sessions.set_cell(book, "Sheet1", "A1", CellValue::Number(99.0))?;
        assert!(sessions.save_to(book, &original).is_err());
        assert!(sessions
            .save_to(book, folder.path().join("missing/book.xlsx"))
            .is_err());
        assert!(sessions.info(book)?.dirty);
        assert_eq!(
            sessions.info(book)?.path.as_deref(),
            Some(book_path.as_path())
        );
        assert_eq!(fs::read(&book_path)?, book_bytes);
        Ok(())
    }

    #[test]
    fn test_invalid_opens_and_edits_do_not_create_or_dirty_sessions(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let mut sessions = OfficeSessions::default();
        assert!(sessions.open(folder.path().join("absent.docx")).is_err());
        assert!(sessions.open(folder.path().join("absent.xlsx")).is_err());
        let invalid = folder.path().join("invalid.docx");
        fs::write(&invalid, b"invalid ZIP")?;
        assert!(sessions.open(&invalid).is_err());
        assert!(sessions
            .open(folder.path().join("unsupported.doc"))
            .is_err());
        assert!(sessions
            .create_workbook(folder.path().join("wrong.docx"), "Sheet1")
            .is_err());
        assert!(!folder.path().join("wrong.docx").exists());
        assert!(sessions.is_empty());
        assert!(sessions.close(123).is_err());
        assert!(sessions.save(123).is_err());
        assert!(sessions.info(123).is_err());
        let id = sessions.create_text(OfficeFormat::Odt)?;
        assert!(sessions.replace_run_text(id, 10, 0, "invalid run").is_err());
        assert!(sessions
            .set_cell(id, "Sheet1", "A1", CellValue::Number(1.0))
            .is_err());
        assert!(sessions.evaluate_cell(id, "Sheet1", "A1").is_err());
        assert!(!sessions.info(id)?.dirty);
        Ok(())
    }
}
