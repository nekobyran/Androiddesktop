use roxmltree::{Document, Node};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::error::Error;
use std::fmt;
use std::io::{self, Cursor, Read, Seek, Write};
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
pub(super) type ComputedCell<'a> = (CellAddress, &'a Cell, SpreadsheetResult<ComputedValue>);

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
    NonFiniteNumber,
    CellError(String),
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
            Self::NonFiniteNumber => write!(formatter, "formula number is not finite"),
            Self::CellError(code) => write!(formatter, "spreadsheet cell error: {code}"),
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
    Date(String),
    Error(String),
}

#[derive(Debug, Clone, PartialEq)]
pub struct Cell {
    value: CellValue,
    style_index: Option<usize>,
}

pub(super) struct CellDelta {
    pub address: CellAddress,
    pub before: CellCheckpoint,
    pub after: CellCheckpoint,
}

#[derive(Clone, PartialEq)]
pub(super) struct CellCheckpoint {
    cell: Option<Cell>,
    updated: bool,
}

impl CellCheckpoint {
    pub(super) fn heap_bytes(&self) -> usize {
        match self.cell.as_ref().map(Cell::value) {
            Some(
                CellValue::Text(text)
                | CellValue::Formula(text)
                | CellValue::Date(text)
                | CellValue::Error(text),
            ) => text.capacity(),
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
    Date(String),
    Number(f64),
    Boolean(bool),
}

#[derive(Debug, Clone)]
pub struct Worksheet {
    name: String,
    part_name: String,
    cells: BTreeMap<CellAddress, Cell>,
    original_xml: String,
    dimensions: dimensions::Dimensions,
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
    styles: Box<styles::Styles>,
    styles_path: String,
    styles_xml: Option<String>,
    theme_xml: Option<String>,
    styles_modified: bool,
    styles_related: bool,
    date1904: bool,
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
        let styles_xml = read_optional_part(&mut archive, &styles_path)?;
        let theme_path = relationship_by_type(&relationships, "/theme")
            .map(|target| resolve_part("xl/workbook.xml", target))
            .transpose()?;
        let theme_xml = match theme_path {
            Some(path) => read_optional_part(&mut archive, &path)?,
            None => None,
        };
        let styles = Box::new(styles::Styles::parse(
            styles_xml.as_deref(),
            theme_xml.as_deref(),
        )?);
        let style_count = styles.count();
        let workbook = Document::parse(&workbook_xml)?;
        let date1904 = workbook
            .descendants()
            .find(|n| n.is_element() && n.tag_name().name() == "workbookPr")
            .and_then(|n| n.attribute("date1904"))
            .is_some_and(|v| matches!(v, "1" | "true" | "on"));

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
            let dimensions = dimensions::Dimensions::parse(&xml, styles_xml.as_deref())?;
            sheets.push(Worksheet {
                name,
                part_name,
                cells,
                original_xml: xml,
                dimensions,
                updated_cells: BTreeSet::new(),
                modified: false,
            });
        }

        Ok(Self {
            package,
            sheets,
            shared_strings,
            style_count,
            styles,
            styles_path,
            styles_xml,
            theme_xml,
            styles_modified: false,
            styles_related: relationship_by_type(&relationships, "/styles").is_some(),
            date1904,
        })
    }

    pub fn sheets(&self) -> &[Worksheet] {
        &self.sheets
    }

    pub fn sheet(&self, name: &str) -> Option<&Worksheet> {
        self.sheet_index(name).map(|index| &self.sheets[index])
    }

    pub(super) fn cell_style(&self, index: Option<usize>) -> &styles::ResolvedStyle {
        self.styles.get(index)
    }

    pub(super) fn display_value(&self, value: &ComputedValue, index: Option<usize>) -> String {
        styles::display(value, self.styles.get(index), self.date1904)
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

    pub(super) fn computed_cells<'a>(
        &'a self,
        part: &str,
        start: &str,
        end: &str,
    ) -> SpreadsheetResult<Vec<ComputedCell<'a>>> {
        let sheet_index = self
            .sheets
            .iter()
            .position(|sheet| sheet.part_name == part)
            .ok_or_else(|| SpreadsheetError::UnknownSheet(part.to_owned()))?;
        let mut evaluator = Evaluator {
            book: self,
            cache: HashMap::new(),
            active: Vec::new(),
        };
        Ok(self.sheets[sheet_index]
            .cells_in_range(start, end)?
            .map(|(address, cell)| {
                let value = evaluator.evaluate_key(CellKey {
                    sheet: sheet_index,
                    address,
                });
                (address, cell, value)
            })
            .collect())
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

