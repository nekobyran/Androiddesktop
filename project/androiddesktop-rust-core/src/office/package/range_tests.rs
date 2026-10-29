use super::*;
use crate::office::{OfficeControlKind, OfficeInline};
use tempfile::tempdir;

fn fixture(format: OfficeFormat, xml: &str) -> OfficeResult<OfficeDocument> {
    let package = blank_package(format)?;
    let mut source = ZipArchive::new(Cursor::new(package.as_ref()))?;
    let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
    for index in 0..source.len() {
        let entry = source.by_index(index)?;
        if entry.name() == format.part_name() {
            writer.start_file(entry.name(), SimpleFileOptions::default())?;
            writer.write_all(xml.as_bytes())?;
        } else {
            writer.raw_copy_file(entry)?;
        }
    }
    OfficeDocument::from_package(format, writer.finish()?.into_inner().into())
}

#[test]
fn range_unicode_replace_in_word_and_odt() -> OfficeResult<()> {
    let mut word = OfficeDocument::create(OfficeFormat::Docx)?;
    assert_eq!(word.append_paragraph("A😀\tB")?, 1);
    assert_eq!(word.paragraphs()[1].plain_text(), "A😀\tB");
    word.replace_text_range(1, 1, 3, "猫")?;
    assert_eq!(word.paragraphs()[1].plain_text(), "A猫\tB");
    assert_eq!(word.paragraphs()[1].utf16_len(), 4);

    let mut odt = OfficeDocument::create(OfficeFormat::Odt)?;
    assert_eq!(odt.append_paragraph("A😀\tB")?, 1);
    assert_eq!(odt.paragraphs()[1].plain_text(), "A😀\tB");
    odt.replace_text_range(1, 1, 3, "猫")?;
    assert_eq!(odt.paragraphs()[1].plain_text(), "A猫\tB");
    assert_eq!(odt.paragraphs()[1].utf16_len(), 4);
    Ok(())
}

#[test]
fn range_rejects_half_surrogate_and_invalid_bounds_without_mutating() -> OfficeResult<()> {
    let mut document = OfficeDocument::create(OfficeFormat::Docx)?;
    document.append_paragraph("A😀\tB")?;
    let revision = document.revision();
    let snapshot = document.snapshot().revision();

    assert!(document.replace_text_range(1, 1, 2, "x").is_err());
    assert!(document.replace_text_range(1, 2, 1, "x").is_err());
    assert!(document.replace_text_range(1, 0, 99, "x").is_err());
    assert!(document.replace_text_range(9, 0, 0, "x").is_err());
    assert_eq!(document.paragraphs()[1].plain_text(), "A😀\tB");
    assert_eq!(document.revision(), revision);
    assert_eq!(document.snapshot().revision(), snapshot);
    Ok(())
}

#[test]
fn range_empty_selection_is_a_noop_but_surrogate_boundary_still_fails() -> OfficeResult<()> {
    let mut document = OfficeDocument::create(OfficeFormat::Docx)?;
    document.append_paragraph("A😀\tB")?;
    let revision = document.revision();

    document.replace_text_range(1, 3, 3, "")?;
    assert_eq!(document.revision(), revision);
    assert_eq!(document.paragraphs()[1].plain_text(), "A😀\tB");

    assert!(document.replace_text_range(1, 1, 2, "").is_err());
    assert!(document.replace_text_range(1, 2, 1, "").is_err());
    assert!(document.replace_text_range(1, 2, 2, "").is_err());
    assert_eq!(document.revision(), revision);
    assert_eq!(document.paragraphs()[1].plain_text(), "A😀\tB");
    Ok(())
}

#[test]
fn range_across_word_runs_keeps_unselected_text_and_run_properties() -> OfficeResult<()> {
    let xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>粗体</w:t></w:r><w:r><w:rPr><w:i/></w:rPr><w:t>斜体</w:t></w:r></w:p></w:body></w:document>"#
    );
    let mut document = fixture(OfficeFormat::Docx, &xml)?;
    assert_eq!(document.paragraphs()[0].plain_text(), "粗体斜体");

    document.replace_text_range(0, 1, 3, "新")?;
    let paragraph = &document.paragraphs()[0];
    assert_eq!(paragraph.plain_text(), "粗新体");

    let bold = paragraph
        .runs()
        .iter()
        .find(|run| run.text().contains('粗'))
        .expect("unselected bold text must stay in a run");
    assert!(bold.formatting_xml().unwrap_or_default().contains("w:b"));

    let italic = paragraph
        .runs()
        .iter()
        .find(|run| run.text().contains('体'))
        .expect("unselected italic text must stay in a run");
    assert!(italic.formatting_xml().unwrap_or_default().contains("w:i"));

    let inserted = paragraph
        .runs()
        .iter()
        .find(|run| run.text().contains('新'))
        .expect("replacement text must be addressable as a run");
    assert!(inserted
        .formatting_xml()
        .unwrap_or_default()
        .contains("w:b"));
    Ok(())
}

