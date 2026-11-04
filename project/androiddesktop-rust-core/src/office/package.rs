use self::selection_edit::{
    OfficeSelection, OfficeSelectionChange, OfficeSelectionEdit, OfficeSelectionPoint,
};
use super::inline::{
    odt_inline_context, odt_span_style, read_control, read_image, OfficeImage, OfficeInline,
    DRAWING_NS, ODT_DRAWING_NS, SVG_NS, WORD_DRAWING_NS, XLINK_NS,
};
use super::media::{MediaCatalog, OFFICE_RELATIONSHIPS_NS};
use super::paragraph_style::ComputedParagraphStyle;
use super::structure::{self, OfficeStructure};
use super::style::{ComputedTextStyle, StyleCatalog};
use super::TextStylePatch;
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

mod history;
mod image_edit;
mod range_edit;
pub(super) mod selection_edit;
mod style_edit;
#[cfg(test)]
mod style_tests;
mod table_edit;
mod text_xml;
pub(super) use history::TextChange;

pub(super) const WORD_NS: &str = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
const OFFICE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
pub(super) const TEXT_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";
const PIC_NS: &str = "http://schemas.openxmlformats.org/drawingml/2006/picture";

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
    RunIndex {
        paragraph: usize,
        run: usize,
    },
    ParagraphIndex(usize),
    InvalidInline(String),
    InvalidSelection(String),
    TextRange {
        paragraph: usize,
        start: usize,
        end: usize,
    },
    InvalidTextCharacter(char),
    InvalidTextStyle(String),
    Media(String),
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
            Self::ParagraphIndex(index) => write!(f, "document paragraph {index} does not exist"),
            Self::InvalidInline(message) => write!(f, "document inline content: {message}"),
            Self::InvalidSelection(message) => write!(f, "invalid document selection: {message}"),
            Self::TextRange {
                paragraph,
                start,
                end,
            } => write!(
                f,
                "document paragraph {paragraph} has no UTF-16 text range {start}..{end}"
            ),
            Self::InvalidTextCharacter(character) => {
                write!(
                    f,
                    "text contains unsupported character U+{:04X}",
                    *character as u32
                )
            }
            Self::InvalidTextStyle(message) => write!(f, "invalid character style: {message}"),
            Self::Media(message) => write!(f, "document media: {message}"),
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
    computed_style: ComputedParagraphStyle,
    formatting_xml: Option<String>,
    runs: Arc<Vec<OfficeTextRun>>,
    inlines: Arc<Vec<OfficeInline>>,
    images: Arc<Vec<OfficeImage>>,
}

impl OfficeParagraph {
    pub fn kind(&self) -> ParagraphKind {
        self.kind
    }

    pub fn style_name(&self) -> Option<&str> {
        self.style_name.as_deref()
    }

    pub fn computed_style(&self) -> &ComputedParagraphStyle {
        &self.computed_style
    }

    pub fn formatting_xml(&self) -> Option<&str> {
        self.formatting_xml.as_deref()
    }

    pub fn runs(&self) -> &[OfficeTextRun] {
        self.runs.as_slice()
    }

    pub fn inlines(&self) -> &[OfficeInline] {
        self.inlines.as_slice()
    }

    pub fn images(&self) -> &[OfficeImage] {
        self.images.as_slice()
    }

    /// Logical XML text plus explicit controls, before layout/ODF whitespace normalization.
    pub fn plain_text(&self) -> String {
        let mut text = String::new();
        for inline in self.inlines.iter() {
            match inline {
                OfficeInline::Text { run } => text.push_str(self.runs[*run].text()),
                OfficeInline::Control(control) => text.extend(std::iter::repeat_n(
                    control.kind().character(),
                    control.count(),
                )),
                OfficeInline::Image { .. } => text.push(OBJECT_CHARACTER),
            }
        }
        text
    }

    pub fn utf16_len(&self) -> usize {
        self.inlines
            .iter()
            .map(|inline| match inline {
                OfficeInline::Text { run } => self.runs[*run].text().encode_utf16().count(),
                OfficeInline::Control(control) => control.count(),
                OfficeInline::Image { .. } => 1,
            })
            .sum()
    }
}

/// One embedded picture is one character in the text model.
pub const OBJECT_CHARACTER: char = '\u{fffc}';

#[derive(Debug, Clone)]
pub struct OfficeTextRun {
    text: String,
    style_name: Option<String>,
    computed_style: ComputedTextStyle,
    formatting_xml: Option<String>,
    /// Picture runs keep a zero-width anchor and never accept text edits.
    editable: bool,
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

    pub fn computed_style(&self) -> &ComputedTextStyle {
        &self.computed_style
    }

    pub fn formatting_xml(&self) -> Option<&str> {
        self.formatting_xml.as_deref()
    }

    pub fn editable(&self) -> bool {
        self.editable
    }
}

