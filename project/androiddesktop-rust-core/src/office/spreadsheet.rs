use roxmltree::{Document, Node};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::error::Error;
use std::fmt;
use std::io::{self, Cursor, Read, Seek, Write};
use std::ops::Range;
use std::path::Path;
use std::sync::Arc;
use tempfile::NamedTempFile;
use zip::result::ZipError;
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

const RELATIONSHIP_NS: &str = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
const XLSX_CONTENT_TYPES: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
</Types>"#;
const XLSX_ROOT_RELS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"#;
const XLSX_WORKBOOK_RELS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"#;
const XLSX_BLANK_SHEET: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData/></worksheet>"#;
const XLSX_STYLES: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>
  <fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>
  <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
  <cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs>
  <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>
</styleSheet>"#;

const MAX_ROW: u32 = 1_048_576;
const MAX_COLUMN: u32 = 16_384;
const MAX_RANGE_CELLS: u64 = 1_000_000;

pub type SpreadsheetResult<T> = Result<T, SpreadsheetError>;

#[derive(Debug)]
pub enum SpreadsheetError {
    Io(io::Error),
    Zip(ZipError),
    Xml(roxmltree::Error),
    InvalidPackage(String),
    InvalidSheetName(String),
    MissingPart(String),
    UnknownSheet(String),
    CellNotFound { sheet: String, reference: String },
    InvalidCellReference(String),
    InvalidNumber { reference: String, value: String },
    UnsupportedCellType { reference: String, kind: String },
    MissingFormula { reference: String },
    InvalidFormula(String),
    UnsupportedFunction(String),
    DivisionByZero,
    CircularReference(String),
    NoNumericValues,
    RangeTooLarge,
    TypeError(String),
}

impl fmt::Display for SpreadsheetError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(error) => write!(formatter, "spreadsheet I/O failed: {error}"),
            Self::Zip(error) => write!(formatter, "spreadsheet ZIP package failed: {error}"),
            Self::Xml(error) => write!(formatter, "spreadsheet XML failed: {error}"),
            Self::InvalidPackage(message) => {
                write!(formatter, "invalid spreadsheet package: {message}")
            }
            Self::InvalidSheetName(name) => write!(formatter, "invalid worksheet name: {name}"),
            Self::MissingPart(part) => write!(formatter, "spreadsheet part is missing: {part}"),
            Self::UnknownSheet(name) => write!(formatter, "unknown worksheet: {name}"),
            Self::CellNotFound { sheet, reference } => {
                write!(formatter, "cell {sheet}!{reference} does not exist")
            }
            Self::InvalidCellReference(reference) => {
                write!(formatter, "invalid A1 cell reference: {reference}")
            }
            Self::InvalidNumber { reference, value } => {
                write!(formatter, "invalid number in {reference}: {value}")
            }
            Self::UnsupportedCellType { reference, kind } => {
                write!(formatter, "unsupported cell type {kind} in {reference}")
            }
            Self::MissingFormula { reference } => {
                write!(formatter, "formula text is missing in {reference}")
            }
            Self::InvalidFormula(message) => write!(formatter, "invalid formula: {message}"),
            Self::UnsupportedFunction(name) => {
                write!(formatter, "unsupported spreadsheet function: {name}")
            }
            Self::DivisionByZero => write!(formatter, "formula division by zero"),
            Self::CircularReference(reference) => {
                write!(formatter, "circular formula reference at {reference}")
            }
            Self::NoNumericValues => write!(formatter, "formula has no numeric values"),
            Self::RangeTooLarge => write!(formatter, "formula range exceeds the supported limit"),
            Self::TypeError(message) => write!(formatter, "formula type error: {message}"),
        }
    }
}

impl Error for SpreadsheetError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::Io(error) => Some(error),
            Self::Zip(error) => Some(error),
            Self::Xml(error) => Some(error),
            _ => None,
        }
    }
}

impl From<io::Error> for SpreadsheetError {
    fn from(error: io::Error) -> Self {
        Self::Io(error)
    }
}

impl From<ZipError> for SpreadsheetError {
    fn from(error: ZipError) -> Self {
        Self::Zip(error)
    }
}

impl From<roxmltree::Error> for SpreadsheetError {
    fn from(error: roxmltree::Error) -> Self {
        Self::Xml(error)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct CellAddress {
    row: u32,
    column: u32,
}

impl CellAddress {
    pub fn new(row: u32, column: u32) -> SpreadsheetResult<Self> {
        if row == 0 || row > MAX_ROW || column == 0 || column > MAX_COLUMN {
            return Err(SpreadsheetError::InvalidCellReference(format!(
                "{row}:{column}"
            )));
        }
        Ok(Self { row, column })
    }

    pub fn parse(reference: &str) -> SpreadsheetResult<Self> {
        let original = reference.trim();
        if original.is_empty() {
            return Err(SpreadsheetError::InvalidCellReference(original.into()));
        }
        let mut input = original;
        if let Some(rest) = input.strip_prefix('$') {
            input = rest;
        }
        let letters = input
            .bytes()
            .take_while(|byte| byte.is_ascii_alphabetic())
            .count();
        if letters == 0 || letters > 3 {
            return Err(SpreadsheetError::InvalidCellReference(original.into()));
        }
        let mut column = 0u32;
        for letter in input[..letters].bytes() {
            column = column
                .checked_mul(26)
                .and_then(|value| {
                    value.checked_add(u32::from(letter.to_ascii_uppercase() - b'A' + 1))
                })
                .ok_or_else(|| SpreadsheetError::InvalidCellReference(original.into()))?;
        }
        input = &input[letters..];
        if let Some(rest) = input.strip_prefix('$') {
            input = rest;
        }
        let digits = input
            .bytes()
            .take_while(|byte| byte.is_ascii_digit())
            .count();
        if digits == 0 || digits != input.len() {
            return Err(SpreadsheetError::InvalidCellReference(original.into()));
        }
        let row = input
            .parse::<u32>()
            .map_err(|_| SpreadsheetError::InvalidCellReference(original.into()))?;
        Self::new(row, column).map_err(|_| SpreadsheetError::InvalidCellReference(original.into()))
    }

    pub fn row(self) -> u32 {
        self.row
    }

    pub fn column(self) -> u32 {
        self.column
    }
}

impl fmt::Display for CellAddress {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        let mut column = self.column;
        let mut letters = Vec::new();
        while column > 0 {
            let remainder = ((column - 1) % 26) as u8;
            letters.push(char::from(b'A' + remainder));
            column = (column - 1) / 26;
        }
        letters.reverse();
        write!(
            formatter,
            "{}{}",
            letters.into_iter().collect::<String>(),
            self.row
        )
    }
}

#[derive(Debug, Clone, PartialEq)]
pub enum CellValue {
    Blank,
    Text(String),
    Number(f64),
    Boolean(bool),
    Formula(String),
}

#[derive(Debug, Clone, PartialEq)]
pub struct Cell {
    value: CellValue,
    style_index: Option<usize>,
}

#[derive(Clone, PartialEq)]
pub(super) struct CellCheckpoint {
    cell: Option<Cell>,
    updated: bool,
}

impl CellCheckpoint {
    pub(super) fn heap_bytes(&self) -> usize {
        match self.cell.as_ref().map(Cell::value) {
            Some(CellValue::Text(text) | CellValue::Formula(text)) => text.len(),
            _ => 0,
        }
    }
}

impl Cell {
    pub fn value(&self) -> &CellValue {
        &self.value
    }

    pub fn style_index(&self) -> Option<usize> {
        self.style_index
    }
}

#[derive(Debug, Clone, PartialEq)]
pub enum ComputedValue {
    Blank,
    Text(String),
    Number(f64),
    Boolean(bool),
}

#[derive(Debug, Clone)]
pub struct Worksheet {
    name: String,
    part_name: String,
    cells: BTreeMap<CellAddress, Cell>,
    original_xml: String,
    updated_cells: BTreeSet<CellAddress>,
    modified: bool,
}

impl Worksheet {
    pub fn name(&self) -> &str {
        &self.name
    }

    pub fn part_name(&self) -> &str {
        &self.part_name
    }

    pub fn cell(&self, reference: &str) -> SpreadsheetResult<&Cell> {
        let address = CellAddress::parse(reference)?;
        self.cells
            .get(&address)
            .ok_or_else(|| SpreadsheetError::CellNotFound {
                sheet: self.name.clone(),
                reference: address.to_string(),
            })
    }

    pub fn cells(&self) -> impl Iterator<Item = (CellAddress, &Cell)> {
        self.cells.iter().map(|(address, cell)| (*address, cell))
    }