fn count_matches(haystack: &str, needle: &str) -> usize {
    haystack.match_indices(needle).count()
}

fn read_part(path: &Path, name: &str) -> OfficeResult<String> {
    let mut archive = ZipArchive::new(fs::File::open(path)?)?;
    let mut xml = String::new();
    archive.by_name(name)?.read_to_string(&mut xml)?;
    Ok(xml)
}

#[test]
fn range_keeps_word_comment_pi_and_cdata_single_copy_after_roundtrip() -> OfficeResult<()> {
    let xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve">前&amp;<!-- keep-comment --><?keep-note pi?><![CDATA[猫<&]]>后</w:t></w:r></w:p></w:body></w:document>"#
    );
    let mut document = fixture(OfficeFormat::Docx, &xml)?;
    assert_eq!(document.paragraphs().len(), 1);
    assert_eq!(document.paragraphs()[0].plain_text(), "前&猫<&后");
    assert_eq!(document.paragraphs()[0].runs().len(), 2);

    document.replace_run_text(0, 0, "甲")?;
    let length = document.paragraphs()[0].utf16_len();
    document.replace_text_range(0, 0, length, "新😀")?;
    assert_eq!(document.paragraphs()[0].plain_text(), "新😀");

    let folder = tempdir()?;
    let path = folder.path().join("range-comment.docx");
    document.save_to(&path)?;
    let saved = read_part(&path, "word/document.xml")?;
    assert_eq!(count_matches(&saved, "keep-comment"), 1);
    assert_eq!(count_matches(&saved, "keep-note"), 1);
    assert_eq!(count_matches(&saved, "<![CDATA["), 0);
    let reopened = OfficeDocument::open(&path)?;
    assert_eq!(reopened.paragraphs()[0].plain_text(), "新😀");
    Ok(())
}

fn odt_space_counts(paragraph: &OfficeParagraph) -> Vec<(usize, Option<String>)> {
    paragraph
        .inlines()
        .iter()
        .filter_map(|inline| match inline {
            OfficeInline::Control(control) if control.kind() == OfficeControlKind::Space => {
                Some((control.count(), control.style_name().map(str::to_owned)))
            }
            _ => None,
        })
        .collect()
}

