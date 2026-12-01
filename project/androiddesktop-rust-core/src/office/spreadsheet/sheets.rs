use super::*;
use std::collections::BTreeSet;

const WORKBOOK: &str = "xl/workbook.xml";
const RELS: &str = "xl/_rels/workbook.xml.rels";
const TYPES: &str = "[Content_Types].xml";
const MAIN_NS: &str = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
const CHART_NS: &str = "http://schemas.openxmlformats.org/drawingml/2006/chart";

struct PartChange {
    path: String,
    before: Option<String>,
    after: Option<String>,
}
struct FormulaChange {
    address: CellAddress,
    before: String,
    after: String,
}
struct TextDelta {
    start: usize,
    before: String,
    after: String,
}
impl TextDelta {
    fn between(before: &str, after: &str) -> Self {
        let mut start = before
            .bytes()
            .zip(after.bytes())
            .take_while(|(a, b)| a == b)
            .count();
        while !before.is_char_boundary(start) || !after.is_char_boundary(start) {
            start -= 1;
        }
        let mut suffix = before.as_bytes()[start..]
            .iter()
            .rev()
            .zip(after.as_bytes()[start..].iter().rev())
            .take_while(|(a, b)| a == b)
            .count();
        while !before.is_char_boundary(before.len() - suffix)
            || !after.is_char_boundary(after.len() - suffix)
        {
            suffix -= 1;
        }
        Self {
            start,
            before: before[start..before.len() - suffix].into(),
            after: after[start..after.len() - suffix].into(),
        }
    }
    fn restore(&self, target: &mut String, forward: bool) {
        let (old, new) = if forward {
            (&self.before, &self.after)
        } else {
            (&self.after, &self.before)
        };
        target.replace_range(self.start..self.start + old.len(), new);
    }
    fn heap_bytes(&self) -> usize {
        self.before.capacity() + self.after.capacity()
    }
}
struct SheetChange {
    part: String,
    xml: TextDelta,
    before_modified: bool,
    formulas: Vec<FormulaChange>,
}
enum StructureChange {
    Add {
        index: usize,
        sheet: Worksheet,
    },
    Rename {
        part: String,
        before: String,
        after: String,
        sheets: Vec<SheetChange>,
    },
}
pub(in crate::office) struct SheetDelta {
    change: StructureChange,
    parts: Vec<PartChange>,
}

impl SheetDelta {
    pub(in crate::office) fn heap_bytes(&self) -> usize {
        let parts: usize = self
            .parts
            .iter()
            .map(|p| {
                p.path.capacity()
                    + p.before.as_ref().map_or(0, String::capacity)
                    + p.after.as_ref().map_or(0, String::capacity)
            })
            .sum();
        let sheets = match &self.change {
            StructureChange::Add { sheet, .. } => sheet.original_xml.capacity(),
            StructureChange::Rename { sheets, .. } => sheets
                .iter()
                .map(|s| {
                    s.xml.heap_bytes()
                        + s.formulas
                            .iter()
                            .map(|f| f.before.capacity() + f.after.capacity())
                            .sum::<usize>()
                })
                .sum(),
        };
        parts + sheets
    }
    pub(in crate::office) fn added_part(&self) -> Option<&str> {
        match &self.change {
            StructureChange::Add { sheet, .. } => Some(&sheet.part_name),
            _ => None,
        }
    }
    pub(in crate::office) fn restore(
        &self,
        book: &mut Spreadsheet,
        forward: bool,
    ) -> SpreadsheetResult<()> {
        for p in &self.parts {
            let value = if forward { &p.after } else { &p.before };
            if let Some(value) = value {
                book.part_edits.insert(p.path.clone(), value.clone());
            } else {
                book.part_edits.remove(&p.path);
            }
        }
        match &self.change {
            StructureChange::Add { index, sheet } => {
                if forward {
                    book.sheets.insert(*index, sheet.clone())
                } else {
                    book.sheets.remove(*index);
                }
            }
            StructureChange::Rename {
                part,
                before,
                after,
                sheets,
            } => {
                let index = book.part_index(part)?;
                book.sheets[index].name = if forward {
                    after.clone()
                } else {
                    before.clone()
                };
                for change in sheets {
                    let index = book.part_index(&change.part)?;
                    let sheet = &mut book.sheets[index];
                    change.xml.restore(&mut sheet.original_xml, forward);
                    sheet.modified = if forward {
                        true
                    } else {
                        change.before_modified
                    };
                    for item in &change.formulas {
                        if let Some(cell) = sheet.cells.get_mut(&item.address) {
                            cell.value = CellValue::Formula(if forward {
                                item.after.clone()
                            } else {
                                item.before.clone()
                            });
                        }
                    }
                }
            }
        }
        Ok(())
    }
}