    /// Reads stored cells in a viewport without scanning rows outside that viewport.
    pub fn cells_in_range(
        &self,
        start: &str,
        end: &str,
    ) -> SpreadsheetResult<impl Iterator<Item = (CellAddress, &Cell)>> {
        let start = CellAddress::parse(start)?;
        let end = CellAddress::parse(end)?;
        if start.row > end.row || start.column > end.column {
            return Err(SpreadsheetError::InvalidCellReference(format!(
                "{start}:{end}"
            )));
        }
        let first = CellAddress {
            row: start.row,
            column: 1,
        };
        let last = CellAddress {
            row: end.row,
            column: MAX_COLUMN,
        };
        Ok(self
            .cells
            .range(first..=last)
            .filter(move |(address, _)| {
                address.column >= start.column && address.column <= end.column
            })
            .map(|(address, cell)| (*address, cell)))
    }
}

#[derive(Debug)]
pub struct Spreadsheet {
    package: Arc<[u8]>,
    sheets: Vec<Worksheet>,
    shared_strings: Vec<String>,
    style_count: usize,
}

impl Spreadsheet {
    /// Creates a new single-sheet XLSX at an unused path, then opens it for editing.
    pub fn create(path: impl AsRef<Path>, sheet_name: &str) -> SpreadsheetResult<Self> {
        if sheet_name.is_empty()
            || sheet_name.encode_utf16().count() > 31
            || sheet_name.starts_with('\'')
            || sheet_name.ends_with('\'')
            || sheet_name.chars().any(|character| {
                character < ' ' || matches!(character, ':' | '\\' | '/' | '?' | '*' | '[' | ']')
            })
        {
            return Err(SpreadsheetError::InvalidSheetName(sheet_name.to_string()));
        }

        let target = path.as_ref();
        let parent = target
            .parent()
            .filter(|parent| !parent.as_os_str().is_empty())
            .unwrap_or_else(|| Path::new("."));
        let workbook = format!(
            r#"<?xml version="1.0" encoding="UTF-8"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets><sheet name="{}" sheetId="1" r:id="rId1"/></sheets>
</workbook>"#,
            escape_xml(sheet_name)
        );
        let parts = [
            ("[Content_Types].xml", XLSX_CONTENT_TYPES),
            ("_rels/.rels", XLSX_ROOT_RELS),
            ("xl/workbook.xml", workbook.as_str()),
            ("xl/_rels/workbook.xml.rels", XLSX_WORKBOOK_RELS),
            ("xl/worksheets/sheet1.xml", XLSX_BLANK_SHEET),
            ("xl/styles.xml", XLSX_STYLES),
        ];
        let mut pending = NamedTempFile::new_in(parent)?;
        {
            let mut writer = ZipWriter::new(pending.as_file_mut());
            let options =
                SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);
            for (name, xml) in parts {
                writer.start_file(name, options)?;
                writer.write_all(xml.as_bytes())?;
            }
            writer.finish()?;
        }
        pending.as_file_mut().sync_all()?;
        pending
            .persist_noclobber(target)
            .map_err(|error| SpreadsheetError::Io(error.error))?;
        Self::open(target)
    }
    pub fn open(path: impl AsRef<Path>) -> SpreadsheetResult<Self> {
        let package: Arc<[u8]> = std::fs::read(path)?.into();
        let mut archive = ZipArchive::new(Cursor::new(Arc::clone(&package)))?;
        let workbook_xml = read_required_part(&mut archive, "xl/workbook.xml")?;
        let relationships_xml = read_required_part(&mut archive, "xl/_rels/workbook.xml.rels")?;
        let relationships = parse_relationships(&relationships_xml)?;

        let shared_strings_path = relationship_by_type(&relationships, "/sharedStrings")
            .map(|target| resolve_part("xl/workbook.xml", target))
            .transpose()?
            .unwrap_or_else(|| "xl/sharedStrings.xml".into());
        let shared_strings = match read_optional_part(&mut archive, &shared_strings_path)? {
            Some(xml) => parse_shared_strings(&xml)?,
            None => Vec::new(),
        };

        let styles_path = relationship_by_type(&relationships, "/styles")
            .map(|target| resolve_part("xl/workbook.xml", target))
            .transpose()?
            .unwrap_or_else(|| "xl/styles.xml".into());
        let style_count = match read_optional_part(&mut archive, &styles_path)? {
            Some(xml) => parse_style_count(&xml)?,
            None => 0,
        };

        let sheet_parts = parse_workbook_sheets(&workbook_xml, &relationships)?;
        let mut sheets = Vec::with_capacity(sheet_parts.len());
        for (name, part_name) in sheet_parts {
            if sheets
                .iter()
                .any(|sheet: &Worksheet| sheet.name.eq_ignore_ascii_case(&name))
            {
                return Err(SpreadsheetError::InvalidPackage(format!(
                    "duplicate worksheet name: {name}"
                )));
            }
            let xml = read_required_part(&mut archive, &part_name)?;
            let cells = parse_worksheet_cells(&name, &xml, &shared_strings, style_count)?;
            sheets.push(Worksheet {
                name,
                part_name,
                cells,
                original_xml: xml,
                updated_cells: BTreeSet::new(),
                modified: false,
            });
        }

        Ok(Self {
            package,
            sheets,
            shared_strings,
            style_count,
        })
    }

    pub fn sheets(&self) -> &[Worksheet] {
        &self.sheets
    }

    pub fn sheet(&self, name: &str) -> Option<&Worksheet> {
        self.sheet_index(name).map(|index| &self.sheets[index])
    }

    pub fn style_count(&self) -> usize {
        self.style_count
    }

    pub fn shared_strings(&self) -> &[String] {
        &self.shared_strings
    }

    pub fn clear_cell(&mut self, sheet: &str, reference: &str) -> SpreadsheetResult<()> {
        self.set_cell_value(sheet, reference, CellValue::Blank)
    }

    pub fn set_text(
        &mut self,
        sheet: &str,
        reference: &str,
        value: impl Into<String>,
    ) -> SpreadsheetResult<()> {
        self.set_cell_value(sheet, reference, CellValue::Text(value.into()))
    }

    pub fn set_number(
        &mut self,
        sheet: &str,
        reference: &str,
        value: f64,
    ) -> SpreadsheetResult<()> {
        if !value.is_finite() {
            return Err(SpreadsheetError::InvalidNumber {
                reference: reference.into(),
                value: value.to_string(),
            });
        }
        self.set_cell_value(sheet, reference, CellValue::Number(value))
    }

    pub fn set_boolean(
        &mut self,
        sheet: &str,
        reference: &str,
        value: bool,
    ) -> SpreadsheetResult<()> {
        self.set_cell_value(sheet, reference, CellValue::Boolean(value))
    }

    pub fn set_formula(
        &mut self,
        sheet: &str,
        reference: &str,
        formula: &str,
    ) -> SpreadsheetResult<()> {
        let formula = formula.trim();
        let formula = formula.strip_prefix('=').unwrap_or(formula).trim();
        if formula.is_empty() {
            return Err(SpreadsheetError::InvalidFormula(
                "formula cannot be empty".into(),
            ));
        }
        self.set_cell_value(sheet, reference, CellValue::Formula(formula.into()))
    }

    pub fn evaluate_cell(&self, sheet: &str, reference: &str) -> SpreadsheetResult<ComputedValue> {
        let sheet_index = self
            .sheet_index(sheet)
            .ok_or_else(|| SpreadsheetError::UnknownSheet(sheet.to_string()))?;
        let address = CellAddress::parse(reference)?;
        let mut evaluator = Evaluator {
            book: self,
            cache: HashMap::new(),
            active: Vec::new(),
        };
        evaluator.evaluate_key(CellKey {
            sheet: sheet_index,
            address,
        })
    }

    fn sheet_index(&self, name: &str) -> Option<usize> {
        self.sheets
            .iter()
            .position(|sheet| sheet.name == name)
            .or_else(|| {
                self.sheets
                    .iter()
                    .position(|sheet| sheet.name.eq_ignore_ascii_case(name))
            })
    }

    fn set_cell_value(
        &mut self,
        sheet: &str,
        reference: &str,
        value: CellValue,
    ) -> SpreadsheetResult<()> {
        let sheet_index = self
            .sheet_index(sheet)
            .ok_or_else(|| SpreadsheetError::UnknownSheet(sheet.to_string()))?;
        let address = CellAddress::parse(reference)?;
        let worksheet = &mut self.sheets[sheet_index];
        if worksheet
            .cells
            .get(&address)
            .is_some_and(|cell| cell.value == value)
            || (value == CellValue::Blank && !worksheet.cells.contains_key(&address))
        {
            return Ok(());
        }
        let style_index = worksheet.cells.get(&address).and_then(Cell::style_index);
        worksheet.cells.insert(address, Cell { value, style_index });
        worksheet.updated_cells.insert(address);
        worksheet.modified = true;
        Ok(())
    }

    pub(super) fn checkpoint_cell(
        &self,
        sheet: &str,
        reference: &str,
    ) -> SpreadsheetResult<CellCheckpoint> {
        let index = self
            .sheet_index(sheet)
            .ok_or_else(|| SpreadsheetError::UnknownSheet(sheet.into()))?;
        let address = CellAddress::parse(reference)?;
        let worksheet = &self.sheets[index];
        Ok(CellCheckpoint {
            cell: worksheet.cells.get(&address).cloned(),
            updated: worksheet.updated_cells.contains(&address),
        })
    }

