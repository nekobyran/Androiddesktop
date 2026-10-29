pub mod bridge;
mod history;
mod inline;
mod media;
mod package;
mod paragraph_style;
mod session;
mod spreadsheet;
mod structure;
mod style;
mod style_patch;
pub use inline::{OfficeControl, OfficeControlKind, OfficeImage, OfficeInline};
pub use package::selection_edit::{
    OfficeSelection, OfficeSelectionChange, OfficeSelectionEdit, OfficeSelectionPoint,
};
pub use package::{
    OfficeDocument, OfficeError, OfficeFormat, OfficeMediaExport, OfficeParagraph, OfficeResult,
    OfficeSnapshot, OfficeTextRun, ParagraphKind, OBJECT_CHARACTER,
};
pub use paragraph_style::{
    ComputedParagraphStyle, ParagraphAlignment, ParagraphBreak, ParagraphLength,
    ParagraphLineSpacing,
};
pub use session::{
    OfficeSessionDocument, OfficeSessionError, OfficeSessionFormat, OfficeSessionInfo,
    OfficeSessionResult, OfficeSessions,
};
pub use spreadsheet::{
    Cell, CellAddress, CellValue, ComputedValue, Spreadsheet, SpreadsheetError, SpreadsheetResult,
    Worksheet,
};
pub use structure::{OfficeBlock, OfficeCell, OfficeRow, OfficeStructure};
pub use style::ComputedTextStyle;
pub use style_patch::TextStylePatch;

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs::File;
    use std::io::{Read, Write};
    use std::path::Path;
    use std::sync::Mutex;
    use tempfile::tempdir;
    use zip::{write::SimpleFileOptions, CompressionMethod, ZipArchive, ZipWriter};

    static CWD_LOCK: Mutex<()> = Mutex::new(());

    const DOCX_XML: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>
    <w:p><w:pPr><w:pStyle w:val="Title"/></w:pPr>
      <w:r><w:rPr><w:b/><w:color w:val="FF3300"/></w:rPr><w:t>猫 &amp; Ω</w:t></w:r>
      <w:r><w:rPr><w:i/></w:rPr><w:t>second</w:t></w:r>
    </w:p>
    <w:tbl><w:tr><w:tc><w:p><w:r><w:t>表格</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
    <w:sectPr><w:pgSz w:w="11906" w:h="16838"/></w:sectPr>
  </w:body>
</w:document>"#;

    const ODT_XML: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
 xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
  <office:body><office:text>
    <text:h text:style-name="Heading_20_1">标题</text:h>
    <text:p text:style-name="Text_20_body">前奏 <text:span text:style-name="Emphasis">加粗 &amp; Ω</text:span> 后续</text:p>
  </office:text></office:body>
