//! Worksheet cell metadata and namespace fidelity tests.
//!
//! Declared as a child module of `spreadsheet` so it can reuse the existing
//! fixture helpers in `spreadsheet::tests`.

use super::tests::{create_book, read_entry, OTHER_SHEET};
use super::*;
use std::error::Error;
use std::path::Path;
use tempfile::tempdir;

const MAIN_NS: &str = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
const EXT_NS: &str = "urn:androiddesktop:test:ext";
const X_NS: &str = "urn:androiddesktop:test:x";

fn sheet1_xml(path: &Path) -> Result<String, Box<dyn Error>> {
    Ok(String::from_utf8(read_entry(
        path,
        "xl/worksheets/sheet1.xml",
    )?)?)
}

fn main_ns_cell<'a, 'input>(document: &'a Document<'input>, reference: &str) -> Node<'a, 'input> {
    document
        .descendants()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "c"
                && node.tag_name().namespace() == Some(MAIN_NS)
                && node.attribute("r") == Some(reference)
        })
        .unwrap_or_else(|| panic!("missing {reference} in the spreadsheet namespace"))
}

const METADATA_SHEET: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
 xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006"
 xmlns:e="urn:androiddesktop:test:ext"
 xmlns:x="urn:androiddesktop:test:x"
 mc:Ignorable="e x">
 <sheetData>
  <row r="1"><c r="A1" s="1" cm="7" vm="8"><v>12</v><e:v>foreign-v</e:v><e:t>foreign-t</e:t><x:extLst><x:ext uri="urn:androiddesktop:keep"><x:payload>keep-me</x:payload></x:ext></x:extLst></c></row>
 </sheetData>
</worksheet>"#;

const PREFIX_ONLY_SHEET: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<x:worksheet xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><x:sheetData/></x:worksheet>"#;

#[test]
fn test_cell_edit_keeps_metadata_and_foreign_namespace_children() -> Result<(), Box<dyn Error>> {
    let folder = tempdir()?;
    let source = folder.path().join("metadata.xlsx");
    let saved = folder.path().join("metadata-saved.xlsx");
    create_book(&source, METADATA_SHEET, OTHER_SHEET)?;

    let mut book = Spreadsheet::open(&source)?;
    book.set_text("Data", "A1", "新值")?;
    book.save_to(&saved)?;

    let xml = sheet1_xml(&saved)?;
    let document = Document::parse(&xml)?;
    let cell = main_ns_cell(&document, "A1");

    assert_eq!(cell.attribute("cm"), Some("7"));
    assert_eq!(cell.attribute("vm"), Some("8"));
    assert_eq!(cell.attribute("s"), Some("1"));
    assert_eq!(cell.attribute("t"), Some("inlineStr"));

    let foreign_value = cell
        .children()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "v"
                && node.tag_name().namespace() == Some(EXT_NS)
        })
        .expect("foreign e:v must survive the edit");
    assert_eq!(foreign_value.text(), Some("foreign-v"));
    let foreign_text = cell
        .children()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "t"
                && node.tag_name().namespace() == Some(EXT_NS)
        })
        .expect("foreign e:t must survive the edit");
    assert_eq!(foreign_text.text(), Some("foreign-t"));
    let extensions = cell
        .children()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "extLst"
                && node.tag_name().namespace() == Some(X_NS)
        })
        .expect("foreign x:extLst must survive the edit");
    assert!(extensions
        .descendants()
        .any(|node| node.is_element() && node.text() == Some("keep-me")));

    let inline = cell
        .children()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "is"
                && node.tag_name().namespace() == Some(MAIN_NS)
        })
        .expect("edited value must be a namespaced inline string");
    let text = inline
        .descendants()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "t"
                && node.tag_name().namespace() == Some(MAIN_NS)
        })
        .expect("inline string must carry a namespaced t");
    assert_eq!(text.text(), Some("新值"));
    Ok(())
}

#[test]
fn test_prefix_only_worksheet_writes_cells_in_the_worksheet_namespace() -> Result<(), Box<dyn Error>>
{
    let folder = tempdir()?;
    let source = folder.path().join("prefix.xlsx");
    let saved = folder.path().join("prefix-saved.xlsx");
    create_book(&source, PREFIX_ONLY_SHEET, OTHER_SHEET)?;

    let mut book = Spreadsheet::open(&source)?;
    book.set_text("Data", "A1", "prefix")?;
    book.save_to(&saved)?;

    let xml = sheet1_xml(&saved)?;
    let document = Document::parse(&xml)?;
    let row = document
        .descendants()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "row"
                && node.tag_name().namespace() == Some(MAIN_NS)
        })
        .expect("new row must be created in the worksheet namespace");
    assert_eq!(row.attribute("r"), Some("1"));

    let cell = main_ns_cell(&document, "A1");
    assert_eq!(cell.parent(), Some(row));
    let inline = cell
        .children()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "is"
                && node.tag_name().namespace() == Some(MAIN_NS)
        })
        .expect("inline string must be namespaced");
    let text = inline
        .descendants()
        .find(|node| {
            node.is_element()
                && node.tag_name().name() == "t"
                && node.tag_name().namespace() == Some(MAIN_NS)
        })
        .expect("text node must be namespaced");
    assert_eq!(text.text(), Some("prefix"));

    assert!(document
        .descendants()
        .filter(|node| {
            node.is_element() && matches!(node.tag_name().name(), "row" | "c" | "is" | "t")
        })
        .all(|node| node.tag_name().namespace() == Some(MAIN_NS)));
    Ok(())
}

