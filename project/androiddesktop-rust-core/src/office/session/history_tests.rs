use super::*;
use tempfile::tempdir;

fn text(sessions: &OfficeSessions, id: u64, paragraph: usize) -> String {
    match sessions.document(id).unwrap() {
        OfficeSessionDocument::Text(document) => document.paragraphs()[paragraph].plain_text(),
        _ => panic!("expected a text document"),
    }
}

#[test]
fn undo_redo_text_tracks_saved_state_and_discarded_branches() -> OfficeSessionResult<()> {
    let folder = tempdir().unwrap();
    for (format, extension) in [(OfficeFormat::Docx, "docx"), (OfficeFormat::Odt, "odt")] {
        let mut sessions = OfficeSessions::default();
        let id = sessions.create_text(format)?;
        assert!(!sessions.info(id)?.can_undo);
        assert!(!sessions.undo(id)?);
        sessions.replace_run_text(id, 0, 0, "猫😀")?;
        let saved = folder.path().join(format!("saved.{extension}"));
        sessions.save_to(id, &saved)?;
        sessions.replace_text_range(id, 0, 3, 3, "Ω")?;
        let revision = sessions.info(id)?.revision;
        assert!(sessions.undo(id)?);
        assert_eq!(text(&sessions, id, 0), "猫😀");
        assert!(!sessions.info(id)?.dirty);
        assert!(sessions.info(id)?.revision > revision);
        assert!(sessions
            .save_to(id, folder.path().join(format!("missing/file.{extension}")))
            .is_err());
        assert!(!sessions.info(id)?.dirty);
        assert!(sessions.info(id)?.can_redo);
        assert!(sessions.undo(id)?);
        assert_eq!(text(&sessions, id, 0), "");
        assert!(sessions.info(id)?.dirty);
        assert!(sessions.redo(id)?);
        assert!(!sessions.info(id)?.dirty);
        sessions.replace_run_text(id, 0, 0, "new branch")?;
        assert!(!sessions.info(id)?.can_redo);
        assert!(!sessions.redo(id)?);
        assert!(sessions.info(id)?.dirty);
        assert_eq!(sessions.info(id)?.path.as_deref(), Some(saved.as_path()));
    }
    Ok(())
}

#[test]
fn undo_text_structure_controls_and_failed_edits_preserve_redo() -> OfficeSessionResult<()> {
    for format in [OfficeFormat::Docx, OfficeFormat::Odt] {
        let mut sessions = OfficeSessions::default();
        let id = sessions.create_text(format)?;
        let other = sessions.create_text(format)?;
        sessions.replace_run_text(id, 0, 0, "A😀\tB")?;
        sessions.append_paragraph(id, "second")?;
        sessions.insert_paragraph_before(id, 1, "middle")?;
        sessions.remove_paragraph(id, 0)?;
        assert!(sessions.undo(id)?);
        assert_eq!(text(&sessions, id, 0), "A😀\tB");
        assert_eq!(text(&sessions, id, 1), "middle");
        assert!(sessions.undo(id)?);
        assert_eq!(text(&sessions, id, 1), "second");
        let revision = sessions.info(id)?.revision;
        assert!(sessions.replace_text_range(id, 0, 2, 2, "bad").is_err());
        let same_run = match sessions.document(id)? {
            OfficeSessionDocument::Text(document) => {
                document.paragraphs()[0].runs()[0].text().to_owned()
            }
            _ => unreachable!(),
        };
        sessions.replace_run_text(id, 0, 0, same_run)?;
        sessions.replace_text_range(id, 0, 0, 0, "")?;
        assert_eq!(sessions.info(id)?.revision, revision);
        assert!(sessions.info(id)?.can_redo);
        assert!(sessions.redo(id)?);
        assert_eq!(text(&sessions, id, 1), "middle");
        assert!(sessions.undo(id)?);
        assert!(sessions.undo(id)?);
        assert!(sessions.undo(id)?);
        assert_eq!(text(&sessions, id, 0), "");
        assert!(sessions.redo(id)?);
        assert_eq!(text(&sessions, id, 0), "A😀\tB");
        assert!(!sessions.info(other)?.dirty);
        assert!(!sessions.info(other)?.can_undo);
    }
    Ok(())
}

#[test]
fn undo_run_deltas_keep_unicode_character_boundaries() -> OfficeSessionResult<()> {
    let mut sessions = OfficeSessions::default();
    let id = sessions.create_text(OfficeFormat::Docx)?;
    sessions.replace_run_text(id, 0, 0, "é😀尾")?;
    sessions.replace_run_text(id, 0, 0, "ê😀尾")?;
    assert!(sessions.undo(id)?);
    assert_eq!(text(&sessions, id, 0), "é😀尾");
    assert!(sessions.redo(id)?);
    assert_eq!(text(&sessions, id, 0), "ê😀尾");
    Ok(())
}