</office:document-content>"#;

    fn make_archive(
        path: &Path,
        primary: &str,
        xml: &str,
        additional: &[(&str, &[u8])],
    ) -> Result<(), Box<dyn std::error::Error>> {
        let output = File::create(path)?;
        let mut zip = ZipWriter::new(output);
        let deflate = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        if primary == "content.xml" {
            zip.start_file(
                "mimetype",
                SimpleFileOptions::default().compression_method(CompressionMethod::Stored),
            )?;
            zip.write_all(b"application/vnd.oasis.opendocument.text")?;
        } else {
            zip.start_file("[Content_Types].xml", deflate)?;
            zip.write_all(
                b"<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>",
            )?;
        }
        zip.start_file(primary, deflate)?;
        zip.write_all(xml.as_bytes())?;
        for (name, bytes) in additional {
            zip.start_file(*name, deflate)?;
            zip.write_all(bytes)?;
        }
        zip.finish()?;
        Ok(())
    }

    fn read_entry(path: &Path, name: &str) -> Result<Vec<u8>, Box<dyn std::error::Error>> {
        let mut zip = ZipArchive::new(File::open(path)?)?;
        let mut bytes = Vec::new();
        zip.by_name(name)?.read_to_end(&mut bytes)?;
        Ok(bytes)
    }

    #[test]
    fn test_docx_edit_retains_structured_runs_and_unknown_parts(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("original.docx");
        let saved = folder.path().join("saved.docx");
        let image = [0, 255, 23, 42, 0, 108];
        let styles = br#"<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:style w:styleId="Custom"/></w:styles>"#;
        make_archive(
            &source,
            "word/document.xml",
            DOCX_XML,
            &[
                ("word/styles.xml", styles),
                ("word/media/picture.bin", &image),
            ],
        )?;

        let mut document = OfficeDocument::open(&source)?;
        assert_eq!(document.format(), OfficeFormat::Docx);
        assert_eq!(document.paragraphs().len(), 2);
        assert_eq!(document.paragraphs()[0].runs().len(), 2);
        assert_eq!(document.paragraphs()[0].runs()[0].text(), "猫 & Ω");
        assert!(document.paragraphs()[0]
            .formatting_xml()
            .unwrap()
            .contains("w:pStyle"));
        assert!(document.paragraphs()[0].runs()[0]
            .formatting_xml()
            .unwrap()
            .contains("<w:b/>"));

        document.replace_run_text(0, 0, "猫咪 <&> α ")?;
        document.save_to(&saved)?;
        let reopened = OfficeDocument::open(&saved)?;
        assert_eq!(reopened.paragraphs()[0].runs()[0].text(), "猫咪 <&> α ");
        assert_eq!(reopened.paragraphs()[0].runs()[1].text(), "second");
        assert_eq!(reopened.paragraphs()[1].runs()[0].text(), "表格");
        let saved_xml = String::from_utf8(read_entry(&saved, "word/document.xml")?)?;
        assert!(saved_xml.contains("<w:rPr><w:b/><w:color w:val=\"FF3300\"/></w:rPr>"));
        assert!(saved_xml.contains("<w:tbl>"));
        assert!(saved_xml.contains("<w:sectPr>"));
        assert!(saved_xml.contains("<w:t xml:space=\"preserve\">猫咪 &lt;&amp;&gt; α </w:t>"));
        assert_eq!(read_entry(&saved, "word/styles.xml")?, styles);
        assert_eq!(read_entry(&saved, "word/media/picture.bin")?, image);
        assert_eq!(
            read_entry(&source, "word/document.xml")?,
            DOCX_XML.as_bytes()
        );
        Ok(())
    }

    #[test]
    fn test_odt_edit_preserves_spans_styles_and_unknown_parts(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("input.odt");
        let saved = folder.path().join("saved.odt");
        let manifest = b"<manifest:manifest><!-- intentionally opaque --></manifest:manifest>";
        let picture = [127, 99, 0, 255, 26];
        make_archive(
            &source,
            "content.xml",
            ODT_XML,
            &[
                ("META-INF/manifest.xml", manifest),
                ("Pictures/photo.bin", &picture),
            ],
        )?;

        let mut document = OfficeDocument::open(&source)?;
        assert_eq!(document.format(), OfficeFormat::Odt);
        assert_eq!(document.paragraphs().len(), 2);
        assert_eq!(document.paragraphs()[0].style_name(), Some("Heading_20_1"));
        assert_eq!(document.paragraphs()[1].style_name(), Some("Text_20_body"));
        assert_eq!(document.paragraphs()[1].runs().len(), 3);
        assert_eq!(
            document.paragraphs()[1].runs()[1].style_name(),
            Some("Emphasis")
        );
        document.replace_run_text(1, 1, "修改 <&> 猫")?;
        document.save_to(&saved)?;

        let reopened = OfficeDocument::open(&saved)?;
        let paragraph = &reopened.paragraphs()[1];
        assert_eq!(paragraph.plain_text(), "前奏 修改 <&> 猫 后续");
        assert_eq!(paragraph.style_name(), Some("Text_20_body"));
        assert!(
            paragraph
                .runs()
                .iter()
                .any(|run| run.style_name() == Some("Emphasis")),
            "edited span must keep its Emphasis style"
        );
        assert!(
            paragraph
                .runs()
                .iter()
                .filter(|run| run.style_name() == Some("Emphasis"))
                .any(|run| run.text().contains('猫')),
            "edited text must stay in the styled span"
        );
        let saved_xml = String::from_utf8(read_entry(&saved, "content.xml")?)?;
        let content = roxmltree::Document::parse(&saved_xml)?;
        let text_ns = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";
        let space_elements = content
            .descendants()
            .filter(|node| node.has_tag_name((text_ns, "s")))
            .count();
        assert_eq!(
            space_elements, 2,
            "the two spaces inside the edited run must be native text:s elements"
        );
        assert_eq!(paragraph.plain_text().matches(' ').count(), 4);
        let emphasis_text = content
            .descendants()
            .find(|node| {
                node.has_tag_name((text_ns, "span"))
                    && node.attribute((text_ns, "style-name")) == Some("Emphasis")
            })
            .map(|span| {
                span.descendants()
                    .filter_map(|node| node.text())
                    .collect::<String>()
            })
            .unwrap_or_default();
        assert!(
            emphasis_text.contains("修改") && emphasis_text.contains("猫"),
            "edited text must stay inside the styled span: {emphasis_text}"
        );
        assert_eq!(read_entry(&saved, "META-INF/manifest.xml")?, manifest);
        assert_eq!(read_entry(&saved, "Pictures/photo.bin")?, picture);
        assert_eq!(
            read_entry(&saved, "mimetype")?,
            b"application/vnd.oasis.opendocument.text"
        );
        Ok(())
    }

    #[test]
    fn test_snapshot_freezes_revision_before_more_edits() -> Result<(), Box<dyn std::error::Error>>
    {
        let folder = tempdir()?;
        let source = folder.path().join("source.docx");
        let first = folder.path().join("first.docx");
        let second = folder.path().join("second.docx");
        make_archive(&source, "word/document.xml", DOCX_XML, &[])?;
        let mut document = OfficeDocument::open(&source)?;
        document.replace_run_text(0, 1, "第一版")?;
        let frozen = document.snapshot();
        assert_eq!(frozen.revision(), 1);
        document.replace_run_text(0, 1, "第二版")?;
        frozen.write_to(&first)?;
        document.save_to(&second)?;
        assert_eq!(
            OfficeDocument::open(&first)?.paragraphs()[0].runs()[1].text(),
            "第一版"
        );
        assert_eq!(
            OfficeDocument::open(&second)?.paragraphs()[0].runs()[1].text(),
            "第二版"
        );
        assert_eq!(
            OfficeDocument::open(&source)?.paragraphs()[0].runs()[1].text(),
            "second"
        );
        Ok(())
    }

    #[test]
    fn test_save_over_existing_source_remains_reopenable() -> Result<(), Box<dyn std::error::Error>>
    {
        let folder = tempdir()?;
        let source = folder.path().join("editable.docx");
        let extra = b"package sidecar remains opaque";
        make_archive(
            &source,
            "word/document.xml",
            DOCX_XML,
            &[("customXml/item1.xml", extra)],
        )
        .map_err(|error| format!("create overwrite fixture: {error}"))?;

        let mut document = OfficeDocument::open(&source)
            .map_err(|error| format!("open overwrite source: {error}"))?;
        document.replace_run_text(0, 1, "更新后的文字")?;
        document
            .save_to(&source)
            .map_err(|error| format!("persist over existing source: {error}"))?;

        let reopened = OfficeDocument::open(&source)
            .map_err(|error| format!("reopen overwritten source: {error}"))?;
        assert_eq!(reopened.paragraphs()[0].runs()[1].text(), "更新后的文字");
        assert_eq!(reopened.paragraphs()[0].runs()[0].text(), "猫 & Ω");
        assert_eq!(read_entry(&source, "customXml/item1.xml")?, extra);
        Ok(())
    }

    #[test]
    fn test_invalid_structure_is_rejected() -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let invalid = folder.path().join("bad.odt");
        make_archive(&invalid, "content.xml", "<root/>", &[])?;
        assert!(OfficeDocument::open(&invalid).is_err());
        Ok(())
    }

    const DOCX_TEXTBOX_XML: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
 xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
 xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
 xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
  <w:body>
    <w:p><w:r><w:t>外层</w:t></w:r>
      <w:r><w:drawing><wp:inline><a:graphic><a:graphicData><wps:wsp><wps:txbx>
        <w:txbxContent><w:p><w:r><w:t>文本框</w:t></w:r></w:p></w:txbxContent>
      </wps:txbx></wps:wsp></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>
    </w:p>
  </w:body>