    pub(super) fn restore_cell(
        &mut self,
        sheet: &str,
        reference: &str,
        checkpoint: &CellCheckpoint,
    ) -> SpreadsheetResult<()> {
        let index = self
            .sheet_index(sheet)
            .ok_or_else(|| SpreadsheetError::UnknownSheet(sheet.into()))?;
        let address = CellAddress::parse(reference)?;
        let worksheet = &mut self.sheets[index];
        if let Some(cell) = &checkpoint.cell {
            worksheet.cells.insert(address, cell.clone());
        } else {
            worksheet.cells.remove(&address);
        }
        if checkpoint.updated {
            worksheet.updated_cells.insert(address);
        } else {
            worksheet.updated_cells.remove(&address);
        }
        // Restoring history changes the sheet state, including when the restored
        // address set is empty and rendering uses cached original_xml.
        worksheet.modified = true;
        Ok(())
    }
}

fn read_required_part<R: Read + Seek>(
    archive: &mut ZipArchive<R>,
    part_name: &str,
) -> SpreadsheetResult<String> {
    let mut entry = archive
        .by_name(part_name)
        .map_err(|_| SpreadsheetError::MissingPart(part_name.into()))?;
    let mut xml = String::new();
    entry.read_to_string(&mut xml)?;
    Ok(xml)
}

fn read_optional_part<R: Read + Seek>(
    archive: &mut ZipArchive<R>,
    part_name: &str,
) -> SpreadsheetResult<Option<String>> {
    match archive.by_name(part_name) {
        Ok(mut entry) => {
            let mut xml = String::new();
            entry.read_to_string(&mut xml)?;
            Ok(Some(xml))
        }
        Err(ZipError::FileNotFound) => Ok(None),
        Err(error) => Err(SpreadsheetError::Zip(error)),
    }
}

#[derive(Debug, Clone)]
struct Relationship {
    target: String,
    kind: String,
}

fn parse_relationships(xml: &str) -> SpreadsheetResult<HashMap<String, Relationship>> {
    let document = Document::parse(xml)?;
    let mut relationships = HashMap::new();
    for relationship in document
        .descendants()
        .filter(|node| node.is_element() && node.tag_name().name() == "Relationship")
    {
        let id = relationship
            .attribute("Id")
            .ok_or_else(|| SpreadsheetError::InvalidPackage("relationship Id missing".into()))?;
        let target = relationship.attribute("Target").ok_or_else(|| {
            SpreadsheetError::InvalidPackage(format!("relationship {id} Target missing"))
        })?;
        let kind = relationship.attribute("Type").ok_or_else(|| {
            SpreadsheetError::InvalidPackage(format!("relationship {id} Type missing"))
        })?;
        relationships.insert(
            id.to_string(),
            Relationship {
                target: target.to_string(),
                kind: kind.to_string(),
            },
        );
    }
    Ok(relationships)
}

fn relationship_by_type<'a>(
    relationships: &'a HashMap<String, Relationship>,
    suffix: &str,
) -> Option<&'a str> {
    relationships
        .iter()
        .find(|(_, relationship)| relationship.kind.ends_with(suffix))
        .map(|(_, relationship)| relationship.target.as_str())
}

fn parse_workbook_sheets(
    xml: &str,
    relationships: &HashMap<String, Relationship>,
) -> SpreadsheetResult<Vec<(String, String)>> {
    let document = Document::parse(xml)?;
    let sheets_node = document
        .descendants()
        .find(|node| node.is_element() && node.tag_name().name() == "sheets")
        .ok_or_else(|| SpreadsheetError::InvalidPackage("workbook sheets node missing".into()))?;
    let mut sheets = Vec::new();
    for sheet in sheets_node
        .children()
        .filter(|node| node.is_element() && node.tag_name().name() == "sheet")
    {
        let name = sheet
            .attribute("name")
            .ok_or_else(|| SpreadsheetError::InvalidPackage("worksheet name missing".into()))?;
        let relationship_id = sheet
            .attribute((RELATIONSHIP_NS, "id"))
            .or_else(|| sheet.attribute("id"))
            .ok_or_else(|| {
                SpreadsheetError::InvalidPackage(format!(
                    "worksheet {name} relationship id missing"
                ))
            })?;
        let relationship = relationships.get(relationship_id).ok_or_else(|| {
            SpreadsheetError::InvalidPackage(format!(
                "worksheet {name} relationship {relationship_id} missing"
            ))
        })?;
        let part_name = resolve_part("xl/workbook.xml", &relationship.target)?;
        sheets.push((name.to_string(), part_name));
    }
    Ok(sheets)
}

fn resolve_part(base_part: &str, target: &str) -> SpreadsheetResult<String> {
    if target.starts_with("http://") || target.starts_with("https://") {
        return Err(SpreadsheetError::InvalidPackage(format!(
            "external relationship target is unsupported: {target}"
        )));
    }
    let target = target.replace('\\', "/");
    let combined = if target.starts_with('/') {
        target.trim_start_matches('/').to_string()
    } else {
        let base = base_part
            .rsplit_once('/')
            .map(|(parent, _)| parent)
            .unwrap_or_default();
        format!("{base}/{target}")
    };
    let mut parts = Vec::new();
    for part in combined.split('/') {
        match part {
            "" | "." => {}
            ".." => {
                parts.pop().ok_or_else(|| {
                    SpreadsheetError::InvalidPackage(format!(
                        "relationship target escapes package root: {target}"
                    ))
                })?;
            }
            value => parts.push(value),
        }
    }
    if parts.is_empty() {
        return Err(SpreadsheetError::InvalidPackage(format!(
            "relationship target is empty: {target}"
        )));
    }
    Ok(parts.join("/"))
}

fn parse_shared_strings(xml: &str) -> SpreadsheetResult<Vec<String>> {
    let document = Document::parse(xml)?;
    let shared_strings = document
        .descendants()
        .filter(|node| node.is_element() && node.tag_name().name() == "si")
        .map(|entry| {
            entry
                .descendants()
                .filter(|node| node.is_element() && node.tag_name().name() == "t")
                .filter_map(|node| node.text())
                .collect::<String>()
        })
        .collect();
    Ok(shared_strings)
}

fn parse_style_count(xml: &str) -> SpreadsheetResult<usize> {
    let document = Document::parse(xml)?;
    let Some(cell_xfs) = document
        .descendants()
        .find(|node| node.is_element() && node.tag_name().name() == "cellXfs")
    else {
        return Ok(0);
    };
    Ok(cell_xfs
        .children()
        .filter(|node| node.is_element() && node.tag_name().name() == "xf")
        .count())
}

fn parse_worksheet_cells(
    sheet_name: &str,
    xml: &str,
    shared_strings: &[String],
    style_count: usize,
) -> SpreadsheetResult<BTreeMap<CellAddress, Cell>> {
    let document = Document::parse(xml)?;
    let sheet_data = document
        .descendants()
        .find(|node| node.is_element() && node.tag_name().name() == "sheetData")
        .ok_or_else(|| {
            SpreadsheetError::InvalidPackage(format!("worksheet {sheet_name} has no sheetData"))
        })?;
    let mut cells = BTreeMap::new();
    for row in sheet_data
        .children()
        .filter(|node| node.is_element() && node.tag_name().name() == "row")
    {
        let row_number = row
            .attribute("r")
            .and_then(|value| value.parse::<u32>().ok());
        let mut next_column = 1u32;
        for cell_node in row
            .children()
            .filter(|node| node.is_element() && node.tag_name().name() == "c")
        {
            let address = match cell_node.attribute("r") {
                Some(reference) => CellAddress::parse(reference)?,
                None => {
                    let row_number = row_number.ok_or_else(|| {
                        SpreadsheetError::InvalidPackage(format!(
                            "worksheet {sheet_name} row or cell reference missing"
                        ))
                    })?;
                    CellAddress::new(row_number, next_column)?
                }
            };
            next_column = address.column().saturating_add(1);
            let style_index = cell_node
                .attribute("s")
                .map(|value| {
                    value.parse::<usize>().map_err(|_| {
                        SpreadsheetError::InvalidPackage(format!(
                            "invalid style index {value} in {sheet_name}!{address}"
                        ))
                    })
                })
                .transpose()?;
            if let Some(index) = style_index {
                if style_count > 0 && index >= style_count {
                    return Err(SpreadsheetError::InvalidPackage(format!(
                        "style index {index} is outside styles.xml in {sheet_name}!{address}"
                    )));
                }
            }
            let value = parse_cell_value(
                &cell_node,
                shared_strings,
                &format!("{sheet_name}!{address}"),
            )?;
            if !matches!(value, CellValue::Blank) || style_index.is_some() {
                cells.insert(address, Cell { value, style_index });
            }
        }
    }
    Ok(cells)
}