fn source_part(book: &Spreadsheet, path: &str) -> SpreadsheetResult<String> {
    if let Some(value) = book.part_edits.get(path) {
        return Ok(value.clone());
    }
    let mut zip = ZipArchive::new(Cursor::new(book.package.as_ref()))?;
    read_required_part(&mut zip, path)
}
fn part_change(book: &Spreadsheet, path: &str, value: String) -> PartChange {
    PartChange {
        path: path.into(),
        before: book.part_edits.get(path).cloned(),
        after: Some(value),
    }
}
fn invalid(message: &str) -> SpreadsheetError {
    SpreadsheetError::InvalidPackage(message.into())
}
fn escape_formula(value: &str) -> String {
    escape_xml(value).replace("&apos;", "'")
}
fn valid_name(book: &Spreadsheet, name: &str, exclude: Option<&str>) -> SpreadsheetResult<()> {
    if name.is_empty()
        || name.encode_utf16().count() > 31
        || name.starts_with('\'')
        || name.ends_with('\'')
        || name
            .chars()
            .any(|c| c < ' ' || matches!(c, ':' | '\\' | '/' | '?' | '*' | '[' | ']'))
    {
        return Err(SpreadsheetError::InvalidSheetName(name.into()));
    }
    if book.sheets.iter().any(|s| {
        Some(s.part_name.as_str()) != exclude && s.name.to_lowercase() == name.to_lowercase()
    }) {
        return Err(invalid("工作表名称已存在"));
    }
    Ok(())
}
fn qname(xml: &str, node: Node<'_, '_>, child: &str) -> String {
    let raw = &xml[node.range().start + 1..];
    let name: String = raw
        .chars()
        .take_while(|c| !c.is_whitespace() && *c != '/' && *c != '>')
        .collect();
    name.rsplit_once(':').map_or_else(
        || child.to_owned(),
        |(prefix, _)| format!("{prefix}:{child}"),
    )
}
fn open_end(xml: &str, node: Node<'_, '_>) -> usize {
    let mut quote = None;
    for (i, b) in xml.as_bytes()[node.range().start..]
        .iter()
        .copied()
        .enumerate()
    {
        match (quote, b) {
            (None, b'\'' | b'"') => quote = Some(b),
            (Some(q), v) if q == v => quote = None,
            (None, b'>') => return node.range().start + i,
            _ => {}
        }
    }
    unreachable!()
}
fn insert_child(xml: &str, node: Node<'_, '_>, child: &str) -> String {
    let end = open_end(xml, node);
    let mut result = xml.to_owned();
    if xml.as_bytes()[end - 1] == b'/' {
        let name = qname(xml, node, node.tag_name().name());
        result.replace_range(end - 1..end + 1, &format!(">{child}</{name}>"));
    } else {
        let pos = node.range().start + xml[node.range()].rfind("</").unwrap();
        result.insert_str(pos, child);
    }
    result
}
fn set_attr(xml: &str, node: Node<'_, '_>, name: &str, value: &str) -> String {
    let mut result = xml.to_owned();
    let text = format!("{name}=\"{}\"", escape_xml(value));
    if let Some(attr) = node
        .attributes()
        .find(|a| a.namespace().is_none() && a.name() == name)
    {
        result.replace_range(attr.range(), &text);
    } else {
        let end = open_end(xml, node);
        let pos = end - usize::from(xml.as_bytes()[end - 1] == b'/');
        result.insert_str(pos, &format!(" {text}"));
    }
    result
}

