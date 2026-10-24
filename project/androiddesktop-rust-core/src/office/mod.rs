mod package;
mod spreadsheet;
pub use package::{
    OfficeDocument, OfficeError, OfficeFormat, OfficeParagraph, OfficeResult, OfficeSnapshot,
    OfficeTextRun, ParagraphKind,
};
pub use spreadsheet::{
    Cell, CellAddress, CellValue, ComputedValue, Spreadsheet, SpreadsheetError, SpreadsheetResult,
    Worksheet,
};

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
        assert_eq!(reopened.paragraphs()[1].runs()[1].text(), "修改 <&> 猫");
        assert_eq!(reopened.paragraphs()[1].runs()[0].text(), "前奏 ");
        assert_eq!(reopened.paragraphs()[1].runs()[2].text(), " 后续");
        let saved_xml = String::from_utf8(read_entry(&saved, "content.xml")?)?;
        assert!(saved_xml.contains("text:style-name=\"Emphasis\""));
        assert!(saved_xml.contains("修改 &lt;&amp;&gt; 猫"));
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
        )?;

        let mut document = OfficeDocument::open(&source)?;
        document.replace_run_text(0, 1, "更新后的文字")?;
        document.save_to(&source)?;

        let reopened = OfficeDocument::open(&source)?;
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
}
