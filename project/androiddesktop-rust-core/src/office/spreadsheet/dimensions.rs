use super::*;
use serde::{Deserialize, Deserializer};
use serde_json::{json, Value};
use std::ops::Bound::{Excluded, Unbounded};

impl Spreadsheet {
    pub(in crate::office) fn set_dimensions(
        &mut self,
        part: &str,
        rows: &[DimensionPatch],
        columns: &[DimensionPatch],
    ) -> SpreadsheetResult<Option<DimensionDelta>> {
        let index = self.part_index(part)?;
        let delta = self.sheets[index].dimensions.update(rows, columns)?;
        if delta.is_some() {
            self.sheets[index].modified = true;
        }
        Ok(delta)
    }

    pub(in crate::office) fn restore_dimensions(
        &mut self,
        part: &str,
        delta: &DimensionDelta,
        forward: bool,
    ) -> SpreadsheetResult<()> {
        let index = self.part_index(part)?;
        delta.restore(&mut self.sheets[index].dimensions, forward);
        self.sheets[index].modified = true;
        Ok(())
    }

    pub(in crate::office) fn dimensions_json(
        &self,
        part: &str,
        revision: u64,
    ) -> SpreadsheetResult<Value> {
        Ok(self.sheets[self.part_index(part)?]
            .dimensions
            .json(part, revision))
    }
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub(in crate::office) struct IndexRange {
    start: u32,
    end: u32,
}
#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
pub(in crate::office) struct Cursor {
    row: u32,
    column: u32,
}
#[derive(Debug, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(in crate::office) enum Axis {
    Row,
    Column,
}

fn validate_ranges(ranges: &[IndexRange], max: u32) -> SpreadsheetResult<u64> {
    let mut total = 0u64;
    let mut previous = 0;
    for range in ranges {
        if range.start == 0 || range.start > range.end || range.end > max || range.start <= previous
        {
            return Err(SpreadsheetError::InvalidPackage(
                "invalid dimension ranges".into(),
            ));
        }
        previous = range.end;
        total += u64::from(range.end - range.start + 1);
    }
    Ok(total)
}
fn contains(ranges: &[IndexRange], index: u32) -> bool {
    let pos = ranges.partition_point(|r| r.start <= index);
    pos > 0 && ranges[pos - 1].end >= index
}

pub(in crate::office) fn viewport<'a>(
    book: &'a Spreadsheet,
    part: &str,
    rows: &[IndexRange],
    columns: &[IndexRange],
) -> SpreadsheetResult<Vec<ComputedCell<'a>>> {
    let row_count = validate_ranges(rows, MAX_ROW)?;
    let column_count = validate_ranges(columns, MAX_COLUMN)?;
    if row_count * column_count > MAX_RANGE_CELLS {
        return Err(SpreadsheetError::RangeTooLarge);
    }
    let index = book.part_index(part)?;
    let sheet = &book.sheets[index];
    let mut evaluator = Evaluator {
        book,
        cache: HashMap::new(),
        active: Vec::new(),
    };
    let mut out = Vec::new();
    for range in rows {
        let first = CellAddress {
            row: range.start,
            column: 1,
        };
        let last = CellAddress {
            row: range.end,
            column: MAX_COLUMN,
        };
        for (&address, cell) in sheet.cells.range(first..=last) {
            if contains(columns, address.column) {
                let value = evaluator.evaluate_key(CellKey {
                    sheet: index,
                    address,
                });
                out.push((address, cell, value));
            }
        }
    }
    Ok(out)
}
type ContentPage<'a> = (Vec<ComputedCell<'a>>, Option<(u32, u32)>);

pub(in crate::office) fn content<'a>(
    book: &'a Spreadsheet,
    part: &str,
    axis: &Axis,
    start: u32,
    end: u32,
    after: Option<&Cursor>,
    limit: usize,
) -> SpreadsheetResult<ContentPage<'a>> {
    let max = match axis {
        Axis::Row => MAX_ROW,
        Axis::Column => MAX_COLUMN,
    };
    if start == 0 || start > end || end > max || limit == 0 || limit > 512 {
        return Err(SpreadsheetError::InvalidPackage(
            "invalid content range".into(),
        ));
    }
    let index = book.part_index(part)?;
    let sheet = &book.sheets[index];
    let first = if let Some(c) = after {
        CellAddress::new(c.row, c.column)?
    } else {
        CellAddress { row: 1, column: 1 }
    };
    let mut matches = sheet
        .cells
        .range((
            if after.is_some() {
                Excluded(first)
            } else {
                std::ops::Bound::Included(first)
            },
            Unbounded,
        ))
        .filter(|(a, _)| {
            let n = match axis {
                Axis::Row => a.row,
                Axis::Column => a.column,
            };
            n >= start && n <= end
        })
        .take(limit + 1);
    let mut evaluator = Evaluator {
        book,
        cache: HashMap::new(),
        active: Vec::new(),
    };
    let mut out = Vec::new();
    for (&address, cell) in matches.by_ref().take(limit) {
        let value = evaluator.evaluate_key(CellKey {
            sheet: index,
            address,
        });
        out.push((address, cell, value));
    }
    let next = if matches.next().is_some() {
        out.last().map(|(a, _, _)| (a.row, a.column))
    } else {
        None
    };
    Ok((out, next))
}

#[derive(Debug, Clone, PartialEq)]
struct Segment {
    start: u32,
    end: u32,
    size: Option<f64>,
    hidden: Option<bool>,
    custom: bool,
    // Original column XML preserves style, outline, extensions and unknown attributes.
    template: Option<String>,
}