fn parse_cell_value(
    cell: &Node<'_, '_>,
    shared_strings: &[String],
    reference: &str,
) -> SpreadsheetResult<CellValue> {
    if let Some(formula) = cell
        .children()
        .find(|node| node.is_element() && node.tag_name().name() == "f")
    {
        let formula = formula.text().unwrap_or_default().trim();
        if formula.is_empty() {
            return Err(SpreadsheetError::MissingFormula {
                reference: reference.into(),
            });
        }
        return Ok(CellValue::Formula(formula.to_string()));
    }

    let value_text = cell
        .children()
        .find(|node| node.is_element() && node.tag_name().name() == "v")
        .and_then(|node| node.text())
        .unwrap_or_default();
    let cell_type = cell.attribute("t").unwrap_or("n");
    match cell_type {
        "s" => {
            if value_text.trim().is_empty() {
                return Ok(CellValue::Blank);
            }
            let index = value_text.trim().parse::<usize>().map_err(|_| {
                SpreadsheetError::InvalidPackage(format!(
                    "invalid shared string index {value_text} in {reference}"
                ))
            })?;
            let value = shared_strings.get(index).ok_or_else(|| {
                SpreadsheetError::InvalidPackage(format!(
                    "shared string index {index} is missing in {reference}"
                ))
            })?;
            Ok(CellValue::Text(value.clone()))
        }
        "inlineStr" => {
            let text = cell
                .children()
                .find(|node| node.is_element() && node.tag_name().name() == "is")
                .map(|inline| {
                    inline
                        .descendants()
                        .filter(|node| node.is_element() && node.tag_name().name() == "t")
                        .filter_map(|node| node.text())
                        .collect::<String>()
                })
                .unwrap_or_default();
            Ok(CellValue::Text(text))
        }
        "str" => Ok(CellValue::Text(value_text.to_string())),
        "b" => match value_text.trim() {
            "1" | "true" | "TRUE" => Ok(CellValue::Boolean(true)),
            "0" | "false" | "FALSE" => Ok(CellValue::Boolean(false)),
            other => Err(SpreadsheetError::InvalidPackage(format!(
                "invalid boolean {other} in {reference}"
            ))),
        },
        "e" => Err(SpreadsheetError::UnsupportedCellType {
            reference: reference.into(),
            kind: "error".into(),
        }),
        "d" => Err(SpreadsheetError::UnsupportedCellType {
            reference: reference.into(),
            kind: "date".into(),
        }),
        "n" | "" => {
            if value_text.trim().is_empty() {
                Ok(CellValue::Blank)
            } else {
                let number = value_text.trim().parse::<f64>().map_err(|_| {
                    SpreadsheetError::InvalidNumber {
                        reference: reference.into(),
                        value: value_text.into(),
                    }
                })?;
                if !number.is_finite() {
                    return Err(SpreadsheetError::InvalidNumber {
                        reference: reference.into(),
                        value: value_text.into(),
                    });
                }
                Ok(CellValue::Number(number))
            }
        }
        other => Err(SpreadsheetError::UnsupportedCellType {
            reference: reference.into(),
            kind: other.into(),
        }),
    }
}

#[derive(Debug, Clone)]
enum Token {
    Number(f64),
    Ident(String),
    Reference {
        sheet: Option<String>,
        start: CellAddress,
        end: Option<CellAddress>,
    },
    Plus,
    Minus,
    Star,
    Slash,
    LeftParen,
    RightParen,
    Comma,
    End,
}

#[derive(Debug, Clone, Copy)]
enum BinaryOp {
    Add,
    Subtract,
    Multiply,
    Divide,
}

#[derive(Debug, Clone)]
enum Expr {
    Number(f64),
    Reference {
        sheet: Option<String>,
        start: CellAddress,
        end: Option<CellAddress>,
    },
    Unary {
        negative: bool,
        value: Box<Expr>,
    },
    Binary {
        operation: BinaryOp,
        left: Box<Expr>,
        right: Box<Expr>,
    },
    Function {
        name: String,
        arguments: Vec<Expr>,
    },
}

fn parse_formula(formula: &str) -> SpreadsheetResult<Expr> {
    let formula = formula.trim();
    let formula = formula.strip_prefix('=').unwrap_or(formula).trim();
    if formula.is_empty() {
        return Err(SpreadsheetError::InvalidFormula(
            "formula cannot be empty".into(),
        ));
    }
    let tokens = tokenize_formula(formula)?;
    let mut parser = FormulaParser {
        tokens,
        position: 0,
    };
    let expression = parser.parse_expression()?;
    if !matches!(parser.current(), Token::End) {
        return Err(SpreadsheetError::InvalidFormula(format!(
            "unexpected token in {formula}"
        )));
    }
    Ok(expression)
}

fn tokenize_formula(formula: &str) -> SpreadsheetResult<Vec<Token>> {
    let characters: Vec<char> = formula.chars().collect();
    let mut position = 0usize;
    let mut tokens = Vec::new();
    while position < characters.len() {
        let character = characters[position];
        if character.is_whitespace() {
            position += 1;
            continue;
        }
        match character {
            '+' => {
                tokens.push(Token::Plus);
                position += 1;
            }
            '-' => {
                tokens.push(Token::Minus);
                position += 1;
            }
            '*' => {
                tokens.push(Token::Star);
                position += 1;
            }
            '/' => {
                tokens.push(Token::Slash);
                position += 1;
            }
            '(' => {
                tokens.push(Token::LeftParen);
                position += 1;
            }
            ')' => {
                tokens.push(Token::RightParen);
                position += 1;
            }
            ',' => {
                tokens.push(Token::Comma);
                position += 1;
            }
            '\'' => {
                position += 1;
                let mut sheet_name = String::new();
                let mut terminated = false;
                while position < characters.len() {
                    if characters[position] == '\'' {
                        if characters.get(position + 1) == Some(&'\'') {
                            sheet_name.push('\'');
                            position += 2;
                            continue;
                        }
                        position += 1;
                        terminated = true;
                        break;
                    }
                    sheet_name.push(characters[position]);
                    position += 1;
                }
                if !terminated || sheet_name.is_empty() {
                    return Err(SpreadsheetError::InvalidFormula(format!(
                        "invalid quoted sheet name in {formula}"
                    )));
                }
                skip_whitespace(&characters, &mut position);
                if characters.get(position) != Some(&'!') {
                    return Err(SpreadsheetError::InvalidFormula(format!(
                        "quoted sheet name must be followed by ! in {formula}"
                    )));
                }
                position += 1;
                skip_whitespace(&characters, &mut position);
                let (start, end) = parse_reference_sequence(&characters, &mut position, formula)?;
                tokens.push(Token::Reference {
                    sheet: Some(sheet_name),
                    start,
                    end,
                });
            }
            value if value.is_ascii_digit() || value == '.' => {
                let start = position;
                while characters
                    .get(position)
                    .is_some_and(|value| value.is_ascii_digit())
                {
                    position += 1;
                }
                if characters.get(position) == Some(&'.') {
                    position += 1;
                    while characters
                        .get(position)
                        .is_some_and(|value| value.is_ascii_digit())
                    {
                        position += 1;
                    }
                }
                if matches!(characters.get(position), Some('e' | 'E')) {
                    let exponent_start = position;
                    position += 1;
                    if matches!(characters.get(position), Some('+' | '-')) {
                        position += 1;
                    }
                    let digits_start = position;
                    while characters
                        .get(position)
                        .is_some_and(|value| value.is_ascii_digit())
                    {
                        position += 1;
                    }
                    if digits_start == position {
                        position = exponent_start;
                    }
                }
                let text: String = characters[start..position].iter().collect();
                let number = text.parse::<f64>().map_err(|_| {
                    SpreadsheetError::InvalidFormula(format!("invalid number {text} in {formula}"))
                })?;
                if !number.is_finite() {
                    return Err(SpreadsheetError::InvalidFormula(format!(
                        "non-finite number {text} in {formula}"
                    )));
                }
                tokens.push(Token::Number(number));
            }
            value if is_formula_word_character(value) => {
                let start = position;
                while characters
                    .get(position)
                    .is_some_and(|value| is_formula_word_character(*value))
                {
                    position += 1;
                }
                let word: String = characters[start..position].iter().collect();
                let mut lookahead = position;
                skip_whitespace(&characters, &mut lookahead);
                if characters.get(lookahead) == Some(&'!') {
                    position = lookahead + 1;
                    skip_whitespace(&characters, &mut position);
                    let (reference_start, reference_end) =
                        parse_reference_sequence(&characters, &mut position, formula)?;
                    tokens.push(Token::Reference {
                        sheet: Some(word),
                        start: reference_start,
                        end: reference_end,
                    });
                } else if characters.get(lookahead) == Some(&'(') {
                    tokens.push(Token::Ident(word));
                } else if looks_like_cell_reference(&word) {
                    let reference_start = CellAddress::parse(&word)?;
                    let mut reference_end = None;
                    let mut colon_position = position;
                    skip_whitespace(&characters, &mut colon_position);
                    if characters.get(colon_position) == Some(&':') {
                        position = colon_position + 1;
                        skip_whitespace(&characters, &mut position);
                        let (end, trailing_range) =
                            parse_reference_sequence(&characters, &mut position, formula)?;
                        if trailing_range.is_some() {
                            return Err(SpreadsheetError::InvalidFormula(
                                "nested formula ranges are unsupported".into(),
                            ));
                        }
                        reference_end = Some(end);
                    }
                    tokens.push(Token::Reference {
                        sheet: None,
                        start: reference_start,
                        end: reference_end,
                    });
                } else {
                    tokens.push(Token::Ident(word));
                }
            }
            other => {
                return Err(SpreadsheetError::InvalidFormula(format!(
                    "unsupported character {other:?} in {formula}"
                )));
            }
        }
    }
    tokens.push(Token::End);
    Ok(tokens)
}

fn is_formula_word_character(character: char) -> bool {
    character.is_alphanumeric() || matches!(character, '_' | '.' | '$')
}

