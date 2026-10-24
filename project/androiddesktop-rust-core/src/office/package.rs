use roxmltree::{Document, Node};
use std::collections::BTreeMap;
use std::error::Error;
use std::fmt;
use std::fs;
use std::io::{self, Cursor, Read, Write};
use std::ops::Range;
use std::path::Path;
use std::sync::Arc;
use tempfile::NamedTempFile;
use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

const WORD_NS: &str = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
const OFFICE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
const TEXT_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";

const DOCX_CONTENT_TYPES: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>"#;
const DOCX_ROOT_RELS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"#;
const DOCX_DOCUMENT_RELS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"#;
const DOCX_BLANK_DOCUMENT: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t></w:t></w:r></w:p><w:sectPr/></w:body></w:document>"#;
const DOCX_STYLES: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
</w:styles>"#;

const ODT_MIMETYPE: &str = "application/vnd.oasis.opendocument.text";
const ODT_BLANK_CONTENT: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
 xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">
  <office:body><office:text><text:p></text:p></office:text></office:body>
</office:document-content>"#;
const ODT_STYLES: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<office:document-styles xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
 xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0" office:version="1.3">
  <office:styles><style:default-style style:family="paragraph"/></office:styles>
</office:document-styles>"#;
const ODT_MANIFEST: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0"
 manifest:version="1.3">
  <manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text" manifest:version="1.3"/>
  <manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>
  <manifest:file-entry manifest:full-path="styles.xml" manifest:media-type="text/xml"/>
</manifest:manifest>"#;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OfficeFormat {
    Docx,
    Odt,
}

impl OfficeFormat {
    fn part_name(self) -> &'static str {
        match self {
            Self::Docx => "word/document.xml",
            Self::Odt => "content.xml",
        }
    }
}

#[derive(Debug)]
pub enum OfficeError {
    Io(io::Error),
    Zip(zip::result::ZipError),
    Xml(roxmltree::Error),
    UnsupportedFormat,
    MissingBody(OfficeFormat),
    RunIndex { paragraph: usize, run: usize },
}

impl fmt::Display for OfficeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(error) => write!(f, "document I/O: {error}"),
            Self::Zip(error) => write!(f, "document ZIP: {error}"),
            Self::Xml(error) => write!(f, "document XML: {error}"),
            Self::UnsupportedFormat => write!(f, "only .docx and .odt are supported"),
            Self::MissingBody(kind) => write!(f, "missing {kind:?} document body"),
            Self::RunIndex { paragraph, run } => {
                write!(f, "document paragraph {paragraph} run {run} does not exist")
            }
        }
    }
}

impl Error for OfficeError {}

impl From<io::Error> for OfficeError {
    fn from(error: io::Error) -> Self {
        Self::Io(error)
    }
}

impl From<zip::result::ZipError> for OfficeError {
    fn from(error: zip::result::ZipError) -> Self {
        Self::Zip(error)
    }
}

impl From<roxmltree::Error> for OfficeError {
    fn from(error: roxmltree::Error) -> Self {
        Self::Xml(error)
    }
}

pub type OfficeResult<T> = Result<T, OfficeError>;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ParagraphKind {
    Paragraph,
    Heading,
}

#[derive(Debug, Clone)]
pub struct OfficeParagraph {
    kind: ParagraphKind,
    style_name: Option<String>,
    formatting_xml: Option<String>,
    runs: Vec<OfficeTextRun>,
}

impl OfficeParagraph {
    pub fn kind(&self) -> ParagraphKind {
        self.kind
    }

    pub fn style_name(&self) -> Option<&str> {
        self.style_name.as_deref()
    }

    pub fn formatting_xml(&self) -> Option<&str> {
        self.formatting_xml.as_deref()
    }

    pub fn runs(&self) -> &[OfficeTextRun] {
        &self.runs
    }
}

#[derive(Debug, Clone)]
pub struct OfficeTextRun {
    text: String,
    style_name: Option<String>,
    formatting_xml: Option<String>,
    text_range: Range<usize>,
    word_open_tag: Option<Range<usize>>,
    word_space: Option<String>,
}

impl OfficeTextRun {
    pub fn text(&self) -> &str {
        &self.text
    }

    pub fn style_name(&self) -> Option<&str> {
        self.style_name.as_deref()
    }

    pub fn formatting_xml(&self) -> Option<&str> {
        self.formatting_xml.as_deref()
    }
}

#[derive(Debug, Clone)]
struct TextEdit {
    end: usize,
    replacement: String,
    word_open_tag: Option<Range<usize>>,
    word_space: Option<String>,
}

/// Owns the unmodified package bytes; editing changes text nodes without flattening markup.
pub struct OfficeDocument {
    format: OfficeFormat,
    package: Arc<[u8]>,
    xml: String,
    paragraphs: Vec<OfficeParagraph>,
    edits: BTreeMap<usize, TextEdit>,
    revision: u64,
}