#[test]
fn range_splits_odt_space_run_keeping_attributes_and_span_style() -> OfficeResult<()> {
    let xml = format!(
        r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p text:style-name="Body">A<text:span text:style-name="Emphasis"><text:s text:c="4" text:custom="keep-me"/></text:span>B</text:p></office:text></office:body></office:document-content>"#
    );
    let mut document = fixture(OfficeFormat::Odt, &xml)?;
    assert_eq!(document.paragraphs()[0].plain_text(), "A    B");
    assert_eq!(
        odt_space_counts(&document.paragraphs()[0]),
        vec![(4, Some("Emphasis".to_owned()))]
    );

    document.replace_text_range(0, 2, 4, "X")?;
    let paragraph = &document.paragraphs()[0];
    assert_eq!(paragraph.plain_text(), "A X B");
    let remaining = odt_space_counts(paragraph);
    assert_eq!(remaining.iter().map(|entry| entry.0).sum::<usize>(), 2);
    assert!(remaining
        .iter()
        .all(|entry| entry.1.as_deref() == Some("Emphasis")));

    let folder = tempdir()?;
    let path = folder.path().join("range-space.odt");
    document.save_to(&path)?;
    let saved = read_part(&path, "content.xml")?;
    assert_eq!(count_matches(&saved, r#"text:custom="keep-me""#), 2);
    assert_eq!(count_odt_elements(&saved, "s"), 2);
    let reopened = OfficeDocument::open(&path)?;
    assert_eq!(reopened.paragraphs()[0].plain_text(), "A X B");
    assert!(odt_space_counts(&reopened.paragraphs()[0])
        .iter()
        .all(|entry| entry.1.as_deref() == Some("Emphasis")));
    Ok(())
}

fn assert_controls_outside_word_text(xml: &str) {
    let mut offset = 0;
    while let Some(relative) = xml[offset..].find("<w:t") {
        let start = offset + relative;
        let boundary = xml[start + 4..].chars().next();
        let is_text_tag =
            matches!(boundary, Some('>') | Some('/')) || boundary.is_some_and(char::is_whitespace);
        if !is_text_tag {
            offset = start + 4;
            continue;
        }
        let open_end = xml[start..].find('>').expect("w:t opening tag") + start;
        if xml[start..open_end].trim_end().ends_with('/') {
            offset = open_end + 1;
            continue;
        }
        let close = xml[open_end..]
            .find("</w:t>")
            .map(|index| index + open_end)
            .unwrap_or(xml.len());
        let contents = &xml[open_end + 1..close];
        assert!(
            !contents.contains("<w:tab") && !contents.contains("<w:br"),
            "controls must stay siblings of w:t: {contents}"
        );
        offset = close.saturating_add(6);
    }
}

fn count_word_controls(xml: &str, name: &str) -> usize {
    let parsed = Document::parse(xml).expect("saved Word XML must parse");
    parsed
        .descendants()
        .skip(1)
        .filter(|node| node.has_tag_name((WORD_NS, name)))
        .count()
}

fn count_odt_elements(xml: &str, name: &str) -> usize {
    let parsed = Document::parse(xml).expect("saved ODT XML must parse");
    parsed
        .descendants()
        .skip(1)
        .filter(|node| node.has_tag_name((TEXT_NS, name)))
        .count()
}

#[test]
fn range_writes_empty_and_self_closing_paragraph_containers() -> OfficeResult<()> {
    let word_xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p/><w:p><w:r><w:rPr><w:b/></w:rPr><w:t/></w:r></w:p><w:p><w:r><w:rPr><w:i/></w:rPr><w:t/></w:r></w:p></w:body></w:document>"#
    );
    let mut word = fixture(OfficeFormat::Docx, &word_xml)?;
    for paragraph in 0..3 {
        word.replace_text_range(paragraph, 0, 0, "猫\t\n")?;
        assert_eq!(word.paragraphs()[paragraph].plain_text(), "猫\t\n");
    }
    let folder = tempdir()?;
    let word_path = folder.path().join("empty.docx");
    word.save_to(&word_path)?;
    let saved_word = read_part(&word_path, "word/document.xml")?;
    assert_eq!(count_word_controls(&saved_word, "tab"), 3);
    assert_eq!(count_word_controls(&saved_word, "br"), 3);
    assert_controls_outside_word_text(&saved_word);
    let reopened_word = OfficeDocument::open(&word_path)?;
    for paragraph in 0..3 {
        assert_eq!(reopened_word.paragraphs()[paragraph].plain_text(), "猫\t\n");
    }
    assert!(reopened_word.paragraphs()[1]
        .runs()
        .iter()
        .any(|run| run.formatting_xml().unwrap_or_default().contains("w:b")));
    assert!(reopened_word.paragraphs()[2]
        .runs()
        .iter()
        .any(|run| run.formatting_xml().unwrap_or_default().contains("w:i")));

    let odt_xml = format!(
        r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p text:style-name="Body"/><text:p text:style-name="Body"><text:span text:style-name="Strong"/></text:p></office:text></office:body></office:document-content>"#
    );
    let mut odt = fixture(OfficeFormat::Odt, &odt_xml)?;
    assert!(odt.paragraphs()[0].runs().is_empty());
    assert!(odt.paragraphs()[1].runs().is_empty());
    for paragraph in 0..2 {
        odt.replace_text_range(paragraph, 0, 0, "猫\t\n")?;
        assert_eq!(odt.paragraphs()[paragraph].plain_text(), "猫\t\n");
        assert_eq!(odt.paragraphs()[paragraph].style_name(), Some("Body"));
    }
    assert!(odt.paragraphs()[0]
        .runs()
        .iter()
        .all(|run| run.style_name().is_none()));
    assert!(odt.paragraphs()[1]
        .runs()
        .iter()
        .any(|run| run.style_name() == Some("Strong") && run.text().contains('猫')));
    let odt_path = folder.path().join("empty.odt");
    odt.save_to(&odt_path)?;
    let saved_odt = read_part(&odt_path, "content.xml")?;
    assert!(saved_odt.contains("Strong") && saved_odt.contains("<text:tab"));
    let reopened_odt = OfficeDocument::open(&odt_path)?;
    for paragraph in 0..2 {
        assert_eq!(reopened_odt.paragraphs()[paragraph].plain_text(), "猫\t\n");
    }
    assert!(reopened_odt.paragraphs()[1]
        .runs()
        .iter()
        .any(|run| run.style_name() == Some("Strong") && run.text().contains('猫')));

    let mut consecutive = fixture(OfficeFormat::Docx, &word_xml)?;
    consecutive.replace_text_range(1, 0, 0, "A\t\t\nB")?;
    assert_eq!(consecutive.paragraphs()[1].plain_text(), "A\t\t\nB");
    let consecutive_path = folder.path().join("consecutive.docx");
    consecutive.save_to(&consecutive_path)?;
    let consecutive_xml = read_part(&consecutive_path, "word/document.xml")?;
    assert_eq!(count_word_controls(&consecutive_xml, "tab"), 2);
    assert_eq!(count_word_controls(&consecutive_xml, "br"), 1);
    assert_controls_outside_word_text(&consecutive_xml);
    assert_eq!(
        OfficeDocument::open(&consecutive_path)?.paragraphs()[1].plain_text(),
        "A\t\t\nB"
    );

    let mut control_only = OfficeDocument::create(OfficeFormat::Odt)?;
    assert_eq!(control_only.append_paragraph("\t\n")?, 1);
    assert_eq!(control_only.paragraphs()[1].plain_text(), "\t\n");
    control_only.replace_text_range(1, 2, 2, "X")?;
    assert_eq!(control_only.paragraphs()[1].plain_text(), "\t\nX");
    let control_path = folder.path().join("control-only.odt");
    control_only.save_to(&control_path)?;
    assert_eq!(
        OfficeDocument::open(&control_path)?.paragraphs()[1].plain_text(),
        "\t\nX"
    );
    Ok(())
}

#[test]
fn range_across_controls_keeps_bookmarks_drawings_and_opaque_parts() -> OfficeResult<()> {
    let xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>前</w:t><w:tab/><w:br/><w:t>后</w:t></w:r><w:bookmarkStart w:id="7" w:name="mark"/><w:r><w:drawing><wp:inline xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"><wp:extent cx="10" cy="10"/></wp:inline></w:drawing></w:r><w:bookmarkEnd w:id="7"/></w:p></w:body></w:document>"#
    );
    let package = blank_package(OfficeFormat::Docx)?;
    let mut source = ZipArchive::new(Cursor::new(package.as_ref()))?;
    let mut writer = ZipWriter::new(Cursor::new(Vec::new()));
    for index in 0..source.len() {
        let entry = source.by_index(index)?;
        if entry.name() == OfficeFormat::Docx.part_name() {
            writer.start_file(entry.name(), SimpleFileOptions::default())?;
            writer.write_all(xml.as_bytes())?;
        } else {
            writer.raw_copy_file(entry)?;
        }
    }
    writer.start_file("word/media/opaque.bin", SimpleFileOptions::default())?;
    writer.write_all(&[9, 7, 5, 3])?;
    let mut document =
        OfficeDocument::from_package(OfficeFormat::Docx, writer.finish()?.into_inner().into())?;
    assert_eq!(document.paragraphs()[0].plain_text(), "前\t\n后");

    document.replace_text_range(0, 0, 3, "换")?;
    assert_eq!(document.paragraphs()[0].plain_text(), "换后");
    let folder = tempdir()?;
    let path = folder.path().join("controls.docx");
    document.save_to(&path)?;
    let saved = read_part(&path, "word/document.xml")?;
    assert!(saved.contains(r#"w:name="mark""#));
    assert!(saved.contains("<wp:inline"));
    assert!(saved.contains(r#"w:id="7""#));
    assert_controls_outside_word_text(&saved);
    let mut archive = ZipArchive::new(fs::File::open(&path)?)?;
    let mut opaque = Vec::new();
    archive
        .by_name("word/media/opaque.bin")?
        .read_to_end(&mut opaque)?;
    assert_eq!(opaque, [9, 7, 5, 3]);
    assert_eq!(
        OfficeDocument::open(&path)?.paragraphs()[0].plain_text(),
        "换后"
    );
    Ok(())
}

#[test]
fn range_repeated_edits_stay_in_lazy_edit_map_with_unchanged_source_xml() -> OfficeResult<()> {
    let xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>起点</w:t></w:r></w:p></w:body></w:document>"#
    );
    let mut document = fixture(OfficeFormat::Docx, &xml)?;
    let style = document.paragraphs()[0].runs()[0]
        .formatting_xml()
        .map(str::to_owned);
    for index in 0..20 {
        document.replace_text_range(0, 0, 0, if index % 2 == 0 { "甲" } else { "乙" })?;
        assert_eq!(document.paragraphs()[0].runs().len(), 1);
        assert_eq!(
            document.paragraphs()[0].runs()[0]
                .formatting_xml()
                .map(str::to_owned),
            style
        );
    }
    assert_eq!(document.xml, xml);
    assert!(!document.xml_changed);
    assert_eq!(document.edits.len(), 1);
    let mut expected = String::new();
    for index in (0..20).rev() {
        expected.push(if index % 2 == 0 { '甲' } else { '乙' });
    }
    expected.push_str("起点");
    assert_eq!(document.paragraphs()[0].plain_text(), expected);
    Ok(())
}

#[test]
fn range_keeps_unselected_carriage_return_in_both_formats() -> OfficeResult<()> {
    let folder = tempdir()?;
    let word_xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>P&#13;Q</w:t></w:r></w:p></w:body></w:document>"#
    );
    let odt_xml = format!(
        r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p>P&#13;Q</text:p></office:text></office:body></office:document-content>"#
    );
    for (format, xml, part, name) in [
        (OfficeFormat::Docx, word_xml, "word/document.xml", "cr.docx"),
        (OfficeFormat::Odt, odt_xml, "content.xml", "cr.odt"),
    ] {
        let mut document = fixture(format, &xml)?;
        assert_eq!(document.paragraphs()[0].plain_text(), "P\rQ");
        document.replace_text_range(0, 2, 3, "X")?;
        assert_eq!(document.paragraphs()[0].plain_text(), "P\rX");
        let path = folder.path().join(name);
        document.save_to(&path)?;
        let saved = read_part(&path, part)?;
        assert!(
            saved.contains("P&#13;X"),
            "unselected CR must stay an escaped carriage return: {saved}"
        );
        assert_eq!(
            OfficeDocument::open(&path)?.paragraphs()[0].plain_text(),
            "P\rX"
        );
    }
    Ok(())
}

#[test]
fn range_odt_body_ignores_annotation_content_and_preserves_it() -> OfficeResult<()> {
    let dc = "http://purl.org/dc/elements/1.1/";
    let xml = format!(
        r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}" xmlns:dc="{dc}"><office:body><office:text><text:p text:style-name="Body">前<office:annotation office:display="true"><dc:creator>AUTHOR</dc:creator><text:p>批注文字</text:p></office:annotation>后</text:p></office:text></office:body></office:document-content>"#
    );
    let mut document = fixture(OfficeFormat::Odt, &xml)?;
    assert_eq!(document.paragraphs()[0].plain_text(), "前后");

    document.replace_text_range(0, 0, 1, "新")?;
    assert_eq!(document.paragraphs()[0].plain_text(), "新后");
    let folder = tempdir()?;
    let path = folder.path().join("annotation.odt");
    document.save_to(&path)?;
    let saved = read_part(&path, "content.xml")?;
    assert!(saved.contains("<dc:creator>AUTHOR</dc:creator>"));
    assert!(saved.contains("<office:annotation"));
    assert!(saved.contains("<text:p>批注文字</text:p>"));
    let reopened = OfficeDocument::open(&path)?;
    assert_eq!(reopened.paragraphs()[0].plain_text(), "新后");
    Ok(())
}

#[test]
fn range_rejects_invalid_xml_characters_without_touching_content() -> OfficeResult<()> {
    let folder = tempdir()?;
    let word_xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>猫😀</w:t></w:r></w:p></w:body></w:document>"#
    );
    let odt_xml = format!(
        r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p>猫😀</text:p></office:text></office:body></office:document-content>"#
    );
    for (format, xml, name) in [
        (OfficeFormat::Docx, word_xml, "invalid.docx"),
        (OfficeFormat::Odt, odt_xml, "invalid.odt"),
    ] {
        let mut document = fixture(format, &xml)?;
        let revision = document.revision();
        for invalid in ["\u{0}", "\u{1}", "\u{fffe}"] {
            let text = format!("A{invalid}B");
            assert!(document.replace_text_range(0, 0, 1, &text).is_err());
            assert!(document.replace_text_range(0, 0, 0, invalid).is_err());
            assert_eq!(document.paragraphs()[0].plain_text(), "猫😀");
            assert_eq!(document.revision(), revision);
            assert_eq!(document.snapshot().revision(), revision);
        }
        let path = folder.path().join(name);
        document.save_to(&path)?;
    }
    Ok(())
}