/// Result of writing one referenced package part to a caller-chosen path.
#[derive(Debug, Clone)]
pub struct OfficeMediaExport {
    pub resource: String,
    pub mime: Option<String>,
    pub bytes: usize,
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
    /// Media parts added while editing; the base ZIP stays immutable.
    media_parts: Arc<BTreeMap<String, Arc<[u8]>>>,
    /// Pictures created by this session, described for save-time packaging.
    added_media: Arc<Vec<AddedMedia>>,
    /// Monotonic picture part number; undo never rewinds it, so a cached
    /// `docId/resource` URL can never be reused for different bytes.
    next_media_number: usize,
    media: Arc<MediaCatalog>,
    styles: StyleCatalog,
    stylesheet: Option<Arc<str>>,
    xml: String,
    paragraphs: Vec<OfficeParagraph>,
    structure: OfficeStructure,
    structural: bool,
    edits: BTreeMap<usize, TextEdit>,
    xml_changed: bool,
    revision: u64,
    recording_history: bool,
    last_change: Option<TextChange>,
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
        let style_part = match format {
            OfficeFormat::Docx => "word/styles.xml",
            OfficeFormat::Odt => "styles.xml",
        };
        let stylesheet = match archive.by_name(style_part) {
            Ok(mut entry) => {
                let mut part = String::new();
                entry.read_to_string(&mut part)?;
                Some(part)
            }
            Err(zip::result::ZipError::FileNotFound) => None,
            Err(error) => return Err(error.into()),
        };
        let parsed = Document::parse(&xml)?;
        let styles = StyleCatalog::load(format, stylesheet.as_deref(), &parsed)?;
        let media = MediaCatalog::load(format, package.as_ref())?;
        let paragraphs = read_paragraphs(format, &xml, &parsed, &styles, Some(&media))?;
        let structure = structure::build(format, &parsed)?;
        Ok(Self {
            format,
            package,
            media_parts: Arc::new(BTreeMap::new()),
            added_media: Arc::new(Vec::new()),
            next_media_number: 1,
            media: Arc::new(media),
            styles,
            stylesheet: stylesheet.map(Arc::from),
            xml,
            paragraphs,
            structure,
            structural: false,
            edits: BTreeMap::new(),
            xml_changed: false,
            revision: 0,
            recording_history: false,
            last_change: None,
        })
    }

    pub fn format(&self) -> OfficeFormat {
        self.format
    }

    pub fn paragraphs(&self) -> &[OfficeParagraph] {
        &self.paragraphs
    }

    /// The cached physical block tree; rebuilt only by structural commits.
    pub fn structure(&self) -> &OfficeStructure {
        &self.structure
    }

    /// Whether the last edit changed the block tree (split, merge, insert,
    /// delete, table or container topology). Plain run typing leaves it false.
    pub fn structural(&self) -> bool {
        self.structural
    }

    /// Writes an embedded part to `path` without touching document state.
    ///
    /// Only parts a picture in this document references are exportable, so the
    /// call can never read unrelated package parts or reach outside the ZIP.
    pub fn export_media(
        &self,
        resource: &str,
        path: impl AsRef<Path>,
    ) -> OfficeResult<OfficeMediaExport> {
        if resource.starts_with('/') || resource.split('/').any(|part| part == ".." || part == ".")
        {
            return Err(OfficeError::Media(format!(
                "not a package part name: {resource}"
            )));
        }
        let entry = self
            .media
            .resource(resource)
            .filter(|entry| !entry.external)
            .ok_or_else(|| OfficeError::Media(format!("unknown media part: {resource}")))?;
        if !self
            .paragraphs
            .iter()
            .flat_map(|paragraph| paragraph.images())
            .any(|image| image.resource() == Some(resource))
        {
            return Err(OfficeError::Media(format!(
                "{resource} is not referenced by a picture"
            )));
        }
        let mime = entry.mime.clone();
        let mut bytes = Vec::new();
        match self.media_parts.get(resource) {
            Some(data) => bytes.extend_from_slice(data),
            None => {
                let mut archive = ZipArchive::new(Cursor::new(self.package.as_ref()))?;
                archive
                    .by_name(resource)
                    .map_err(|_| OfficeError::Media(format!("package has no part {resource}")))?
                    .read_to_end(&mut bytes)?;
            }
        }
        fs::write(path.as_ref(), &bytes)?;
        Ok(OfficeMediaExport {
            resource: resource.to_owned(),
            mime,
            bytes: bytes.len(),
        })
    }

    pub fn computed_style(&self, paragraph: usize, run: usize) -> OfficeResult<ComputedTextStyle> {
        self.paragraphs
            .get(paragraph)
            .and_then(|entry| entry.runs.get(run))
            .map(|entry| entry.computed_style.clone())
            .ok_or(OfficeError::RunIndex { paragraph, run })
    }

    pub fn computed_paragraph_style(
        &self,
        paragraph: usize,
    ) -> OfficeResult<ComputedParagraphStyle> {
        self.paragraphs
            .get(paragraph)
            .map(|entry| entry.computed_style.clone())
            .ok_or(OfficeError::ParagraphIndex(paragraph))
    }

    /// Applies character properties to a UTF-16 selection; other properties and text remain intact.
    pub fn apply_text_style(
        &mut self,
        paragraph: usize,
        start: usize,
        end: usize,
        patch: &TextStylePatch,
    ) -> OfficeResult<()> {
        patch.validate(self.format)?;
        let xml = self.rendered_xml();
        let rendered = style_edit::apply(
            self.format,
            &xml,
            paragraph,
            start,
            end,
            patch,
            &self.styles,
        )?;
        self.commit_structure(rendered)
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
        let replacement = text_xml::normalize(self.format, &text.into())?;
        self.set_run_text(paragraph, run, replacement, None)
    }

    /// Stores a fully prepared run replacement as a lazy text edit.
    ///
    /// Callers that already normalized only the newly inserted text pass the
    /// whole spliced run here so preserved characters stay byte-identical.
    fn set_run_text(
        &mut self,
        paragraph: usize,
        run: usize,
        replacement: String,
        supplied_change: Option<TextChange>,
    ) -> OfficeResult<()> {
        let current = self
            .paragraphs
            .get(paragraph)
            .and_then(|entry| entry.runs.get(run))
            .ok_or(OfficeError::RunIndex { paragraph, run })?;
        if !current.editable {
            return Err(OfficeError::InvalidInline(format!(
                "paragraph {paragraph} run {run} is a picture"
            )));
        }
        if current.text == replacement {
            return Ok(());
        }
        let run_entry = &mut Arc::make_mut(&mut self.paragraphs[paragraph].runs)[run];
        let change = self.recording_history.then(|| {
            supplied_change
                .unwrap_or_else(|| TextChange::run(paragraph, run, &run_entry.text, &replacement))
        });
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
        self.last_change = change;
        self.revision += 1;
        Ok(())
    }

    /// Replaces a UTF-16 character range inside one paragraph.
    ///
    /// A range that stays inside one text run is spliced in the model and saved
    /// through a lazy edit, so ordinary typing never reparses the document.
    /// Ranges that cross runs, controls or empty anchors are rewritten by
    /// `range_edit::replace` and committed through a structural update.
    pub fn replace_text_range(
        &mut self,
        paragraph: usize,
        start: usize,
        end: usize,
        text: &str,
    ) -> OfficeResult<()> {
        let normalized = text_xml::normalize(self.format, text)?;
        let entry = self
            .paragraphs
            .get(paragraph)
            .ok_or(OfficeError::ParagraphIndex(paragraph))?;
        if start > end || end > entry.utf16_len() {
            return Err(OfficeError::TextRange {
                paragraph,
                start,
                end,
            });
        }

        let mut cursor = 0usize;
        let mut anchor = None;
        for inline in entry.inlines() {
            match inline {
                OfficeInline::Text { run } => {
                    let source = entry.runs()[*run].text();
                    let length = source.encode_utf16().count();
                    let (from, to) = (cursor, cursor + length);
                    for offset in [start, end] {
                        if offset > from
                            && offset < to
                            && range_edit::utf16_byte(source, offset - from).is_none()
                        {
                            return Err(OfficeError::TextRange {
                                paragraph,
                                start,
                                end,
                            });
                        }
                    }
                    if anchor.is_none() {
                        let selected = if start == end {
                            (from < start && start <= to) || (start == 0 && from == 0)
                        } else {
                            from <= start && end <= to
                        };
                        if selected {
                            anchor = Some((*run, from, to));
                        }
                    }
                    cursor = to;
                }
                OfficeInline::Control(control) => cursor += control.count(),
                // A picture is one atomic object character; styling skips it
                // but the caret still moves past it.
                OfficeInline::Image { .. } => cursor += 1,
            }
        }

        if start == end && normalized.is_empty() {
            return Ok(());
        }

        let same_run = if start == end {
            anchor.filter(|(_, from, to)| *from <= start && start <= *to)
        } else {
            anchor.filter(|(_, from, to)| *from <= start && end <= *to)
        };
        if let Some((run, from, _)) = same_run {
            let source = entry.runs()[run].text();
            let begin =
                range_edit::utf16_byte(source, start - from).ok_or(OfficeError::TextRange {
                    paragraph,
                    start,
                    end,
                })?;
            let finish =
                range_edit::utf16_byte(source, end - from).ok_or(OfficeError::TextRange {
                    paragraph,
                    start,
                    end,
                })?;
            let mut spliced = String::with_capacity(source.len() + normalized.len());
            spliced.push_str(&source[..begin]);
            spliced.push_str(&normalized);
            spliced.push_str(&source[finish..]);
            let change = self.recording_history.then(|| TextChange::Run {
                paragraph,
                run,
                start: begin,
                removed: source[begin..finish].to_owned(),
                inserted: normalized.clone(),
            });
            return self.set_run_text(paragraph, run, spliced, change);
        }

        let xml = self.rendered_xml();
        let rendered = range_edit::replace(
            self.format,
            &xml,
            paragraph,
            start,
            end,
            &normalized,
            &self.styles,
        )?;
        self.commit_structure(rendered)
    }

    /// Inserts a sibling immediately before the indexed paragraph, including inside lists/cells.
    pub fn insert_paragraph_before(&mut self, paragraph: usize, text: &str) -> OfficeResult<()> {
        let mut xml = self.rendered_xml();
        let position = {
            let parsed = Document::parse(&xml)?;
            let body = document_body(self.format, &parsed)?;
            body.descendants()
                .filter(|node| map_paragraph_tag(self.format, *node))
                .nth(paragraph)
                .ok_or(OfficeError::ParagraphIndex(paragraph))?
                .range()
                .start
        };
        xml.insert_str(position, &paragraph_xml(self.format, text));
        self.commit_structure(xml)
    }

    /// Appends to the document body, before DOCX section properties, and returns its flat index.
    pub fn append_paragraph(&mut self, text: &str) -> OfficeResult<usize> {
        let mut xml = self.rendered_xml();
        let index = self.paragraphs.len();
        let content = paragraph_xml(self.format, text);
        let (range, replacement) = {
            let parsed = Document::parse(&xml)?;
            let body = document_body(self.format, &parsed)?;
            if let Some(section) = body
                .children()
                .find(|node| node.has_tag_name((WORD_NS, "sectPr")))
            {
                (section.range().start..section.range().start, content)
            } else if empty_element_text_start(body, &xml).is_some() {
                let body_xml = &xml[body.range()];
                let close = body.range().start
                    + body_xml
                        .rfind("</")
                        .expect("parsed nonempty body has a closing tag");
                (close..close, content)
            } else {
                let opening = &xml[body.range()];
                let name = opening[1..]
                    .split(|c: char| c.is_whitespace() || c == '/' || c == '>')
                    .next()
                    .expect("parsed element has a name");
                (
                    body.range(),
                    format!("{}>{content}</{name}>", &opening[..opening.len() - 2]),
                )
            }
        };
        xml.replace_range(range, &replacement);
        self.commit_structure(xml)?;
        Ok(index)
    }

    /// Removes a paragraph. A required final cell/text-box paragraph is cleared instead.
    pub fn remove_paragraph(&mut self, paragraph: usize) -> OfficeResult<()> {
        let mut xml = self.rendered_xml();
        let (range, replacement) = {
            let parsed = Document::parse(&xml)?;
            let body = document_body(self.format, &parsed)?;
            let node = body
                .descendants()
                .filter(|node| map_paragraph_tag(self.format, *node))
                .nth(paragraph)
                .ok_or(OfficeError::ParagraphIndex(paragraph))?;
            let parent = node
                .parent_element()
                .expect("document paragraph has an element parent");
            let last_cell_paragraph = self.format == OfficeFormat::Docx
                && parent.has_tag_name((WORD_NS, "tc"))
                && parent.last_element_child() == Some(node)
                && !parent
                    .children()
                    .filter(|child| child.is_element())
                    .take_while(|child| *child != node)
                    .last()
                    .is_some_and(|child| child.has_tag_name((WORD_NS, "p")));
            let only_textbox_paragraph = self.format == OfficeFormat::Docx
                && parent.has_tag_name((WORD_NS, "txbxContent"))
                && !parent.children().any(|child| {
                    child != node
                        && (child.has_tag_name((WORD_NS, "p"))
                            || child.has_tag_name((WORD_NS, "tbl")))
                });
            let replacement = if last_cell_paragraph || only_textbox_paragraph {
                cleared_word_paragraph(node, &xml)
            } else {
                String::new()
            };
            (node.range(), replacement)
        };
        xml.replace_range(range, &replacement);
        self.commit_structure(xml)
    }

    fn commit_structure(&mut self, xml: String) -> OfficeResult<()> {
        self.commit_structure_with_media(xml, None)
    }

    /// Commits a structural change; `before_media` describes the picture
    /// ownership from before the edit so undo can release newly added parts.
    fn commit_structure_with_media(
        &mut self,
        xml: String,
        before_media: Option<history::MediaState>,
    ) -> OfficeResult<()> {
        if xml == self.rendered_xml() {
            return Ok(());
        }
        let parsed = Document::parse(&xml)?;
        let refreshed = if self.format == OfficeFormat::Odt {
            Some(StyleCatalog::load(
                self.format,
                self.stylesheet.as_deref(),
                &parsed,
            )?)
        } else {
            None
        };
        let paragraphs = read_paragraphs(
            self.format,
            &xml,
            &parsed,
            refreshed.as_ref().unwrap_or(&self.styles),
            Some(&self.media),
        )?;
        let structure = structure::build(self.format, &parsed)?;
        // Node-by-node comparison of the cached tree; no hashing and no extra
        // whole-document parse beyond the one this commit already performs.
        let structural = structure != self.structure;
        // Rendering above is immutable. Preserve the exact pre-commit run mapping,
        // including lazy edits that have not yet become native inline controls.
        let before = self.recording_history.then(|| {
            let mut checkpoint = self.history_checkpoint();
            if let Some(state) = &before_media {
                checkpoint.use_media_state(state);
            }
            checkpoint
        });
        self.xml = xml;
        self.paragraphs = paragraphs;
        self.structure = structure;
        self.structural = structural;
        // The live overlay only keeps pictures the current text still refers to;
        // history checkpoints hold the bytes needed by undo and redo.
        self.prune_media();
        if let Some(styles) = refreshed {
            self.styles = styles;
        }
        self.edits.clear();
        self.xml_changed = true;
        self.revision += 1;
        self.last_change = before.map(|before| TextChange::Structure {
            before: Box::new(before),
            after: Box::new(self.history_checkpoint()),
        });
        Ok(())
    }

    fn rendered_xml(&self) -> String {
        let mut rendered_xml = self.xml.clone();
        let mut changes: Vec<(Range<usize>, String)> = Vec::new();
        let mut openings: BTreeMap<usize, (Range<usize>, String)> = BTreeMap::new();
        for (start, edit) in &self.edits {
            let replacement = match self.format {
                OfficeFormat::Docx => {
                    let range = edit
                        .word_open_tag
                        .as_ref()
                        .expect("DOCX text edit has a text opening");
                    let original = &self.xml[range.clone()];
                    let opening = if edit.word_space.as_deref() != Some("preserve")
                        && (edge_space(&edit.replacement) || has_word_control(&edit.replacement))
                    {
                        word_preserve_space(original)
                    } else {
                        original.to_owned()
                    };
                    openings.insert(range.start, (range.clone(), opening.clone()));
                    text_xml::word_replacement(&edit.replacement, &opening)
                }
                OfficeFormat::Odt => text_xml::odt_elements(&edit.replacement),
            };
            changes.push((*start..edit.end, replacement));
        }
        changes.extend(
            openings
                .into_values()
                .filter(|(range, opening)| *opening != self.xml[range.clone()]),
        );
        changes.sort_unstable_by_key(|(range, _)| std::cmp::Reverse(range.start));
        for (range, replacement) in changes {
            rendered_xml.replace_range(range, &replacement);
        }
        rendered_xml
    }

    /// Inserts a real table before `paragraph`; the caret lands in its first cell.
    pub fn insert_table(
        &mut self,
        paragraph: usize,
        rows: usize,
        columns: usize,
    ) -> OfficeResult<OfficeSelectionEdit> {
        if rows == 0 || columns == 0 {
            return Err(OfficeError::InvalidInline(
                "a table needs at least one row and one column".into(),
            ));
        }
        rows.checked_mul(columns)
            .ok_or_else(|| OfficeError::InvalidInline("table cell count overflows".into()))?;
        let xml = self.rendered_xml();
        let edit = table_edit::insert(self.format, &xml, paragraph, rows, columns)?;
        self.commit_structure(edit.xml)?;
        let caret = selection_edit::paragraph_at_offset(self.format, &self.xml, edit.caret)?;
        Ok(OfficeSelectionEdit {
            selection: OfficeSelection::collapsed(OfficeSelectionPoint {
                paragraph: caret,
                offset_utf16: 0,
            }),
            change: OfficeSelectionChange {
                start_paragraph: caret,
                removed_paragraphs: edit.removed,
                inserted_paragraphs: edit.inserted,
            },
        })
    }

    /// Appends one row at the end of the table that owns `paragraph`.
    pub fn append_table_row(&mut self, paragraph: usize) -> OfficeResult<OfficeSelectionEdit> {
        let xml = self.rendered_xml();
        let edit = table_edit::append_row(self.format, &xml, paragraph)?;
        self.commit_structure(edit.xml)?;
        let caret = selection_edit::paragraph_at_offset(self.format, &self.xml, edit.caret)?;
        Ok(OfficeSelectionEdit {
            selection: OfficeSelection::collapsed(OfficeSelectionPoint {
                paragraph: caret,
                offset_utf16: 0,
            }),
            change: OfficeSelectionChange {
                start_paragraph: caret,
                removed_paragraphs: edit.removed,
                inserted_paragraphs: edit.inserted,
            },
        })
    }

    /// Appends one column at the end of every row of the owning table.
    pub fn append_table_column(&mut self, paragraph: usize) -> OfficeResult<OfficeSelectionEdit> {
        let xml = self.rendered_xml();
        let edit = table_edit::append_column(self.format, &xml, paragraph)?;
        self.commit_structure(edit.xml)?;
        let caret = selection_edit::paragraph_at_offset(self.format, &self.xml, edit.caret)?;
        Ok(OfficeSelectionEdit {
            selection: OfficeSelection::collapsed(OfficeSelectionPoint {
                paragraph: caret,
                offset_utf16: 0,
            }),
            change: OfficeSelectionChange {
                start_paragraph: caret,
                removed_paragraphs: edit.removed,
                inserted_paragraphs: edit.inserted,
            },
        })
    }

    /// Removes the whole table that owns `paragraph`.
    pub fn remove_table(&mut self, paragraph: usize) -> OfficeResult<OfficeSelectionEdit> {
        let xml = self.rendered_xml();
        let edit = table_edit::remove(self.format, &xml, paragraph)?;
        let first = selection_edit::paragraph_at_offset(self.format, &xml, edit.first)?;
        self.commit_structure(edit.xml)?;
        let caret = selection_edit::paragraph_at_offset(self.format, &self.xml, edit.caret)?;
        Ok(OfficeSelectionEdit {
            selection: OfficeSelection::collapsed(OfficeSelectionPoint {
                paragraph: caret,
                offset_utf16: 0,
            }),
            change: OfficeSelectionChange {
                start_paragraph: first,
                removed_paragraphs: edit.removed,
                inserted_paragraphs: 0,
            },
        })
    }

    /// Embeds one picture as an inline object character at the selection.
    #[allow(clippy::too_many_arguments)]
    pub fn insert_image(
        &mut self,
        selection: &OfficeSelection,
        path: impl AsRef<Path>,
        mime: &str,
        width_pt: f64,
        height_pt: f64,
    ) -> OfficeResult<(OfficeSelectionEdit, String)> {
        let extension = media_extension(mime)
            .ok_or_else(|| OfficeError::Media(format!("unsupported picture type: {mime}")))?;
        check_points(width_pt)?;
        check_points(height_pt)?;
        let (start, end) = self.validate_selection(selection)?;
        let bytes = fs::read(path.as_ref())?;
        // Selection replacement keeps the existing same-container rule; the
        // merge it performs is a real tree change the commit reports.
        let (merged, _) = self.prepare_selection_replacement(start, end, &[""])?;
        let media_before = self.media_state();
        let (resource, relation) = self.add_media_part(extension, mime, bytes)?;
        let fragment =
            self.picture_fragment(&resource, relation.as_deref(), width_pt, height_pt)?;
        let rendered = image_edit::insert(
            self.format,
            &merged,
            start.paragraph,
            start.offset_utf16,
            &fragment,
            &self.styles,
        );
        let rendered = match rendered {
            Ok(rendered) => rendered,
            Err(error) => {
                self.restore_media(&media_before);
                return Err(error);
            }
        };
        if let Err(error) = self.commit_structure_with_media(rendered, Some(media_before.clone())) {
            self.restore_media(&media_before);
            return Err(error);
        }
        Ok((
            OfficeSelectionEdit {
                selection: OfficeSelection::collapsed(OfficeSelectionPoint {
                    paragraph: start.paragraph,
                    offset_utf16: start.offset_utf16 + 1,
                }),
                change: OfficeSelectionChange {
                    start_paragraph: start.paragraph,
                    removed_paragraphs: end.paragraph - start.paragraph + 1,
                    inserted_paragraphs: 1,
                },
            },
            resource,
        ))
    }

    /// Rewrites the native size of the picture at one inline offset.
    pub fn set_image_size(
        &mut self,
        paragraph: usize,
        offset_utf16: usize,
        width_pt: f64,
        height_pt: f64,
    ) -> OfficeResult<OfficeSelectionEdit> {
        check_points(width_pt)?;
        check_points(height_pt)?;
        let entry = self
            .paragraphs
            .get(paragraph)
            .ok_or(OfficeError::ParagraphIndex(paragraph))?;
        let mut cursor = 0usize;
        let mut found = None;
        for inline in entry.inlines() {
            match inline {
                OfficeInline::Text { run } => {
                    cursor += entry.runs()[*run].text().encode_utf16().count();
                }
                OfficeInline::Control(control) => cursor += control.count(),
                OfficeInline::Image { image, .. } => {
                    if offset_utf16 >= cursor && offset_utf16 < cursor + 1 {
                        found = Some((*image, cursor));
                    }
                    cursor += 1;
                }
            }
        }
        let (ordinal, start) = found.ok_or_else(|| {
            OfficeError::InvalidSelection(format!(
                "paragraph {paragraph} has no picture at offset {offset_utf16}"
            ))
        })?;
        let rendered = self.rendered_xml();
        let parsed = Document::parse(&rendered)?;
        let node = range_edit::paragraph_node(self.format, &parsed, paragraph)?;
        let refreshed = read_paragraph(
            self.format,
            &rendered,
            node,
            &self.styles,
            Some(&self.media),
        )?;
        let range = refreshed
            .images()
            .get(ordinal)
            .ok_or_else(|| OfficeError::Media("picture index is stale".into()))?
            .range();
        let xml = image_edit::resize(self.format, &rendered, &range, width_pt, height_pt)?;
        self.commit_structure(xml)?;
        Ok(OfficeSelectionEdit {
            selection: OfficeSelection {
                anchor: OfficeSelectionPoint {
                    paragraph,
                    offset_utf16: start,
                },
                head: OfficeSelectionPoint {
                    paragraph,
                    offset_utf16: start + 1,
                },
            },
            change: OfficeSelectionChange {
                start_paragraph: paragraph,
                removed_paragraphs: 0,
                inserted_paragraphs: 0,
            },
        })
    }

    /// Picture whose object character starts at `offset_utf16`.
    pub fn image_at(&self, paragraph: usize, offset_utf16: usize) -> Option<&OfficeImage> {
        let entry = self.paragraphs.get(paragraph)?;
        let mut cursor = 0usize;
        for inline in entry.inlines() {
            match inline {
                OfficeInline::Text { run } => {
                    cursor += entry.runs()[*run].text().encode_utf16().count();
                }
                OfficeInline::Control(control) => cursor += control.count(),
                OfficeInline::Image { image, .. } => {
                    if cursor == offset_utf16 {
                        return Some(&entry.images()[*image]);
                    }
                    cursor += 1;
                }
            }
        }
        None
    }

    #[cfg(test)]
    pub(super) fn media_part_count(&self) -> usize {
        self.media_parts.len()
    }

    fn media_state(&self) -> history::MediaState {
        history::MediaState {
            media: Arc::clone(&self.media),
            parts: Arc::clone(&self.media_parts),
            added: Arc::clone(&self.added_media),
        }
    }

    fn restore_media(&mut self, state: &history::MediaState) {
        self.media = Arc::clone(&state.media);
        self.media_parts = Arc::clone(&state.parts);
        self.added_media = Arc::clone(&state.added);
    }

    /// Drops overlay parts the current text no longer references.
    fn prune_media(&mut self) {
        if self.media_parts.is_empty() {
            return;
        }
        let referenced: std::collections::BTreeSet<String> = self
            .paragraphs
            .iter()
            .flat_map(|paragraph| paragraph.images())
            .filter_map(|image| image.resource().map(str::to_owned))
            .collect();
        if self
            .media_parts
            .keys()
            .all(|resource| referenced.contains(resource))
        {
            return;
        }
        Arc::make_mut(&mut self.media_parts).retain(|resource, _| referenced.contains(resource));
        Arc::make_mut(&mut self.added_media).retain(|media| referenced.contains(&media.resource));
    }

    /// Allocates a fresh media part and registers its relationship id.
    fn add_media_part(
        &mut self,
        extension: &str,
        mime: &str,
        bytes: Vec<u8>,
    ) -> OfficeResult<(String, Option<String>)> {
        let mut archive = ZipArchive::new(Cursor::new(self.package.as_ref()))?;
        let mut names: std::collections::BTreeSet<String> =
            self.media_parts.keys().cloned().collect();
        for index in 0..archive.len() {
            names.insert(archive.by_index(index)?.name().to_owned());
        }
        // Names are monotonic for the whole editing session: undo restores the
        // overlay but never the allocator, so a resource URL always maps to the
        // same bytes.
        let mut number = self.next_media_number.max(1);
        let resource = loop {
            let candidate = match self.format {
                OfficeFormat::Docx => format!("word/media/image{number}.{extension}"),
                OfficeFormat::Odt => format!("Pictures/image{number}.{extension}"),
            };
            if !names.contains(&candidate) {
                break candidate;
            }
            number += 1;
        };
        self.next_media_number = number + 1;
        let relation = match self.format {
            OfficeFormat::Docx => {
                let relationships = read_part_text(&mut archive, "word/_rels/document.xml.rels")?
                    .unwrap_or_default();
                // Relationship ids created earlier in this session are not in
                // the base part yet, so both sources decide the next free id.
                let added = self
                    .added_media
                    .iter()
                    .filter_map(|media| media.relation.as_deref())
                    .filter_map(relation_number)
                    .max()
                    .unwrap_or(0);
                let next = highest_relation(&relationships).max(added) + 1;
                Some(format!("rId{next}"))
            }
            OfficeFormat::Odt => None,
        };
        Arc::make_mut(&mut self.media_parts).insert(resource.clone(), Arc::from(bytes));
        Arc::make_mut(&mut self.added_media).push(AddedMedia {
            resource: resource.clone(),
            mime: mime.to_owned(),
            relation: relation.clone(),
        });
        Arc::make_mut(&mut self.media).add(relation.clone(), resource.clone(), mime);
        Ok((resource, relation))
    }

    /// Builds an inline picture run shaped like `CT_Inline`/`CT_Picture` so
    /// Word and LibreOffice both render it, including the frame geometry.
    fn picture_fragment(
        &self,
        resource: &str,
        relation: Option<&str>,
        width_pt: f64,
        height_pt: f64,
    ) -> OfficeResult<String> {
        let name = resource.rsplit('/').next().unwrap_or(resource);
        match self.format {
            OfficeFormat::Docx => {
                let rendered = self.rendered_xml();
                let parsed = Document::parse(&rendered)?;
                let mut used = std::collections::BTreeSet::new();
                for element in parsed
                    .descendants()
                    .filter(|node| node.has_tag_name((WORD_DRAWING_NS, "docPr")))
                {
                    if let Some(id) = element
                        .attribute("id")
                        .and_then(|value| value.trim().parse::<usize>().ok())
                    {
                        used.insert(id);
                    }
                }
                let mut id = 1usize;
                while used.contains(&id) {
                    id += 1;
                }
                let cx = (width_pt * 12700.0).round() as i64;
                let cy = (height_pt * 12700.0).round() as i64;
                Ok(format!(
                    r#"<w:r xmlns:w="{WORD_NS}"><w:drawing><wp:inline xmlns:wp="{WORD_DRAWING_NS}" distT="0" distB="0" distL="0" distR="0"><wp:extent cx="{cx}" cy="{cy}"/><wp:effectExtent l="0" t="0" r="0" b="0"/><wp:docPr id="{id}" name="Picture {id}"/><wp:cNvGraphicFramePr><a:graphicFrameLocks xmlns:a="{DRAWING_NS}" noChangeAspect="1"/></wp:cNvGraphicFramePr><a:graphic xmlns:a="{DRAWING_NS}"><a:graphicData uri="{PIC_NS}"><pic:pic xmlns:pic="{PIC_NS}"><pic:nvPicPr><pic:cNvPr id="{id}" name="{name}"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip xmlns:r="{OFFICE_RELATIONSHIPS_NS}" r:embed="{}"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="{cx}" cy="{cy}"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>"#,
                    relation.unwrap_or_default()
                ))
            }
            OfficeFormat::Odt => Ok(format!(
                r#"<draw:frame xmlns:draw="{ODT_DRAWING_NS}" xmlns:text="{TEXT_NS}" xmlns:svg="{SVG_NS}" xmlns:xlink="{XLINK_NS}" text:anchor-type="as-char" svg:width="{width_pt}pt" svg:height="{height_pt}pt"><draw:image xlink:href="{resource}"/></draw:frame>"#
            )),
        }
    }

    /// Produces immutable ZIP and XML content, independent of subsequent edits to the model.
    pub fn snapshot(&self) -> OfficeSnapshot {
        let referenced: std::collections::BTreeSet<String> = self
            .paragraphs
            .iter()
            .flat_map(|paragraph| paragraph.images())
            .filter_map(|image| image.resource().map(str::to_owned))
            .collect();
        OfficeSnapshot {
            format: self.format,
            package: Arc::clone(&self.package),
            media: Arc::clone(&self.media_parts),
            added: Arc::clone(&self.added_media),
            referenced: Arc::new(referenced),
            changed_xml: (self.xml_changed || !self.edits.is_empty()).then(|| self.rendered_xml()),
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
    media: Arc<BTreeMap<String, Arc<[u8]>>>,
    added: Arc<Vec<AddedMedia>>,
    referenced: Arc<std::collections::BTreeSet<String>>,
    changed_xml: Option<String>,
    revision: u64,
}

/// One picture part created by this session.
#[derive(Debug, Clone)]
pub(in crate::office) struct AddedMedia {
    resource: String,
    mime: String,
    relation: Option<String>,
}

impl OfficeSnapshot {
    pub fn revision(&self) -> u64 {
        self.revision
    }

    /// Writes to a same-directory temporary file and renames after ZIP finalization.
    pub fn write_to(&self, target: impl AsRef<Path>) -> OfficeResult<()> {
        let target = target.as_ref();
        let mut source = ZipArchive::new(Cursor::new(self.package.as_ref()))?;
        let overrides = self.overrides(&mut source)?;
        let mut pending = NamedTempFile::new_in(target.parent().unwrap_or(Path::new(".")))?;
        {
            let mut writer = ZipWriter::new(pending.as_file_mut());
            let mut seen: std::collections::BTreeSet<String> = std::collections::BTreeSet::new();
            for index in 0..source.len() {
                let entry = source.by_index(index)?;
                let name = entry.name().to_owned();
                seen.insert(name.clone());
                let replacement: Option<&[u8]> = if name == self.format.part_name() {
                    self.changed_xml.as_ref().map(|xml| xml.as_bytes())
                } else {
                    overrides.get(&name).map(|bytes| bytes.as_slice())
                };
                match replacement {
                    Some(bytes) => {
                        let mut options =
                            SimpleFileOptions::default().compression_method(entry.compression());
                        if let Some(timestamp) = entry.last_modified() {
                            options = options.last_modified_time(timestamp);
                        }
                        if let Some(mode) = entry.unix_mode() {
                            options = options.unix_permissions(mode);
                        }
                        writer.start_file(name, options)?;
                        writer.write_all(bytes)?;
                    }
                    // Raw copy retains compressed payload and metadata for opaque parts.
                    None => writer.raw_copy_file(entry)?,
                }
            }
            for (name, bytes) in &overrides {
                if seen.contains(name) {
                    continue;
                }
                writer.start_file(
                    name.as_str(),
                    SimpleFileOptions::default()
                        .compression_method(zip::CompressionMethod::Deflated),
                )?;
                writer.write_all(bytes)?;
            }
            writer.finish()?;
        }
        pending.as_file_mut().sync_all()?;
        pending
            .into_temp_path()
            .persist(target)
            .map_err(|error| OfficeError::Io(error.error))?;
        Ok(())
    }

    /// Package parts implied by the pictures the current document references.
    ///
    /// Media created in this session are written only while an inline still
    /// refers to them, so undoing an insertion and saving cannot leak an
    /// unreferenced part. Relationship, content-type and manifest entries are
    /// appended to the original parts and never rewrite existing entries.
    fn overrides(
        &self,
        archive: &mut ZipArchive<Cursor<&[u8]>>,
    ) -> OfficeResult<BTreeMap<String, Vec<u8>>> {
        let mut overrides = BTreeMap::new();
        if self.added.is_empty() {
            return Ok(overrides);
        }
        let referenced: Vec<&AddedMedia> = self
            .added
            .iter()
            .filter(|media| self.referenced.contains(&media.resource))
            .collect();
        if referenced.is_empty() {
            return Ok(overrides);
        }
        for media in &referenced {
            if let Some(bytes) = self.media.get(&media.resource) {
                overrides.insert(media.resource.clone(), bytes.to_vec());
            }
        }
        match self.format {
            OfficeFormat::Docx => {
                let mut relationships = read_part_text(archive, "word/_rels/document.xml.rels")?
                    .unwrap_or_else(|| {
                        r#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"></Relationships>"#.to_owned()
                    });
                let closing = relationships
                    .rfind("</Relationships>")
                    .ok_or_else(|| OfficeError::Media("relationship part is malformed".into()))?;
                let mut entries = String::new();
                for media in &referenced {
                    entries.push_str(&format!(
                        r#"<Relationship Id="{}" Type="{IMAGE_RELATIONSHIP}" Target="{}"/>"#,
                        media.relation.as_deref().unwrap_or_default(),
                        media.resource.trim_start_matches("word/")
                    ));
                }
                relationships.insert_str(closing, &entries);
                overrides.insert(
                    "word/_rels/document.xml.rels".to_owned(),
                    relationships.into_bytes(),
                );

                let mut types = read_part_text(archive, "[Content_Types].xml")?.unwrap_or_default();
                let mut defaults = String::new();
                let mut declared = std::collections::BTreeSet::new();
                for media in &referenced {
                    let extension = media.resource.rsplit('.').next().unwrap_or_default();
                    if types.contains(&format!(r#"Extension="{extension}""#))
                        || !declared.insert(extension.to_owned())
                    {
                        continue;
                    }
                    defaults.push_str(&format!(
                        r#"<Default Extension="{extension}" ContentType="{}"/>"#,
                        media.mime
                    ));
                }
                if !defaults.is_empty() {
                    let closing = types.rfind("</Types>").ok_or_else(|| {
                        OfficeError::Media("content type part is malformed".into())
                    })?;
                    types.insert_str(closing, &defaults);
                    overrides.insert("[Content_Types].xml".to_owned(), types.into_bytes());
                }
            }
            OfficeFormat::Odt => {
                let mut manifest =
                    read_part_text(archive, "META-INF/manifest.xml")?.unwrap_or_default();
                let closing = manifest
                    .rfind("</manifest:manifest>")
                    .ok_or_else(|| OfficeError::Media("package manifest is malformed".into()))?;
                let mut entries = String::new();
                for media in &referenced {
                    entries.push_str(&format!(
                        r#"<manifest:file-entry manifest:full-path="{}" manifest:media-type="{}"/>"#,
                        media.resource, media.mime
                    ));
                }
                manifest.insert_str(closing, &entries);
                overrides.insert("META-INF/manifest.xml".to_owned(), manifest.into_bytes());
            }
        }
        Ok(overrides)
    }
}

pub(super) const IMAGE_RELATIONSHIP: &str =
    "http://schemas.openxmlformats.org/officeDocument/2006/relationships/image";

fn read_part_text(
    archive: &mut ZipArchive<Cursor<&[u8]>>,
    name: &str,
) -> OfficeResult<Option<String>> {
    let mut text = String::new();
    match archive.by_name(name) {
        Ok(mut entry) => {
            entry.read_to_string(&mut text)?;
            Ok(Some(text))
        }
        Err(zip::result::ZipError::FileNotFound) => Ok(None),
        Err(error) => Err(error.into()),
    }
}

/// Picture formats the engine embeds without re-encoding the source bytes.
fn media_extension(mime: &str) -> Option<&'static str> {
    match mime {
        "image/png" => Some("png"),
        "image/jpeg" => Some("jpg"),
        "image/gif" => Some("gif"),
        "image/bmp" => Some("bmp"),
        "image/webp" => Some("webp"),
        "image/svg+xml" => Some("svg"),
        _ => None,
    }
}

fn check_points(value: f64) -> OfficeResult<()> {
    if value.is_finite() && value > 0.0 {
        Ok(())
    } else {
        Err(OfficeError::Media(
            "picture size must be a finite positive point value".into(),
        ))
    }
}

fn relation_number(id: &str) -> Option<usize> {
    id.strip_prefix("rId")?.parse::<usize>().ok()
}

/// Highest `rIdN` used by an existing relationship part.
fn highest_relation(relationships: &str) -> usize {
    let mut highest = 0usize;
    for segment in relationships.split("Id=\"rId").skip(1) {
        let digits: String = segment.chars().take_while(char::is_ascii_digit).collect();
        if let Ok(number) = digits.parse::<usize>() {
            highest = highest.max(number);
        }
    }
    highest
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

fn read_paragraphs(
    format: OfficeFormat,
    xml: &str,
    parsed: &Document<'_>,
    styles: &StyleCatalog,
    media: Option<&MediaCatalog>,
) -> OfficeResult<Vec<OfficeParagraph>> {
    let body = document_body(format, parsed)?;

    let mut paragraphs = Vec::new();
    for paragraph in body
        .descendants()
        .filter(|node| map_paragraph_tag(format, *node))
    {
        paragraphs.push(read_paragraph(format, xml, paragraph, styles, media)?);
    }
    Ok(paragraphs)
}

fn read_paragraph(
    format: OfficeFormat,
    xml: &str,
    paragraph: Node<'_, '_>,
    styles: &StyleCatalog,
    media: Option<&MediaCatalog>,
) -> OfficeResult<OfficeParagraph> {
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
    let mut inlines = Vec::new();
    let mut images = Vec::new();
    for node in paragraph.descendants() {
        // A text box may contain nested paragraphs with independent run indices.
        if nearest_paragraph(format, node) != Some(paragraph) {
            continue;
        }
        if node.is_text() {
            if let Some(run) = read_run(format, paragraph, node, xml, styles) {
                inlines.push(OfficeInline::Text { run: runs.len() });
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
                    inlines.push(OfficeInline::Text { run: runs.len() });
                    runs.push(OfficeTextRun {
                        text: String::new(),
                        style_name: None,
                        computed_style: styles.resolve(format, paragraph, node),
                        formatting_xml: child_xml(word_run, WORD_NS, "rPr", xml),
                        editable: true,
                        text_range: position..position,
                        word_open_tag: Some(node.range().start..position),
                        word_space: node
                            .attribute((roxmltree::NS_XML_URI, "space"))
                            .map(str::to_owned),
                    });
                }
            }
        }
        if let Some(image) = read_image(format, paragraph, node, media)? {
            // A picture keeps its own run entry so inline `run` indexes stay
            // aligned with the ordered run list even in mixed runs.
            runs.push(OfficeTextRun {
                text: String::new(),
                style_name: None,
                computed_style: styles.resolve(format, paragraph, node),
                formatting_xml: None,
                editable: false,
                text_range: node.range().start..node.range().start,
                word_open_tag: None,
                word_space: None,
            });
            images.push(image);
            inlines.push(OfficeInline::Image {
                run: runs.len() - 1,
                image: images.len() - 1,
            });
        }
        if let Some(control) = read_control(format, paragraph, node, xml)? {
            inlines.push(OfficeInline::Control(Box::new(control)));
        }
    }
    if format == OfficeFormat::Odt
        && runs.is_empty()
        && !paragraph.children().any(|child| child.is_element())
    {
        // Only a truly empty <text:p></text:p> gets a synthetic anchor. A
        // paragraph holding an empty span or control keeps its own source
        // token so a range edit cannot invent a sibling text node.
        if let Some(position) = empty_element_text_start(paragraph, xml) {
            inlines.push(OfficeInline::Text { run: runs.len() });
            runs.push(OfficeTextRun {
                text: String::new(),
                style_name: None,
                computed_style: styles.resolve(format, paragraph, paragraph),
                formatting_xml: None,
                editable: true,
                text_range: position..position,
                word_open_tag: None,
                word_space: None,
            });
        }
    }
    Ok(OfficeParagraph {
        kind,
        style_name,
        computed_style: styles.resolve_paragraph(format, paragraph),
        formatting_xml,
        runs: Arc::new(runs),
        inlines: Arc::new(inlines),
        images: Arc::new(images),
    })
}

pub(super) fn document_body<'a, 'input>(
    format: OfficeFormat,
    parsed: &'a Document<'input>,
) -> OfficeResult<Node<'a, 'input>> {
    parsed
        .descendants()
        .find(|node| match format {
            OfficeFormat::Docx => node.has_tag_name((WORD_NS, "body")),
            OfficeFormat::Odt => node.has_tag_name((OFFICE_NS, "text")),
        })
        .ok_or(OfficeError::MissingBody(format))
}

fn paragraph_xml(format: OfficeFormat, text: &str) -> String {
    match format {
        OfficeFormat::Docx => {
            let mut contents = String::new();
            let mut segment = String::new();
            let mut characters = text.chars().peekable();
            while let Some(character) = characters.next() {
                if matches!(character, '\t' | '\n' | '\r') {
                    if !segment.is_empty() {
                        contents.push_str(&format!(
                            r#"<w:t xml:space="preserve">{}</w:t>"#,
                            escape_xml(&segment)
                        ));
                        segment.clear();
                    }
                    if character == '\t' {
                        contents.push_str("<w:tab/>");
                    } else {
                        if character == '\r' && characters.peek() == Some(&'\n') {
                            characters.next();
                        }
                        contents.push_str("<w:br/>");
                    }
                } else {
                    segment.push(character);
                }
            }
            if !segment.is_empty() || contents.is_empty() {
                contents.push_str(&format!(
                    r#"<w:t xml:space="preserve">{}</w:t>"#,
                    escape_xml(&segment)
                ));
            }
            format!(r#"<w:p xmlns:w="{WORD_NS}"><w:r>{contents}</w:r></w:p>"#)
        }
        OfficeFormat::Odt => {
            let mut contents = String::new();
            let mut spaces = 0;
            let mut characters = text.chars().peekable();
            while let Some(character) = characters.next() {
                if character == ' ' {
                    spaces += 1;
                    continue;
                }
                append_odt_spaces(&mut contents, spaces);
                spaces = 0;
                match character {
                    '\t' => contents.push_str("<text:tab/>"),
                    '\r' | '\n' => {
                        if character == '\r' && characters.peek() == Some(&'\n') {
                            characters.next();
                        }
                        contents.push_str("<text:line-break/>");
                    }
                    '&' => contents.push_str("&amp;"),
                    '<' => contents.push_str("&lt;"),
                    '>' => contents.push_str("&gt;"),
                    _ => contents.push(character),
                }
            }
            append_odt_spaces(&mut contents, spaces);
            format!(r#"<text:p xmlns:text="{TEXT_NS}">{contents}</text:p>"#)
        }
    }
}

fn append_odt_spaces(output: &mut String, count: usize) {
    if count == 1 {
        output.push_str("<text:s/>");
    } else if count > 1 {
        output.push_str(&format!(r#"<text:s text:c="{count}"/>"#));
    }
}

fn cleared_word_paragraph(node: Node<'_, '_>, xml: &str) -> String {
    let range = node.range();
    let element = &xml[range.clone()];
    let name = element[1..]
        .split(|c: char| c.is_whitespace() || c == '/' || c == '>')
        .next()
        .expect("parsed paragraph has a name");
    let opening = if let Some(end) = empty_element_text_start(node, xml) {
        xml[range.start..end].to_owned()
    } else {
        format!("{}>", &element[..element.len() - 2])
    };
    let properties = child_xml(node, WORD_NS, "pPr", xml).unwrap_or_default();
    format!(r#"{opening}{properties}<w:r xmlns:w="{WORD_NS}"><w:t></w:t></w:r></{name}>"#)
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

pub(super) fn nearest_paragraph<'a, 'input>(
    format: OfficeFormat,
    node: Node<'a, 'input>,
) -> Option<Node<'a, 'input>> {
    node.ancestors()
        .find(|ancestor| map_paragraph_tag(format, *ancestor))
}

pub(super) fn map_paragraph_tag(format: OfficeFormat, node: Node<'_, '_>) -> bool {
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
    styles: &StyleCatalog,
) -> Option<OfficeTextRun> {
    let parent = text.parent()?;
    let text_range = range_edit::text_payload_range(text, xml);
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
            let opening_end = empty_element_text_start(parent, xml)?;
            (
                None,
                child_xml(word_run, WORD_NS, "rPr", xml),
                Some(parent.range().start..opening_end),
                parent
                    .attribute((roxmltree::NS_XML_URI, "space"))
                    .map(str::to_owned),
            )
        }
        OfficeFormat::Odt => {
            if !odt_inline_context(text, paragraph) {
                return None;
            }
            (odt_span_style(text, paragraph), None, None, None)
        }
    };
    Some(OfficeTextRun {
        text: value,
        style_name,
        computed_style: styles.resolve(format, paragraph, text),
        formatting_xml,
        editable: true,
        text_range,
        word_open_tag,
        word_space,
    })
}

pub(super) fn child_xml(
    node: Node<'_, '_>,
    namespace: &str,
    name: &str,
    source: &str,
) -> Option<String> {
    node.children()
        .find(|child| child.has_tag_name((namespace, name)))
        .map(|child| source[child.range()].to_owned())
}

pub(super) fn escape_xml(text: &str) -> String {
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

fn has_word_control(text: &str) -> bool {
    text.chars()
        .any(|character| matches!(character, '\t' | '\n' | '\u{b}' | '\u{c}'))
}

fn word_preserve_space(opening: &str) -> String {
    let bytes = opening.as_bytes();
    let close = match opening.rfind('>') {
        Some(close) => close,
        None => return opening.to_owned(),
    };
    let mut index = usize::from(opening.starts_with('<'));
    while index < close && !bytes[index].is_ascii_whitespace() && bytes[index] != b'/' {
        index += 1;
    }
    while index < close {
        while index < close && bytes[index].is_ascii_whitespace() {
            index += 1;
        }
        let name_start = index;
        while index < close
            && !bytes[index].is_ascii_whitespace()
            && bytes[index] != b'='
            && bytes[index] != b'>'
        {
            index += 1;
        }
        let name = &opening[name_start..index];
        while index < close && bytes[index].is_ascii_whitespace() {
            index += 1;
        }
        if name.is_empty() || index == close || bytes[index] != b'=' {
            continue;
        }
        index += 1;
        while index < close && bytes[index].is_ascii_whitespace() {
            index += 1;
        }
        if index == close || !matches!(bytes[index], b'\'' | b'"') {
            continue;
        }
        let quote = bytes[index];
        let value_start = index + 1;
        index = value_start;
        while index < close && bytes[index] != quote {
            index += 1;
        }
        if name == "xml:space" {
            let mut revised = opening.to_owned();
            revised.replace_range(value_start..index.min(close), "preserve");
            return revised;
        }
    }
    let mut revised = opening.to_owned();
    revised.insert_str(close, " xml:space=\"preserve\"");
    revised
}

#[cfg(test)]
mod range_tests;

#[cfg(test)]
mod paragraph_tests {
    use super::*;
    use tempfile::tempdir;

    pub(super) fn fixture(format: OfficeFormat, xml: &str) -> OfficeResult<OfficeDocument> {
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
        writer.start_file("unmodified.bin", SimpleFileOptions::default())?;
        writer.write_all(&[0, 255, 17, 92])?;
        OfficeDocument::from_package(format, writer.finish()?.into_inner().into())
    }

    pub(super) fn main_xml(path: &Path, format: OfficeFormat) -> OfficeResult<String> {
        let mut archive = ZipArchive::new(fs::File::open(path)?)?;
        let mut xml = String::new();
        archive
            .by_name(format.part_name())?
            .read_to_string(&mut xml)?;
        let mut marker = Vec::new();
        archive
            .by_name("unmodified.bin")?
            .read_to_end(&mut marker)?;
        assert_eq!(marker, [0, 255, 17, 92]);
        Ok(xml)
    }

    #[test]
    fn test_inline_docx_controls_styles_pending_edits_and_roundtrip() -> OfficeResult<()> {
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="720"/></w:tabs></w:pPr><w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve"> A😀</w:t><w:tab/><w:t>猫 &amp;</w:t><w:br/><w:t>Z</w:t><w:br w:type="page"/><w:br w:type="column"/><w:cr/><w:noBreakHyphen/><w:softHyphen/><w:lastRenderedPageBreak/><w:ptab w:alignment="right" w:relativeTo="margin" w:leader="none"/></w:r></w:p></w:body></w:document>"#
        );
        let mut document = fixture(OfficeFormat::Docx, &xml)?;
        let paragraph = &document.paragraphs()[0];
        let expected = " A😀\t猫 &\nZ\u{c}\u{b}\n\u{2011}\u{ad}\t";
        assert_eq!(paragraph.plain_text(), expected);
        assert_eq!(paragraph.utf16_len(), expected.encode_utf16().count());
        assert_eq!(paragraph.runs().len(), 3);
        assert_eq!(paragraph.inlines().len(), 11);
        let super::super::OfficeInline::Control(control) = &paragraph.inlines()[1] else {
            panic!("expected tab")
        };
        assert_eq!(control.kind(), super::super::OfficeControlKind::Tab);
        assert!(control.formatting_xml().unwrap().contains("w:b"));
        document.replace_run_text(0, 1, "换😀")?;
        let expected = " A😀\t换😀\nZ\u{c}\u{b}\n\u{2011}\u{ad}\t";
        assert_eq!(document.paragraphs()[0].plain_text(), expected);
        let folder = tempdir()?;
        let path = folder.path().join("controls.docx");
        document.save_to(&path)?;
        let saved_xml = main_xml(&path, OfficeFormat::Docx)?;
        assert!(saved_xml.contains(r#"w:relativeTo="margin""#));
        assert!(saved_xml.contains(r#"w:pos="720""#));
        let reopened = OfficeDocument::open(path)?;
        assert_eq!(reopened.paragraphs()[0].plain_text(), expected);
        assert_eq!(reopened.paragraphs()[0].runs()[1].text(), "换😀");
        Ok(())
    }

    #[test]
    fn test_inline_odt_explicit_spaces_and_span_controls_roundtrip() -> OfficeResult<()> {
        let xml = format!(
            r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p text:style-name="Body">A<text:s text:c="3"/><text:span text:style-name="Emphasis">😀<text:tab/><text:s/><text:line-break/>Z</text:span><text:soft-page-break/>尾</text:p></office:text></office:body></office:document-content>"#
        );
        let mut document = fixture(OfficeFormat::Odt, &xml)?;
        let paragraph = &document.paragraphs()[0];
        assert_eq!(paragraph.plain_text(), "A   😀\t \nZ尾");
        assert_eq!(paragraph.runs().len(), 4);
        let super::super::OfficeInline::Control(control) = &paragraph.inlines()[3] else {
            panic!("expected tab")
        };
        assert_eq!(control.style_name(), Some("Emphasis"));
        document.replace_run_text(0, 1, "猫😀")?;
        assert_eq!(document.paragraphs()[0].plain_text(), "A   猫😀\t \nZ尾");
        let folder = tempdir()?;
        let path = folder.path().join("controls.odt");
        document.save_to(&path)?;
        main_xml(&path, OfficeFormat::Odt)?;
        assert_eq!(
            OfficeDocument::open(path)?.paragraphs()[0].plain_text(),
            "A   猫😀\t \nZ尾"
        );
        Ok(())
    }

    #[test]
    fn test_inline_nested_word_textbox_has_independent_content() -> OfficeResult<()> {
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>外</w:t><w:tab/><w:pict><w:txbxContent><w:p><w:r><w:t>内</w:t><w:br/><w:t>结束</w:t></w:r></w:p></w:txbxContent></w:pict><w:t>尾</w:t></w:r></w:p></w:body></w:document>"#
        );
        let document = fixture(OfficeFormat::Docx, &xml)?;
        assert_eq!(document.paragraphs().len(), 2);
        assert_eq!(document.paragraphs()[0].plain_text(), "外\t尾");
        assert_eq!(document.paragraphs()[1].plain_text(), "内\n结束");
        Ok(())
    }

    #[test]
    fn test_inline_odt_unstyled_nested_span_inherits_nearest_explicit_style() -> OfficeResult<()> {
        let xml = format!(
            r#"<o:document-content xmlns:o="{OFFICE_NS}" xmlns:t="{TEXT_NS}"><o:body><o:text><t:p><t:span t:style-name="Outer"><t:span>猫<t:tab/></t:span><t:span t:style-name="Inner"><t:span>内<t:line-break/></t:span></t:span></t:span></t:p></o:text></o:body></o:document-content>"#
        );
        let document = fixture(OfficeFormat::Odt, &xml)?;
        let paragraph = &document.paragraphs()[0];
        assert_eq!(paragraph.runs()[0].style_name(), Some("Outer"));
        assert_eq!(paragraph.runs()[1].style_name(), Some("Inner"));
        let super::super::OfficeInline::Control(tab) = &paragraph.inlines()[1] else {
            panic!("expected tab")
        };
        assert_eq!(tab.style_name(), Some("Outer"));
        let super::super::OfficeInline::Control(line) = &paragraph.inlines()[3] else {
            panic!("expected break")
        };
        assert_eq!(line.style_name(), Some("Inner"));
        Ok(())
    }

    #[test]
    fn test_inline_blank_and_appended_native_whitespace_match_both_formats() -> OfficeResult<()> {
        for format in [OfficeFormat::Docx, OfficeFormat::Odt] {
            let mut document = OfficeDocument::create(format)?;
            assert_eq!(document.paragraphs()[0].plain_text(), "");
            assert_eq!(document.paragraphs()[0].utf16_len(), 0);
            let index = document.append_paragraph("  A\t😀\r\n尾  ")?;
            assert_eq!(document.paragraphs()[index].plain_text(), "  A\t😀\n尾  ");
            assert_eq!(document.paragraphs()[index].utf16_len(), 10);
        }
        Ok(())
    }

    #[test]
    fn test_inline_invalid_control_values_are_not_silently_reinterpreted() {
        for count in ["0", "bad", "-1"] {
            let xml = format!(
                r#"<o:document-content xmlns:o="{OFFICE_NS}" xmlns:t="{TEXT_NS}"><o:body><o:text><t:p><t:s t:c="{count}"/></t:p></o:text></o:body></o:document-content>"#
            );
            assert!(fixture(OfficeFormat::Odt, &xml).is_err());
        }
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:br w:type="invalid"/></w:r></w:p></w:body></w:document>"#
        );
        assert!(fixture(OfficeFormat::Docx, &xml).is_err());
    }

    #[test]
    fn test_paragraph_docx_structure_pending_edits_and_snapshot() -> OfficeResult<()> {
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:t>外</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p><w:r><w:t>格</w:t></w:r></w:p></w:tc></w:tr></w:tbl><w:p><w:r><w:t>尾</w:t></w:r></w:p><w:sectPr><w:pgSz w:w="11906"/></w:sectPr></w:body></w:document>"#
        );
        let mut document = fixture(OfficeFormat::Docx, &xml)?;
        document.replace_run_text(0, 0, "改")?;
        let previous = document.snapshot();
        document.insert_paragraph_before(1, " 新格 & Ω ")?;
        assert_eq!(document.append_paragraph("追加")?, 4);
        document.remove_paragraph(2)?;
        document.replace_run_text(0, 0, "第二次修改")?;
        let folder = tempdir()?;
        let saved = folder.path().join("saved.docx");
        document.save_to(&saved)?;
        let result = main_xml(&saved, OfficeFormat::Docx)?;
        let parsed = Document::parse(&result)?;
        let cell = parsed
            .descendants()
            .find(|n| n.has_tag_name((WORD_NS, "tc")))
            .unwrap();
        assert_eq!(
            cell.children()
                .filter(|n| n.has_tag_name((WORD_NS, "p")))
                .count(),
            1
        );
        assert!(cell.descendants().any(|n| n.text() == Some(" 新格 & Ω ")));
        let body = parsed
            .descendants()
            .find(|n| n.has_tag_name((WORD_NS, "body")))
            .unwrap();
        assert!(body
            .last_element_child()
            .unwrap()
            .has_tag_name((WORD_NS, "sectPr")));
        let reopened = OfficeDocument::open(&saved)?;
        assert_eq!(reopened.paragraphs().len(), 4);
        assert_eq!(reopened.paragraphs()[0].runs()[0].text(), "第二次修改");
        assert_eq!(reopened.paragraphs()[1].runs()[0].text(), " 新格 & Ω ");
        assert_eq!(reopened.paragraphs()[3].runs()[0].text(), "追加");
        let old = folder.path().join("old.docx");
        previous.write_to(&old)?;
        let old = OfficeDocument::open(old)?;
        assert_eq!(old.paragraphs().len(), 3);
        assert_eq!(old.paragraphs()[0].runs()[0].text(), "改");
        assert_eq!(old.paragraphs()[1].runs()[0].text(), "格");
        Ok(())
    }

    #[test]
    fn test_paragraph_odt_keeps_list_parent_and_foreign_content() -> OfficeResult<()> {
        let xml = format!(
            r#"<office:document-content xmlns:office="{OFFICE_NS}" xmlns:text="{TEXT_NS}"><office:body><office:text><text:p/><text:list><text:list-item><text:p>列表</text:p></text:list-item></text:list><text:h text:outline-level="1">标题</text:h><!--preserve--></office:text></office:body></office:document-content>"#
        );
        let mut document = fixture(OfficeFormat::Odt, &xml)?;
        document.insert_paragraph_before(1, "新 & Ω")?;
        document.remove_paragraph(2)?;
        assert_eq!(document.append_paragraph("末尾")?, 3);
        document.remove_paragraph(0)?;
        document.replace_run_text(0, 0, "列表内新文字")?;
        let folder = tempdir()?;
        let path = folder.path().join("saved.odt");
        document.save_to(&path)?;
        let result = main_xml(&path, OfficeFormat::Odt)?;
        let parsed = Document::parse(&result)?;
        let list = parsed
            .descendants()
            .find(|n| n.has_tag_name((TEXT_NS, "list-item")))
            .unwrap();
        assert_eq!(
            list.children()
                .filter(|n| n.has_tag_name((TEXT_NS, "p")))
                .count(),
            1
        );
        assert!(list.descendants().any(|n| n.text() == Some("列表内新文字")));
        assert!(result.contains("<!--preserve-->"));
        let reopened = OfficeDocument::open(path)?;
        assert_eq!(reopened.paragraphs().len(), 3);
        assert_eq!(reopened.paragraphs()[1].kind(), ParagraphKind::Heading);
        assert_eq!(reopened.paragraphs()[2].runs()[0].text(), "末尾");
        Ok(())
    }

    #[test]
    fn test_paragraph_empty_self_closing_bodies_are_editable() -> OfficeResult<()> {
        for format in [OfficeFormat::Docx, OfficeFormat::Odt] {
            let xml = match format {
                OfficeFormat::Docx => format!(
                    r#"<q:document xmlns:q="{WORD_NS}"><q:body data="a&gt;b"/></q:document>"#
                ),
                OfficeFormat::Odt => format!(
                    r#"<o:document-content xmlns:o="{OFFICE_NS}"><o:body><o:text data="a&gt;b"/></o:body></o:document-content>"#
                ),
            };
            let mut document = fixture(format, &xml)?;
            assert_eq!(document.append_paragraph("猫 & Ω")?, 0);
            document.remove_paragraph(0)?;
            assert!(document.paragraphs().is_empty());
            assert_eq!(document.append_paragraph("恢复")?, 0);
            document.replace_run_text(0, 0, "可继续编辑")?;
            assert_eq!(document.paragraphs()[0].runs()[0].text(), "可继续编辑");
            let folder = tempdir()?;
            let path = folder.path().join(match format {
                OfficeFormat::Docx => "blank.docx",
                OfficeFormat::Odt => "blank.odt",
            });
            document.save_to(&path)?;
            let result = main_xml(&path, format)?;
            assert!(result.contains(r#"data="a&gt;b""#));
            assert_eq!(
                OfficeDocument::open(path)?.paragraphs()[0].runs()[0].text(),
                "可继续编辑"
            );
        }
        Ok(())
    }

    #[test]
    fn test_paragraph_cell_and_textbox_retain_required_empty_paragraph() -> OfficeResult<()> {
        for container in ["tc", "txbxContent"] {
            let (inside, index) = if container == "tc" {
                (
                    "<w:tbl><w:tr><w:tc><w:tcPr/><w:p/></w:tc></w:tr></w:tbl>",
                    0,
                )
            } else {
                (
                    r#"<w:p><w:r><w:pict><v:shape xmlns:v="urn:schemas-microsoft-com:vml"><v:textbox><w:txbxContent><w:p/></w:txbxContent></v:textbox></v:shape></w:pict></w:r></w:p>"#,
                    1,
                )
            };
            let xml = format!(
                r#"<w:document xmlns:w="{WORD_NS}"><w:body>{inside}</w:body></w:document>"#
            );
            let mut document = fixture(OfficeFormat::Docx, &xml)?;
            document.remove_paragraph(index)?;
            assert_eq!(document.paragraphs().len(), index + 1);
            document.replace_run_text(index, 0, "恢复")?;
            assert_eq!(document.paragraphs()[index].runs()[0].text(), "恢复");
        }
        Ok(())
    }

    #[test]
    fn test_paragraph_failed_edit_keeps_revision_and_pending_text() -> OfficeResult<()> {
        let mut document = OfficeDocument::create(OfficeFormat::Docx)?;
        document.replace_run_text(0, 0, "尚未保存")?;
        let revision = document.revision();
        assert!(document.insert_paragraph_before(100, "无效位置").is_err());
        assert!(document.remove_paragraph(100).is_err());
        assert!(document.append_paragraph("非法XML\0").is_err());
        assert_eq!(document.revision(), revision);
        assert_eq!(document.paragraphs().len(), 1);
        assert_eq!(document.paragraphs()[0].runs()[0].text(), "尚未保存");
        Ok(())
    }

    #[test]
    fn test_paragraph_whitespace_uses_native_format_elements() -> OfficeResult<()> {
        for format in [OfficeFormat::Docx, OfficeFormat::Odt] {
            let mut document = OfficeDocument::create(format)?;
            document.append_paragraph("  a\tb\nc ")?;
            let xml = document.snapshot().changed_xml.unwrap();
            let parsed = Document::parse(&xml)?;
            let paragraph = document_body(format, &parsed)?
                .descendants()
                .rfind(|node| map_paragraph_tag(format, *node))
                .unwrap();
            let (namespace, tab, line) = match format {
                OfficeFormat::Docx => (WORD_NS, "tab", "br"),
                OfficeFormat::Odt => (TEXT_NS, "tab", "line-break"),
            };
            assert_eq!(
                paragraph
                    .descendants()
                    .filter(|n| n.has_tag_name((namespace, tab)))
                    .count(),
                1
            );
            assert_eq!(
                paragraph
                    .descendants()
                    .filter(|n| n.has_tag_name((namespace, line)))
                    .count(),
                1
            );
            let mut rendered = String::new();
            for node in paragraph.descendants() {
                if node.is_text() {
                    rendered.push_str(node.text().unwrap());
                } else if node.has_tag_name((namespace, tab)) {
                    rendered.push('\t');
                } else if node.has_tag_name((namespace, line)) {
                    rendered.push('\n');
                } else if node.has_tag_name((TEXT_NS, "s")) {
                    let count = node
                        .attribute((TEXT_NS, "c"))
                        .unwrap_or("1")
                        .parse::<usize>()
                        .unwrap();
                    rendered.extend(std::iter::repeat_n(' ', count));
                }
            }
            assert_eq!(rendered, "  a\tb\nc ");
            if format == OfficeFormat::Odt {
                assert_eq!(
                    paragraph
                        .descendants()
                        .filter(|n| n.has_tag_name((TEXT_NS, "s")))
                        .count(),
                    2
                );
            }
        }
        Ok(())
    }

    #[test]
    fn test_paragraph_clearing_last_cell_preserves_paragraph_properties() -> OfficeResult<()> {
        let xml = format!(
            r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:tbl><w:tr><w:tc><w:p w:rsidR="12345678"><w:pPr><w:pStyle w:val="CellStyle"/></w:pPr><w:r><w:t>删除内容</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>"#
        );
        let mut document = fixture(OfficeFormat::Docx, &xml)?;
        document.remove_paragraph(0)?;
        assert_eq!(document.paragraphs()[0].style_name(), Some("CellStyle"));
        assert!(document
            .snapshot()
            .changed_xml
            .unwrap()
            .contains(r#"w:rsidR="12345678""#));
        document.replace_run_text(0, 0, "继续输入")?;
        assert_eq!(document.paragraphs()[0].runs()[0].text(), "继续输入");
        Ok(())
    }
}