fn skip_whitespace(characters: &[char], position: &mut usize) {
    while characters
        .get(*position)
        .is_some_and(|value| value.is_whitespace())
    {
        *position += 1;
    }
}

fn looks_like_cell_reference(word: &str) -> bool {
    word.chars().any(|value| value.is_ascii_alphabetic())
        && word.chars().any(|value| value.is_ascii_digit())
}

fn parse_reference_sequence(
    characters: &[char],
    position: &mut usize,
    formula: &str,
) -> SpreadsheetResult<(CellAddress, Option<CellAddress>)> {
    let start = *position;
    while characters
        .get(*position)
        .is_some_and(|value| is_formula_word_character(*value))
    {
        *position += 1;
    }
    let first: String = characters[start..*position].iter().collect();
    if first.is_empty() {
        return Err(SpreadsheetError::InvalidFormula(format!(
            "cell reference missing in {formula}"
        )));
    }
    let start_address = CellAddress::parse(&first)?;
    let mut lookahead = *position;
    skip_whitespace(characters, &mut lookahead);
    if characters.get(lookahead) != Some(&':') {
        return Ok((start_address, None));
    }
    *position = lookahead + 1;
    skip_whitespace(characters, position);
    let end_start = *position;
    while characters
        .get(*position)
        .is_some_and(|value| is_formula_word_character(*value))
    {
        *position += 1;
    }
    let second: String = characters[end_start..*position].iter().collect();
    if second.is_empty() {
        return Err(SpreadsheetError::InvalidFormula(format!(
            "range end missing in {formula}"
        )));
    }
    let end_address = CellAddress::parse(&second)?;
    Ok((start_address, Some(end_address)))
}

struct FormulaParser {
    tokens: Vec<Token>,
    position: usize,
}

impl FormulaParser {
    fn current(&self) -> &Token {
        &self.tokens[self.position]
    }

    fn advance(&mut self) -> Token {
        let token = self.tokens[self.position].clone();
        self.position += 1;
        token
    }

    fn parse_expression(&mut self) -> SpreadsheetResult<Expr> {
        let mut expression = self.parse_term()?;
        loop {
            let operation = match self.current() {
                Token::Plus => BinaryOp::Add,
                Token::Minus => BinaryOp::Subtract,
                _ => break,
            };
            self.advance();
            let right = self.parse_term()?;
            expression = Expr::Binary {
                operation,
                left: Box::new(expression),
                right: Box::new(right),
            };
        }
        Ok(expression)
    }

    fn parse_term(&mut self) -> SpreadsheetResult<Expr> {
        let mut expression = self.parse_unary()?;
        loop {
            let operation = match self.current() {
                Token::Star => BinaryOp::Multiply,
                Token::Slash => BinaryOp::Divide,
                _ => break,
            };
            self.advance();
            let right = self.parse_unary()?;
            expression = Expr::Binary {
                operation,
                left: Box::new(expression),
                right: Box::new(right),
            };
        }
        Ok(expression)
    }

    fn parse_unary(&mut self) -> SpreadsheetResult<Expr> {
        if matches!(self.current(), Token::Plus) {
            self.advance();
            return self.parse_unary();
        }
        if matches!(self.current(), Token::Minus) {
            self.advance();
            return Ok(Expr::Unary {
                negative: true,
                value: Box::new(self.parse_unary()?),
            });
        }
        self.parse_primary()
    }