</w:document>"#;

    #[test]
    fn test_docx_textbox_paragraph_does_not_leak_runs_into_outer_paragraph(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("textbox.docx");
        let saved = folder.path().join("textbox-saved.docx");
        make_archive(&source, "word/document.xml", DOCX_TEXTBOX_XML, &[])?;

        let mut document = OfficeDocument::open(&source)?;
        assert_eq!(document.paragraphs().len(), 2);
        assert_eq!(document.paragraphs()[0].runs().len(), 1);
        assert_eq!(document.paragraphs()[0].runs()[0].text(), "外层");
        assert_eq!(document.paragraphs()[1].runs()[0].text(), "文本框");

        document.replace_run_text(0, 0, "改后外层")?;
        document.save_to(&saved)?;
        let reopened = OfficeDocument::open(&saved)?;
        assert_eq!(reopened.paragraphs()[0].runs()[0].text(), "改后外层");
        assert_eq!(reopened.paragraphs()[1].runs()[0].text(), "文本框");
        Ok(())
    }

    #[test]
    fn test_docx_paragraph_style_name_is_exposed() -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("styled.docx");
        make_archive(&source, "word/document.xml", DOCX_XML, &[])?;
        let document = OfficeDocument::open(&source)?;
        assert_eq!(document.paragraphs()[0].style_name(), Some("Title"));
        assert_eq!(document.paragraphs()[1].style_name(), None);
        Ok(())
    }

    #[test]
    fn test_save_to_bare_relative_filename() -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("relative-source.docx");
        make_archive(&source, "word/document.xml", DOCX_XML, &[])?;
        let mut document = OfficeDocument::open(&source)?;
        document.replace_run_text(0, 1, "相对文件名")?;

        let _guard = CWD_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let previous = std::env::current_dir()?;
        std::env::set_current_dir(folder.path())?;
        let saved = document.save_to("relative-target.docx");
        std::env::set_current_dir(&previous)?;
        saved?;

        assert_eq!(
            OfficeDocument::open(folder.path().join("relative-target.docx"))?.paragraphs()[0]
                .runs()[1]
                .text(),
            "相对文件名"
        );
        Ok(())
    }

    #[test]
    fn test_create_blank_docx_has_editable_empty_run_and_complete_package(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let blank = folder.path().join("blank.docx");
        let edited = folder.path().join("edited.docx");
        let cleared = folder.path().join("cleared.docx");
        let mut document = OfficeDocument::create(OfficeFormat::Docx)?;
        assert_eq!(document.revision(), 0);
        assert_eq!(document.paragraphs().len(), 1);
        assert_eq!(document.paragraphs()[0].runs().len(), 1);
        assert_eq!(document.paragraphs()[0].runs()[0].text(), "");
        document.save_to(&blank)?;

        let mut package = ZipArchive::new(File::open(&blank)?)?;
        for name in [
            "[Content_Types].xml",
            "_rels/.rels",
            "word/document.xml",
            "word/_rels/document.xml.rels",
            "word/styles.xml",
        ] {
            assert!(package.by_name(name).is_ok(), "missing DOCX part {name}");
        }
        let content_types = String::from_utf8(read_entry(&blank, "[Content_Types].xml")?)?;
        let types = roxmltree::Document::parse(&content_types)?;
        assert!(types.descendants().any(|node| {
            node.tag_name().name() == "Override"
                && node.attribute("PartName") == Some("/word/document.xml")
                && node
                    .attribute("ContentType")
                    .is_some_and(|value| value.ends_with(".document.main+xml"))
        }));
        let root_rels = String::from_utf8(read_entry(&blank, "_rels/.rels")?)?;
        let relations = roxmltree::Document::parse(&root_rels)?;
        assert!(relations.descendants().any(|node| {
            node.tag_name().name() == "Relationship"
                && node.attribute("Target") == Some("word/document.xml")
                && node
                    .attribute("Type")
                    .is_some_and(|value| value.ends_with("/officeDocument"))
        }));
        let body_xml = String::from_utf8(read_entry(&blank, "word/document.xml")?)?;
        let body = roxmltree::Document::parse(&body_xml)?;
        assert!(body.descendants().any(|node| {
            node.has_tag_name((
                "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
                "p",
            ))
        }));
        assert!(body_xml.contains("<w:t></w:t>"));
        roxmltree::Document::parse(&String::from_utf8(read_entry(&blank, "word/styles.xml")?)?)?;
        drop(package);

        document.replace_run_text(0, 0, "中文猫 <&> Ω \"双引号\" ")?;
        document.save_to(&edited)?;
        let mut reopened = OfficeDocument::open(&edited)?;
        assert_eq!(
            reopened.paragraphs()[0].runs()[0].text(),
            "中文猫 <&> Ω \"双引号\" "
        );
        let edited_xml = String::from_utf8(read_entry(&edited, "word/document.xml")?)?;
        assert!(edited_xml.contains("中文猫 &lt;&amp;&gt; Ω"));
        assert!(edited_xml.contains("xml:space=\"preserve\""));

        reopened.replace_run_text(0, 0, "")?;
        reopened.save_to(&cleared)?;
        let mut cleared_document = OfficeDocument::open(&cleared)?;
        assert_eq!(cleared_document.paragraphs()[0].runs()[0].text(), "");
        cleared_document.replace_run_text(0, 0, "再次输入")?;
        cleared_document.save_to(&blank)?;
        assert_eq!(
            OfficeDocument::open(&blank)?.paragraphs()[0].runs()[0].text(),
            "再次输入"
        );
        Ok(())
    }

    #[test]
    fn test_create_blank_odt_stored_mimetype_manifest_and_roundtrip(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let blank = folder.path().join("blank.odt");
        let edited = folder.path().join("edited.odt");
        let mut document = OfficeDocument::create(OfficeFormat::Odt)?;
        assert_eq!(document.paragraphs().len(), 1);
        assert_eq!(document.paragraphs()[0].runs().len(), 1);
        assert_eq!(document.paragraphs()[0].runs()[0].text(), "");
        document.save_to(&blank)?;

        let mut archive = ZipArchive::new(File::open(&blank)?)?;
        let mimetype = archive.by_index(0)?;
        assert_eq!(mimetype.name(), "mimetype");
        assert_eq!(mimetype.compression(), CompressionMethod::Stored);
        assert!(mimetype.extra_data().is_none_or(|bytes| bytes.is_empty()));
        drop(mimetype);
        for name in ["META-INF/manifest.xml", "content.xml", "styles.xml"] {
            assert!(archive.by_name(name).is_ok(), "missing ODT part {name}");
        }
        assert_eq!(
            read_entry(&blank, "mimetype")?,
            b"application/vnd.oasis.opendocument.text"
        );
        let manifest_xml = String::from_utf8(read_entry(&blank, "META-INF/manifest.xml")?)?;
        let manifest = roxmltree::Document::parse(&manifest_xml)?;
        for (name, mime) in [
            ("/", "application/vnd.oasis.opendocument.text"),
            ("content.xml", "text/xml"),
            ("styles.xml", "text/xml"),
        ] {
            assert!(
                manifest.descendants().any(|entry| {
                    entry.tag_name().name() == "file-entry"
                        && entry.attribute((
                            "urn:oasis:names:tc:opendocument:xmlns:manifest:1.0",
                            "full-path",
                        )) == Some(name)
                        && entry.attribute((
                            "urn:oasis:names:tc:opendocument:xmlns:manifest:1.0",
                            "media-type",
                        )) == Some(mime)
                }),
                "missing ODT manifest entry {name}"
            );
        }
        let content_xml = String::from_utf8(read_entry(&blank, "content.xml")?)?;
        let content = roxmltree::Document::parse(&content_xml)?;
        let paragraph = content
            .descendants()
            .find(|node| node.has_tag_name(("urn:oasis:names:tc:opendocument:xmlns:text:1.0", "p")))
            .expect("blank ODT has a paragraph");
        assert!(paragraph.descendants().all(|node| !node.is_text()));
        roxmltree::Document::parse(&String::from_utf8(read_entry(&blank, "styles.xml")?)?)?;
        drop(archive);

        document.replace_run_text(0, 0, "空白起笔：猫 <&> Ω")?;
        document.save_to(&edited)?;
        assert_eq!(
            OfficeDocument::open(&edited)?.paragraphs()[0].plain_text(),
            "空白起笔：猫 <&> Ω"
        );
        let edited_content = String::from_utf8(read_entry(&edited, "content.xml")?)?;
        let edited_dom = roxmltree::Document::parse(&edited_content)?;
        let text_ns = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";
        assert!(
            edited_dom
                .descendants()
                .any(|node| node.has_tag_name((text_ns, "p"))),
            "edited ODT paragraph must keep its paragraph markup: {edited_content}"
        );
        assert_eq!(
            edited_dom
                .descendants()
                .filter(|node| node.has_tag_name((text_ns, "s")))
                .count(),
            2,
            "both edited ODT spaces must be explicit text:s elements"
        );
        document.replace_run_text(0, 0, "")?;
        document.save_to(&blank)?;
        let mut cleared = OfficeDocument::open(&blank)?;
        cleared.replace_run_text(0, 0, "第二次编辑")?;
        cleared.save_to(&edited)?;
        assert_eq!(
            OfficeDocument::open(&edited)?.paragraphs()[0].plain_text(),
            "第二次编辑"
        );
        Ok(())
    }

    #[test]
    fn test_create_blank_xlsx_complete_parts_formula_roundtrip_and_noclobber(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let folder = tempdir()?;
        let blank = folder.path().join("blank.xlsx");
        let edited = folder.path().join("edited.xlsx");
        let sheet = "数据<&>猫";
        let mut workbook = Spreadsheet::create(&blank, sheet)?;
        assert_eq!(workbook.sheets().len(), 1);
        assert_eq!(workbook.sheets()[0].name(), sheet);
        assert_eq!(workbook.sheets()[0].cells().count(), 0);
        assert_eq!(workbook.style_count(), 1);
        let mut archive = ZipArchive::new(File::open(&blank)?)?;
        for name in [
            "[Content_Types].xml",
            "_rels/.rels",
            "xl/workbook.xml",
            "xl/_rels/workbook.xml.rels",
            "xl/worksheets/sheet1.xml",
            "xl/styles.xml",
        ] {
            assert!(archive.by_name(name).is_ok(), "missing XLSX part {name}");
        }
        let workbook_xml = String::from_utf8(read_entry(&blank, "xl/workbook.xml")?)?;
        let parsed_workbook = roxmltree::Document::parse(&workbook_xml)?;
        assert!(parsed_workbook.descendants().any(|node| {
            node.tag_name().name() == "sheet" && node.attribute("name") == Some(sheet)
        }));
        let styles_xml = String::from_utf8(read_entry(&blank, "xl/styles.xml")?)?;
        let styles = roxmltree::Document::parse(&styles_xml)?;
        assert_eq!(
            styles
                .descendants()
                .find(|node| node.tag_name().name() == "cellXfs")
                .unwrap()
                .children()
                .filter(|node| node.tag_name().name() == "xf")
                .count(),
            1
        );
        let content_types_xml = String::from_utf8(read_entry(&blank, "[Content_Types].xml")?)?;
        let content_types = roxmltree::Document::parse(&content_types_xml)?;
        assert!(content_types
            .descendants()
            .any(|node| { node.attribute("PartName") == Some("/xl/worksheets/sheet1.xml") }));
        let relations_xml = String::from_utf8(read_entry(&blank, "xl/_rels/workbook.xml.rels")?)?;
        let relations = roxmltree::Document::parse(&relations_xml)?;
        assert!(relations.descendants().any(|node| {
            node.attribute("Target") == Some("worksheets/sheet1.xml")
                && node
                    .attribute("Type")
                    .is_some_and(|value| value.ends_with("/worksheet"))
        }));

        workbook.set_text(sheet, "A1", "中文猫 <&> Ω")?;
        workbook.set_number(sheet, "B1", 3.0)?;
        workbook.set_number(sheet, "B2", 7.0)?;
        workbook.set_formula(sheet, "C1", "=SUM(B1:B2)/2+1")?;
        assert_eq!(
            workbook.evaluate_cell(sheet, "C1")?,
            ComputedValue::Number(6.0)
        );
        workbook.save_to(&edited)?;
        let reopened = Spreadsheet::open(&edited)?;
        assert_eq!(
            reopened.sheet(sheet).unwrap().cell("A1")?.value(),
            &CellValue::Text("中文猫 <&> Ω".into())
        );
        assert_eq!(
            reopened.sheet(sheet).unwrap().cell("C1")?.value(),
            &CellValue::Formula("SUM(B1:B2)/2+1".into())
        );
        assert_eq!(
            reopened.evaluate_cell(sheet, "C1")?,
            ComputedValue::Number(6.0)
        );

        let original_bytes = std::fs::read(&blank)?;
        let failure = Spreadsheet::create(&blank, "Other").unwrap_err();
        assert!(matches!(failure, SpreadsheetError::Io(ref err)
            if err.kind() == std::io::ErrorKind::AlreadyExists));
        assert_eq!(std::fs::read(&blank)?, original_bytes);
        assert!(matches!(
            Spreadsheet::create(folder.path().join("invalid.xlsx"), "bad/name"),
            Err(SpreadsheetError::InvalidSheetName(_))
        ));
        Ok(())
    }
}