impl OfficeDocument {
    /// Creates a blank, editable DOCX or ODT package entirely in memory.
    pub fn create(format: OfficeFormat) -> OfficeResult<Self> {
        Self::from_package(format, blank_package(format)?)
    }

    pub fn open(path: impl AsRef<Path>) -> OfficeResult<Self> {
        let format = match path
            .as_ref()
            .extension()
            .and_then(|extension| extension.to_str())
        {
            Some(extension) if extension.eq_ignore_ascii_case("docx") => OfficeFormat::Docx,
            Some(extension) if extension.eq_ignore_ascii_case("odt") => OfficeFormat::Odt,
            _ => return Err(OfficeError::UnsupportedFormat),
        };
        Self::from_package(format, fs::read(path)?.into())
    }

    fn from_package(format: OfficeFormat, package: Arc<[u8]>) -> OfficeResult<Self> {
        let mut archive = ZipArchive::new(Cursor::new(package.as_ref()))?;
        let mut xml = String::new();
        archive
            .by_name(format.part_name())?
            .read_to_string(&mut xml)?;
        let paragraphs = read_paragraphs(format, &xml)?;
        Ok(Self {
            format,
            package,
            xml,
            paragraphs,
            edits: BTreeMap::new(),
            revision: 0,
        })
    }

    pub fn format(&self) -> OfficeFormat {
        self.format
    }

    pub fn paragraphs(&self) -> &[OfficeParagraph] {
        &self.paragraphs
    }

    pub fn revision(&self) -> u64 {
        self.revision
    }

    /// Replaces one XML text segment, keeping its run properties, paragraph and package topology.
    pub fn replace_run_text(
        &mut self,
        paragraph: usize,
        run: usize,
        text: impl Into<String>,
    ) -> OfficeResult<()> {
        let run_entry = self
            .paragraphs
            .get_mut(paragraph)
            .and_then(|entry| entry.runs.get_mut(run))
            .ok_or(OfficeError::RunIndex { paragraph, run })?;
        let replacement = text.into();
        self.edits.insert(
            run_entry.text_range.start,
            TextEdit {
                end: run_entry.text_range.end,
                replacement: replacement.clone(),
                word_open_tag: run_entry.word_open_tag.clone(),
                word_space: run_entry.word_space.clone(),
            },
        );
        run_entry.text = replacement;
        self.revision += 1;
        Ok(())
    }

    /// Produces immutable ZIP and XML content, independent of subsequent edits to the model.
    pub fn snapshot(&self) -> OfficeSnapshot {
        let mut rendered_xml = self.xml.clone();
        let mut changes: Vec<(Range<usize>, String)> = Vec::new();
        for (start, edit) in &self.edits {
            changes.push((*start..edit.end, escape_xml(&edit.replacement)));
            if let Some(opening) = &edit.word_open_tag {
                if edge_space(&edit.replacement) && edit.word_space.as_deref() != Some("preserve") {
                    let current = &self.xml[opening.clone()];
                    changes.push((opening.clone(), word_preserve_space(current)));
                }
            }
        }
        changes.sort_unstable_by_key(|(range, _)| std::cmp::Reverse(range.start));
        for (range, replacement) in changes {
            rendered_xml.replace_range(range, &replacement);
        }
        OfficeSnapshot {
            format: self.format,
            package: Arc::clone(&self.package),
            changed_xml: (!self.edits.is_empty()).then_some(rendered_xml),
            revision: self.revision,
        }
    }

    pub fn save_to(&self, path: impl AsRef<Path>) -> OfficeResult<()> {
        self.snapshot().write_to(path)
    }
}

/// A durable save checkpoint. The original document model remains editable.
pub struct OfficeSnapshot {
    format: OfficeFormat,
    package: Arc<[u8]>,
    changed_xml: Option<String>,
    revision: u64,
}

impl OfficeSnapshot {
    pub fn revision(&self) -> u64 {
        self.revision
    }

    /// Writes to a same-directory temporary file and renames after ZIP finalization.
    pub fn write_to(&self, target: impl AsRef<Path>) -> OfficeResult<()> {
        let target = target.as_ref();
        let mut source = ZipArchive::new(Cursor::new(self.package.as_ref()))?;
        let mut pending = NamedTempFile::new_in(target.parent().unwrap_or(Path::new(".")))?;
        {
            let mut writer = ZipWriter::new(pending.as_file_mut());
            for index in 0..source.len() {
                let entry = source.by_index(index)?;
                if entry.name() == self.format.part_name() {
                    if let Some(xml) = &self.changed_xml {
                        let mut options =
                            SimpleFileOptions::default().compression_method(entry.compression());
                        if let Some(timestamp) = entry.last_modified() {
                            options = options.last_modified_time(timestamp);
                        }
                        if let Some(mode) = entry.unix_mode() {
                            options = options.unix_permissions(mode);
                        }
                        writer.start_file(entry.name(), options)?;
                        writer.write_all(xml.as_bytes())?;
                    } else {
                        writer.raw_copy_file(entry)?;
                    }
                } else {
                    // Raw copy retains compressed payload and metadata for opaque parts.
                    writer.raw_copy_file(entry)?;
                }
            }
            writer.finish()?;
        }
        pending.as_file_mut().sync_all()?;
        pending
            .persist(target)
            .map_err(|error| OfficeError::Io(error.error))?;
        Ok(())
    }
}