#[derive(Debug, Clone, PartialEq)]
pub(super) struct Dimensions {
    row_height: f64,
    column_width: Option<f64>,
    base_column_width: u32,
    row_hidden: bool,
    rows: Vec<Segment>,
    columns: Vec<Segment>,
    font_family: String,
    font_size_pt: f64,
    font_bold: bool,
    font_italic: bool,
    changed: bool,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub(in crate::office) struct DimensionPatch {
    pub start: u32,
    pub end: u32,
    #[serde(default, rename = "heightPt", deserialize_with = "double_option")]
    height_pt: Option<Option<f64>>,
    #[serde(default, deserialize_with = "double_option")]
    width: Option<Option<f64>>,
    #[serde(default)]
    hidden: Option<bool>,
}

fn double_option<'de, D: Deserializer<'de>>(d: D) -> Result<Option<Option<f64>>, D::Error> {
    Ok(Some(Option::<f64>::deserialize(d)?))
}

fn element<'a, 'b>(parent: Node<'a, 'b>, name: &str) -> Option<Node<'a, 'b>> {
    parent.children().find(|n| {
        n.is_element()
            && n.tag_name().namespace() == parent.tag_name().namespace()
            && n.tag_name().name() == name
    })
}
fn number(node: Node<'_, '_>, name: &str) -> Option<f64> {
    unqualified_attribute(node, name).and_then(|s| s.parse().ok())
}
fn boolean(node: Node<'_, '_>, name: &str) -> Option<bool> {
    unqualified_attribute(node, name).and_then(|s| match s {
        "1" | "true" => Some(true),
        "0" | "false" => Some(false),
        _ => None,
    })
}

impl Dimensions {
    pub(super) fn parse(xml: &str, style_xml: Option<&str>) -> SpreadsheetResult<Self> {
        let doc = Document::parse(xml)?;
        let root = doc.root_element();
        let format = element(root, "sheetFormatPr");
        let mut result = Self {
            row_height: format
                .and_then(|n| number(n, "defaultRowHeight"))
                .unwrap_or(15.0),
            column_width: format.and_then(|n| number(n, "defaultColWidth")),
            base_column_width: format
                .and_then(|n| unqualified_attribute(n, "baseColWidth"))
                .and_then(|s| s.parse().ok())
                .unwrap_or(8),
            row_hidden: format
                .and_then(|n| boolean(n, "zeroHeight"))
                .unwrap_or(false),
            rows: Vec::new(),
            columns: Vec::new(),
            font_family: "Calibri".into(),
            font_size_pt: 11.0,
            font_bold: false,
            font_italic: false,
            changed: false,
        };
        if let Some(xml) = style_xml {
            let style = Document::parse(xml)?;
            let root = style.root_element();
            let normal = element(root, "cellStyles").and_then(|n| {
                n.children()
                    .find(|n| n.is_element() && n.attribute("builtinId") == Some("0"))
            });
            let xf_id = normal
                .and_then(|n| n.attribute("xfId"))
                .and_then(|s| s.parse::<usize>().ok())
                .unwrap_or(0);
            let font_id = element(root, "cellStyleXfs")
                .and_then(|n| {
                    n.children()
                        .filter(|n| n.is_element() && n.tag_name().name() == "xf")
                        .nth(xf_id)
                })
                .and_then(|n| n.attribute("fontId"))
                .and_then(|s| s.parse::<usize>().ok())
                .unwrap_or(0);
            if let Some(font) = element(root, "fonts").and_then(|n| {
                n.children()
                    .filter(|n| n.is_element() && n.tag_name().name() == "font")
                    .nth(font_id)
            }) {
                if let Some(name) = element(font, "name").and_then(|n| n.attribute("val")) {
                    result.font_family = name.to_owned();
                }
                if let Some(size) = element(font, "sz").and_then(|n| number(n, "val")) {
                    result.font_size_pt = size;
                }
                let enabled = |name| {
                    element(font, name)
                        .is_some_and(|n| !matches!(n.attribute("val"), Some("0" | "false" | "off")))
                };
                result.font_bold = enabled("b");
                result.font_italic = enabled("i");
            }
        }
        if let Some(data) = element(root, "sheetData") {
            for row in data.children().filter(|n| {
                n.is_element()
                    && n.tag_name().namespace() == data.tag_name().namespace()
                    && n.tag_name().name() == "row"
            }) {
                let Some(index) = unqualified_attribute(row, "r")
                    .and_then(|s| s.parse::<u32>().ok())
                    .or_else(|| {
                        worksheet_row_cells(row, "sheet")
                            .next()
                            .and_then(Result::ok)
                            .map(|(address, _)| address.row())
                    })
                else {
                    continue;
                };
                let size = number(row, "ht");
                let hidden = boolean(row, "hidden");
                let custom = boolean(row, "customHeight").unwrap_or(false);
                if size.is_some() || hidden.is_some() || custom {
                    result.rows.push(Segment {
                        start: index,
                        end: index,
                        size,
                        hidden,
                        custom,
                        template: None,
                    });
                }
            }
        }
        if let Some(cols) = element(root, "cols") {
            for col in cols.children().filter(|n| {
                n.is_element()
                    && n.tag_name().namespace() == cols.tag_name().namespace()
                    && n.tag_name().name() == "col"
            }) {
                let Some(start) =
                    unqualified_attribute(col, "min").and_then(|s| s.parse::<u32>().ok())
                else {
                    continue;
                };
                let Some(end) =
                    unqualified_attribute(col, "max").and_then(|s| s.parse::<u32>().ok())
                else {
                    continue;
                };
                let incoming = Segment {
                    start,
                    end,
                    size: number(col, "width"),
                    hidden: boolean(col, "hidden"),
                    custom: boolean(col, "customWidth").unwrap_or(false),
                    template: Some(preserve_child_namespaces(xml, col, root)),
                };
                overlay_column(&mut result.columns, incoming, col, xml, root)?;
            }
        }
        result.rows.sort_by_key(|s| s.start);
        Ok(result)
    }

    pub(super) fn json(&self, sheet: &str, revision: u64) -> Value {
        let rows: Vec<_> = self.rows.iter().map(|s| json!({"start":s.start,"end":s.end,"heightPt":s.size,"hidden":s.hidden.unwrap_or(self.row_hidden),"customHeight":s.custom})).collect();
        let columns: Vec<_> = self.columns.iter().map(|s| json!({"start":s.start,"end":s.end,"width":s.size,"hidden":s.hidden.unwrap_or(false),"customWidth":s.custom})).collect();
        json!({"revision":revision,"sheet":sheet,"rowCount":MAX_ROW,"columnCount":MAX_COLUMN,
            "defaults":{"rowHeightPt":self.row_height,"columnWidth":self.column_width,"baseColumnWidth":self.base_column_width,"rowHidden":self.row_hidden},
            "normalFont":{"fontFamily":self.font_family,"fontSizePt":self.font_size_pt,"bold":self.font_bold,"italic":self.font_italic},"rows":rows,"columns":columns})
    }

    pub(super) fn update(
        &mut self,
        rows: &[DimensionPatch],
        columns: &[DimensionPatch],
    ) -> SpreadsheetResult<Option<DimensionDelta>> {
        if rows.is_empty() && columns.is_empty() {
            return Err(SpreadsheetError::InvalidPackage(
                "empty dimensions patch".into(),
            ));
        }
        for (patches, max, row) in [(rows, MAX_ROW, true), (columns, MAX_COLUMN, false)] {
            for p in patches {
                let value = if row { p.height_pt } else { p.width };
                if p.start == 0
                    || p.start > p.end
                    || p.end > max
                    || (row && p.width.is_some())
                    || (!row && p.height_pt.is_some())
                    || (value.is_none() && p.hidden.is_none())
                    || value.flatten().is_some_and(|v| {
                        !v.is_finite() || v <= 0.0 || v > if row { 409.5 } else { 255.0 }
                    })
                {
                    return Err(SpreadsheetError::InvalidPackage(
                        "invalid dimensions patch".into(),
                    ));
                }
            }
        }
        let before = self.clone();
        for p in rows {
            self.apply(p, true);
        }
        for p in columns {
            self.apply(p, false);
        }
        if *self == before {
            return Ok(None);
        }
        self.changed = true;
        Ok(Some(DimensionDelta::between(&before, self)))
    }