impl Spreadsheet {
    pub(in crate::office) fn add_sheet(
        &mut self,
        name: &str,
    ) -> SpreadsheetResult<(String, SheetDelta)> {
        valid_name(self, name, None)?;
        let workbook = source_part(self, WORKBOOK)?;
        let rels = source_part(self, RELS)?;
        let types = source_part(self, TYPES)?;
        let wb = Document::parse(&workbook)?;
        let root = wb.root_element();
        let sheets = element(root, "sheets").ok_or_else(|| invalid("工作簿缺少 sheets"))?;
        let ids: BTreeSet<u32> = sheets
            .children()
            .filter_map(|n| n.attribute("sheetId")?.parse().ok())
            .collect();
        let sheet_id = (1..=u32::MAX)
            .find(|n| !ids.contains(n))
            .ok_or_else(|| invalid("没有可用工作表编号"))?;
        let rel_doc = Document::parse(&rels)?;
        let rel_root = rel_doc.root_element();
        let rel_ids: BTreeSet<_> = rel_root
            .children()
            .filter_map(|n| n.attribute("Id"))
            .collect();
        let rel_id = (1..)
            .map(|n| format!("rId{n}"))
            .find(|s| !rel_ids.contains(s.as_str()))
            .unwrap();
        let type_doc = Document::parse(&types)?;
        let type_root = type_doc.root_element();
        let mut reserved: BTreeSet<String> = type_root
            .children()
            .filter_map(|n| n.attribute("PartName"))
            .map(|s| s.trim_start_matches('/').to_owned())
            .collect();
        for node in rel_root
            .children()
            .filter(|n| n.is_element() && n.attribute("TargetMode") != Some("External"))
        {
            if let Some(target) = node.attribute("Target") {
                if let Ok(path) = resolve_part(WORKBOOK, target) {
                    reserved.insert(path);
                }
            }
        }
        let mut zip = ZipArchive::new(Cursor::new(self.package.as_ref()))?;
        let part = (1..)
            .map(|n| format!("xl/worksheets/sheet{n}.xml"))
            .find(|p| {
                !reserved.contains(p)
                    && zip.by_name(p).is_err()
                    && !self.sheets.iter().any(|s| &s.part_name == p)
                    && !self.part_edits.contains_key(p)
            })
            .unwrap();
        let sheet_tag = qname(&workbook, sheets, "sheet");
        let entry=format!("<{sheet_tag} xmlns:sheetRel=\"{RELATIONSHIP_NS}\" name=\"{}\" sheetId=\"{sheet_id}\" sheetRel:id=\"{rel_id}\"/>",escape_xml(name));
        let new_workbook = insert_child(&workbook, sheets, &entry);
        let rel_tag = qname(&rels, rel_root, "Relationship");
        let target = part.strip_prefix("xl/").unwrap();
        let new_rels = insert_child(
            &rels,
            rel_root,
            &format!(
                "<{rel_tag} Id=\"{rel_id}\" Type=\"{RELATIONSHIP_NS}/worksheet\" Target=\"{}\"/>",
                escape_xml(target)
            ),
        );
        let type_tag = qname(&types, type_root, "Override");
        let new_types=insert_child(&types,type_root,&format!("<{type_tag} PartName=\"/{part}\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"));
        let sheet = Worksheet {
            name: name.into(),
            part_name: part.clone(),
            cells: BTreeMap::new(),
            original_xml: XLSX_BLANK_SHEET.into(),
            dimensions: dimensions::Dimensions::parse(
                XLSX_BLANK_SHEET,
                self.styles_xml.as_deref(),
            )?,
            updated_cells: BTreeSet::new(),
            modified: true,
        };
        let delta = SheetDelta {
            change: StructureChange::Add {
                index: self.sheets.len(),
                sheet,
            },
            parts: vec![
                part_change(self, WORKBOOK, new_workbook),
                part_change(self, RELS, new_rels),
                part_change(self, TYPES, new_types),
            ],
        };
        delta.restore(self, true)?;
        Ok((part, delta))
    }
}

fn element<'a, 'b>(parent: Node<'a, 'b>, name: &str) -> Option<Node<'a, 'b>> {
    parent.children().find(|n| {
        n.is_element()
            && n.tag_name().namespace() == parent.tag_name().namespace()
            && n.tag_name().name() == name
    })
}