#[test]
fn range_2000_paragraph_typing_stays_local_per_keystroke() -> OfficeResult<()> {
    let paragraphs = (0..2000)
        .map(|index| format!(r#"<w:p><w:r><w:t>{index} body</w:t></w:r></w:p>"#))
        .collect::<String>();
    let xml =
        format!(r#"<w:document xmlns:w="{WORD_NS}"><w:body>{paragraphs}</w:body></w:document>"#);
    let mut document = fixture(OfficeFormat::Docx, &xml)?;
    let target = 1000usize;
    let start = document.paragraphs()[target].utf16_len();
    let keys = 400usize;
    let started = std::time::Instant::now();
    for step in 0..keys {
        let offset = start + step;
        document.replace_text_range(target, offset, offset, "x")?;
    }
    let elapsed = started.elapsed();
    eprintln!("SELF_OFFICE_TYPE_2000_MS={}", elapsed.as_millis());
    eprintln!(
        "SELF_OFFICE_TYPE_2000_US_PER_KEY={}",
        elapsed.as_micros() / keys as u128
    );
    assert_eq!(document.paragraphs()[target].utf16_len(), start + keys);
    assert_eq!(document.paragraphs()[0].utf16_len(), "0 body".len());
    Ok(())
}

#[test]
fn undo_releases_inserted_media_from_the_live_document() -> OfficeResult<()> {
    const BYTES: &[u8] = b"\x89PNG\r\n\x1a\nrelease-check";
    let folder = tempdir()?;
    let xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>Intro</w:t></w:r></w:p></w:body></w:document>"#
    );
    let mut document = fixture(OfficeFormat::Docx, &xml)?;
    let source = folder.path().join("release.png");
    fs::write(&source, BYTES)?;
    let selection = OfficeSelection::collapsed(OfficeSelectionPoint {
        paragraph: 0,
        offset_utf16: 0,
    });
    let (_, change) = document.recorded_edit(|document| {
        document.insert_image(&selection, &source, "image/png", 20.0, 20.0)
    })?;
    let change = change.expect("picture insertion records history");
    assert_eq!(document.media_part_count(), 1);
    let resource = document.paragraphs()[0].images()[0]
        .resource()
        .expect("picture part")
        .to_owned();
    let exported = folder.path().join("after-undo.png");
    let reexported = folder.path().join("after-redo.png");

    document.restore_change(&change, false)?;
    assert_eq!(document.media_part_count(), 0, "undo drops the new part");
    assert!(
        document.export_media(&resource, &exported).is_err(),
        "undone picture is no longer referenced"
    );

    document.restore_change(&change, true)?;
    assert_eq!(document.media_part_count(), 1, "redo restores the part");
    document.export_media(&resource, &reexported)?;
    assert_eq!(fs::read(&reexported)?, BYTES);

    // Deleting the picture drops the active bytes; the checkpoint keeps them
    // for undo while the live overlay no longer pins them.
    let (_, deletion) =
        document.recorded_edit(|document| document.replace_text_range(0, 0, 1, ""))?;
    assert_eq!(
        document.media_part_count(),
        0,
        "deleted picture leaves the live overlay"
    );
    document.restore_change(deletion.as_ref().expect("recorded"), false)?;
    assert_eq!(document.media_part_count(), 1, "undo brings the bytes back");
    Ok(())
}