    pub(super) fn set_cell_value(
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

    pub(super) fn part_index(&self, part: &str) -> SpreadsheetResult<usize> {
        self.sheets
            .iter()
            .position(|sheet| sheet.part_name == part)
            .ok_or_else(|| SpreadsheetError::UnknownSheet(part.to_owned()))
    }

    pub(super) fn part_for_name(&self, name: &str) -> SpreadsheetResult<String> {
        let index = self
            .sheet_index(name)
            .ok_or_else(|| SpreadsheetError::UnknownSheet(name.to_owned()))?;
        Ok(self.sheets[index].part_name.clone())
    }

    pub(super) fn apply_cells(
        &mut self,
        part: &str,
        values: Vec<(CellAddress, CellValue)>,
    ) -> SpreadsheetResult<Vec<CellDelta>> {
        let index = self.part_index(part)?;
        let worksheet = &mut self.sheets[index];
        let mut changes = Vec::with_capacity(values.len());
        for (address, value) in values {
            let before = CellCheckpoint {
                cell: worksheet.cells.get(&address).cloned(),
                updated: worksheet.updated_cells.contains(&address),
            };
            let style_index = worksheet.cells.get(&address).and_then(Cell::style_index);
            if value == CellValue::Blank && style_index.is_none() {
                worksheet.cells.remove(&address);
            } else {
                worksheet.cells.insert(address, Cell { value, style_index });
            }
            let after_cell = worksheet.cells.get(&address).cloned();
            if before.cell != after_cell {
                worksheet.updated_cells.insert(address);
                worksheet.modified = true;
                changes.push(CellDelta {
                    address,
                    before,
                    after: CellCheckpoint {
                        cell: after_cell,
                        updated: true,
                    },
                });
            }
        }
        Ok(changes)
    }

    pub(super) fn format_cells(
        &mut self,
        part: &str,
        start: &str,
        end: &str,
        patch: &style_edit::StylePatch,
    ) -> SpreadsheetResult<Vec<CellDelta>> {
        patch.validate()?;
        let index = self.part_index(part)?;
        let start = CellAddress::parse(start)?;
        let end = CellAddress::parse(end)?;
        if start.row > end.row || start.column > end.column {
            return Err(SpreadsheetError::InvalidCellReference(format!(
                "{start}:{end}"
            )));
        }
        if u64::from(end.row - start.row + 1) * u64::from(end.column - start.column + 1)
            > MAX_RANGE_CELLS
        {
            return Err(SpreadsheetError::RangeTooLarge);
        }
        let mut replacements = BTreeMap::new();
        let mut xml = self
            .styles_xml
            .clone()
            .unwrap_or_else(|| XLSX_STYLES.to_owned());
        for row in start.row..=end.row {
            for column in start.column..=end.column {
                let address = CellAddress { row, column };
                let old = self.sheets[index]
                    .cells
                    .get(&address)
                    .and_then(Cell::style_index)
                    .unwrap_or(0);
                if let std::collections::btree_map::Entry::Vacant(entry) = replacements.entry(old) {
                    let new = if patch.matches(self.styles.get(Some(old))) {
                        old
                    } else {
                        style_edit::apply(&mut xml, old, patch)?
                    };
                    entry.insert(new);
                }
            }
        }
        let new_styles = styles::Styles::parse(Some(&xml), self.theme_xml.as_deref())?;
        let worksheet = &mut self.sheets[index];
        let mut changes = Vec::new();
        for row in start.row..=end.row {
            for column in start.column..=end.column {
                let address = CellAddress { row, column };
                let before = CellCheckpoint {
                    cell: worksheet.cells.get(&address).cloned(),
                    updated: worksheet.updated_cells.contains(&address),
                };
                let old = before
                    .cell
                    .as_ref()
                    .and_then(Cell::style_index)
                    .unwrap_or(0);
                let new = replacements[&old];
                if old == new {
                    continue;
                }
                let cell = worksheet.cells.entry(address).or_insert(Cell {
                    value: CellValue::Blank,
                    style_index: None,
                });
                cell.style_index = Some(new);
                worksheet.updated_cells.insert(address);
                worksheet.modified = true;
                changes.push(CellDelta {
                    address,
                    before,
                    after: CellCheckpoint {
                        cell: Some(cell.clone()),
                        updated: true,
                    },
                });
            }
        }
        if !changes.is_empty() {
            self.style_count = new_styles.count();
            *self.styles = new_styles;
            self.styles_xml = Some(xml);
            self.styles_modified = true;
        }
        Ok(changes)
    }

    pub(super) fn clear_values(
        &self,
        part: &str,
        start: &str,
        end: &str,
    ) -> SpreadsheetResult<Vec<(CellAddress, CellValue)>> {
        let index = self.part_index(part)?;
        Ok(self.sheets[index]
            .cells_in_range(start, end)?
            .map(|(address, _)| (address, CellValue::Blank))
            .collect())
    }

    pub(super) fn restore_cells(
        &mut self,
        part: &str,
        cells: &[CellDelta],
        forward: bool,
    ) -> SpreadsheetResult<()> {
        let index = self.part_index(part)?;
        let worksheet = &mut self.sheets[index];
        for delta in cells {
            let checkpoint = if forward { &delta.after } else { &delta.before };
            if let Some(cell) = &checkpoint.cell {
                worksheet.cells.insert(delta.address, cell.clone());
            } else {
                worksheet.cells.remove(&delta.address);
            }
            if checkpoint.updated {
                worksheet.updated_cells.insert(delta.address);
            } else {
                worksheet.updated_cells.remove(&delta.address);
            }
        }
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

fn same_element(node: Node<'_, '_>, parent: Node<'_, '_>, name: &str) -> bool {
    node.is_element()
        && node.tag_name().name() == name
        && node.tag_name().namespace() == parent.tag_name().namespace()
}

fn unqualified_attribute<'a>(node: Node<'a, '_>, name: &str) -> Option<&'a str> {
    node.attributes()
        .find(|attribute| attribute.namespace().is_none() && attribute.name() == name)
        .map(|attribute| attribute.value())
}

fn worksheet_data<'a, 'input>(
    document: &'a Document<'input>,
    name: &str,
) -> SpreadsheetResult<Node<'a, 'input>> {
    let root = document.root_element();
    root.children()
        .find(|node| same_element(*node, root, "sheetData"))
        .ok_or_else(|| {
            SpreadsheetError::InvalidPackage(format!("worksheet {name} has no sheetData"))
        })
}

fn worksheet_row_cells<'a, 'input>(
    row: Node<'a, 'input>,
    sheet: &'a str,
) -> impl Iterator<Item = SpreadsheetResult<(CellAddress, Node<'a, 'input>)>> + 'a {
    let row_number = unqualified_attribute(row, "r").and_then(|value| value.parse::<u32>().ok());
    let mut next_column = 1;
    row.children()
        .filter(move |node| same_element(*node, row, "c"))
        .map(move |node| {
            let address = match unqualified_attribute(node, "r") {
                Some(reference) => CellAddress::parse(reference)?,
                None => CellAddress::new(
                    row_number.ok_or_else(|| {
                        SpreadsheetError::InvalidPackage(format!(
                            "worksheet {sheet} row or cell reference missing"
                        ))
                    })?,
                    next_column,
                )?,
            };
            next_column = address.column().saturating_add(1);
            Ok((address, node))
        })
}

fn parse_worksheet_cells(
    sheet_name: &str,
    xml: &str,
    shared_strings: &[String],
    style_count: usize,
) -> SpreadsheetResult<BTreeMap<CellAddress, Cell>> {
    let document = Document::parse(xml)?;
    let sheet_data = worksheet_data(&document, sheet_name)?;
    let mut cells = BTreeMap::new();
    for row in sheet_data
        .children()
        .filter(|node| same_element(*node, sheet_data, "row"))
    {
        for entry in worksheet_row_cells(row, sheet_name) {
            let (address, cell_node) = entry?;
            let style_index = unqualified_attribute(cell_node, "s")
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
    if let Some(formula) = cell.children().find(|node| same_element(*node, *cell, "f")) {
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
        .find(|node| same_element(*node, *cell, "v"))
        .and_then(|node| node.text())
        .unwrap_or_default();
    let cell_type = unqualified_attribute(*cell, "t").unwrap_or("n");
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
                .find(|node| same_element(*node, *cell, "is"))
                .map(|inline| {
                    inline
                        .descendants()
                        .filter(|node| same_element(*node, inline, "t"))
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
        "e" => Ok(CellValue::Error(value_text.to_owned())),
        "d" => Ok(CellValue::Date(value_text.to_owned())),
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
                    return Err(SpreadsheetError::NonFiniteNumber);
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
            Some(CellValue::Date(value)) => ComputedValue::Date(value.clone()),
            Some(CellValue::Error(code)) => return Err(SpreadsheetError::CellError(code.clone())),
            Some(CellValue::Formula(formula)) => {
                self.active.push(key);
                let result = parse_formula(formula)
                    .and_then(|expression| self.evaluate_expression(&expression, key.sheet));
                self.active.pop();
                match result? {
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
                | RuntimeValue::Scalar(ComputedValue::Boolean(_))
                | RuntimeValue::Scalar(ComputedValue::Date(_)) => {}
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
        ComputedValue::Date(value) | ComputedValue::Text(value) => Err(
            SpreadsheetError::TypeError(format!("text {value:?} cannot be used as a number")),
        ),
    }
}

fn finite_number(value: f64) -> SpreadsheetResult<RuntimeValue> {
    if !value.is_finite() {
        return Err(SpreadsheetError::NonFiniteNumber);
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
                xml_writer::render_worksheet_xml(worksheet, &self.shared_strings)?,
            );
        }

        let mut replacements_seen = BTreeSet::new();
        let mut source = ZipArchive::new(Cursor::new(self.package.as_ref()))?;
        let mut new_style_part = false;
        if self.styles_modified {
            replacements.insert(self.styles_path.clone(), self.styles_xml.clone().unwrap());
            new_style_part = source.by_name(&self.styles_path).is_err();
            if !self.styles_related {
                let rel_path = "xl/_rels/workbook.xml.rels";
                let rels = read_required_part(&mut source, rel_path)?;
                let doc = Document::parse(&rels)?;
                let root = doc.root_element();
                let mut n = 1;
                while root
                    .children()
                    .any(|node| node.attribute("Id") == Some(format!("rId{n}").as_str()))
                {
                    n += 1;
                }
                let name = style_edit::root_child_name(&rels, "Relationship")?;
                let entry = format!("<{name} Id=\"rId{n}\" Type=\"{RELATIONSHIP_NS}/styles\" Target=\"styles.xml\"/>");
                replacements.insert(rel_path.into(), style_edit::append_root(&rels, &entry)?);
                let types_path = "[Content_Types].xml";
                let types = read_required_part(&mut source, types_path)?;
                let types_doc = Document::parse(&types)?;
                if !types_doc
                    .descendants()
                    .any(|node| node.attribute("PartName") == Some("/xl/styles.xml"))
                {
                    let name = style_edit::root_child_name(&types, "Override")?;
                    let entry = format!("<{name} PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>");
                    replacements
                        .insert(types_path.into(), style_edit::append_root(&types, &entry)?);
                }
            }
        }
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
            if new_style_part {
                writer.start_file(
                    &self.styles_path,
                    SimpleFileOptions::default()
                        .compression_method(zip::CompressionMethod::Deflated),
                )?;
                writer.write_all(replacements[&self.styles_path].as_bytes())?;
                replacements_seen.insert(self.styles_path.clone());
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
            .into_temp_path()
            .persist(target)
            .map_err(|error| SpreadsheetError::Io(error.error))?;
        Ok(())
    }
}

pub(super) mod style_edit;
mod styles;
mod xml_writer;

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
mod xml_tests;

pub(super) mod dimensions;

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

    pub(super) const OTHER_SHEET: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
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

    pub(super) fn create_book(
        path: &Path,
        data_sheet: &str,
        other_sheet: &str,
    ) -> Result<(), Box<dyn Error>> {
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

    pub(super) fn read_entry(path: &Path, name: &str) -> Result<Vec<u8>, Box<dyn Error>> {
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

    // Fixture extends the existing OOXML ZIP builder with a theme and package declarations.
    fn g3_style_fixture(path: &Path, sheet: &str, date1904: bool) -> Result<(), Box<dyn Error>> {
        const STYLE: &str = r##"<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="8"><numFmt numFmtId="164" formatCode="yyyy-mm-dd"/><numFmt numFmtId="165" formatCode="0.00"/><numFmt numFmtId="166" formatCode="#,##0.00"/><numFmt numFmtId="167" formatCode="0.0%"/><numFmt numFmtId="168" formatCode="$#,##0.00"/><numFmt numFmtId="169" formatCode="0.00;[Red](0.00)"/><numFmt numFmtId="170" formatCode="0.##"/><numFmt numFmtId="171" formatCode="#,##0,"/></numFmts><fonts count="2"><font><name val="Arial"/><sz val="14"/><b/><i/><u/><color rgb="FF112233"/></font><font><name val="Calibri"/><sz val="11"/><color theme="0" tint="0.5"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFFF0000"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="11"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/><xf numFmtId="0" fontId="0" fillId="1" borderId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="center"/></xf><xf numFmtId="0" fontId="1" fillId="0" borderId="0" applyFont="1"/><xf numFmtId="164" fontId="1" fillId="0" borderId="0" applyNumberFormat="1"/><xf numFmtId="165" fontId="1" fillId="0" borderId="0" applyNumberFormat="1"/><xf numFmtId="166" fontId="1" fillId="0" borderId="0" applyNumberFormat="1"/><xf numFmtId="167" fontId="1" fillId="0" borderId="0" applyNumberFormat="1"/><xf numFmtId="168" fontId="1" fillId="0" borderId="0" applyNumberFormat="1"/><xf numFmtId="169" fontId="1" fillId="0" borderId="0" applyNumberFormat="1"/><xf numFmtId="170" fontId="1" fillId="0" borderId="0" applyNumberFormat="1"/><xf numFmtId="171" fontId="1" fillId="0" borderId="0" applyNumberFormat="1"/></cellXfs></styleSheet>"##;
        const THEME: &str = r##"<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="Test"><a:themeElements><a:clrScheme name="Test"><a:dk1><a:srgbClr val="000000"/></a:dk1><a:lt1><a:srgbClr val="000000"/></a:lt1><a:dk2><a:srgbClr val="111111"/></a:dk2><a:lt2><a:srgbClr val="FFFFFF"/></a:lt2><a:accent1><a:srgbClr val="FF0000"/></a:accent1><a:accent2><a:srgbClr val="00FF00"/></a:accent2><a:accent3><a:srgbClr val="0000FF"/></a:accent3><a:accent4><a:srgbClr val="FFFF00"/></a:accent4><a:accent5><a:srgbClr val="FF00FF"/></a:accent5><a:accent6><a:srgbClr val="00FFFF"/></a:accent6><a:hlink><a:srgbClr val="0000FF"/></a:hlink><a:folHlink><a:srgbClr val="800080"/></a:folHlink></a:clrScheme></a:themeElements></a:theme>"##;
        const THEME_TAIL: &str = r#"<a:fontScheme name="Test"><a:majorFont><a:latin typeface="Arial"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont></a:fontScheme><a:fmtScheme name="Test"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst><a:lnStyleLst><a:ln><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst><a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst><a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme></a:themeElements>"#;
        let base = path.with_extension("base.xlsx");
        create_book(&base, sheet, OTHER_SHEET)?;
        let mut source = ZipArchive::new(File::open(&base)?)?;
        let mut output = ZipWriter::new(File::create(path)?);
        for index in 0..source.len() {
            let mut entry = source.by_index(index)?;
            let name = entry.name().to_owned();
            match name.as_str() {
                "[Content_Types].xml" => {
                    output.start_file(&name, SimpleFileOptions::default())?;
                    output.write_all(br#"<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="bin" ContentType="application/octet-stream"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/><Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/><Override PartName="/xl/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/></Types>"#)?;
                }
                "xl/styles.xml" => {
                    output.start_file(&name, SimpleFileOptions::default())?;
                    output.write_all(STYLE.as_bytes())?;
                }
                "xl/workbook.xml" if date1904 => {
                    let mut xml = String::new();
                    entry.read_to_string(&mut xml)?;
                    output.start_file(&name, SimpleFileOptions::default())?;
                    output.write_all(
                        xml.replace("<sheets>", "<workbookPr date1904=\"1\"/><sheets>")
                            .as_bytes(),
                    )?;
                }
                "xl/_rels/workbook.xml.rels" => {
                    let mut xml = String::new();
                    entry.read_to_string(&mut xml)?;
                    output.start_file(&name, SimpleFileOptions::default())?;
                    output.write_all(xml.replace("</Relationships>", "<Relationship Id=\"rTheme\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme\" Target=\"theme/theme1.xml\"/></Relationships>").as_bytes())?;
                }
                _ => {
                    output.raw_copy_file(entry)?;
                }
            }
        }
        output.start_file("_rels/.rels", SimpleFileOptions::default())?;
        output.write_all(br#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>"#)?;
        output.start_file("xl/theme/theme1.xml", SimpleFileOptions::default())?;
        output.write_all(THEME.replace("</a:themeElements>", THEME_TAIL).as_bytes())?;
        output.finish()?;
        Ok(())
    }

    fn g3_query(
        bridge: &super::super::bridge::OfficeBridge,
        id: i64,
        request: serde_json::Value,
    ) -> Result<serde_json::Value, Box<dyn Error>> {
        Ok(serde_json::from_str(
            &bridge.query(id, &request.to_string())?,
        )?)
    }

    #[test]
    fn test_g3_styles_resolve_and_save_preserves_original_parts() -> Result<(), Box<dyn Error>> {
        use serde_json::json;
        let folder = tempdir()?;
        let source = folder.path().join("styles.xlsx");
        let saved = folder.path().join("styles-saved.xlsx");
        g3_style_fixture(
            &source,
            r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" s="1"><v>12</v></c><c r="B1" s="2"><v>4</v></c></row></sheetData></worksheet>"#,
            false,
        )?;
        let bridge = super::super::bridge::OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let result = g3_query(
            &bridge,
            id,
            json!({"query":"computed_cells","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"B1"}),
        )?;
        let a = &result["cells"][0];
        assert_eq!(a["styleIndex"], 1);
        assert_eq!(a["style"]["fontFamily"], "Arial");
        assert_eq!(a["style"]["fontSizePt"].as_f64(), Some(14.0));
        assert_eq!(a["style"]["bold"], true);
        assert_eq!(a["style"]["italic"], true);
        assert_eq!(a["style"]["underline"], true);
        assert_eq!(a["style"]["align"], "center");
        assert_eq!(a["style"]["color"], "#112233");
        assert_eq!(a["style"]["fill"], "#FF0000");
        assert_eq!(a["style"]["numberFormat"], "General");
        assert_eq!(result["cells"][1]["style"]["color"], "#808080");
        bridge.execute(id, &json!({"action":"set_cell","sheet":"Data","reference":"C1","value":{"kind":"number","value":99}}).to_string())?;
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        for part in ["xl/styles.xml", "xl/theme/theme1.xml", "customXml/item.bin"] {
            assert_eq!(
                read_entry(&source, part)?,
                read_entry(&saved, part)?,
                "part {part}"
            );
        }
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let after = g3_query(
            &bridge,
            reopened,
            json!({"query":"computed_cells","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"B1"}),
        )?;
        assert_eq!(after["cells"][0]["style"], a["style"]);
        assert_eq!(after["cells"][1]["style"], result["cells"][1]["style"]);
        Ok(())
    }

    #[test]
    fn test_xlsx_format_range_history_and_zip_roundtrip() -> Result<(), Box<dyn Error>> {
        use serde_json::json;
        let folder = tempdir()?;
        let source = folder.path().join("format-source.xlsx");
        let saved = folder.path().join("format-saved.xlsx");
        g3_style_fixture(
            &source,
            r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" s="1"><f>1+1</f><v>2</v><extLst><ext uri="keep"/></extLst></c><c r="B1" s="2"><v>4</v></c></row></sheetData></worksheet>"#,
            false,
        )?;
        let bridge = super::super::bridge::OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let sheet = "xl/worksheets/sheet1.xml";
        let query = json!({"query":"computed_cells","sheet":sheet,"start":"A1","end":"C1"});
        let before = g3_query(&bridge, id, query.clone())?;
        let revision = g3_query(&bridge, id, json!({"query":"info"}))?["revision"]
            .as_u64()
            .unwrap();
        let command = json!({"action":"format_cells","sheet":sheet,"start":"A1","end":"C1","style":{"bold":false,"numberFormat":"number"}});
        let reply: serde_json::Value =
            serde_json::from_str(&bridge.execute(id, &command.to_string())?)?;
        assert_eq!(reply["revision"], revision + 1);
        let formatted = g3_query(&bridge, id, query.clone())?;
        assert_eq!(formatted["cells"].as_array().unwrap().len(), 3);
        assert_eq!(formatted["cells"][0]["style"]["bold"], false);
        assert_eq!(formatted["cells"][0]["style"]["italic"], true);
        assert_eq!(
            formatted["cells"][0]["style"]["fill"],
            before["cells"][0]["style"]["fill"]
        );
        assert_eq!(
            formatted["cells"][1]["style"]["color"],
            before["cells"][1]["style"]["color"]
        );
        assert_eq!(formatted["cells"][0]["style"]["numberFormat"], "0.00");
        assert_eq!(formatted["cells"][1]["display"], "4.00");
        bridge.execute(id, r#"{"action":"undo"}"#)?;
        assert_eq!(
            g3_query(&bridge, id, query.clone())?["cells"],
            before["cells"]
        );
        bridge.execute(id, r#"{"action":"redo"}"#)?;
        assert_eq!(
            g3_query(&bridge, id, query.clone())?["cells"],
            formatted["cells"]
        );
        let current_revision = g3_query(&bridge, id, json!({"query":"info"}))?["revision"]
            .as_u64()
            .unwrap();
        bridge.execute(id, &command.to_string())?;
        assert_eq!(
            g3_query(&bridge, id, json!({"query":"info"}))?["revision"],
            current_revision
        );
        assert!(bridge.execute(id, &json!({"action":"format_cells","sheet":sheet,"start":"A1","end":"XFE1","style":{"bold":true}}).to_string()).is_err());
        assert!(bridge.execute(id, &json!({"action":"format_cells","sheet":sheet,"start":"A1","end":"C1","style":{"bold":true,"align":"invalid"}}).to_string()).is_err());
        assert_eq!(
            g3_query(&bridge, id, json!({"query":"info"}))?["revision"],
            current_revision
        );
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let xml = String::from_utf8(read_entry(&saved, sheet)?)?;
        assert!(xml.contains("<f>1+1</f><v>2</v><extLst><ext uri=\"keep\"/></extLst>"));
        assert_eq!(
            read_entry(&source, "customXml/item.bin")?,
            read_entry(&saved, "customXml/item.bin")?
        );
        let reopened = bridge.open(saved.to_str().unwrap())?;
        assert_eq!(
            g3_query(&bridge, reopened, query)?["cells"],
            formatted["cells"]
        );
        Ok(())
    }

    #[test]
    fn test_xlsx_format_missing_styles_with_prefixed_package_namespaces(
    ) -> Result<(), Box<dyn Error>> {
        use serde_json::json;
        let folder = tempdir()?;
        let base = folder.path().join("base.xlsx");
        let source = folder.path().join("no-styles.xlsx");
        let saved = folder.path().join("with-styles.xlsx");
        create_book(&base, OTHER_SHEET, OTHER_SHEET)?;
        let mut input = ZipArchive::new(File::open(&base)?)?;
        let mut output = ZipWriter::new(File::create(&source)?);
        for index in 0..input.len() {
            let entry = input.by_index(index)?;
            let name = entry.name().to_owned();
            match name.as_str() {
                "xl/styles.xml" => {}
                "[Content_Types].xml" => {
                    zip_entry(&mut output, &name, br#"<ct:Types xmlns:ct="http://schemas.openxmlformats.org/package/2006/content-types"/>"#)?;
                }
                "xl/_rels/workbook.xml.rels" => {
                    zip_entry(&mut output, &name, br#"<p:Relationships xmlns:p="http://schemas.openxmlformats.org/package/2006/relationships"><p:Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><p:Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/></p:Relationships>"#)?;
                }
                _ => {
                    output.raw_copy_file(entry)?;
                }
            }
        }
        output.finish()?;
        let bridge = super::super::bridge::OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let sheet = "xl/worksheets/sheet1.xml";
        bridge.execute(id, &json!({"action":"format_cells","sheet":sheet,"start":"A1","end":"B1","style":{"bold":true,"numberFormat":"date"}}).to_string())?;
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let rels = String::from_utf8(read_entry(&saved, "xl/_rels/workbook.xml.rels")?)?;
        let doc = Document::parse(&rels)?;
        assert!(doc
            .descendants()
            .any(|n| n.tag_name().name() == "Relationship"
                && n.tag_name().namespace()
                    == Some("http://schemas.openxmlformats.org/package/2006/relationships")
                && n.attribute("Type").is_some_and(|v| v.ends_with("/styles"))));
        let types = String::from_utf8(read_entry(&saved, "[Content_Types].xml")?)?;
        let doc = Document::parse(&types)?;
        assert!(doc.descendants().any(|n| n.tag_name().name() == "Override"
            && n.tag_name().namespace()
                == Some("http://schemas.openxmlformats.org/package/2006/content-types")
            && n.attribute("PartName") == Some("/xl/styles.xml")));
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let result = g3_query(
            &bridge,
            reopened,
            json!({"query":"computed_cells","sheet":sheet,"start":"A1","end":"B1"}),
        )?;
        assert_eq!(result["cells"][0]["style"]["bold"], true);
        assert_eq!(result["cells"][0]["style"]["numberFormat"], "yyyy-mm-dd");
        assert_eq!(result["cells"][1]["style"]["bold"], true);
        assert_eq!(
            read_entry(&base, "customXml/item.bin")?,
            read_entry(&saved, "customXml/item.bin")?
        );
        Ok(())
    }

    #[test]
    fn test_xlsx_format_preserves_xf_font_metadata_and_presets() -> Result<(), Box<dyn Error>> {
        use serde_json::json;
        let folder = tempdir()?;
        let base = folder.path().join("base.xlsx");
        let source = folder.path().join("rich-format.xlsx");
        let saved = folder.path().join("rich-saved.xlsx");
        create_book(
            &base,
            r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" s="1"><f>1+1</f><v>2</v></c><c r="B1"><v>12</v></c><c r="C1"><v>12</v></c><c r="D1"><v>12</v></c><c r="E1"><v>0.25</v></c><c r="F1"><v>61</v></c><c r="G1"><v>12</v></c></row></sheetData></worksheet>"#,
            OTHER_SHEET,
        )?;
        let mut input = ZipArchive::new(File::open(&base)?)?;
        let mut output = ZipWriter::new(File::create(&source)?);
        for index in 0..input.len() {
            let entry = input.by_index(index)?;
            if entry.name() == "xl/styles.xml" {
                zip_entry(&mut output, "xl/styles.xml", br#"<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><name val="Calibri"/></font><font><name val="Arial" custom="name-keep"/><sz val="14" custom="size-keep"/><u val="single" custom="underline-keep"/><color theme="1" indexed="2" auto="1" tint="0.2" custom="color-keep"/><scheme val="minor"/></font><extLst><ext uri="fonts-keep"/></extLst></fonts><fills count="2"><fill/><fill custom="fill-keep"><patternFill patternType="solid"><fgColor rgb="FFCC0000"/></patternFill><extLst><ext uri="fill-keep"/></extLst></fill><extLst><ext uri="fills-keep"/></extLst></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="2"><xf fontId="0" fillId="0" borderId="0" numFmtId="0"/><xf fontId="1" fillId="1" borderId="0" numFmtId="0"><protection locked="1"/><extLst><ext uri="keep"/></extLst></xf><extLst><ext uri="xfs-keep"/></extLst></cellXfs></styleSheet>"#)?;
            } else {
                output.raw_copy_file(entry)?;
            }
        }
        output.finish()?;
        let bridge = super::super::bridge::OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let sheet = "xl/worksheets/sheet1.xml";
        bridge.execute(id, &json!({"action":"format_cells","sheet":sheet,"start":"A1","end":"A1","style":{"fontFamily":"Noto Sans CJK SC","fontSizePt":16,"underline":false,"color":"#123456","fill":"#AABBCC","align":"center"}}).to_string())?;
        for (reference, preset) in [
            ("B1", "general"),
            ("C1", "number"),
            ("D1", "currency"),
            ("E1", "percent"),
            ("F1", "date"),
            ("G1", "text"),
        ] {
            bridge.execute(id, &json!({"action":"format_cells","sheet":sheet,"start":reference,"end":reference,"style":{"numberFormat":preset}}).to_string())?;
        }
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let worksheet = String::from_utf8(read_entry(&saved, sheet)?)?;
        let cells = Document::parse(&worksheet)?;
        let style_index: usize = cells
            .descendants()
            .find(|n| n.attribute("r") == Some("A1") && n.tag_name().name() == "c")
            .unwrap()
            .attribute("s")
            .unwrap()
            .parse()?;
        let xml = String::from_utf8(read_entry(&saved, "xl/styles.xml")?)?;
        let styles = Document::parse(&xml)?;
        let xfs = styles
            .descendants()
            .find(|n| {
                n.has_tag_name((
                    "http://schemas.openxmlformats.org/spreadsheetml/2006/main",
                    "cellXfs",
                ))
            })
            .unwrap();
        let xf = xfs
            .children()
            .filter(|n| n.is_element() && n.tag_name().name() == "xf")
            .nth(style_index)
            .unwrap();
        let children: Vec<_> = xf
            .children()
            .filter(|n| n.is_element())
            .map(|n| n.tag_name().name())
            .collect();
        assert_eq!(children, ["alignment", "protection", "extLst"]);
        let font_index: usize = xf.attribute("fontId").unwrap().parse()?;
        let fonts = styles
            .descendants()
            .find(|n| n.tag_name().name() == "fonts")
            .unwrap();
        let font = fonts
            .children()
            .filter(|n| n.is_element() && n.tag_name().name() == "font")
            .nth(font_index)
            .unwrap();
        let item = |name| {
            font.children()
                .find(|n| n.is_element() && n.tag_name().name() == name)
                .unwrap()
        };
        assert_eq!(item("name").attribute("custom"), Some("name-keep"));
        assert_eq!(item("sz").attribute("custom"), Some("size-keep"));
        assert_eq!(item("u").attribute("custom"), Some("underline-keep"));
        assert_eq!(item("u").attribute("val"), Some("none"));
        let color = item("color");
        assert_eq!(color.attribute("custom"), Some("color-keep"));
        assert_eq!(color.attribute("rgb"), Some("FF123456"));
        for name in ["theme", "indexed", "auto", "tint"] {
            assert_eq!(color.attribute(name), None);
        }
        assert!(!font.children().any(|n| n.is_element()
            && n.tag_name().name() == "scheme"
            && n.attribute("val") != Some("none")));
        let fill_index: usize = xf.attribute("fillId").unwrap().parse()?;
        let fills = styles
            .descendants()
            .find(|n| n.tag_name().name() == "fills")
            .unwrap();
        let fill = fills
            .children()
            .filter(|n| n.is_element() && n.tag_name().name() == "fill")
            .nth(fill_index)
            .unwrap();
        assert_eq!(fill.attribute("custom"), Some("fill-keep"));
        assert!(fill
            .descendants()
            .any(|n| n.attribute("uri") == Some("fill-keep")));
        assert!(fill
            .descendants()
            .any(|n| n.tag_name().name() == "fgColor" && n.attribute("rgb") == Some("FFAABBCC")));
        assert!(worksheet.contains("<f>1+1</f><v>2</v>"));
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let result = g3_query(
            &bridge,
            reopened,
            json!({"query":"computed_cells","sheet":sheet,"start":"B1","end":"G1"}),
        )?;
        let cells = result["cells"].as_array().unwrap();
        for (cell, expected) in
            cells
                .iter()
                .zip(["General", "0.00", "$#,##0.00", "0.00%", "yyyy-mm-dd", "@"])
        {
            assert_eq!(cell["style"]["numberFormat"], expected);
        }
        assert_eq!(cells[1]["display"], "12.00");
        assert_eq!(cells[3]["display"], "25.00%");
        assert_eq!(cells[4]["display"], "1900-03-01");
        Ok(())
    }

    #[test]
    fn test_g3_common_numeric_formats_and_alignment_clipboard() -> Result<(), Box<dyn Error>> {
        use serde_json::json;
        let folder = tempdir()?;
        let source = folder.path().join("numeric.xlsx");
        g3_style_fixture(
            &source,
            r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" s="4"><v>12.5</v></c><c r="B1" s="5"><v>-1234.5</v></c><c r="C1" s="6"><v>0.125</v></c><c r="D1" s="7"><v>1234.5</v></c><c r="E1"><v>42</v></c><c r="F1" t="b"><v>1</v></c><c r="G1" t="inlineStr"><is><t>text</t></is></c><c r="H1"><f>1/0</f></c><c r="I1" s="7"><v>-1234.5</v></c><c r="J1" s="4"><v>-12.5</v></c><c r="K1" s="6"><v>-0.125</v></c></row></sheetData></worksheet>"#,
            false,
        )?;
        let bridge = super::super::bridge::OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let sheet = "xl/worksheets/sheet1.xml";
        let result = g3_query(
            &bridge,
            id,
            json!({"query":"computed_cells","sheet":sheet,"start":"A1","end":"K1"}),
        )?;
        let cells = result["cells"].as_array().unwrap();
        let displays = [
            "12.50",
            "-1,234.50",
            "12.5%",
            "$1,234.50",
            "42",
            "TRUE",
            "text",
            "#DIV/0!",
            "-$1,234.50",
            "-12.50",
            "-12.5%",
        ];
        for (cell, expected) in cells.iter().zip(displays) {
            assert_eq!(cell["display"], expected);
        }
        assert_eq!(cells.len(), displays.len());
        assert_eq!(cells[4]["style"]["align"], "right");
        assert_eq!(cells[5]["style"]["align"], "center");
        assert_eq!(cells[6]["style"]["align"], "left");
        assert_eq!(cells[7]["style"]["align"], "center");
        let clipboard = g3_query(
            &bridge,
            id,
            json!({"query":"clipboard_range","sheet":sheet,"start":"A1","end":"K1"}),
        )?;
        assert_eq!(clipboard["text"], displays.join("\t"));
        Ok(())
    }

    #[test]
    fn test_g3_unsupported_numeric_format_preserves_code_and_raw_value(
    ) -> Result<(), Box<dyn Error>> {
        use serde_json::json;
        let folder = tempdir()?;
        let source = folder.path().join("unsupported-formats.xlsx");
        g3_style_fixture(
            &source,
            r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" s="8"><v>-12.5</v></c><c r="B1" s="9"><v>12.5</v></c><c r="C1" s="10"><v>1234</v></c></row></sheetData></worksheet>"#,
            false,
        )?;
        let bridge = super::super::bridge::OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let sheet = "xl/worksheets/sheet1.xml";
        let result = g3_query(
            &bridge,
            id,
            json!({"query":"computed_cells","sheet":sheet,"start":"A1","end":"C1"}),
        )?;
        let cells = result["cells"].as_array().unwrap();
        let expected = [
            ("0.00;[Red](0.00)", "-12.5"),
            ("0.##", "12.5"),
            ("#,##0,", "1234"),
        ];
        assert_eq!(cells.len(), expected.len());
        for (cell, (format, display)) in cells.iter().zip(expected) {
            assert_eq!(cell["style"]["numberFormat"], format);
            assert_eq!(cell["display"], display);
        }
        let clipboard = g3_query(
            &bridge,
            id,
            json!({"query":"clipboard_range","sheet":sheet,"start":"A1","end":"C1"}),
        )?;
        assert_eq!(clipboard["text"], "-12.5\t12.5\t1234");
        Ok(())
    }

    #[test]
    fn test_g3_numeric_date_format_respects_workbook_epoch() -> Result<(), Box<dyn Error>> {
        use serde_json::json;
        let folder = tempdir()?;
        for (date1904, expected) in [
            (
                false,
                vec!["1900-01-02", "1900-02-28", "1900-02-29", "1900-03-01"],
            ),
            (
                true,
                vec![
                    "1904-01-03",
                    "1904-02-29",
                    "1904-03-01",
                    "1904-03-02",
                    "1904-01-01",
                ],
            ),
        ] {
            let path = folder.path().join(format!("date-{date1904}.xlsx"));
            g3_style_fixture(
                &path,
                r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" s="3"><v>2</v></c><c r="B1" s="3"><v>59</v></c><c r="C1" s="3"><v>60</v></c><c r="D1" s="3"><v>61</v></c><c r="E1" s="3"><v>0</v></c></row></sheetData></worksheet>"#,
                date1904,
            )?;
            let bridge = super::super::bridge::OfficeBridge::default();
            let id = bridge.open(path.to_str().unwrap())?;
            let end = if date1904 { "E1" } else { "D1" };
            let result = g3_query(
                &bridge,
                id,
                json!({"query":"computed_cells","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":end}),
            )?;
            let cells = result["cells"].as_array().unwrap();
            assert_eq!(cells.len(), expected.len());
            for (cell, display) in cells.iter().zip(&expected) {
                assert_eq!(cell["style"]["numberFormat"], "yyyy-mm-dd");
                assert_eq!(cell["display"], *display);
            }
            assert_eq!(cells[0]["editText"], "2");
            let clipboard = g3_query(
                &bridge,
                id,
                json!({"query":"clipboard_range","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":end}),
            )?;
            assert_eq!(clipboard["text"], expected.join("\t"));
        }
        Ok(())
    }

    #[test]
    fn test_g3_error_and_iso_date_cells_open_and_preserve_types() -> Result<(), Box<dyn Error>> {
        use serde_json::json;
        let folder = tempdir()?;
        let source = folder.path().join("typed.xlsx");
        let saved = folder.path().join("typed-saved.xlsx");
        g3_style_fixture(
            &source,
            r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="e"><v>#DIV/0!</v></c><c r="B1" t="d"><v>2024-02-29</v></c><c r="C1"><f>A1</f></c><c r="D1"><f>SUM(A1:A1)</f></c></row></sheetData></worksheet>"#,
            false,
        )?;
        let bridge = super::super::bridge::OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let cells = g3_query(
            &bridge,
            id,
            json!({"query":"cells","sheet":"Data","start":"A1","end":"B1"}),
        )?;
        assert_eq!(
            cells["cells"][0]["value"],
            json!({"kind":"error","value":"#DIV/0!"})
        );
        assert_eq!(
            cells["cells"][1]["value"],
            json!({"kind":"date","value":"2024-02-29"})
        );
        for (reference, text) in [("A1", "#DIV/0!"), ("B1", "2024-02-29")] {
            bridge.execute(id, &json!({"action":"set_cell_input","sheet":"xl/worksheets/sheet1.xml","reference":reference,"text":text}).to_string())?;
        }
        let unchanged = g3_query(
            &bridge,
            id,
            json!({"query":"cells","sheet":"Data","start":"A1","end":"B1"}),
        )?;
        assert_eq!(unchanged["cells"], cells["cells"]);
        let result = g3_query(
            &bridge,
            id,
            json!({"query":"computed_cells","sheet":"xl/worksheets/sheet1.xml","start":"A1","end":"D1"}),
        )?;
        assert_eq!(result["cells"][0]["display"], "#DIV/0!");
        assert_eq!(result["cells"][0]["error"]["code"], "#DIV/0!");
        assert_eq!(result["cells"][1]["display"], "2024-02-29");
        for cell in [&result["cells"][2], &result["cells"][3]] {
            assert_eq!(cell["display"], "#DIV/0!");
            assert_eq!(cell["error"]["code"], "#DIV/0!");
        }
        bridge.execute(id, &json!({"action":"set_cell","sheet":"Data","reference":"E1","value":{"kind":"number","value":3}}).to_string())?;
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let after = g3_query(
            &bridge,
            reopened,
            json!({"query":"cells","sheet":"Data","start":"A1","end":"B1"}),
        )?;
        assert_eq!(after["cells"], cells["cells"]);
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
    fn test_bulk_clear_save_reopen_and_restore_preserves_cell_markup() -> Result<(), Box<dyn Error>>
    {
        const SHEET: &str = r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" s="2"><v>7</v></c></row><row r="20"><c r="Z20" cm="2"><v>9</v><extLst><ext uri="urn:test"><opaque>keep</opaque></ext></extLst></c></row></sheetData></worksheet>"#;
        let folder = tempdir()?;
        let source = folder.path().join("source.xlsx");
        let cleared = folder.path().join("cleared.xlsx");
        let restored = folder.path().join("restored.xlsx");
        create_book(&source, SHEET, OTHER_SHEET)?;
        let mut book = Spreadsheet::open(&source)?;
        let part = "xl/worksheets/sheet1.xml";
        let values = book.clear_values(part, "A1", "Z20")?;
        let change = book.apply_cells(part, values)?;
        book.save_to(&cleared)?;

        let reopened = Spreadsheet::open(&cleared)?;
        let sheet = reopened.sheet("Data").unwrap();
        let cells: Vec<_> = sheet.cells().collect();
        assert_eq!(cells.len(), 1);
        assert_eq!(cells[0].0.to_string(), "A1");
        assert_eq!(cells[0].1.value(), &CellValue::Blank);
        assert_eq!(cells[0].1.style_index(), Some(2));
        let xml = String::from_utf8(read_entry(&cleared, part)?)?;
        assert!(xml.contains("cm=\"2\""));
        assert!(xml.contains("<opaque>keep</opaque>"));

        book.restore_cells(part, &change, false)?;
        book.save_to(&restored)?;
        let reopened = Spreadsheet::open(&restored)?;
        let sheet = reopened.sheet("Data").unwrap();
        assert_eq!(sheet.cell("A1")?.value(), &CellValue::Number(7.0));
        assert_eq!(sheet.cell("A1")?.style_index(), Some(2));
        assert_eq!(sheet.cell("Z20")?.value(), &CellValue::Number(9.0));
        let xml = String::from_utf8(read_entry(&restored, part)?)?;
        assert!(xml.contains("cm=\"2\""));
        assert!(xml.contains("<opaque>keep</opaque>"));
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