#[test]
fn test_cell_type_changes_preserve_attributes_extensions_and_inferred_address(
) -> Result<(), Box<dyn Error>> {
    let folder = tempdir()?;
    let path = folder.path().join("typed.xlsx");
    let source = format!(
        r#"<x:worksheet xmlns:x="{MAIN_NS}" xmlns:e="{EXT_NS}"
        xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006" mc:Ignorable="e">
        <x:sheetData><x:row r="1"><x:c s="0" cm="7" vm="8" ph="1" e:t="foreign" e:note="a > b">
        <x:v>12</x:v><!--keep comment--><e:v>opaque</e:v><e:is><e:t>opaque text</e:t></e:is>
        <x:extLst><x:ext uri="urn:keep"><e:payload>keep &amp; exact</e:payload></x:ext></x:extLst>
        </x:c></x:row></x:sheetData></x:worksheet>"#
    );
    create_book(&path, &source, OTHER_SHEET)?;
    let mut book = Spreadsheet::open(&path)?;
    for value in [
        CellValue::Text("猫 <&>".into()),
        CellValue::Formula("1+2".into()),
        CellValue::Boolean(false),
        CellValue::Blank,
    ] {
        book.set_cell_value("Data", "A1", value.clone())?;
        book.save_to(&path)?;
        let xml = sheet1_xml(&path)?;
        let document = Document::parse(&xml)?;
        let cells: Vec<_> = document
            .descendants()
            .filter(|node| node.has_tag_name((MAIN_NS, "c")))
            .collect();
        assert_eq!(
            cells.len(),
            1,
            "inferred A1 must be updated rather than duplicated"
        );
        let cell = cells[0];
        assert_eq!(cell.attribute("cm"), Some("7"));
        assert_eq!(cell.attribute("vm"), Some("8"));
        assert_eq!(cell.attribute("ph"), Some("1"));
        assert_eq!(cell.attribute((EXT_NS, "t")), Some("foreign"));
        assert_eq!(cell.attribute((EXT_NS, "note")), Some("a > b"));
        assert!(
            xml.contains("<!--keep comment--><e:v>opaque</e:v><e:is><e:t>opaque text</e:t></e:is>")
        );
        assert!(xml.contains(r#"<x:extLst><x:ext uri="urn:keep"><e:payload>keep &amp; exact</e:payload></x:ext></x:extLst>"#));
        let extension = cell
            .children()
            .find(|node| node.has_tag_name((MAIN_NS, "extLst")))
            .unwrap();
        for payload in cell.children().filter(|node| {
            node.tag_name().namespace() == Some(MAIN_NS)
                && matches!(node.tag_name().name(), "f" | "v" | "is")
        }) {
            assert!(payload.range().end <= extension.range().start);
        }
        let reopened = Spreadsheet::open(&path)?;
        assert_eq!(reopened.sheet("Data").unwrap().cell("A1")?.value(), &value);
    }
    Ok(())
}

#[test]
fn test_new_cells_follow_local_namespace_and_column_order() -> Result<(), Box<dyn Error>> {
    let folder = tempdir()?;
    let path = folder.path().join("local.xlsx");
    let xml = format!(
        r#"<x:worksheet xmlns:x="{MAIN_NS}" xmlns:e="{EXT_NS}">
        <x:sheetData><x:row r="1"><x:c r="C1"><x:v>3</x:v></x:c><x:extLst><x:ext uri="keep"/></x:extLst></x:row>
        <y:row xmlns:y="{MAIN_NS}" xmlns:x="{EXT_NS}" r="2"><y:c r="C2"><y:v>3</y:v></y:c></y:row>
        <y:row xmlns:y="{MAIN_NS}" xmlns="{EXT_NS}" r="3"/>
        </x:sheetData></x:worksheet>"#
    );
    create_book(&path, &xml, OTHER_SHEET)?;
    let mut book = Spreadsheet::open(&path)?;
    for reference in ["A1", "B1", "D1", "A2", "A3", "A4"] {
        book.set_number("Data", reference, 1.0)?;
    }
    book.save_to(&path)?;
    let xml = sheet1_xml(&path)?;
    let document = Document::parse(&xml)?;
    for reference in ["A1", "B1", "D1", "A2", "A3", "A4"] {
        let cell = main_ns_cell(&document, reference);
        assert!(cell
            .children()
            .any(|node| node.has_tag_name((MAIN_NS, "v"))));
        assert!(cell.parent().unwrap().has_tag_name((MAIN_NS, "row")));
    }
    let row = main_ns_cell(&document, "A1").parent().unwrap();
    assert_eq!(
        row.children()
            .filter(|node| node.has_tag_name((MAIN_NS, "c")))
            .map(|node| node.attribute("r").unwrap())
            .collect::<Vec<_>>(),
        ["A1", "B1", "C1", "D1"]
    );
    assert!(row
        .children()
        .rfind(Node::is_element)
        .unwrap()
        .has_tag_name((MAIN_NS, "extLst")));
    Ok(())
}