#[test]
fn undo_typing_history_retains_deltas_not_whole_runs() -> OfficeSessionResult<()> {
    let mut sessions = OfficeSessions::default();
    let id = sessions.create_text(OfficeFormat::Docx)?;
    let size = 128 * 1024;
    sessions.replace_run_text(id, 0, 0, "a".repeat(size))?;
    for index in 0..140 {
        sessions.replace_text_range(id, 0, size + index, size + index, "x")?;
    }
    assert!(sessions.session(id)?.history.retained_bytes() < 64 * 1024);
    for _ in 0..128 {
        assert!(sessions.undo(id)?);
    }
    assert!(!sessions.undo(id)?);
    assert_eq!(text(&sessions, id, 0).len(), size + 12);
    Ok(())
}

#[test]
fn undo_history_keeps_latest_edit_when_it_exceeds_soft_budget() -> OfficeSessionResult<()> {
    let mut sessions = OfficeSessions::default();
    let id = sessions.create_text(OfficeFormat::Docx)?;
    let size = 9 * 1024 * 1024;
    sessions.replace_run_text(id, 0, 0, "a".repeat(size))?;
    assert!(sessions.session(id)?.history.retained_bytes() > 8 * 1024 * 1024);
    assert!(sessions.undo(id)?);
    assert_eq!(text(&sessions, id, 0), "");
    assert!(sessions.redo(id)?);
    sessions.replace_text_range(id, 0, size, size, "x")?;
    assert!(sessions.undo(id)?);
    assert_eq!(text(&sessions, id, 0).len(), size);
    assert!(!sessions.undo(id)?);
    Ok(())
}

#[test]
fn undo_workbook_after_overwrite_save_restores_missing_cell_and_value() -> OfficeSessionResult<()> {
    let folder = tempdir().unwrap();
    let path = folder.path().join("book.xlsx");
    let mut sessions = OfficeSessions::default();
    let id = sessions.create_workbook(&path, "Sheet1")?;
    sessions.set_cell(id, "Sheet1", "A1", CellValue::Number(12.0))?;
    sessions.save(id)?;
    sessions.set_cell(id, "Sheet1", "A1", CellValue::Number(24.0))?;
    sessions.save(id)?;
    assert!(sessions.undo(id)?);
    assert!(sessions.info(id)?.dirty);
    sessions.save(id)?;
    let book = Spreadsheet::open(&path)?;
    assert_eq!(
        book.sheet("Sheet1").unwrap().cell("A1")?.value(),
        &CellValue::Number(12.0)
    );
    assert!(sessions.undo(id)?);
    sessions.save(id)?;
    let book = Spreadsheet::open(&path)?;
    assert!(book.sheet("Sheet1").unwrap().cell("A1").is_err());
    assert!(sessions.redo(id)?);
    sessions.save(id)?;
    assert!(!sessions.info(id)?.dirty);
    sessions.set_cell(id, "Sheet1", "Z99", CellValue::Blank)?;
    assert!(sessions.info(id)?.can_redo);
    assert!(!sessions.info(id)?.dirty);
    sessions.close(id)?;
    assert!(sessions.undo(id).is_err());
    Ok(())
}

#[test]
fn save_as_workbook_keeps_working_after_source_removal_with_undo() -> OfficeSessionResult<()> {
    let folder = tempdir().unwrap();
    let source = folder.path().join("source.xlsx");
    let saved = folder.path().join("renamed.xlsx");
    let mut sessions = OfficeSessions::default();
    let id = sessions.create_workbook(&source, "Sheet1")?;
    sessions.set_cell(id, "Sheet1", "A1", CellValue::Text("source & 猫".into()))?;
    sessions.save_to(id, &saved)?;
    std::fs::remove_file(&source).unwrap();
    sessions.set_cell(id, "Sheet1", "A1", CellValue::Number(9.0))?;
    sessions.save(id)?;
    assert!(sessions.undo(id)?);
    assert!(sessions.info(id)?.dirty);
    sessions.save(id)?;
    assert_eq!(sessions.info(id)?.path.as_deref(), Some(saved.as_path()));
    assert!(!sessions.info(id)?.dirty);
    assert!(sessions.info(id)?.can_redo);
    let book = Spreadsheet::open(&saved)?;
    assert_eq!(
        book.sheet("Sheet1").unwrap().cell("A1")?.value(),
        &CellValue::Text("source & 猫".into())
    );
    assert!(!source.exists());
    Ok(())
}