fn blank_package(format: OfficeFormat) -> OfficeResult<Arc<[u8]>> {
    let mut writer = ZipWriter::new(Cursor::new(Vec::<u8>::new()));
    let deflate = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
    let parts: &[(&str, &str)] = match format {
        OfficeFormat::Docx => &[
            ("[Content_Types].xml", DOCX_CONTENT_TYPES),
            ("_rels/.rels", DOCX_ROOT_RELS),
            ("word/document.xml", DOCX_BLANK_DOCUMENT),
            ("word/_rels/document.xml.rels", DOCX_DOCUMENT_RELS),
            ("word/styles.xml", DOCX_STYLES),
        ],
        OfficeFormat::Odt => {
            writer.start_file(
                "mimetype",
                SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored),
            )?;
            writer.write_all(ODT_MIMETYPE.as_bytes())?;
            &[
                ("content.xml", ODT_BLANK_CONTENT),
                ("styles.xml", ODT_STYLES),
                ("META-INF/manifest.xml", ODT_MANIFEST),
            ]
        }
    };
    for (name, xml) in parts {
        writer.start_file(*name, deflate)?;
        writer.write_all(xml.as_bytes())?;
    }
    Ok(writer.finish()?.into_inner().into())
}

fn read_paragraphs(format: OfficeFormat, xml: &str) -> OfficeResult<Vec<OfficeParagraph>> {
    let parsed = Document::parse(xml)?;
    let body = match format {
        OfficeFormat::Docx => parsed
            .descendants()
            .find(|node| node.has_tag_name((WORD_NS, "body"))),
        OfficeFormat::Odt => parsed
            .descendants()
            .find(|node| node.has_tag_name((OFFICE_NS, "text"))),
    }
    .ok_or(OfficeError::MissingBody(format))?;

    let mut paragraphs = Vec::new();
    for paragraph in body.descendants().filter(|node| match format {
        OfficeFormat::Docx => node.has_tag_name((WORD_NS, "p")),
        OfficeFormat::Odt => node.has_tag_name((TEXT_NS, "p")) || node.has_tag_name((TEXT_NS, "h")),
    }) {
        let kind = if format == OfficeFormat::Odt && paragraph.has_tag_name((TEXT_NS, "h")) {
            ParagraphKind::Heading
        } else {
            ParagraphKind::Paragraph
        };
        let formatting_xml = if format == OfficeFormat::Docx {
            child_xml(paragraph, WORD_NS, "pPr", xml)
        } else {
            None
        };
        let style_name = match format {
            OfficeFormat::Docx => paragraph
                .children()
                .find(|child| child.has_tag_name((WORD_NS, "pPr")))
                .and_then(|properties| {
                    properties
                        .children()
                        .find(|child| child.has_tag_name((WORD_NS, "pStyle")))
                })
                .and_then(|style| style.attribute((WORD_NS, "val")))
                .map(str::to_owned),
            OfficeFormat::Odt => paragraph
                .attribute((TEXT_NS, "style-name"))
                .map(str::to_owned),
        };
        let mut runs = Vec::new();
        for node in paragraph.descendants() {
            // A text box may contain nested paragraphs with independent run indices.
            if nearest_paragraph(format, node) != Some(paragraph) {
                continue;
            }
            if node.is_text() {
                if let Some(run) = read_run(format, paragraph, node, xml) {
                    runs.push(run);
                }
            } else if format == OfficeFormat::Docx
                && node.has_tag_name((WORD_NS, "t"))
                && node.children().all(|child| !child.is_text())
            {
                // roxmltree has no text node for <w:t></w:t>; its zero-width
                // position remains a real, editable XML anchor.
                if let Some(word_run) = node
                    .ancestors()
                    .take_while(|ancestor| *ancestor != paragraph)
                    .find(|ancestor| ancestor.has_tag_name((WORD_NS, "r")))
                {
                    if let Some(position) = empty_element_text_start(node, xml) {
                        runs.push(OfficeTextRun {
                            text: String::new(),
                            style_name: None,
                            formatting_xml: child_xml(word_run, WORD_NS, "rPr", xml),
                            text_range: position..position,
                            word_open_tag: Some(node.range().start..position),
                            word_space: node
                                .attribute((roxmltree::NS_XML_URI, "space"))
                                .map(str::to_owned),
                        });
                    }
                }
            }
        }
        if format == OfficeFormat::Odt && runs.is_empty() {
            // <text:p></text:p> also has no text node. Insert directly into it.
            if let Some(position) = empty_element_text_start(paragraph, xml) {
                runs.push(OfficeTextRun {
                    text: String::new(),
                    style_name: None,
                    formatting_xml: None,
                    text_range: position..position,
                    word_open_tag: None,
                    word_space: None,
                });
            }
        }
        paragraphs.push(OfficeParagraph {
            kind,
            style_name,
            formatting_xml,
            runs,
        });
    }
    Ok(paragraphs)
}