    fn parse_primary(&mut self) -> SpreadsheetResult<Expr> {
        match self.advance() {
            Token::Number(value) => Ok(Expr::Number(value)),
            Token::Reference { sheet, start, end } => Ok(Expr::Reference { sheet, start, end }),
            Token::LeftParen => {
                let expression = self.parse_expression()?;
                if !matches!(self.current(), Token::RightParen) {
                    return Err(SpreadsheetError::InvalidFormula(
                        "closing parenthesis missing".into(),
                    ));
                }
                self.advance();
                Ok(expression)
            }
            Token::Ident(name) => {
                if !matches!(self.current(), Token::LeftParen) {
                    return Err(SpreadsheetError::InvalidFormula(format!(
                        "function {name} requires parentheses"
                    )));
                }
                self.advance();
                let mut arguments = Vec::new();
                if !matches!(self.current(), Token::RightParen) {
                    loop {
                        arguments.push(self.parse_expression()?);
                        match self.current() {
                            Token::Comma => {
                                self.advance();
                            }
                            Token::RightParen => break,
                            _ => {
                                return Err(SpreadsheetError::InvalidFormula(
                                    "function arguments are malformed".into(),
                                ));
                            }
                        }
                    }
                }
                if !matches!(self.current(), Token::RightParen) {
                    return Err(SpreadsheetError::InvalidFormula(
                        "function closing parenthesis missing".into(),
                    ));
                }
                self.advance();
                Ok(Expr::Function { name, arguments })
            }
            token => Err(SpreadsheetError::InvalidFormula(format!(
                "unexpected token {token:?}"
            ))),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
struct CellKey {
    sheet: usize,
    address: CellAddress,
}

#[derive(Debug, Clone)]
enum RuntimeValue {
    Scalar(ComputedValue),
    Range {
        sheet: usize,
        start: CellAddress,
        end: CellAddress,
    },
}

struct Evaluator<'a> {
    book: &'a Spreadsheet,
    cache: HashMap<CellKey, ComputedValue>,
    active: Vec<CellKey>,
}

impl Evaluator<'_> {
    fn evaluate_key(&mut self, key: CellKey) -> SpreadsheetResult<ComputedValue> {
        if let Some(value) = self.cache.get(&key) {
            return Ok(value.clone());
        }
        if let Some(cycle_start) = self.active.iter().position(|active| *active == key) {
            let mut chain: Vec<String> = self.active[cycle_start..]
                .iter()
                .map(|active| self.display_key(*active))
                .collect();
            chain.push(self.display_key(key));
            return Err(SpreadsheetError::CircularReference(chain.join(" -> ")));
        }
        let cell = self.book.sheets[key.sheet].cells.get(&key.address);
        let value = match cell.map(Cell::value) {
            None => ComputedValue::Blank,
            Some(CellValue::Blank) => ComputedValue::Blank,
            Some(CellValue::Text(text)) => ComputedValue::Text(text.clone()),
            Some(CellValue::Number(number)) => ComputedValue::Number(*number),
            Some(CellValue::Boolean(boolean)) => ComputedValue::Boolean(*boolean),
            Some(CellValue::Formula(formula)) => {
                self.active.push(key);
                let expression = parse_formula(formula)?;
                let value = self.evaluate_expression(&expression, key.sheet)?;
                self.active.pop();
                match value {
                    RuntimeValue::Scalar(value) => value,
                    RuntimeValue::Range { .. } => {
                        return Err(SpreadsheetError::TypeError(
                            "a range cannot be a cell result".into(),
                        ));
                    }
                }
            }
        };
        self.cache.insert(key, value.clone());
        Ok(value)
    }

    fn display_key(&self, key: CellKey) -> String {
        format!("{}!{}", self.book.sheets[key.sheet].name, key.address)
    }

    fn evaluate_expression(
        &mut self,
        expression: &Expr,
        current_sheet: usize,
    ) -> SpreadsheetResult<RuntimeValue> {
        match expression {
            Expr::Number(number) => Ok(RuntimeValue::Scalar(ComputedValue::Number(*number))),
            Expr::Reference { sheet, start, end } => {
                let sheet = match sheet {
                    Some(name) => self
                        .book
                        .sheet_index(name)
                        .ok_or_else(|| SpreadsheetError::UnknownSheet(name.clone()))?,
                    None => current_sheet,
                };
                match end {
                    Some(end) => {
                        if *start > *end {
                            return Err(SpreadsheetError::InvalidFormula(format!(
                                "range start {} is after {}",
                                start, end
                            )));
                        }
                        let count = u64::from(end.row() - start.row() + 1)
                            * u64::from(end.column() - start.column() + 1);
                        if count > MAX_RANGE_CELLS {
                            return Err(SpreadsheetError::RangeTooLarge);
                        }
                        Ok(RuntimeValue::Range {
                            sheet,
                            start: *start,
                            end: *end,
                        })
                    }
                    None => self
                        .evaluate_key(CellKey {
                            sheet,
                            address: *start,
                        })
                        .map(RuntimeValue::Scalar),
                }
            }
            Expr::Unary { negative, value } => {
                let RuntimeValue::Scalar(value) = self.evaluate_expression(value, current_sheet)?
                else {
                    return Err(SpreadsheetError::TypeError(
                        "a range cannot be negated".into(),
                    ));
                };
                let number = scalar_number(&value)?;
                let result = if *negative { -number } else { number };
                finite_number(result)
            }
            Expr::Binary {
                operation,
                left,
                right,
            } => {
                let RuntimeValue::Scalar(left) = self.evaluate_expression(left, current_sheet)?
                else {
                    return Err(SpreadsheetError::TypeError(
                        "left range operand is not scalar".into(),
                    ));
                };
                let RuntimeValue::Scalar(right) = self.evaluate_expression(right, current_sheet)?
                else {
                    return Err(SpreadsheetError::TypeError(
                        "right range operand is not scalar".into(),
                    ));
                };
                let left = scalar_number(&left)?;
                let right = scalar_number(&right)?;
                let result = match operation {
                    BinaryOp::Add => left + right,
                    BinaryOp::Subtract => left - right,
                    BinaryOp::Multiply => left * right,
                    BinaryOp::Divide if right == 0.0 => {
                        return Err(SpreadsheetError::DivisionByZero);
                    }
                    BinaryOp::Divide => left / right,
                };
                finite_number(result)
            }
            Expr::Function { name, arguments } => {
                let upper = name.to_ascii_uppercase();
                if !matches!(upper.as_str(), "SUM" | "AVERAGE" | "MIN" | "MAX" | "COUNT") {
                    return Err(SpreadsheetError::UnsupportedFunction(name.clone()));
                }
                let numbers = self.collect_numbers(arguments, current_sheet)?;
                let value = match upper.as_str() {
                    "SUM" => numbers.iter().sum(),
                    "AVERAGE" => {
                        if numbers.is_empty() {
                            return Err(SpreadsheetError::NoNumericValues);
                        }
                        numbers.iter().sum::<f64>() / numbers.len() as f64
                    }
                    "MIN" => numbers
                        .iter()
                        .copied()
                        .reduce(f64::min)
                        .ok_or(SpreadsheetError::NoNumericValues)?,
                    "MAX" => numbers
                        .iter()
                        .copied()
                        .reduce(f64::max)
                        .ok_or(SpreadsheetError::NoNumericValues)?,
                    "COUNT" => numbers.len() as f64,
                    _ => unreachable!(),
                };
                finite_number(value)
            }
        }
    }

    fn collect_numbers(
        &mut self,
        arguments: &[Expr],
        current_sheet: usize,
    ) -> SpreadsheetResult<Vec<f64>> {
        let mut numbers = Vec::new();
        for argument in arguments {
            match self.evaluate_expression(argument, current_sheet)? {
                RuntimeValue::Scalar(ComputedValue::Number(number)) => numbers.push(number),
                RuntimeValue::Scalar(ComputedValue::Blank) => {}
                RuntimeValue::Scalar(ComputedValue::Text(_))
                | RuntimeValue::Scalar(ComputedValue::Boolean(_)) => {}
                RuntimeValue::Range { sheet, start, end } => {
                    for row in start.row()..=end.row() {
                        for column in start.column()..=end.column() {
                            let value = self.evaluate_key(CellKey {
                                sheet,
                                address: CellAddress { row, column },
                            })?;
                            if let ComputedValue::Number(number) = value {
                                numbers.push(number);
                            }
                        }
                    }
                }
            }
        }
        Ok(numbers)
    }
}

fn scalar_number(value: &ComputedValue) -> SpreadsheetResult<f64> {
    match value {
        ComputedValue::Number(number) => Ok(*number),
        ComputedValue::Blank => Ok(0.0),
        ComputedValue::Boolean(value) => Ok(if *value { 1.0 } else { 0.0 }),
        ComputedValue::Text(value) => Err(SpreadsheetError::TypeError(format!(
            "text {value:?} cannot be used as a number"
        ))),
    }
}

fn finite_number(value: f64) -> SpreadsheetResult<RuntimeValue> {
    if !value.is_finite() {
        return Err(SpreadsheetError::InvalidFormula(
            "numeric result is not finite".into(),
        ));
    }
    Ok(RuntimeValue::Scalar(ComputedValue::Number(value)))
}

impl Spreadsheet {
    pub fn save_to(&self, path: impl AsRef<Path>) -> SpreadsheetResult<()> {
        let target = path.as_ref();
        let mut replacements = HashMap::new();
        for worksheet in self.sheets.iter().filter(|worksheet| worksheet.modified) {
            replacements.insert(
                worksheet.part_name.clone(),
                render_worksheet_xml(worksheet)?,
            );
        }

        let mut replacements_seen = BTreeSet::new();
        let mut source = ZipArchive::new(Cursor::new(self.package.as_ref()))?;
        let parent = target
            .parent()
            .filter(|parent| !parent.as_os_str().is_empty())
            .unwrap_or_else(|| Path::new("."));
        let mut pending = NamedTempFile::new_in(parent)?;
        {
            let mut writer = ZipWriter::new(pending.as_file_mut());
            for index in 0..source.len() {
                let entry = source.by_index(index)?;
                let member_name = entry.name().to_string();
                if let Some(xml) = replacements.get(&member_name) {
                    let mut options =
                        SimpleFileOptions::default().compression_method(entry.compression());
                    if let Some(timestamp) = entry.last_modified() {
                        options = options.last_modified_time(timestamp);
                    }
                    if let Some(mode) = entry.unix_mode() {
                        options = options.unix_permissions(mode);
                    }
                    writer.start_file(&member_name, options)?;
                    writer.write_all(xml.as_bytes())?;
                    replacements_seen.insert(member_name);
                } else {
                    writer.raw_copy_file(entry)?;
                }
            }
            if let Some(missing) = replacements
                .keys()
                .find(|part| !replacements_seen.contains(*part))
            {
                return Err(SpreadsheetError::MissingPart(missing.clone()));
            }
            writer.finish()?;
        }
        drop(source);
        pending.as_file_mut().sync_all()?;
        pending
            .persist(target)
            .map_err(|error| SpreadsheetError::Io(error.error))?;
        Ok(())
    }
}

struct XmlEdit {
    range: Range<usize>,
    replacement: String,
}

fn render_worksheet_xml(worksheet: &Worksheet) -> SpreadsheetResult<String> {
    if worksheet.updated_cells.is_empty() {
        return Ok(worksheet.original_xml.clone());
    }
    let xml = &worksheet.original_xml;
    let document = Document::parse(xml)?;
    let sheet_data = document
        .descendants()
        .find(|node| node.is_element() && node.tag_name().name() == "sheetData")
        .ok_or_else(|| {
            SpreadsheetError::InvalidPackage(format!(
                "worksheet {} has no sheetData",
                worksheet.name
            ))
        })?;
    let sheet_data_range = sheet_data.range();
    let sheet_data_text = &xml[sheet_data_range.clone()];

    let mut row_ranges = BTreeMap::new();
    for row in sheet_data
        .children()
        .filter(|node| node.is_element() && node.tag_name().name() == "row")
    {
        if let Some(row_number) = row
            .attribute("r")
            .and_then(|value| value.parse::<u32>().ok())
        {
            row_ranges.insert(row_number, row.range());
        }
    }

    let mut cell_ranges = HashMap::new();
    for cell in sheet_data
        .descendants()
        .filter(|node| node.is_element() && node.tag_name().name() == "c")
    {
        if let Some(reference) = cell.attribute("r") {
            if let Ok(address) = CellAddress::parse(reference) {
                cell_ranges.insert(address, cell.range());
            }
        }
    }

    let mut edits = Vec::new();
    let mut missing_by_row: BTreeMap<u32, Vec<CellAddress>> = BTreeMap::new();
    for address in &worksheet.updated_cells {
        let cell = worksheet.cells.get(address).ok_or_else(|| {
            SpreadsheetError::InvalidPackage(format!(
                "updated cell {}!{address} is missing",
                worksheet.name
            ))
        })?;
        let replacement = render_cell_xml(*address, cell);
        if let Some(range) = cell_ranges.get(address) {
            edits.push(XmlEdit {
                range: range.clone(),
                replacement,
            });
        } else {
            missing_by_row
                .entry(address.row())
                .or_default()
                .push(*address);
        }
    }

    let mut new_rows = Vec::new();
    for (row, addresses) in &mut missing_by_row {
        addresses.sort_by_key(|address| address.column());
        let cells = addresses
            .iter()
            .map(|address| {
                let cell = &worksheet.cells[address];
                render_cell_xml(*address, cell)
            })
            .collect::<String>();
        if let Some(range) = row_ranges.get(row) {
            let row_text = &xml[range.clone()];
            if row_text.trim_end().ends_with("/>") {
                let opening = row_text
                    .trim_end()
                    .strip_suffix("/>")
                    .unwrap_or(row_text)
                    .trim_end();
                edits.push(XmlEdit {
                    range: range.clone(),
                    replacement: format!("{opening}>{cells}</row>"),
                });
            } else {
                let closing = row_text.rfind("</").ok_or_else(|| {
                    SpreadsheetError::InvalidPackage(format!(
                        "worksheet {} row {row} has no closing tag",
                        worksheet.name
                    ))
                })?;
                let position = range.start + closing;
                edits.push(XmlEdit {
                    range: position..position,
                    replacement: cells,
                });
            }
        } else {
            new_rows.push((*row, format!("<row r=\"{row}\">{cells}</row>")));
        }
    }

    if !new_rows.is_empty() {
        let sheet_data_self_closing = sheet_data_text.trim_end().ends_with("/>");
        let sheet_data_closing = if sheet_data_self_closing {
            0
        } else {
            sheet_data_text.rfind("</").ok_or_else(|| {
                SpreadsheetError::InvalidPackage(format!(
                    "worksheet {} sheetData has no closing tag",
                    worksheet.name
                ))
            })?
        };
        let mut rows_by_position: BTreeMap<usize, Vec<String>> = BTreeMap::new();
        for (row_number, row_xml) in new_rows {
            if sheet_data_self_closing {
                rows_by_position
                    .entry(sheet_data_range.start)
                    .or_default()
                    .push(row_xml);
                continue;
            }
            let position = row_ranges
                .range((row_number + 1)..)
                .next()
                .map(|(_, range)| range.start)
                .unwrap_or(sheet_data_range.start + sheet_data_closing);
            rows_by_position.entry(position).or_default().push(row_xml);
        }
        for (position, rows) in rows_by_position {
            if sheet_data_self_closing {
                let opening = sheet_data_text
                    .trim_end()
                    .strip_suffix("/>")
                    .unwrap_or(sheet_data_text)
                    .trim_end();
                edits.push(XmlEdit {
                    range: sheet_data_range.clone(),
                    replacement: format!("{opening}>{}</sheetData>", rows.concat()),
                });
            } else {
                edits.push(XmlEdit {
                    range: position..position,
                    replacement: rows.concat(),
                });
            }
        }
    }

    edits.sort_by_key(|edit| std::cmp::Reverse(edit.range.start));
    let mut edited_until = usize::MAX;
    let mut rendered = xml.clone();
    for edit in edits {
        if edit.range.end > edited_until {
            return Err(SpreadsheetError::InvalidPackage(format!(
                "worksheet {} cell edits overlap",
                worksheet.name
            )));
        }
        edited_until = edit.range.start;
        rendered.replace_range(edit.range, &edit.replacement);
    }
    Document::parse(&rendered)?;
    Ok(rendered)
}

fn render_cell_xml(address: CellAddress, cell: &Cell) -> String {
    let mut xml = format!("<c r=\"{address}\"");
    if let Some(style_index) = cell.style_index {
        xml.push_str(&format!(" s=\"{style_index}\""));
    }
    match &cell.value {
        CellValue::Blank => xml.push_str("/>"),
        CellValue::Text(text) => {
            xml.push_str(" t=\"inlineStr\"><is><t xml:space=\"preserve\">");
            xml.push_str(&escape_xml(text));
            xml.push_str("</t></is></c>");
        }
        CellValue::Number(number) => {
            xml.push_str(&format!("><v>{number}</v></c>"));
        }
        CellValue::Boolean(value) => {
            xml.push_str(&format!(
                " t=\"b\"><v>{}</v></c>",
                if *value { 1 } else { 0 }
            ));
        }
        CellValue::Formula(formula) => {
            xml.push_str("><f>");
            xml.push_str(&escape_xml(formula));
            xml.push_str("</f></c>");
        }
    }
    xml
}

fn escape_xml(value: &str) -> String {
    let mut escaped = String::with_capacity(value.len());
    for character in value.chars() {
        match character {
            '&' => escaped.push_str("&amp;"),
            '<' => escaped.push_str("&lt;"),
            '>' => escaped.push_str("&gt;"),
            '"' => escaped.push_str("&quot;"),
            '\'' => escaped.push_str("&apos;"),
            character => escaped.push(character),
        }
    }
    escaped
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::error::Error;
    use std::fs::File;
    use std::io::{Read, Write};
    use std::path::Path;
    use tempfile::tempdir;
    use zip::write::SimpleFileOptions;
    use zip::{CompressionMethod, ZipArchive, ZipWriter};

    const WORKBOOK_XML: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
 <sheets>
  <sheet name="Data" sheetId="1" r:id="rId1"/>
  <sheet name="Other" sheetId="2" r:id="rId2"/>
 </sheets>
</workbook>"#;

    const WORKBOOK_RELS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
 <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
 <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="/xl/worksheets/sheet2.xml"/>
 <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
 <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"#;

    const SHARED_STRINGS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="2" uniqueCount="2">
 <si><t>Name</t></si>
 <si><r><t>猫</t></r><r><t xml:space="preserve"> &amp; Ω</t></r></si>
</sst>"#;

    const STYLES: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
 <fonts count="2"><font/><font><b/></font></fonts>
 <fills count="2"><fill/><fill/></fills>
 <borders count="1"><border/></borders>
 <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
 <cellXfs count="3">
  <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
  <xf numFmtId="4" fontId="0" fillId="0" borderId="0" xfId="0"/>
  <xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0"/>
 </cellXfs>
</styleSheet>"#;

    const DATA_SHEET: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
 <dimension ref="A1:F8"/>
 <sheetData>
  <row r="1">
   <c r="A1" s="2" t="s"><v>0</v></c>
   <c r="B1" t="s"><v>1</v></c>
   <c r="C1" s="1"><v>42.5</v></c>
   <c r="D1" t="b"><v>1</v></c>
   <c r="E1" s="2"><f>SUM(C1:C2)</f><v>99</v></c>
  </row>
  <row r="2"><c r="C2"><v>56.5</v></c></row>
 </sheetData>
 <mergeCells count="1"><mergeCell ref="A1:B1"/></mergeCells>
 <extLst><ext uri="urn:androiddesktop:test"><opaque>keep-me</opaque></ext></extLst>
</worksheet>"#;

    const OTHER_SHEET: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
 <sheetData><row r="1"><c r="A1"><v>10</v></c></row></sheetData>
 <pageMargins left="0.7" right="0.7" top="0.75" bottom="0.75" header="0.3" footer="0.3"/>
</worksheet>"#;

    fn zip_entry(
        zip: &mut ZipWriter<File>,
        name: &str,
        bytes: &[u8],
    ) -> Result<(), zip::result::ZipError> {
        let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        zip.start_file(name, options)?;
        zip.write_all(bytes)?;
        Ok(())
    }

    fn create_book(path: &Path, data_sheet: &str, other_sheet: &str) -> Result<(), Box<dyn Error>> {
        let output = File::create(path)?;
        let mut zip = ZipWriter::new(output);
        zip_entry(
            &mut zip,
            "[Content_Types].xml",
            br#"<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>"#,
        )?;
        zip_entry(&mut zip, "xl/workbook.xml", WORKBOOK_XML.as_bytes())?;
        zip_entry(
            &mut zip,
            "xl/_rels/workbook.xml.rels",
            WORKBOOK_RELS.as_bytes(),
        )?;
        zip_entry(&mut zip, "xl/sharedStrings.xml", SHARED_STRINGS.as_bytes())?;
        zip_entry(&mut zip, "xl/styles.xml", STYLES.as_bytes())?;
        zip_entry(&mut zip, "xl/worksheets/sheet1.xml", data_sheet.as_bytes())?;
        zip_entry(&mut zip, "xl/worksheets/sheet2.xml", other_sheet.as_bytes())?;
        zip_entry(&mut zip, "customXml/item.bin", &[0, 159, 146, 150, 255, 7])?;
        zip.finish()?;
        Ok(())
    }

    fn read_entry(path: &Path, name: &str) -> Result<Vec<u8>, Box<dyn Error>> {
        let mut zip = ZipArchive::new(File::open(path)?)?;
        let mut bytes = Vec::new();
        zip.by_name(name)?.read_to_end(&mut bytes)?;
        Ok(bytes)
    }

    fn number(value: ComputedValue) -> f64 {
        match value {
            ComputedValue::Number(number) => number,
            other => panic!("expected number, got {other:?}"),
        }
    }

    #[test]
    fn test_saves_use_opened_package_after_source_is_removed_or_replaced(
    ) -> Result<(), Box<dyn Error>> {
        for changed_source in ["removed", "invalid", "other_workbook"] {
            let folder = tempdir()?;
            let source = folder.path().join("source.xlsx");
            let saved = folder.path().join("saved.xlsx");
            create_book(&source, DATA_SHEET, OTHER_SHEET)?;
            let mut book = Spreadsheet::open(&source)?;
            book.save_to(&saved)?;
            match changed_source {
                "removed" => std::fs::remove_file(&source)?,
                "invalid" => std::fs::write(&source, b"external replacement")?,
                _ => {
                    let replacement = folder.path().join("replacement.xlsx");
                    Spreadsheet::create(&replacement, "Unrelated")?;
                    std::fs::write(&source, std::fs::read(replacement)?)?;
                }
            }
            book.set_number("Data", "C1", 11.0)?;
            book.save_to(&saved)?;
            assert_eq!(
                read_entry(&saved, "customXml/item.bin")?,
                [0, 159, 146, 150, 255, 7]
            );
            assert_eq!(
                read_entry(&saved, "xl/worksheets/sheet2.xml")?,
                OTHER_SHEET.as_bytes()
            );
            let reopened = Spreadsheet::open(&saved)?;
            assert_eq!(
                reopened.sheet("Data").unwrap().cell("C1")?.value(),
                &CellValue::Number(11.0)
            );
            assert_eq!(
                reopened.sheet("Data").unwrap().cell("C1")?.style_index(),
                Some(1)
            );
            assert_eq!(
                reopened.sheet("Data").unwrap().cell("B1")?.value(),
                &CellValue::Text("猫 & Ω".into())
            );
        }
        Ok(())
    }

    #[test]
    fn test_open_reads_relationships_shared_strings_styles_and_cell_types(
    ) -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("types.xlsx");
        create_book(&source, DATA_SHEET, OTHER_SHEET)?;

        let book = Spreadsheet::open(&source)?;
        assert_eq!(
            book.sheets()
                .iter()
                .map(Worksheet::name)
                .collect::<Vec<_>>(),
            vec!["Data", "Other"]
        );
        assert_eq!(
            book.sheet("Data").unwrap().cell("A1")?.value(),
            &CellValue::Text("Name".into())
        );
        assert_eq!(
            book.sheet("Data").unwrap().cell("B1")?.value(),
            &CellValue::Text("猫 & Ω".into())
        );
        assert_eq!(
            book.sheet("Data").unwrap().cell("C1")?.value(),
            &CellValue::Number(42.5)
        );
        assert_eq!(
            book.sheet("Data").unwrap().cell("D1")?.value(),
            &CellValue::Boolean(true)
        );
        assert_eq!(
            book.sheet("Data").unwrap().cell("E1")?.value(),
            &CellValue::Formula("SUM(C1:C2)".into())
        );
        assert_eq!(
            book.sheet("Data").unwrap().cell("C1")?.style_index(),
            Some(1)
        );
        assert_eq!(
            book.sheet("Data").unwrap().cell("E1")?.style_index(),
            Some(2)
        );
        assert_eq!(book.style_count(), 3);
        Ok(())
    }