fn rewrite_qualifier(value: &str, old: &str, new: &str) -> Option<String> {
    if value.contains('[') || value.contains(']') {
        return None;
    }
    let mut parts: Vec<String> = value.split(':').map(str::to_owned).collect();
    if parts.len() > 2 {
        return None;
    }
    let mut changed = false;
    for part in &mut parts {
        if part.to_lowercase() == old.to_lowercase() {
            *part = new.to_owned();
            changed = true;
        }
    }
    changed.then(|| format!("'{}'", parts.join(":").replace("'", "''")))
}
fn is_word(c: char) -> bool {
    c.is_alphanumeric() || matches!(c, '_' | '.' | '\\' | ':' | '[' | ']')
}
fn sheet_component(formula: &str, mut i: usize) -> Option<(String, usize)> {
    if i >= formula.len() {
        return None;
    }
    if formula[i..].starts_with('\'') {
        i += 1;
        let mut value = String::new();
        while i < formula.len() {
            let c = formula[i..].chars().next()?;
            i += c.len_utf8();
            if c == '\'' {
                if formula[i..].starts_with('\'') {
                    value.push('\'');
                    i += 1;
                } else {
                    return Some((value, i));
                }
            } else {
                value.push(c);
            }
        }
        None
    } else {
        let start = i;
        while i < formula.len() {
            let c = formula[i..].chars().next()?;
            if !is_word(c) || c == ':' {
                break;
            }
            i += c.len_utf8();
        }
        (i > start).then(|| (formula[start..i].to_owned(), i))
    }
}
fn qualifier(formula: &str, start: usize, old: &str, new: &str) -> Option<(usize, Option<String>)> {
    let (first, mut end) = sheet_component(formula, start)?;
    let mut value = first;
    if formula[end..].starts_with(':') {
        let (second, next) = sheet_component(formula, end + 1)?;
        value.push(':');
        value.push_str(&second);
        end = next;
    }
    let mut look = end;
    while look < formula.len() {
        let c = formula[look..].chars().next()?;
        if !c.is_whitespace() {
            break;
        }
        look += c.len_utf8();
    }
    formula[look..]
        .starts_with('!')
        .then(|| (end, rewrite_qualifier(&value, old, new)))
}
fn rewrite_formula(formula: &str, old: &str, new: &str) -> String {
    let mut out = String::with_capacity(formula.len());
    let mut i = 0;
    while i < formula.len() {
        let ch = formula[i..].chars().next().unwrap();
        if ch == '"' {
            let start = i;
            i += 1;
            while i < formula.len() {
                let c = formula[i..].chars().next().unwrap();
                i += c.len_utf8();
                if c == '"' {
                    if formula[i..].starts_with('"') {
                        i += 1;
                    } else {
                        break;
                    }
                }
            }
            out.push_str(&formula[start..i]);
            continue;
        }
        if (ch == '\'' || is_word(ch)) && ch != ':' {
            if let Some((end, changed)) = qualifier(formula, i, old, new) {
                if let Some(value) = changed {
                    out.push_str(&value);
                } else {
                    out.push_str(&formula[i..end]);
                }
                i = end;
                continue;
            }
        }
        if ch == '\'' {
            let start = i;
            i += 1;
            let mut value = String::new();
            let mut closed = false;
            while i < formula.len() {
                let c = formula[i..].chars().next().unwrap();
                i += c.len_utf8();
                if c == '\'' {
                    if formula[i..].starts_with('\'') {
                        value.push('\'');
                        i += 1;
                    } else {
                        closed = true;
                        break;
                    }
                } else {
                    value.push(c);
                }
            }
            let end = i;
            let mut look = i;
            while look < formula.len() && formula[look..].chars().next().unwrap().is_whitespace() {
                look += formula[look..].chars().next().unwrap().len_utf8();
            }
            if closed && formula[look..].starts_with('!') {
                if let Some(rewritten) = rewrite_qualifier(&value, old, new) {
                    out.push_str(&rewritten);
                } else {
                    out.push_str(&formula[start..end]);
                }
            } else {
                out.push_str(&formula[start..end]);
            }
            continue;
        }
        if is_word(ch) {
            let start = i;
            i += ch.len_utf8();
            while i < formula.len() {
                let c = formula[i..].chars().next().unwrap();
                if !is_word(c) {
                    break;
                }
                i += c.len_utf8();
            }
            let mut look = i;
            while look < formula.len() && formula[look..].chars().next().unwrap().is_whitespace() {
                look += formula[look..].chars().next().unwrap().len_utf8();
            }
            if formula[look..].starts_with('!') {
                if let Some(rewritten) = rewrite_qualifier(&formula[start..i], old, new) {
                    out.push_str(&rewritten);
                } else {
                    out.push_str(&formula[start..i]);
                }
            } else {
                out.push_str(&formula[start..i]);
            }
            continue;
        }
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

fn rewrite_part(xml: &str, old: &str, new: &str, workbook: bool) -> SpreadsheetResult<String> {
    let doc = Document::parse(xml)?;
    let mut edits: Vec<(std::ops::Range<usize>, String)> = Vec::new();
    for node in doc.descendants().filter(Node::is_element) {
        let ns = node.tag_name().namespace().unwrap_or("");
        let name = node.tag_name().name();
        let formula = (ns == MAIN_NS
            && matches!(
                name,
                "f" | "formula"
                    | "formula1"
                    | "formula2"
                    | "definedName"
                    | "calculatedColumnFormula"
                    | "totalsRowFormula"
            ))
            || (ns == CHART_NS && name == "f")
            || (ns.starts_with("http://schemas.microsoft.com/office/")
                && matches!(name, "f" | "formula" | "formula1" | "formula2"));
        if formula {
            let texts: Vec<_> = node.children().filter(Node::is_text).collect();
            let value = texts.iter().filter_map(Node::text).collect::<String>();
            let changed = rewrite_formula(&value, old, new);
            if changed != value {
                if texts.len() != 1 {
                    return Err(invalid("无法安全更新分段公式"));
                }
                edits.push((texts[0].range(), escape_formula(&changed)));
            }
        }
        if ns == MAIN_NS && name == "hyperlink" {
            if let Some(attr) = node
                .attributes()
                .find(|a| a.namespace().is_none() && a.name() == "location")
            {
                let changed = rewrite_formula(attr.value(), old, new);
                if changed != attr.value() {
                    edits.push((
                        attr.range(),
                        format!("location=\"{}\"", escape_formula(&changed)),
                    ));
                }
            }
        }
        if ns == MAIN_NS
            && name == "worksheetSource"
            && node.attribute((RELATIONSHIP_NS, "id")).is_none()
        {
            if let Some(attr) = node
                .attributes()
                .find(|a| a.namespace().is_none() && a.name() == "sheet")
            {
                if attr.value().to_lowercase() == old.to_lowercase() {
                    edits.push((attr.range(), format!("sheet=\"{}\"", escape_xml(new))));
                }
            }
        }
        if workbook
            && ns == MAIN_NS
            && name == "sheet"
            && node.parent().is_some_and(|p| {
                p.is_element()
                    && p.tag_name().namespace() == Some(MAIN_NS)
                    && p.tag_name().name() == "sheets"
            })
            && node.attribute("name") == Some(old)
        {
            if let Some(attr) = node
                .attributes()
                .find(|a| a.namespace().is_none() && a.name() == "name")
            {
                edits.push((attr.range(), format!("name=\"{}\"", escape_xml(new))));
            }
        }
    }
    edits.sort_by_key(|item| std::cmp::Reverse(item.0.start));
    let mut result = xml.to_owned();
    for (range, value) in edits {
        result.replace_range(range, &value);
    }
    Document::parse(&result)?;
    Ok(result)
}
fn mark_recalculate(xml: &str) -> SpreadsheetResult<String> {
    let doc = Document::parse(xml)?;
    let root = doc.root_element();
    if let Some(calc) = element(root, "calcPr") {
        let result = set_attr(xml, calc, "fullCalcOnLoad", "1");
        let doc = Document::parse(&result)?;
        let calc = element(doc.root_element(), "calcPr").unwrap();
        return Ok(set_attr(&result, calc, "forceFullCalc", "1"));
    }
    let tag = qname(xml, root, "calcPr");
    let entry = format!("<{tag} fullCalcOnLoad=\"1\" forceFullCalc=\"1\"/>");
    let after = [
        "oleSize",
        "customWorkbookViews",
        "pivotCaches",
        "smartTagPr",
        "smartTagTypes",
        "webPublishing",
        "fileRecoveryPr",
        "webPublishObjects",
        "extLst",
    ];
    if let Some(next) = root.children().find(|n| {
        n.is_element()
            && n.tag_name().namespace() == root.tag_name().namespace()
            && after.contains(&n.tag_name().name())
    }) {
        let mut result = xml.to_owned();
        result.insert_str(next.range().start, &entry);
        Ok(result)
    } else {
        Ok(insert_child(xml, root, &entry))
    }
}

impl Spreadsheet {
    pub(in crate::office) fn rename_sheet(
        &mut self,
        part: &str,
        name: &str,
    ) -> SpreadsheetResult<Option<SheetDelta>> {
        let index = self.part_index(part)?;
        valid_name(self, name, Some(part))?;
        let old = self.sheets[index].name.clone();
        if old == name {
            return Ok(None);
        }
        let workbook = source_part(self, WORKBOOK)?;
        let mut changed_workbook = rewrite_part(&workbook, &old, name, true)?;
        let mut sheet_changes = Vec::new();
        let mut formula_changed = rewrite_part(&workbook, &old, name, false)? != workbook;
        for sheet in &self.sheets {
            let after_xml = rewrite_part(&sheet.original_xml, &old, name, false)?;
            let formulas: Vec<_> = sheet
                .cells
                .iter()
                .filter_map(|(address, cell)| {
                    if let CellValue::Formula(before) = &cell.value {
                        let after = rewrite_formula(before, &old, name);
                        (after != *before).then(|| FormulaChange {
                            address: *address,
                            before: before.clone(),
                            after,
                        })
                    } else {
                        None
                    }
                })
                .collect();
            if after_xml != sheet.original_xml || !formulas.is_empty() {
                formula_changed = true;
                sheet_changes.push(SheetChange {
                    part: sheet.part_name.clone(),
                    xml: TextDelta::between(&sheet.original_xml, &after_xml),
                    before_modified: sheet.modified,
                    formulas,
                });
            }
        }
        let mut parts = Vec::new();
        let mut zip = ZipArchive::new(Cursor::new(self.package.as_ref()))?;
        for i in 0..zip.len() {
            let mut entry = zip.by_index(i)?;
            let path = entry.name().to_owned();
            if !(path.starts_with("xl/charts/")
                || path.starts_with("xl/tables/")
                || path.starts_with("xl/pivotCache/"))
                || !path.ends_with(".xml")
            {
                continue;
            }
            let xml = if let Some(value) = self.part_edits.get(&path) {
                value.clone()
            } else {
                let mut value = String::new();
                entry.read_to_string(&mut value)?;
                value
            };
            let changed = rewrite_part(&xml, &old, name, false)?;
            if changed != xml {
                formula_changed = true;
                parts.push(part_change(self, &path, changed));
            }
        }
        if changed_workbook != workbook || formula_changed {
            if formula_changed {
                changed_workbook = mark_recalculate(&changed_workbook)?;
            }
            parts.push(part_change(self, WORKBOOK, changed_workbook));
        }
        let delta = SheetDelta {
            change: StructureChange::Rename {
                part: part.into(),
                before: old,
                after: name.into(),
                sheets: sheet_changes,
            },
            parts,
        };
        delta.restore(self, true)?;
        Ok(Some(delta))
    }
}

#[cfg(test)]
mod tests {
    use super::super::*;
    use super::RELS;
    use crate::office::bridge::OfficeBridge;
    use serde_json::{json, Value};
    use std::error::Error;
    use std::fs::File;
    use tempfile::tempdir;

    const DATA: &str = "xl/worksheets/sheet1.xml";

    fn query(bridge: &OfficeBridge, id: i64, request: Value) -> Result<Value, Box<dyn Error>> {
        Ok(serde_json::from_str(
            &bridge.query(id, &request.to_string())?,
        )?)
    }
    fn execute(bridge: &OfficeBridge, id: i64, request: Value) -> Result<Value, Box<dyn Error>> {
        Ok(serde_json::from_str(
            &bridge.execute(id, &request.to_string())?,
        )?)
    }

    #[test]
    fn test_formula_rename_3d_second_endpoint_and_literals() {
        let input = r#"SUM('Data:Other'!A1,'Data':'Other'!A1,Data:Other!A1,INDIRECT("Other!A1"),'[ext.xlsx]Other'!A1)"#;
        let value = super::rewrite_formula(input, "Other", "后表");
        assert_eq!(value.matches("'Data:后表'!A1").count(), 3);
        assert!(value.contains("INDIRECT(\"Other!A1\")"));
        assert!(value.contains("'[ext.xlsx]Other'!A1"));
        assert_eq!(
            super::rewrite_formula("'O''Brien'!A1+\"O'Brien!A1\"", "O'Brien", "新名称"),
            "'新名称'!A1+\"O'Brien!A1\""
        );
    }

    #[test]
    fn test_sheet_add_undo_redo_and_real_zip_roundtrip() -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("add.xlsx");
        let saved = folder.path().join("add-saved.xlsx");
        super::super::tests::create_book(
            &source,
            super::super::tests::OTHER_SHEET,
            super::super::tests::OTHER_SHEET,
        )?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        execute(
            &bridge,
            id,
            json!({"action":"format_cells","sheet":DATA,"start":"A1","end":"A1","style":{"bold":true}}),
        )?;
        let before = query(&bridge, id, json!({"query":"info"}))?;
        let add = execute(
            &bridge,
            id,
            json!({"action":"add_sheet","name":"预算 2026"}),
        )?;
        assert_eq!(add["revision"], before["revision"].as_u64().unwrap() + 1);
        let part = add["activeSheetId"].as_str().unwrap().to_owned();
        assert_ne!(part, DATA);
        assert_eq!(add["sheets"].as_array().unwrap().len(), 3);
        assert!(add["sheets"]
            .as_array()
            .unwrap()
            .iter()
            .any(|s| s["id"] == part && s["name"] == "预算 2026"));
        let undo = execute(&bridge, id, json!({"action":"undo"}))?;
        assert_eq!(undo["sheets"].as_array().unwrap().len(), 2);
        let redo = execute(&bridge, id, json!({"action":"redo"}))?;
        assert_eq!(redo["activeSheetId"], part);
        assert_eq!(redo["sheets"].as_array().unwrap().len(), 3);
        execute(
            &bridge,
            id,
            json!({"action":"set_cell_input","sheet":part,"reference":"A1","text":"42"}),
        )?;
        execute(
            &bridge,
            id,
            json!({"action":"set_sheet_dimensions","sheet":part,"rows":[{"start":1,"end":1,"heightPt":30}]}),
        )?;
        let current = query(&bridge, id, json!({"query":"info"}))?["revision"]
            .as_u64()
            .unwrap();
        assert!(bridge
            .execute(id, &json!({"action":"add_sheet","name":"DATA"}).to_string())
            .is_err());
        assert!(bridge
            .execute(
                id,
                &json!({"action":"add_sheet","name":"bad/name"}).to_string()
            )
            .is_err());
        assert_eq!(
            query(&bridge, id, json!({"query":"info"}))?["revision"],
            current
        );
        execute(&bridge, id, json!({"action":"save_to","path":saved}))?;
        assert_eq!(
            super::super::tests::read_entry(&source, "customXml/item.bin")?,
            super::super::tests::read_entry(&saved, "customXml/item.bin")?
        );
        let sheet = String::from_utf8(super::super::tests::read_entry(&saved, &part)?)?;
        Document::parse(&sheet)?;
        let workbook =
            String::from_utf8(super::super::tests::read_entry(&saved, "xl/workbook.xml")?)?;
        assert!(workbook.contains("预算 2026"));
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let sheets = query(&bridge, reopened, json!({"query":"sheets"}))?;
        assert!(sheets["sheets"]
            .as_array()
            .unwrap()
            .iter()
            .any(|s| s["id"] == part && s["name"] == "预算 2026"));
        let values = query(
            &bridge,
            reopened,
            json!({"query":"computed_cells","sheet":part,"start":"A1","end":"A1"}),
        )?;
        assert_eq!(values["cells"][0]["display"], "42");
        let original = query(
            &bridge,
            reopened,
            json!({"query":"computed_cells","sheet":DATA,"start":"A1","end":"A1"}),
        )?;
        assert_eq!(original["cells"][0]["style"]["bold"], true);
        let dimensions = query(
            &bridge,
            reopened,
            json!({"query":"sheet_dimensions","sheet":part}),
        )?;
        assert_eq!(dimensions["rows"][0]["heightPt"].as_f64(), Some(30.0));
        Ok(())
    }

    #[test]
    fn test_sheet_add_and_new_styles_share_package_relationships() -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let base = folder.path().join("base.xlsx");
        let source = folder.path().join("unstyled.xlsx");
        let saved = folder.path().join("saved.xlsx");
        super::super::tests::create_book(
            &base,
            super::super::tests::OTHER_SHEET,
            super::super::tests::OTHER_SHEET,
        )?;
        let mut input = ZipArchive::new(File::open(&base)?)?;
        let mut output = ZipWriter::new(File::create(&source)?);
        for index in 0..input.len() {
            let mut entry = input.by_index(index)?;
            let name = entry.name().to_owned();
            if name == "xl/styles.xml" {
                continue;
            }
            if name == RELS {
                let mut xml = String::new();
                entry.read_to_string(&mut xml)?;
                let xml = xml
                    .lines()
                    .filter(|line| !line.contains("relationships/styles"))
                    .collect::<Vec<_>>()
                    .join("\n");
                output.start_file(&name, SimpleFileOptions::default())?;
                output.write_all(xml.as_bytes())?;
            } else {
                output.raw_copy_file(entry)?;
            }
        }
        output.finish()?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        execute(
            &bridge,
            id,
            json!({"action":"format_cells","sheet":DATA,"start":"A1","end":"A1","style":{"bold":true}}),
        )?;
        let added = execute(&bridge, id, json!({"action":"add_sheet","name":"新表"}))?;
        let part = added["activeSheetId"].as_str().unwrap();
        execute(&bridge, id, json!({"action":"save_to","path":saved}))?;
        let rels = String::from_utf8(super::super::tests::read_entry(&saved, RELS)?)?;
        let doc = Document::parse(&rels)?;
        let relations: Vec<_> = doc
            .descendants()
            .filter(|n| n.is_element() && n.tag_name().name() == "Relationship")
            .collect();
        assert_eq!(
            relations
                .iter()
                .filter(|n| n.attribute("Type").is_some_and(|v| v.ends_with("/styles")))
                .count(),
            1
        );
        let ids: BTreeSet<_> = relations.iter().filter_map(|n| n.attribute("Id")).collect();
        assert_eq!(ids.len(), relations.len());
        assert!(relations
            .iter()
            .any(|n| n.attribute("Target") == Some(part.strip_prefix("xl/").unwrap())));
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let value = query(
            &bridge,
            reopened,
            json!({"query":"computed_cells","sheet":DATA,"start":"A1","end":"A1"}),
        )?;
        assert_eq!(value["cells"][0]["style"]["bold"], true);
        assert!(
            query(&bridge, reopened, json!({"query":"sheets"}))?["sheets"]
                .as_array()
                .unwrap()
                .iter()
                .any(|s| s["id"] == part)
        );
        Ok(())
    }

    #[test]
    fn test_sheet_rename_rewrites_internal_references_without_touching_literals(
    ) -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let base = folder.path().join("base.xlsx");
        let source = folder.path().join("rename.xlsx");
        let saved = folder.path().join("rename-saved.xlsx");
        let sheet = r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1"><v>3</v></c><c r="B1"><f t="shared" si="2" ref="B1:B1">SUM('Data'!A1,'Data:Other'!A1,'Data':'Other'!A1,Data:'Other'!A1,UNKNOWN(Data!B1),INDIRECT("Data!A1"),'[outside.xlsx]Data'!A1)</f><v>99</v><extLst><ext uri="keep"/></extLst></c></row></sheetData><conditionalFormatting sqref="A1"><cfRule type="expression" priority="1"><formula>Data!$A$1&gt;0</formula></cfRule></conditionalFormatting><dataValidations count="1"><dataValidation type="custom" sqref="A1"><formula1>'Data'!A1</formula1></dataValidation></dataValidations><hyperlinks><hyperlink ref="A1" location="'Data'!A1"/></hyperlinks></worksheet>"#;
        super::super::tests::create_book(&base, sheet, super::super::tests::OTHER_SHEET)?;
        let mut input = ZipArchive::new(File::open(&base)?)?;
        let mut output = ZipWriter::new(File::create(&source)?);
        for index in 0..input.len() {
            let mut entry = input.by_index(index)?;
            let name = entry.name().to_owned();
            if name == "xl/workbook.xml" {
                let mut xml = String::new();
                entry.read_to_string(&mut xml)?;
                let xml=xml.replace("</sheets>","</sheets><definedNames><definedName name=\"test_name\">'Data'!$A$1</definedName></definedNames>");
                output.start_file(&name, SimpleFileOptions::default())?;
                output.write_all(xml.as_bytes())?;
            } else {
                output.raw_copy_file(entry)?;
            }
        }
        output.start_file("xl/charts/chart1.xml", SimpleFileOptions::default())?;
        output.write_all(br#"<c:chartSpace xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart"><c:chart><c:f>Data!$A$1:$A$2</c:f></c:chart></c:chartSpace>"#)?;
        output.start_file("xl/tables/table1.xml", SimpleFileOptions::default())?;
        output.write_all(br#"<table xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><tableColumns count="1"><tableColumn id="1" name="A"><calculatedColumnFormula>Data!A1</calculatedColumnFormula></tableColumn></tableColumns></table>"#)?;
        output.start_file(
            "xl/pivotCache/pivotCacheDefinition1.xml",
            SimpleFileOptions::default(),
        )?;
        output.write_all(br#"<pivotCacheDefinition xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><cacheSource><worksheetSource ref="A1" sheet="Data"/></cacheSource></pivotCacheDefinition>"#)?;
        output.finish()?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        execute(
            &bridge,
            id,
            json!({"action":"format_cells","sheet":DATA,"start":"A1","end":"A1","style":{"bold":true}}),
        )?;
        execute(
            &bridge,
            id,
            json!({"action":"set_sheet_dimensions","sheet":DATA,"rows":[{"start":2,"end":2,"heightPt":30}]}),
        )?;
        let before = query(&bridge, id, json!({"query":"info"}))?["revision"]
            .as_u64()
            .unwrap();
        let renamed = execute(
            &bridge,
            id,
            json!({"action":"rename_sheet","sheet":DATA,"name":"销售'2026"}),
        )?;
        assert_eq!(renamed["revision"], before + 1);
        assert!(renamed.get("activeSheetId").is_none());
        assert!(renamed["sheets"]
            .as_array()
            .unwrap()
            .iter()
            .any(|s| s["id"] == DATA && s["name"] == "销售'2026"));
        let undo = execute(&bridge, id, json!({"action":"undo"}))?;
        assert!(undo["sheets"]
            .as_array()
            .unwrap()
            .iter()
            .any(|s| s["id"] == DATA && s["name"] == "Data"));
        execute(&bridge, id, json!({"action":"redo"}))?;
        execute(&bridge, id, json!({"action":"save_to","path":saved}))?;
        let xml = String::from_utf8(super::super::tests::read_entry(&saved, DATA)?)?;
        let doc = Document::parse(&xml)?;
        let f = doc
            .descendants()
            .find(|n| n.is_element() && n.tag_name().name() == "f")
            .unwrap();
        assert_eq!(f.attribute("t"), Some("shared"));
        assert_eq!(f.attribute("si"), Some("2"));
        let formula = f.text().unwrap();
        assert!(formula.contains("'销售''2026'!A1"));
        assert!(formula.contains("'销售''2026:Other'!A1"));
        assert_eq!(formula.matches("'销售''2026:Other'!A1").count(), 3);
        assert!(formula.contains("UNKNOWN('销售''2026'!B1)"));
        assert!(formula.contains("INDIRECT(\"Data!A1\")"));
        assert!(formula.contains("'[outside.xlsx]Data'!A1"));
        assert!(xml.contains("<v>99</v><extLst><ext uri=\"keep\"/></extLst>"));
        let workbook =
            String::from_utf8(super::super::tests::read_entry(&saved, "xl/workbook.xml")?)?;
        assert!(workbook.contains("'销售''2026'!$A$1"));
        let chart = String::from_utf8(super::super::tests::read_entry(
            &saved,
            "xl/charts/chart1.xml",
        )?)?;
        assert!(chart.contains("'销售''2026'!$A$1:$A$2"));
        let table = String::from_utf8(super::super::tests::read_entry(
            &saved,
            "xl/tables/table1.xml",
        )?)?;
        assert!(table.contains("'销售''2026'!A1"));
        let pivot = String::from_utf8(super::super::tests::read_entry(
            &saved,
            "xl/pivotCache/pivotCacheDefinition1.xml",
        )?)?;
        let pivot_doc = Document::parse(&pivot)?;
        assert_eq!(
            pivot_doc
                .descendants()
                .find(|n| n.is_element() && n.tag_name().name() == "worksheetSource")
                .unwrap()
                .attribute("sheet"),
            Some("销售'2026")
        );
        assert!(xml.contains("'销售''2026'!$A$1"));
        assert!(xml.contains("location=\"'销售''2026'!A1\""));
        assert_eq!(
            super::super::tests::read_entry(&source, "customXml/item.bin")?,
            super::super::tests::read_entry(&saved, "customXml/item.bin")?
        );
        let reopened = bridge.open(saved.to_str().unwrap())?;
        assert!(
            query(&bridge, reopened, json!({"query":"sheets"}))?["sheets"]
                .as_array()
                .unwrap()
                .iter()
                .any(|s| s["id"] == DATA && s["name"] == "销售'2026")
        );
        Ok(())
    }
}