fn empty_element_text_start(element: Node<'_, '_>, xml: &str) -> Option<usize> {
    let range = element.range();
    let bytes = xml[range.clone()].as_bytes();
    let mut quoted = None;
    for (index, byte) in bytes.iter().enumerate() {
        match (*byte, quoted) {
            (b'\'' | b'"', None) => quoted = Some(*byte),
            (value, Some(quote)) if value == quote => quoted = None,
            (b'>', None) => {
                if index > 0 && bytes[index - 1] != b'/' {
                    return Some(range.start + index + 1);
                }
                return None;
            }
            _ => {}
        }
    }
    None
}

fn nearest_paragraph<'a, 'input>(
    format: OfficeFormat,
    node: Node<'a, 'input>,
) -> Option<Node<'a, 'input>> {
    node.ancestors()
        .find(|ancestor| map_paragraph_tag(format, *ancestor))
}

fn map_paragraph_tag(format: OfficeFormat, node: Node<'_, '_>) -> bool {
    match format {
        OfficeFormat::Docx => node.has_tag_name((WORD_NS, "p")),
        OfficeFormat::Odt => node.has_tag_name((TEXT_NS, "p")) || node.has_tag_name((TEXT_NS, "h")),
    }
}

fn read_run(
    format: OfficeFormat,
    paragraph: Node<'_, '_>,
    text: Node<'_, '_>,
    xml: &str,
) -> Option<OfficeTextRun> {
    let parent = text.parent()?;
    let text_range = text.range();
    let value = text.text()?.to_owned();
    let (style_name, formatting_xml, word_open_tag, word_space) = match format {
        OfficeFormat::Docx => {
            if !parent.has_tag_name((WORD_NS, "t")) {
                return None;
            }
            let word_run = text
                .ancestors()
                .take_while(|node| *node != paragraph)
                .find(|node| node.has_tag_name((WORD_NS, "r")))?;
            (
                None,
                child_xml(word_run, WORD_NS, "rPr", xml),
                Some(parent.range().start..text_range.start),
                parent
                    .attribute((roxmltree::NS_XML_URI, "space"))
                    .map(str::to_owned),
            )
        }
        OfficeFormat::Odt => {
            let span = text
                .ancestors()
                .find(|node| node.has_tag_name((TEXT_NS, "span")));
            (
                span.and_then(|node| node.attribute((TEXT_NS, "style-name")))
                    .map(str::to_owned),
                None,
                None,
                None,
            )
        }
    };
    Some(OfficeTextRun {
        text: value,
        style_name,
        formatting_xml,
        text_range,
        word_open_tag,
        word_space,
    })
}

fn child_xml(node: Node<'_, '_>, namespace: &str, name: &str, source: &str) -> Option<String> {
    node.children()
        .find(|child| child.has_tag_name((namespace, name)))
        .map(|child| source[child.range()].to_owned())
}

fn escape_xml(text: &str) -> String {
    let mut escaped = String::with_capacity(text.len());
    for character in text.chars() {
        match character {
            '&' => escaped.push_str("&amp;"),
            '<' => escaped.push_str("&lt;"),
            '>' => escaped.push_str("&gt;"),
            _ => escaped.push(character),
        }
    }
    escaped
}

fn edge_space(text: &str) -> bool {
    text.chars().next().is_some_and(char::is_whitespace)
        || text.chars().last().is_some_and(char::is_whitespace)
}

fn word_preserve_space(opening: &str) -> String {
    let mut revised = opening.to_owned();
    if let Some(index) = revised.find("xml:space=") {
        let quote = revised.as_bytes()[index + 10] as char;
        let value_start = index + 11;
        if let Some(value_end) = revised[value_start..].find(quote) {
            revised.replace_range(value_start..value_start + value_end, "preserve");
            return revised;
        }
    }
    if let Some(close) = revised.rfind('>') {
        revised.insert_str(close, " xml:space=\"preserve\"");
    }
    revised
}