    #[test]
    fn test_cell_reference_lowercase_targets_the_same_cell() -> Result<(), Box<dyn Error>> {
        for reference in ["a1", "$a$1", "Aa1", "xfd1048576"] {
            let expected = reference.replace('$', "").to_ascii_uppercase();
            assert_eq!(CellAddress::parse(reference)?.to_string(), expected);
        }
        Ok(())
    }

    #[test]
    fn test_viewport_preserves_styled_blank_cells_after_save() -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("styled.xlsx");
        create_book(&source, DATA_SHEET, OTHER_SHEET)?;
        let mut book = Spreadsheet::open(&source)?;
        book.clear_cell("Data", "C1")?;
        book.save_to(&source)?;
        let reopened = Spreadsheet::open(&source)?;
        let cells: Vec<_> = reopened
            .sheet("Data")
            .unwrap()
            .cells_in_range("C1", "C1")?
            .collect();
        assert_eq!(cells.len(), 1);
        assert_eq!(cells[0].0.to_string(), "C1");
        assert_eq!(cells[0].1.style_index(), Some(1));
        assert_eq!(cells[0].1.value(), &CellValue::Blank);
        Ok(())
    }

    #[test]
    fn test_edit_save_preserves_styles_unknown_parts_and_unmodified_sheets(
    ) -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("source.xlsx");
        let saved = folder.path().join("saved.xlsx");
        create_book(&source, DATA_SHEET, OTHER_SHEET)?;
        let source_data = read_entry(&source, "xl/worksheets/sheet1.xml")?;
        let source_other = read_entry(&source, "xl/worksheets/sheet2.xml")?;

        let mut book = Spreadsheet::open(&source)?;
        book.set_text("Data", "A1", "修改 <&> 猫")?;
        book.set_number("Data", "C1", 7.25)?;
        book.set_boolean("Data", "D1", false)?;
        book.set_formula("Data", "E1", "=SUM(C1:C2)")?;
        book.set_text("Data", "F5", "新增")?;
        book.set_number("Data", "A6", 3.5)?;
        assert_eq!(number(book.evaluate_cell("Data", "E1")?), 63.75);

        book.save_to(&saved)?;
        assert_eq!(
            read_entry(&source, "xl/worksheets/sheet1.xml")?,
            source_data
        );
        assert_eq!(
            read_entry(&saved, "xl/worksheets/sheet2.xml")?,
            source_other
        );
        assert_eq!(
            read_entry(&saved, "customXml/item.bin")?,
            [0, 159, 146, 150, 255, 7]
        );

        let saved_xml = String::from_utf8(read_entry(&saved, "xl/worksheets/sheet1.xml")?)?;
        assert!(saved_xml.contains("s=\"2\""));
        assert!(saved_xml.contains("<mergeCells"));
        assert!(saved_xml.contains("<extLst>"));
        assert!(saved_xml.contains("keep-me"));

        let reopened = Spreadsheet::open(&saved)?;
        assert_eq!(
            reopened.sheet("Data").unwrap().cell("A1")?.value(),
            &CellValue::Text("修改 <&> 猫".into())
        );
        assert_eq!(
            reopened.sheet("Data").unwrap().cell("C1")?.value(),
            &CellValue::Number(7.25)
        );
        assert_eq!(
            reopened.sheet("Data").unwrap().cell("D1")?.value(),
            &CellValue::Boolean(false)
        );
        assert_eq!(
            reopened.sheet("Data").unwrap().cell("E1")?.style_index(),
            Some(2)
        );
        assert_eq!(
            reopened.sheet("Data").unwrap().cell("F5")?.value(),
            &CellValue::Text("新增".into())
        );
        assert_eq!(number(reopened.evaluate_cell("Data", "E1")?), 63.75);

        book.save_to(&source)?;
        let same_path = Spreadsheet::open(&source)?;
        assert_eq!(
            same_path.sheet("Data").unwrap().cell("A1")?.value(),
            &CellValue::Text("修改 <&> 猫".into())
        );
        Ok(())
    }

    #[test]
    fn test_formula_engine_handles_ranges_precedence_dependencies_and_cross_sheet_refs(
    ) -> Result<(), Box<dyn Error>> {
        const FORMULA_SHEET: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
 <sheetData>
  <row r="1"><c r="A1"><v>2</v></c><c r="B1" t="inlineStr"><is><t>skip</t></is></c><c r="C1" t="b"><v>1</v></c></row>
  <row r="2"><c r="A2"><v>4</v></c><c r="A3"><f>SUM(A1:A2)</f></c><c r="A4"><f>A3*2+1</f></c></row>
  <row r="3"><c r="B3"><f>AVERAGE(A1:A2)</f></c><c r="B4"><f>MIN(A1:A2)</f></c><c r="B5"><f>MAX(A1:A2)</f></c><c r="C3"><f>SUM(A1:B2)</f></c></row>
  <row r="4"><c r="B6"><f>COUNT(A1:A2)</f></c><c r="B7"><f>($A$1+$A$2)*2</f></c><c r="B8"><f>'Other'!A1+Data!A2</f></c></row>
 </sheetData>
</worksheet>"#;
        let folder = tempdir()?;
        let source = folder.path().join("formulas.xlsx");
        create_book(&source, FORMULA_SHEET, OTHER_SHEET)?;
        let book = Spreadsheet::open(&source)?;

        assert_eq!(number(book.evaluate_cell("Data", "A3")?), 6.0);
        assert_eq!(number(book.evaluate_cell("Data", "A4")?), 13.0);
        assert_eq!(number(book.evaluate_cell("Data", "B3")?), 3.0);
        assert_eq!(number(book.evaluate_cell("Data", "B4")?), 2.0);
        assert_eq!(number(book.evaluate_cell("Data", "B5")?), 4.0);
        assert_eq!(number(book.evaluate_cell("Data", "B6")?), 2.0);
        assert_eq!(number(book.evaluate_cell("Data", "B7")?), 12.0);
        assert_eq!(number(book.evaluate_cell("Data", "B8")?), 14.0);
        assert_eq!(number(book.evaluate_cell("Data", "C3")?), 6.0);
        Ok(())
    }

    #[test]
    fn test_formula_errors_are_explicit_for_unsupported_or_invalid_cases(
    ) -> Result<(), Box<dyn Error>> {
        const ERROR_SHEET: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
 <sheetData>
  <row r="1"><c r="A1"><v>2</v></c><c r="B1"><v>0</v></c></row>
  <row r="2"><c r="C1"><f>MEDIAN(A1:A2)</f></c><c r="C2"><f>A1/B1</f></c></row>
  <row r="3"><c r="C3"><f>A0+1</f></c><c r="C4"><f>1+</f></c></row>
  <row r="4"><c r="C5"><f>C6</f></c><c r="C6"><f>C5</f></c></row>
 </sheetData>
</worksheet>"#;
        let folder = tempdir()?;
        let source = folder.path().join("errors.xlsx");
        create_book(&source, ERROR_SHEET, OTHER_SHEET)?;
        let book = Spreadsheet::open(&source)?;

        assert!(matches!(
            book.evaluate_cell("Data", "C1"),
            Err(SpreadsheetError::UnsupportedFunction(name)) if name == "MEDIAN"
        ));
        assert!(matches!(
            book.evaluate_cell("Data", "C2"),
            Err(SpreadsheetError::DivisionByZero)
        ));
        assert!(matches!(
            book.evaluate_cell("Data", "C3"),
            Err(SpreadsheetError::InvalidCellReference(reference)) if reference == "A0"
        ));
        assert!(matches!(
            book.evaluate_cell("Data", "C4"),
            Err(SpreadsheetError::InvalidFormula(_))
        ));
        assert!(matches!(
            book.evaluate_cell("Data", "C5"),
            Err(SpreadsheetError::CircularReference(_))
        ));
        assert!(matches!(
            book.evaluate_cell("Missing", "A1"),
            Err(SpreadsheetError::UnknownSheet(name)) if name == "Missing"
        ));
        Ok(())
    }
}