    fn apply(&mut self, p: &DimensionPatch, row: bool) {
        let max = if row { MAX_ROW } else { MAX_COLUMN };
        let value = if row { p.height_pt } else { p.width };
        let segments = if row {
            &mut self.rows
        } else {
            &mut self.columns
        };
        let whole = p.start == 1 && p.end == max;
        if whole {
            if let Some(v) = value {
                if row {
                    self.row_height = v.unwrap_or(15.0);
                } else {
                    self.column_width = v;
                }
                for s in segments.iter_mut() {
                    s.size = None;
                    s.custom = false;
                }
            }
            if let Some(v) = p.hidden {
                if row {
                    self.row_hidden = v;
                    for s in segments.iter_mut() {
                        s.hidden = None;
                    }
                }
            }
            segments.retain(|s| {
                s.size.is_some() || s.hidden.is_some() || s.custom || s.template.is_some()
            });
            if row || p.hidden.is_none() {
                return;
            }
        }
        let value = if whole { None } else { value };
        let default_hidden = if row { self.row_hidden } else { false };
        let mut out = Vec::new();
        let mut cursor = p.start;
        for original in segments.drain(..) {
            if original.end < p.start || original.start > p.end {
                out.push(original);
                continue;
            }
            if original.start < p.start {
                let mut left = original.clone();
                left.end = p.start - 1;
                out.push(left);
            }
            let start = original.start.max(p.start);
            let end = original.end.min(p.end);
            if cursor < start {
                let mut gap = Segment {
                    start: cursor,
                    end: start - 1,
                    size: None,
                    hidden: None,
                    custom: false,
                    template: None,
                };
                update_segment(&mut gap, value, p.hidden, default_hidden);
                out.push(gap);
            }
            let mut middle = original.clone();
            middle.start = start;
            middle.end = end;
            update_segment(&mut middle, value, p.hidden, default_hidden);
            out.push(middle);
            cursor = end + 1;
            if original.end > p.end {
                let mut right = original;
                right.start = p.end + 1;
                out.push(right);
            }
        }
        if cursor <= p.end {
            let mut gap = Segment {
                start: cursor,
                end: p.end,
                size: None,
                hidden: None,
                custom: false,
                template: None,
            };
            update_segment(&mut gap, value, p.hidden, default_hidden);
            out.push(gap);
        }
        out.retain(|s| s.size.is_some() || s.hidden.is_some() || s.custom || s.template.is_some());
        out.sort_by_key(|s| s.start);
        let mut merged: Vec<Segment> = Vec::new();
        for s in out {
            if let Some(last) = merged.last_mut() {
                if last.end + 1 == s.start
                    && last.size == s.size
                    && last.hidden == s.hidden
                    && last.custom == s.custom
                    && last.template == s.template
                {
                    last.end = s.end;
                    continue;
                }
            }
            merged.push(s);
        }
        *segments = merged;
    }
}

fn update_segment(
    s: &mut Segment,
    value: Option<Option<f64>>,
    hidden: Option<bool>,
    default_hidden: bool,
) {
    if let Some(value) = value {
        s.size = value;
        s.custom = value.is_some();
    }
    if let Some(value) = hidden {
        if s.hidden.unwrap_or(default_hidden) != value {
            s.hidden = Some(value);
        }
    }
}

struct SegmentDelta {
    index: usize,
    before: Vec<Segment>,
    after: Vec<Segment>,
}
impl SegmentDelta {
    fn between(before: &[Segment], after: &[Segment]) -> Self {
        let prefix = before.iter().zip(after).take_while(|(a, b)| a == b).count();
        let suffix = before[prefix..]
            .iter()
            .rev()
            .zip(after[prefix..].iter().rev())
            .take_while(|(a, b)| a == b)
            .count();
        Self {
            index: prefix,
            before: before[prefix..before.len() - suffix].to_vec(),
            after: after[prefix..after.len() - suffix].to_vec(),
        }
    }
    fn restore(&self, target: &mut Vec<Segment>, forward: bool) {
        let (old, new) = if forward {
            (&self.before, &self.after)
        } else {
            (&self.after, &self.before)
        };
        target.splice(self.index..self.index + old.len(), new.iter().cloned());
    }
    fn heap_bytes(&self) -> usize {
        self.before
            .iter()
            .chain(&self.after)
            .map(|s| {
                std::mem::size_of::<Segment>() + s.template.as_ref().map_or(0, String::capacity)
            })
            .sum()
    }
}

#[derive(Clone, Copy)]
struct Defaults {
    row_height: f64,
    column_width: Option<f64>,
    row_hidden: bool,
    changed: bool,
}
impl Defaults {
    fn from(d: &Dimensions) -> Self {
        Self {
            row_height: d.row_height,
            column_width: d.column_width,
            row_hidden: d.row_hidden,
            changed: d.changed,
        }
    }
    fn restore(self, d: &mut Dimensions) {
        d.row_height = self.row_height;
        d.column_width = self.column_width;
        d.row_hidden = self.row_hidden;
        d.changed = self.changed;
    }
}
pub(in crate::office) struct DimensionDelta {
    before: Defaults,
    after: Defaults,
    rows: SegmentDelta,
    columns: SegmentDelta,
}
impl DimensionDelta {
    fn between(before: &Dimensions, after: &Dimensions) -> Self {
        Self {
            before: Defaults::from(before),
            after: Defaults::from(after),
            rows: SegmentDelta::between(&before.rows, &after.rows),
            columns: SegmentDelta::between(&before.columns, &after.columns),
        }
    }
    pub(super) fn restore(&self, target: &mut Dimensions, forward: bool) {
        (if forward { self.after } else { self.before }).restore(target);
        self.rows.restore(&mut target.rows, forward);
        self.columns.restore(&mut target.columns, forward);
    }
    pub(in crate::office) fn heap_bytes(&self) -> usize {
        self.rows.heap_bytes() + self.columns.heap_bytes()
    }
}

fn qname(xml: &str, node: Node<'_, '_>, child: &str) -> String {
    let local = &xml[node.range().start + 1..];
    let name: String = local
        .chars()
        .take_while(|c| !c.is_whitespace() && *c != '>' && *c != '/')
        .collect();
    name.rsplit_once(':').map_or_else(
        || child.to_owned(),
        |(prefix, _)| format!("{prefix}:{child}"),
    )
}
fn wrapped_template(xml: &str, root: Node<'_, '_>, template: &str) -> String {
    let opening = &xml[root.range().start..=open_end(xml, root)];
    let name = qname(xml, root, root.tag_name().name());
    format!("{opening}{template}</{name}>")
}
fn local_namespace_declarations(xml: &str, node: Node<'_, '_>) -> BTreeSet<String> {
    let start = node.range().start + 1;
    let end = open_end(xml, node);
    let bytes = xml.as_bytes();
    let mut i = start;
    while i < end && !bytes[i].is_ascii_whitespace() && bytes[i] != b'/' {
        i += 1;
    }
    let mut result = BTreeSet::new();
    while i < end {
        while i < end && (bytes[i].is_ascii_whitespace() || bytes[i] == b'/') {
            i += 1;
        }
        let begin = i;
        while i < end && !bytes[i].is_ascii_whitespace() && bytes[i] != b'=' && bytes[i] != b'/' {
            i += 1;
        }
        if begin == i {
            break;
        }
        let name = &xml[begin..i];
        if name == "xmlns" {
            result.insert(String::new());
        } else if let Some(prefix) = name.strip_prefix("xmlns:") {
            result.insert(prefix.to_owned());
        }
        while i < end && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= end || bytes[i] != b'=' {
            break;
        }
        i += 1;
        while i < end && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= end {
            break;
        }
        let quote = bytes[i];
        i += 1;
        while i < end && bytes[i] != quote {
            i += 1;
        }
        if i < end {
            i += 1;
        }
    }
    result
}
fn preserve_child_namespaces(xml: &str, child: Node<'_, '_>, target: Node<'_, '_>) -> String {
    let declared = local_namespace_declarations(xml, child);
    let mut additions = String::new();
    for namespace in child.namespaces() {
        let prefix = namespace.name();
        let key = prefix.unwrap_or("");
        if key == "xml"
            || declared.contains(key)
            || target.lookup_namespace_uri(prefix) == Some(namespace.uri())
        {
            continue;
        }
        if let Some(prefix) = prefix {
            additions.push_str(&format!(
                " xmlns:{prefix}=\"{}\"",
                escape_xml(namespace.uri())
            ));
        } else {
            additions.push_str(&format!(" xmlns=\"{}\"", escape_xml(namespace.uri())));
        }
    }
    let start = child.range().start;
    let end = open_end(xml, child);
    let empty = xml.as_bytes()[end - 1] == b'/';
    let mut result = xml[child.range()].to_owned();
    result.insert_str(end - start - usize::from(empty), &additions);
    result
}
fn overlay_template(
    xml: &str,
    root: Node<'_, '_>,
    base: &str,
    incoming: Node<'_, '_>,
) -> SpreadsheetResult<String> {
    let wrapper = wrapped_template(xml, root, base);
    let doc = Document::parse(&wrapper)?;
    let target = doc
        .root_element()
        .children()
        .find(|n| n.is_element())
        .ok_or_else(|| SpreadsheetError::InvalidPackage("missing column template".into()))?;
    let start = target.range().start;
    let end = open_end(&wrapper, target);
    let empty = wrapper.as_bytes()[end - 1] == b'/';
    let mut edits = Vec::new();
    let mut additions = String::new();
    let mut prefixes: HashMap<(String, String), String> = HashMap::new();
    for attr in incoming
        .attributes()
        .filter(|a| !(a.namespace().is_none() && matches!(a.name(), "min" | "max")))
    {
        let raw = &xml[attr.range()];
        let mut text = raw.to_owned();
        let name = raw.split('=').next().unwrap().trim();
        if let (Some((prefix, _)), Some(uri)) = (name.split_once(':'), attr.namespace()) {
            if target.lookup_namespace_uri(Some(prefix)) != Some(uri) {
                let key = (prefix.to_owned(), uri.to_owned());
                let mapped = if let Some(value) = prefixes.get(&key) {
                    value.clone()
                } else {
                    let mut candidate = prefix.to_owned();
                    if target.lookup_namespace_uri(Some(&candidate)).is_some()
                        || prefixes.values().any(|v| v == &candidate)
                    {
                        let mut i = 1;
                        loop {
                            candidate = format!("codexcol{i}");
                            if target.lookup_namespace_uri(Some(&candidate)).is_none()
                                && !prefixes.values().any(|v| v == &candidate)
                            {
                                break;
                            }
                            i += 1;
                        }
                    }
                    additions.push_str(&format!(" xmlns:{candidate}=\"{}\"", escape_xml(uri)));
                    prefixes.insert(key, candidate.clone());
                    candidate
                };
                if mapped != prefix {
                    text = format!("{mapped}:{}", &raw[prefix.len() + 1..]);
                }
            }
        }
        if let Some(old) = target
            .attributes()
            .find(|a| a.namespace() == attr.namespace() && a.name() == attr.name())
        {
            edits.push((old.range(), text));
        } else {
            additions.push(' ');
            additions.push_str(&text);
        }
    }
    if !additions.is_empty() {
        let pos = end - usize::from(empty);
        edits.push((pos..pos, additions));
    }
    let old_children: Vec<_> = target
        .children()
        .filter(|n| n.is_element())
        .map(|n| wrapper[n.range()].to_owned())
        .collect();
    let new_children: String = incoming
        .children()
        .filter(|n| n.is_element())
        .filter(|n| !old_children.iter().any(|old| old == &xml[n.range()]))
        .map(|n| preserve_child_namespaces(xml, n, target))
        .collect();
    if !new_children.is_empty() {
        if empty {
            let name = qname(&wrapper, target, target.tag_name().name());
            edits.push((end - 1..end + 1, format!(">{new_children}</{name}>")));
        } else {
            let pos = start + wrapper[target.range()].rfind("</").unwrap();
            edits.push((pos..pos, new_children));
        }
    }
    edits.sort_by(|a, b| b.0.start.cmp(&a.0.start).then(b.0.end.cmp(&a.0.end)));
    let mut result = wrapper[target.range()].to_owned();
    for (range, text) in edits {
        result.replace_range(range.start - start..range.end - start, &text);
    }
    Ok(result)
}
fn overlay_column(
    segments: &mut Vec<Segment>,
    incoming: Segment,
    node: Node<'_, '_>,
    xml: &str,
    root: Node<'_, '_>,
) -> SpreadsheetResult<()> {
    let mut out = Vec::new();
    let mut cursor = incoming.start;
    for old in segments.drain(..) {
        if old.end < incoming.start || old.start > incoming.end {
            out.push(old);
            continue;
        }
        if old.start < incoming.start {
            let mut left = old.clone();
            left.end = incoming.start - 1;
            out.push(left);
        }
        let start = old.start.max(incoming.start);
        let end = old.end.min(incoming.end);
        if cursor < start {
            let mut gap = incoming.clone();
            gap.start = cursor;
            gap.end = start - 1;
            out.push(gap);
        }
        let mut middle = old.clone();
        middle.start = start;
        middle.end = end;
        if unqualified_attribute(node, "width").is_some() {
            middle.size = incoming.size;
        }
        if unqualified_attribute(node, "hidden").is_some() {
            middle.hidden = incoming.hidden;
        }
        if unqualified_attribute(node, "customWidth").is_some() {
            middle.custom = incoming.custom;
        }
        middle.template = Some(overlay_template(
            xml,
            root,
            old.template.as_deref().unwrap(),
            node,
        )?);
        out.push(middle);
        cursor = end + 1;
        if old.end > incoming.end {
            let mut right = old;
            right.start = incoming.end + 1;
            out.push(right);
        }
    }
    if cursor <= incoming.end {
        let mut gap = incoming;
        gap.start = cursor;
        out.push(gap);
    }
    out.sort_by_key(|s| s.start);
    *segments = out;
    Ok(())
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
fn patch_element(xml: &str, node: Node<'_, '_>, attrs: &[(&str, Option<String>)]) -> String {
    let start = node.range().start;
    let end = open_end(xml, node);
    let empty = xml.as_bytes()[end - 1] == b'/';
    let mut edits = Vec::new();
    let mut additions = String::new();
    for (key, value) in attrs {
        let found = node
            .attributes()
            .find(|a| a.namespace().is_none() && a.name() == *key);
        if let Some(attr) = found {
            let text = value
                .as_ref()
                .map(|v| format!("{key}=\"{}\"", escape_xml(v)))
                .unwrap_or_default();
            edits.push((attr.range(), text));
        } else if let Some(value) = value {
            additions.push_str(&format!(" {key}=\"{}\"", escape_xml(value)));
        }
    }
    if !additions.is_empty() {
        let pos = end - usize::from(empty);
        edits.push((pos..pos, additions));
    }
    edits.sort_by_key(|item| std::cmp::Reverse(item.0.start));
    let mut result = xml[node.range()].to_owned();
    for (range, text) in edits {
        result.replace_range(range.start - start..range.end - start, &text);
    }
    result
}
fn size_attrs(segment: Option<&Segment>, row: bool) -> Vec<(&'static str, Option<String>)> {
    let size = segment.and_then(|s| s.size).map(|v| v.to_string());
    let hidden = segment
        .and_then(|s| s.hidden)
        .map(|v| if v { "1" } else { "0" }.to_owned());
    let custom = segment.filter(|s| s.custom).map(|_| "1".to_owned());
    if row {
        vec![("ht", size), ("customHeight", custom), ("hidden", hidden)]
    } else {
        vec![("width", size), ("customWidth", custom), ("hidden", hidden)]
    }
}
fn at(segments: &[Segment], index: u32) -> Option<&Segment> {
    let pos = segments.partition_point(|s| s.start <= index);
    pos.checked_sub(1)
        .and_then(|p| segments.get(p))
        .filter(|s| index <= s.end)
}

pub(super) fn render(xml: &str, dimensions: &Dimensions) -> SpreadsheetResult<String> {
    if !dimensions.changed {
        return Ok(xml.to_owned());
    }
    let original = Dimensions::parse(xml, None)?;
    let doc = Document::parse(xml)?;
    let root = doc.root_element();
    let data = element(root, "sheetData")
        .ok_or_else(|| SpreadsheetError::InvalidPackage("missing sheetData".into()))?;
    let mut edits: Vec<(std::ops::Range<usize>, String)> = Vec::new();
    let attrs = [
        ("defaultRowHeight", Some(dimensions.row_height.to_string())),
        (
            "defaultColWidth",
            dimensions.column_width.map(|v| v.to_string()),
        ),
        (
            "baseColWidth",
            Some(dimensions.base_column_width.to_string()),
        ),
        (
            "zeroHeight",
            Some(if dimensions.row_hidden { "1" } else { "0" }.to_owned()),
        ),
    ];
    if let Some(format) = element(root, "sheetFormatPr") {
        edits.push((format.range(), patch_element(xml, format, &attrs)));
    } else {
        let name = qname(xml, root, "sheetFormatPr");
        let mut tag = format!("<{name}");
        for (key, value) in attrs {
            if let Some(value) = value {
                tag.push_str(&format!(" {key}=\"{value}\""));
            }
        }
        tag.push_str("/>");
        let position = element(root, "cols")
            .map(|n| n.range().start)
            .unwrap_or(data.range().start);
        edits.push((position..position, tag));
    }
    let cols = element(root, "cols");
    if original.columns != dimensions.columns {
        let existing_cols: Vec<_> = cols
            .into_iter()
            .flat_map(|n| n.children())
            .filter(|n| {
                n.is_element()
                    && n.tag_name().name() == "col"
                    && n.tag_name().namespace() == root.tag_name().namespace()
            })
            .collect();
        let mut rendered_cols = String::new();
        for segment in &dimensions.columns {
            let mut attrs = size_attrs(Some(segment), false);
            attrs.push(("min", Some(segment.start.to_string())));
            attrs.push(("max", Some(segment.end.to_string())));
            if let Some(template) = segment.template.as_ref() {
                let wrapper = wrapped_template(xml, root, template);
                let doc = Document::parse(&wrapper)?;
                let node = doc
                    .root_element()
                    .children()
                    .find(|n| n.is_element())
                    .ok_or_else(|| {
                        SpreadsheetError::InvalidPackage("missing column template".into())
                    })?;
                rendered_cols.push_str(&patch_element(&wrapper, node, &attrs));
            } else {
                let name = qname(xml, cols.unwrap_or(root), "col");
                let mut tag = format!("<{name}");
                for (key, value) in attrs {
                    if let Some(value) = value {
                        tag.push_str(&format!(" {key}=\"{}\"", escape_xml(&value)));
                    }
                }
                tag.push_str("/>");
                rendered_cols.push_str(&tag);
            }
        }
        if let Some(cols) = cols {
            let mut body = String::new();
            let mut cursor = open_end(xml, cols) + 1;
            let closing = cols.range().start
                + xml[cols.range()]
                    .rfind("</")
                    .unwrap_or(cols.range().len() - 2);
            for (i, col) in existing_cols.iter().enumerate() {
                body.push_str(&xml[cursor..col.range().start]);
                if i == 0 {
                    body.push_str(&rendered_cols);
                }
                cursor = col.range().end;
            }
            if existing_cols.is_empty() {
                body.push_str(&rendered_cols);
            }
            if cursor <= closing {
                body.push_str(&xml[cursor..closing]);
            }
            let name = qname(xml, cols, "cols");
            let end = open_end(xml, cols);
            let empty = xml.as_bytes()[end - 1] == b'/';
            let opening = &xml[cols.range().start..end - usize::from(empty)];
            edits.push((cols.range(), format!("{opening}>{body}</{name}>")));
        } else if !rendered_cols.is_empty() {
            let name = qname(xml, root, "cols");
            let pos = data.range().start;
            let entry = format!("<{name}>{rendered_cols}</{name}>");
            if let Some((_, text)) = edits
                .iter_mut()
                .find(|(range, _)| range.start == pos && range.end == pos)
            {
                text.push_str(&entry);
            } else {
                edits.push((pos..pos, entry));
            }
        }
    }
    let mut row_nodes = BTreeMap::new();
    for row in data.children().filter(|n| {
        n.is_element()
            && n.tag_name().namespace() == data.tag_name().namespace()
            && n.tag_name().name() == "row"
    }) {
        let index = unqualified_attribute(row, "r")
            .and_then(|s| s.parse::<u32>().ok())
            .or_else(|| {
                worksheet_row_cells(row, "sheet")
                    .next()
                    .and_then(Result::ok)
                    .map(|(a, _)| a.row())
            });
        if let Some(index) = index {
            row_nodes.insert(index, row);
            let old = at(&original.rows, index);
            let new = at(&dimensions.rows, index);
            let properties = |s: Option<&Segment>| {
                (
                    s.and_then(|v| v.size),
                    s.and_then(|v| v.hidden),
                    s.is_some_and(|v| v.custom),
                )
            };
            if properties(old) != properties(new) {
                edits.push((row.range(), patch_element(xml, row, &size_attrs(new, true))));
            }
        }
    }
    let mut inserts: BTreeMap<usize, String> = BTreeMap::new();
    for segment in &dimensions.rows {
        for index in segment.start..=segment.end {
            if row_nodes.contains_key(&index) {
                continue;
            }
            let pos = row_nodes
                .range(index..)
                .next()
                .map(|(_, n)| n.range().start)
                .unwrap_or_else(|| {
                    if xml.as_bytes()[open_end(xml, data) - 1] == b'/' {
                        open_end(xml, data) - 1
                    } else {
                        data.range().start + xml[data.range()].rfind("</").unwrap()
                    }
                });
            let name = qname(xml, data, "row");
            let mut tag = format!("<{name} r=\"{index}\"");
            for (key, value) in size_attrs(Some(segment), true) {
                if let Some(value) = value {
                    tag.push_str(&format!(" {key}=\"{value}\""));
                }
            }
            tag.push_str("/>");
            inserts.entry(pos).or_default().push_str(&tag);
        }
    }
    if !inserts.is_empty() && xml.as_bytes()[open_end(xml, data) - 1] == b'/' {
        let end = open_end(xml, data);
        let start = data.range().start;
        let name = qname(xml, data, "sheetData");
        let body = inserts.into_values().collect::<String>();
        edits.push((
            data.range(),
            format!("{}>{body}</{name}>", &xml[start..end - 1]),
        ));
    } else {
        for (pos, text) in inserts {
            edits.push((pos..pos, text));
        }
    }
    edits.sort_by(|a, b| b.0.start.cmp(&a.0.start).then(b.0.end.cmp(&a.0.end)));
    let mut result = xml.to_owned();
    for (range, text) in edits {
        result.replace_range(range, &text);
    }
    Document::parse(&result)?;
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::super::*;
    use crate::office::bridge::OfficeBridge;
    use serde_json::{json, Value};
    use std::error::Error;
    use tempfile::tempdir;

    const SHEET: &str = "xl/worksheets/sheet1.xml";
    const INPUT: &str = r#"<x:worksheet xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:z="urn:test"><x:sheetFormatPr defaultRowHeight="15" baseColWidth="8" defaultColWidth="9" zeroHeight="1"/><x:cols><x:col min="1" max="10" width="12" customWidth="1" style="2" outlineLevel="2" bestFit="1" z:keep="col"/></x:cols><x:sheetData><x:row r="2" ht="24" customHeight="1" hidden="0" z:keep="row"><x:c r="A2" t="s"><x:v>0</x:v></x:c><x:extLst><x:ext uri="keep"/></x:extLst></x:row><x:row r="1000000" hidden="0"><x:c r="C1000000"><x:f>1+1</x:f><x:v>2</x:v></x:c></x:row></x:sheetData><x:extLst><x:ext uri="worksheet-keep"/></x:extLst></x:worksheet>"#;

    fn query(bridge: &OfficeBridge, id: i64, request: Value) -> Result<Value, Box<dyn Error>> {
        Ok(serde_json::from_str(
            &bridge.query(id, &request.to_string())?,
        )?)
    }

    #[test]
    fn test_sheet_dimensions_bulk_history_and_prefixed_zip_roundtrip() -> Result<(), Box<dyn Error>>
    {
        let folder = tempdir()?;
        let source = folder.path().join("dimensions.xlsx");
        let saved = folder.path().join("saved.xlsx");
        super::super::tests::create_book(&source, INPUT, super::super::tests::OTHER_SHEET)?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let request = json!({"query":"sheet_dimensions","sheet":SHEET});
        let before = query(&bridge, id, request.clone())?;
        assert_eq!(before["rowCount"], 1_048_576);
        assert_eq!(before["columnCount"], 16_384);
        assert_eq!(before["defaults"]["rowHeightPt"].as_f64(), Some(15.0));
        assert_eq!(before["defaults"]["columnWidth"].as_f64(), Some(9.0));
        assert_eq!(before["defaults"]["baseColumnWidth"], 8);
        assert_eq!(before["defaults"]["rowHidden"], true);
        assert!(before["normalFont"]["fontFamily"].is_string());
        assert!(before["normalFont"]["fontSizePt"].as_f64().unwrap() > 0.0);
        let initial_rows = before["rows"].as_array().unwrap();
        let row = initial_rows.iter().find(|r| r["start"] == 2).unwrap();
        assert_eq!(row["heightPt"].as_f64(), Some(24.0));
        assert_eq!(row["hidden"], false);
        assert_eq!(row["customHeight"], true);
        assert_eq!(before["columns"][0]["start"], 1);
        assert_eq!(before["columns"][0]["end"], 10);
        assert_eq!(before["columns"][0]["customWidth"], true);
        let revision = before["revision"].as_u64().unwrap();
        let command = json!({"action":"set_sheet_dimensions","sheet":SHEET,
        "rows":[{"start":2,"end":2,"heightPt":36,"hidden":false}],
        "columns":[{"start":3,"end":5,"width":20,"hidden":true}]});
        let changed: Value = serde_json::from_str(&bridge.execute(id, &command.to_string())?)?;
        assert_eq!(changed["revision"], revision + 1);
        let after = query(&bridge, id, request.clone())?;
        let row = after["rows"]
            .as_array()
            .unwrap()
            .iter()
            .find(|r| r["start"] == 2)
            .unwrap();
        assert_eq!(row["heightPt"].as_f64(), Some(36.0));
        assert_eq!(row["hidden"], false);
        let cols = after["columns"].as_array().unwrap();
        assert!(cols.iter().any(|c| c["start"] == 1
            && c["end"] == 2
            && c["width"].as_f64() == Some(12.0)
            && c["hidden"] == false));
        assert!(cols.iter().any(|c| c["start"] == 3
            && c["end"] == 5
            && c["width"].as_f64() == Some(20.0)
            && c["hidden"] == true));
        assert!(cols.iter().any(|c| c["start"] == 6
            && c["end"] == 10
            && c["width"].as_f64() == Some(12.0)
            && c["hidden"] == false));
        bridge.execute(id, r#"{"action":"undo"}"#)?;
        let undone = query(&bridge, id, request.clone())?;
        assert_eq!(undone["rows"], before["rows"]);
        assert_eq!(undone["columns"], before["columns"]);
        bridge.execute(id, r#"{"action":"redo"}"#)?;
        let redone = query(&bridge, id, request.clone())?;
        assert_eq!(redone["rows"], after["rows"]);
        assert_eq!(redone["columns"], after["columns"]);
        let current = redone["revision"].as_u64().unwrap();
        bridge.execute(id, &command.to_string())?;
        assert_eq!(query(&bridge, id, request.clone())?["revision"], current);
        assert!(bridge.execute(id, &json!({"action":"set_sheet_dimensions","sheet":SHEET,"rows":[{"start":2,"end":2,"heightPt":30}],"columns":[{"start":1,"end":2,"width":256}]}).to_string()).is_err());
        assert_eq!(query(&bridge, id, request.clone())?["revision"], current);
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let xml = String::from_utf8(super::super::tests::read_entry(&saved, SHEET)?)?;
        let doc = Document::parse(&xml)?;
        let sheet_ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        let row = doc
            .descendants()
            .find(|n| n.has_tag_name((sheet_ns, "row")) && n.attribute("r") == Some("2"))
            .unwrap();
        assert_eq!(row.attribute(("urn:test", "keep")), Some("row"));
        assert_eq!(row.attribute("hidden"), Some("0"));
        assert!(row
            .descendants()
            .any(|n| n.attribute("uri") == Some("keep")));
        for col in doc
            .descendants()
            .filter(|n| n.has_tag_name((sheet_ns, "col")))
        {
            assert_eq!(col.attribute("style"), Some("2"));
            assert_eq!(col.attribute("outlineLevel"), Some("2"));
            assert_eq!(col.attribute("bestFit"), Some("1"));
            assert_eq!(col.attribute(("urn:test", "keep")), Some("col"));
        }
        assert!(xml.contains("<x:f>1+1</x:f><x:v>2</x:v>"));
        assert_eq!(
            super::super::tests::read_entry(&source, "customXml/item.bin")?,
            super::super::tests::read_entry(&saved, "customXml/item.bin")?
        );
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let reread = query(&bridge, reopened, request)?;
        assert_eq!(reread["rows"], after["rows"]);
        assert_eq!(reread["columns"], after["columns"]);
        Ok(())
    }

    #[test]
    fn test_dimensions_sparse_viewport_and_content_cursor() -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("sparse.xlsx");
        super::super::tests::create_book(&source, INPUT, super::super::tests::OTHER_SHEET)?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let viewport = query(
            &bridge,
            id,
            json!({"query":"viewport_cells","sheet":SHEET,
        "rows":[{"start":2,"end":2},{"start":1000000,"end":1000000}],
        "columns":[{"start":1,"end":1},{"start":3,"end":3}]}),
        )?;
        let cells = viewport["cells"].as_array().unwrap();
        assert_eq!(cells.len(), 2);
        assert_eq!(cells[0]["address"], "A2");
        assert_eq!(cells[1]["address"], "C1000000");
        assert_eq!(cells[1]["display"], "2");
        let first = query(
            &bridge,
            id,
            json!({"query":"dimension_content","sheet":SHEET,"axis":"row","start":2,"end":1000000,"limit":1}),
        )?;
        assert_eq!(first["cells"].as_array().unwrap().len(), 1);
        assert_eq!(first["cells"][0]["address"], "A2");
        let cursor = first["next"].clone();
        assert!(cursor.is_object());
        let second = query(
            &bridge,
            id,
            json!({"query":"dimension_content","sheet":SHEET,"axis":"row","start":2,"end":1000000,"limit":1,"after":cursor}),
        )?;
        assert_eq!(second["cells"][0]["address"], "C1000000");
        assert!(second["next"].is_null());
        assert_eq!(first["revision"], second["revision"]);
        Ok(())
    }

    #[test]
    fn test_dimensions_whole_axis_and_reset_inherit_sparsely() -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("whole.xlsx");
        let saved = folder.path().join("whole-saved.xlsx");
        super::super::tests::create_book(&source, INPUT, super::super::tests::OTHER_SHEET)?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let request = json!({"query":"sheet_dimensions","sheet":SHEET});
        let whole = json!({"action":"set_sheet_dimensions","sheet":SHEET,
        "rows":[{"start":1,"end":1048576,"heightPt":30,"hidden":false}],
        "columns":[{"start":1,"end":16384,"width":18}]});
        bridge.execute(id, &whole.to_string())?;
        let after = query(&bridge, id, request.clone())?;
        assert_eq!(after["defaults"]["rowHeightPt"].as_f64(), Some(30.0));
        assert_eq!(after["defaults"]["columnWidth"].as_f64(), Some(18.0));
        assert_eq!(after["defaults"]["rowHidden"], false);
        assert!(after["rows"].as_array().unwrap().len() < 10);
        assert!(after["columns"].as_array().unwrap().len() < 10);
        bridge.execute(
            id,
            &json!({"action":"set_sheet_dimensions","sheet":SHEET,
        "rows":[{"start":2,"end":2,"heightPt":null}],
        "columns":[{"start":3,"end":5,"width":null}]})
            .to_string(),
        )?;
        let reset = query(&bridge, id, request.clone())?;
        let row = reset["rows"]
            .as_array()
            .unwrap()
            .iter()
            .find(|r| r["start"] == 2);
        assert!(row.is_none_or(|r| r["heightPt"].is_null() && r["customHeight"] == false));
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let xml = String::from_utf8(super::super::tests::read_entry(&saved, SHEET)?)?;
        assert!(xml.len() < 20_000);
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let reread = query(&bridge, reopened, request)?;
        assert_eq!(reread["defaults"], reset["defaults"]);
        assert_eq!(reread["rows"], reset["rows"]);
        assert_eq!(reread["columns"], reset["columns"]);
        Ok(())
    }

    #[test]
    fn test_dimensions_overlapping_columns_merge_and_roundtrip() -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("overlapping.xlsx");
        let saved = folder.path().join("overlapping-saved.xlsx");
        let input = INPUT.replace(
        r#"<x:col min="1" max="10" width="12" customWidth="1" style="2" outlineLevel="2" bestFit="1" z:keep="col"/>"#,
        r#"<x:col min="1" max="6" width="12" customWidth="1" style="2" hidden="0" z:first="keep"/><x:col xmlns:q="urn:second" min="4" max="9" width="20" outlineLevel="2" q:second="keep"/><x:col min="5" max="7" hidden="1" bestFit="1"/>"#,
    );
        super::super::tests::create_book(&source, &input, super::super::tests::OTHER_SHEET)?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        let request = json!({"query":"sheet_dimensions","sheet":SHEET});
        let before = query(&bridge, id, request.clone())?;
        let cols = before["columns"].as_array().unwrap();
        let actual: Vec<_> = cols
            .iter()
            .map(|c| {
                (
                    c["start"].as_u64().unwrap(),
                    c["end"].as_u64().unwrap(),
                    c["width"].as_f64(),
                    c["hidden"].as_bool().unwrap(),
                )
            })
            .collect();
        assert_eq!(
            actual,
            vec![
                (1, 3, Some(12.0), false),
                (4, 4, Some(20.0), false),
                (5, 6, Some(20.0), true),
                (7, 7, Some(20.0), true),
                (8, 9, Some(20.0), false)
            ]
        );
        let revision = before["revision"].as_u64().unwrap();
        bridge.execute(id, &json!({"action":"set_sheet_dimensions","sheet":SHEET,"columns":[{"start":5,"end":5,"width":30,"hidden":false}]}).to_string())?;
        let after = query(&bridge, id, request.clone())?;
        assert_eq!(after["revision"], revision + 1);
        bridge.execute(id, r#"{"action":"undo"}"#)?;
        assert_eq!(
            query(&bridge, id, request.clone())?["columns"],
            before["columns"]
        );
        bridge.execute(id, r#"{"action":"redo"}"#)?;
        assert_eq!(
            query(&bridge, id, request.clone())?["columns"],
            after["columns"]
        );
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let xml = String::from_utf8(super::super::tests::read_entry(&saved, SHEET)?)?;
        let doc = Document::parse(&xml)?;
        let ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        let at = |index: u32| {
            doc.descendants()
                .find(|n| {
                    n.has_tag_name((ns, "col"))
                        && n.attribute("min").unwrap().parse::<u32>().unwrap() <= index
                        && n.attribute("max").unwrap().parse::<u32>().unwrap() >= index
                })
                .unwrap()
        };
        let fourth = at(4);
        assert_eq!(fourth.attribute("style"), Some("2"));
        assert_eq!(fourth.attribute("outlineLevel"), Some("2"));
        assert_eq!(fourth.attribute(("urn:test", "first")), Some("keep"));
        assert_eq!(fourth.attribute(("urn:second", "second")), Some("keep"));
        let fifth = at(5);
        assert_eq!(fifth.attribute("style"), Some("2"));
        assert_eq!(fifth.attribute("outlineLevel"), Some("2"));
        assert_eq!(fifth.attribute("bestFit"), Some("1"));
        assert_eq!(fifth.attribute(("urn:test", "first")), Some("keep"));
        assert_eq!(fifth.attribute(("urn:second", "second")), Some("keep"));
        assert_eq!(fifth.attribute("width"), Some("30"));
        assert_eq!(fifth.attribute("hidden"), Some("0"));
        let reopened = bridge.open(saved.to_str().unwrap())?;
        assert_eq!(
            query(&bridge, reopened, request)?["columns"],
            after["columns"]
        );
        Ok(())
    }

    #[test]
    fn test_dimensions_overlap_child_local_namespace_conflict() -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("local-ns.xlsx");
        let saved = folder.path().join("local-ns-saved.xlsx");
        let input=INPUT.replace(
        r#"<x:col min="1" max="10" width="12" customWidth="1" style="2" outlineLevel="2" bestFit="1" z:keep="col"/>"#,
        r#"<x:col xmlns:q="urn:first" min="1" max="6" width="12" q:base="preserve"/><x:col xmlns:q="urn:second" min="3" max="5" width="20"><q:extra q:key="preserve">payload</q:extra></x:col>"#,
    );
        super::super::tests::create_book(&source, &input, super::super::tests::OTHER_SHEET)?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        bridge.execute(id,&json!({"action":"set_sheet_dimensions","sheet":SHEET,"columns":[{"start":4,"end":4,"width":23}]}).to_string())?;
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let xml = String::from_utf8(super::super::tests::read_entry(&saved, SHEET)?)?;
        let doc = Document::parse(&xml)?;
        let column = doc
            .descendants()
            .find(|n| {
                n.has_tag_name((
                    "http://schemas.openxmlformats.org/spreadsheetml/2006/main",
                    "col",
                )) && n.attribute("min") == Some("4")
                    && n.attribute("max") == Some("4")
            })
            .unwrap();
        assert_eq!(column.attribute(("urn:first", "base")), Some("preserve"));
        let child = column
            .descendants()
            .find(|n| n.has_tag_name(("urn:second", "extra")))
            .unwrap();
        assert_eq!(child.attribute(("urn:second", "key")), Some("preserve"));
        assert_eq!(child.text(), Some("payload"));
        let reopened = bridge.open(saved.to_str().unwrap())?;
        assert!(query(
            &bridge,
            reopened,
            json!({"query":"sheet_dimensions","sheet":SHEET})
        )
        .is_ok());
        Ok(())
    }

    #[test]
    fn test_dimensions_local_prefix_containers_roundtrip() -> Result<(), Box<dyn Error>> {
        let folder = tempdir()?;
        let source = folder.path().join("local-prefix.xlsx");
        let saved = folder.path().join("local-prefix-saved.xlsx");
        let input = r#"<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetFormatPr defaultRowHeight="15"/><p:cols xmlns:p="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:k="urn:column"><p:col min="1" max="3" width="12" customWidth="1" k:keep="metadata"/></p:cols><d:sheetData xmlns:d="http://schemas.openxmlformats.org/spreadsheetml/2006/main"/></worksheet>"#;
        super::super::tests::create_book(&source, input, super::super::tests::OTHER_SHEET)?;
        let bridge = OfficeBridge::default();
        let id = bridge.open(source.to_str().unwrap())?;
        bridge.execute(id, &json!({"action":"set_sheet_dimensions","sheet":SHEET,"rows":[{"start":2,"end":2,"heightPt":36}],"columns":[{"start":2,"end":2,"width":20}]}).to_string())?;
        bridge.execute(id, &json!({"action":"save_to","path":saved}).to_string())?;
        let xml = String::from_utf8(super::super::tests::read_entry(&saved, SHEET)?)?;
        let doc = Document::parse(&xml)?;
        let ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
        assert!(doc.descendants().any(|n| n.has_tag_name((ns, "cols"))));
        let col = doc
            .descendants()
            .find(|n| {
                n.has_tag_name((ns, "col"))
                    && n.attribute("min") == Some("2")
                    && n.attribute("max") == Some("2")
            })
            .unwrap();
        assert_eq!(col.attribute(("urn:column", "keep")), Some("metadata"));
        assert_eq!(col.attribute("width"), Some("20"));
        let row = doc
            .descendants()
            .find(|n| n.has_tag_name((ns, "row")) && n.attribute("r") == Some("2"))
            .unwrap();
        assert_eq!(row.attribute("ht"), Some("36"));
        let reopened = bridge.open(saved.to_str().unwrap())?;
        let dimensions = query(
            &bridge,
            reopened,
            json!({"query":"sheet_dimensions","sheet":SHEET}),
        )?;
        assert!(dimensions["rows"]
            .as_array()
            .unwrap()
            .iter()
            .any(|r| r["start"] == 2 && r["heightPt"].as_f64() == Some(36.0)));
        assert!(dimensions["columns"]
            .as_array()
            .unwrap()
            .iter()
            .any(|c| c["start"] == 2 && c["end"] == 2 && c["width"].as_f64() == Some(20.0)));
        Ok(())
    }
}
