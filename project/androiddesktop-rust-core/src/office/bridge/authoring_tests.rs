//! Real authoring: tables and pictures across DOCX and ODT.

use super::super::package::{TEXT_NS, WORD_NS};
use super::*;
use serde_json::json;
use std::fs;
use std::io::{Read, Write};
use std::path::Path;
use tempfile::tempdir;
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

const ODT_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
const TABLE_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:table:1.0";
const DRAW_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0";
const SVG_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0";
const XLINK_NS: &str = "http://www.w3.org/1999/xlink";

const PNG: &[u8] = b"\x89PNG\r\n\x1a\ncreated-picture-bytes";

const DOCX_TYPES: &str = r#"<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"#;
const DOCX_ROOT_RELS: &str = r#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"#;
const DOCX_EMPTY_RELS: &str = r#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"></Relationships>"#;

fn write_package(path: &Path, parts: &[(&str, &[u8])]) {
    let mut archive = ZipWriter::new(fs::File::create(path).unwrap());
    let options = SimpleFileOptions::default();
    for (name, bytes) in parts {
        archive.start_file(*name, options).unwrap();
        archive.write_all(bytes).unwrap();
    }
    archive.finish().unwrap();
}

fn read_part(path: &Path, part: &str) -> String {
    let mut archive = ZipArchive::new(fs::File::open(path).unwrap()).unwrap();
    let mut text = String::new();
    let mut entry = archive.by_name(part).unwrap();
    entry.read_to_string(&mut text).unwrap();
    text
}

fn part_bytes(path: &Path, part: &str) -> Vec<u8> {
    let mut archive = ZipArchive::new(fs::File::open(path).unwrap()).unwrap();
    let mut bytes = Vec::new();
    let mut entry = archive.by_name(part).unwrap();
    entry.read_to_end(&mut bytes).unwrap();
    bytes
}

fn docx_namespaces() -> String {
    format!(
        r#"xmlns:w="{WORD_NS}" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture""#
    )
}

fn docx_document(body: &str) -> String {
    format!(
        r#"<w:document {}><w:body>{body}</w:body></w:document>"#,
        docx_namespaces()
    )
}

fn word_paragraph(text: &str) -> String {
    format!(r#"<w:p><w:r><w:t>{text}</w:t></w:r></w:p>"#)
}

fn merged_word_table() -> String {
    r#"<w:tbl><w:tblGrid><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/><w:gridCol w:w="2000"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:vMerge w:val="restart"/></w:tcPr><w:p><w:r><w:t>A</w:t></w:r></w:p></w:tc><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>B</w:t></w:r></w:p></w:tc></w:tr><w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p><w:r><w:t>D</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>E</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"#.to_owned()
}

fn open_docx(folder: &Path, name: &str, body: &str) -> (OfficeBridge, i64) {
    let path = folder.join(name);
    let document = docx_document(body);
    write_package(
        &path,
        &[
            ("[Content_Types].xml", DOCX_TYPES.as_bytes()),
            ("_rels/.rels", DOCX_ROOT_RELS.as_bytes()),
            ("word/document.xml", document.as_bytes()),
            ("word/_rels/document.xml.rels", DOCX_EMPTY_RELS.as_bytes()),
        ],
    );
    let bridge = OfficeBridge::default();
    let id = bridge.open(path.to_str().unwrap()).unwrap();
    (bridge, id)
}

fn odt_document(body: &str) -> String {
    format!(
        r#"<office:document-content xmlns:office="{ODT_NS}" xmlns:text="{TEXT_NS}" xmlns:table="{TABLE_NS}" xmlns:draw="{DRAW_NS}" xmlns:svg="{SVG_NS}" xmlns:xlink="{XLINK_NS}"><office:body><office:text>{body}</office:text></office:body></office:document-content>"#
    )
}

fn odt_manifest(extra: &str) -> String {
    format!(
        r#"<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3"><manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text"/><manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>{extra}</manifest:manifest>"#
    )
}

fn open_odt(folder: &Path, name: &str, body: &str) -> (OfficeBridge, i64) {
    let path = folder.join(name);
    let document = odt_document(body);
    let manifest = odt_manifest("");
    write_package(
        &path,
        &[
            ("mimetype", b"application/vnd.oasis.opendocument.text"),
            ("content.xml", document.as_bytes()),
            ("META-INF/manifest.xml", manifest.as_bytes()),
        ],
    );
    let bridge = OfficeBridge::default();
    let id = bridge.open(path.to_str().unwrap()).unwrap();
    (bridge, id)
}

fn odt_merged_table() -> String {
    r#"<table:table table:name="Merged"><table:table-column table:number-columns-repeated="3"/><table:table-row><table:table-cell table:number-rows-spanned="2"><text:p>A</text:p></table:table-cell><table:table-cell table:number-columns-spanned="2"><text:p>B</text:p></table:table-cell></table:table-row><table:table-row><table:covered-table-cell><text:p>D</text:p></table:covered-table-cell><table:table-cell><text:p>E</text:p></table:table-cell></table:table-row></table:table>"#.to_owned()
}

fn plain_body() -> String {
    format!(
        "{}{}{}",
        word_paragraph("Intro"),
        word_paragraph("Anchor"),
        word_paragraph("Tail")
    )
}

fn plain_odt_body() -> String {
    r#"<text:p>Intro</text:p><text:p>Anchor</text:p><text:p>Tail</text:p>"#.to_owned()
}

fn read(bridge: &OfficeBridge, id: i64, request: Value) -> Value {
    serde_json::from_str(&bridge.query(id, &request.to_string()).unwrap()).unwrap()
}

fn execute(bridge: &OfficeBridge, id: i64, request: Value) -> Value {
    serde_json::from_str(&bridge.execute(id, &request.to_string()).unwrap()).unwrap()
}

#[test]
fn insert_table_creates_editable_grid_in_both_formats() {
    for format in ["docx", "odt"] {
        let folder = tempdir().unwrap();
        let (bridge, id) = if format == "docx" {
            open_docx(folder.path(), "table.docx", &plain_body())
        } else {
            open_odt(folder.path(), "table.odt", &plain_odt_body())
        };
        let before = read(&bridge, id, json!({"query":"structure"}));
        let edit = execute(
            &bridge,
            id,
            json!({"action":"insert_table","paragraph":1,"rows":2,"columns":3}),
        );
        assert_eq!(edit["change"]["structural"], true, "{format}");
        assert_eq!(edit["change"]["startParagraph"], 1, "{format}");
        assert_eq!(edit["change"]["insertedParagraphs"], 6, "{format}");
        assert_eq!(edit["selection"]["head"]["paragraph"], 1, "{format}");
        assert_eq!(edit["selection"]["head"]["offset_utf16"], 0, "{format}");

        let structure = read(&bridge, id, json!({"query":"structure"}));
        let blocks = structure["blocks"].as_array().unwrap();
        assert_eq!(
            blocks[0],
            json!({"kind":"paragraph","paragraph":0}),
            "{format}"
        );
        assert_eq!(blocks[1]["kind"], "table", "{format}");
        let rows = blocks[1]["rows"].as_array().unwrap();
        assert_eq!(rows.len(), 2, "{format}");
        for row in rows {
            let cells = row["cells"].as_array().unwrap();
            assert_eq!(cells.len(), 3, "{format}");
            for cell in cells {
                assert_eq!(cell["colSpan"], 1, "{format}");
                assert_eq!(cell["blocks"].as_array().unwrap().len(), 1, "{format}");
            }
        }
        assert_eq!(
            blocks[2],
            json!({"kind":"paragraph","paragraph":7}),
            "{format}"
        );
        assert_eq!(
            read(&bridge, id, json!({"query":"paragraph_text","paragraph":7}))["text"],
            "Anchor",
            "{format}"
        );

        execute(
            &bridge,
            id,
            json!({"action":"replace_text_range","paragraph":1,"start_utf16":0,"end_utf16":0,"text":"Cell"}),
        );
        assert_eq!(
            read(&bridge, id, json!({"query":"paragraph_text","paragraph":1}))["text"],
            "Cell",
            "{format}"
        );

        execute(&bridge, id, json!({"action":"undo"}));
        execute(&bridge, id, json!({"action":"undo"}));
        assert_eq!(
            read(&bridge, id, json!({"query":"structure"}))["blocks"],
            before["blocks"],
            "{format}"
        );
        execute(&bridge, id, json!({"action":"redo"}));
        execute(&bridge, id, json!({"action":"redo"}));

        let saved = folder.path().join(format!("saved.{format}"));
        execute(&bridge, id, json!({"action":"save_to","path":saved}));
        if format == "docx" {
            let xml = read_part(&saved, "word/document.xml");
            assert_eq!(xml.matches("<w:gridCol").count(), 3);
            assert_eq!(xml.matches("<w:tr>").count(), 2);
        } else {
            let xml = read_part(&saved, "content.xml");
            assert_eq!(xml.matches("<table:table-row>").count(), 2);
            assert_eq!(xml.matches("<table:table-cell").count(), 6);
        }
        let reopened = bridge.open(saved.to_str().unwrap()).unwrap();
        assert_eq!(
            read(
                &bridge,
                reopened,
                json!({"query":"paragraph_text","paragraph":1})
            )["text"],
            "Cell",
            "{format}"
        );
        assert_eq!(
            read(&bridge, reopened, json!({"query":"structure"}))["blocks"],
            read(&bridge, id, json!({"query":"structure"}))["blocks"],
            "{format}"
        );
    }
}

#[test]
fn append_row_and_column_keep_existing_merges() {
    for format in ["docx", "odt"] {
        let folder = tempdir().unwrap();
        let (bridge, id) = if format == "docx" {
            let body = format!(
                "{}{}{}",
                word_paragraph("Top"),
                merged_word_table(),
                word_paragraph("Bottom")
            );
            open_docx(folder.path(), "merged.docx", &body)
        } else {
            let body = format!(
                "<text:p>Top</text:p>{}{}",
                odt_merged_table(),
                "<text:p>Bottom</text:p>"
            );
            open_odt(folder.path(), "merged.odt", &body)
        };
        let before = read(&bridge, id, json!({"query":"structure"}));
        assert_eq!(before["blocks"][1]["rows"][0]["cells"][0]["rowSpan"], 2);
        assert_eq!(before["blocks"][1]["rows"][0]["cells"][1]["colSpan"], 2);
        assert_eq!(before["blocks"][1]["rows"][1]["cells"][0]["covered"], true);

        let row = execute(
            &bridge,
            id,
            json!({"action":"append_table_row","paragraph":1}),
        );
        assert_eq!(row["change"]["structural"], true, "{format}");
        assert_eq!(row["change"]["insertedParagraphs"], 3, "{format}");
        let after_row = read(&bridge, id, json!({"query":"structure"}));
        let rows = after_row["blocks"][1]["rows"].as_array().unwrap();
        assert_eq!(rows.len(), 3, "{format}");
        assert_eq!(
            rows[0]["cells"][0]["rowSpan"], 2,
            "{format}: merges stay closed"
        );
        assert_eq!(rows[0]["cells"][1]["colSpan"], 2, "{format}");
        assert_eq!(rows[1]["cells"][0]["covered"], true, "{format}");
        assert_eq!(rows[2]["cells"].as_array().unwrap().len(), 3, "{format}");
        for cell in rows[2]["cells"].as_array().unwrap() {
            let paragraph = cell["blocks"][0]["paragraph"].as_u64().unwrap();
            assert_eq!(
                read(
                    &bridge,
                    id,
                    json!({"query":"paragraph_text","paragraph":paragraph})
                )["text"],
                "",
                "{format}"
            );
        }

        let column = execute(
            &bridge,
            id,
            json!({"action":"append_table_column","paragraph":1}),
        );
        assert_eq!(column["change"]["structural"], true, "{format}");
        assert_eq!(column["change"]["insertedParagraphs"], 3, "{format}");
        let after_column = read(&bridge, id, json!({"query":"structure"}));
        let rows = after_column["blocks"][1]["rows"].as_array().unwrap();
        assert_eq!(rows[0]["cells"].as_array().unwrap().len(), 3, "{format}");
        assert_eq!(rows[0]["cells"][0]["rowSpan"], 2, "{format}");
        assert_eq!(rows[0]["cells"][1]["colSpan"], 2, "{format}");
        assert_eq!(rows[1]["cells"][0]["covered"], true, "{format}");
        assert_eq!(rows[2]["cells"].as_array().unwrap().len(), 4, "{format}");

        let saved = folder.path().join(format!("merged-saved.{format}"));
        execute(&bridge, id, json!({"action":"save_to","path":saved}));
        if format == "docx" {
            let xml = read_part(&saved, "word/document.xml");
            assert_eq!(xml.matches("<w:gridCol").count(), 4, "grid column added");
            assert!(
                xml.contains(r#"<w:vMerge w:val="restart"/>"#),
                "merge restart kept"
            );
            assert!(xml.contains(r#"<w:gridSpan w:val="2"/>"#), "grid span kept");
        } else {
            let xml = read_part(&saved, "content.xml");
            // One extra column element joins the repeated three-column grid.
            assert_eq!(
                xml.matches("<table:table-column").count(),
                2,
                "column added"
            );
            assert!(
                xml.contains(r#"table:number-columns-repeated="3""#),
                "grid kept"
            );
            assert!(xml.contains(r#"table:number-rows-spanned="2""#));
            assert!(xml.contains(r#"table:number-columns-spanned="2""#));
        }
        let reopened = bridge.open(saved.to_str().unwrap()).unwrap();
        assert_eq!(
            read(&bridge, reopened, json!({"query":"structure"}))["blocks"],
            after_column["blocks"],
            "{format}"
        );
    }
}

#[test]
fn remove_table_keeps_an_editable_paragraph() {
    for format in ["docx", "odt"] {
        let folder = tempdir().unwrap();
        let (bridge, id) = if format == "docx" {
            let body = format!("{}{}", merged_word_table(), word_paragraph("Bottom"));
            open_docx(folder.path(), "remove.docx", &body)
        } else {
            let body = format!("{}{}", odt_merged_table(), "<text:p>Bottom</text:p>");
            open_odt(folder.path(), "remove.odt", &body)
        };
        let edit = execute(&bridge, id, json!({"action":"remove_table","paragraph":0}));
        assert_eq!(edit["change"]["structural"], true, "{format}");
        assert_eq!(edit["change"]["startParagraph"], 0, "{format}");
        assert_eq!(edit["change"]["removedParagraphs"], 4, "{format}");
        assert_eq!(edit["selection"]["head"]["paragraph"], 0, "{format}");
        let structure = read(&bridge, id, json!({"query":"structure"}));
        assert_eq!(
            structure["blocks"],
            json!([{"kind":"paragraph","paragraph":0}]),
            "{format}"
        );
        assert_eq!(
            read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
            "Bottom",
            "{format}"
        );
        execute(&bridge, id, json!({"action":"undo"}));
        assert_eq!(
            read(&bridge, id, json!({"query":"structure"}))["blocks"][0]["kind"],
            "table",
            "{format}"
        );
        execute(&bridge, id, json!({"action":"undo"}));
    }

    // A table-only document keeps an editable empty paragraph where the table was.
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path(), "only-table.docx", &merged_word_table());
    let edit = execute(&bridge, id, json!({"action":"remove_table","paragraph":0}));
    assert_eq!(edit["change"]["structural"], true);
    assert_eq!(edit["change"]["removedParagraphs"], 4);
    assert_eq!(edit["selection"]["head"]["paragraph"], 0);
    let structure = read(&bridge, id, json!({"query":"structure"}));
    assert_eq!(
        structure["blocks"],
        json!([{"kind":"paragraph","paragraph":0}])
    );
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
        ""
    );
    execute(
        &bridge,
        id,
        json!({"action":"replace_text_range","paragraph":0,"start_utf16":0,"end_utf16":0,"text":"After"}),
    );
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
        "After"
    );
}

fn insert_picture(
    bridge: &OfficeBridge,
    id: i64,
    folder: &Path,
    paragraph: usize,
    offset: usize,
) -> Value {
    let source = folder.join(format!("source-{offset}.png"));
    fs::write(&source, PNG).unwrap();
    execute(
        bridge,
        id,
        json!({
            "action":"insert_image",
            "selection":{
                "anchor":{"paragraph":paragraph,"offset_utf16":offset},
                "head":{"paragraph":paragraph,"offset_utf16":offset}
            },
            "path": source.to_str().unwrap(),
            "mime":"image/png",
            "width_pt":120.0,
            "height_pt":80.0
        }),
    )
}

#[test]
fn insert_image_embeds_a_real_part_and_survives_undo_redo_save() {
    for format in ["docx", "odt"] {
        let folder = tempdir().unwrap();
        let (bridge, id) = if format == "docx" {
            open_docx(folder.path(), "picture.docx", &plain_body())
        } else {
            open_odt(folder.path(), "picture.odt", &plain_odt_body())
        };
        let edit = insert_picture(&bridge, id, folder.path(), 0, 0);
        assert_eq!(edit["change"]["structural"], false, "{format}");
        assert_eq!(edit["selection"]["head"]["paragraph"], 0, "{format}");
        assert_eq!(edit["selection"]["head"]["offset_utf16"], 1, "{format}");
        let resource = edit["resource"].as_str().unwrap().to_owned();
        assert_eq!(edit["mime"], "image/png", "{format}");
        if format == "docx" {
            assert_eq!(resource, "word/media/image1.png");
        } else {
            assert!(resource.starts_with("Pictures/"), "{resource}");
        }

        let page = read(
            &bridge,
            id,
            json!({"query":"paragraphs","offset":0,"limit":1}),
        );
        let paragraph = &page["paragraphs"][0];
        assert_eq!(paragraph["utf16Length"], 6, "{format}");
        let image = paragraph["inlines"]
            .as_array()
            .unwrap()
            .iter()
            .find(|inline| inline["kind"] == "image")
            .expect("picture inline")
            .clone();
        assert_eq!(image["startUtf16"], 0);
        assert_eq!(image["endUtf16"], 1);
        assert_eq!(image["resource"], resource.as_str());
        assert_eq!(image["widthPt"], 120.0);
        assert_eq!(image["heightPt"], 80.0);
        assert_eq!(image["missing"], false);

        execute(&bridge, id, json!({"action":"undo"}));
        let undone = read(
            &bridge,
            id,
            json!({"query":"paragraphs","offset":0,"limit":1}),
        );
        assert!(!undone["paragraphs"][0]["inlines"]
            .as_array()
            .unwrap()
            .iter()
            .any(|inline| inline["kind"] == "image"));
        execute(&bridge, id, json!({"action":"redo"}));

        let saved = folder.path().join(format!("picture-saved.{format}"));
        let before_save = read(&bridge, id, json!({"query":"info"}));
        execute(
            &bridge,
            id,
            json!({"action":"snapshot_to","path":folder.path().join(format!("snap.{format}"))}),
        );
        assert_eq!(
            read(&bridge, id, json!({"query":"info"})),
            before_save,
            "{format}"
        );
        execute(&bridge, id, json!({"action":"save_to","path":saved}));
        assert_eq!(part_bytes(&saved, &resource), PNG, "{format}");
        if format == "docx" {
            assert!(read_part(&saved, "[Content_Types].xml").contains("image/png"));
            let rels = read_part(&saved, "word/_rels/document.xml.rels");
            assert!(rels.contains("relationships/image"), "{rels}");
            assert!(rels.contains("media/image1.png"), "{rels}");
        } else {
            let manifest = read_part(&saved, "META-INF/manifest.xml");
            assert!(manifest.contains("image/png"), "{manifest}");
            assert!(manifest.contains(&resource), "{manifest}");
            let xml = read_part(&saved, "content.xml");
            assert!(xml.contains("<draw:frame"), "{xml}");
            assert!(xml.contains(r#"text:anchor-type="as-char""#), "{xml}");
            assert!(
                xml.contains(&format!(r#"xlink:href="{resource}""#)),
                "{xml}"
            );
        }

        let reopened = bridge.open(saved.to_str().unwrap()).unwrap();
        let reopened_page = read(
            &bridge,
            reopened,
            json!({"query":"paragraphs","offset":0,"limit":1}),
        );
        assert!(reopened_page["paragraphs"][0]["inlines"]
            .as_array()
            .unwrap()
            .iter()
            .any(|inline| inline["kind"] == "image" && inline["resource"] == resource.as_str()));
        let target = folder.path().join(format!("exported.{format}.png"));
        execute(
            &bridge,
            reopened,
            json!({"action":"export_media","resource":resource,"path":target}),
        );
        assert_eq!(fs::read(&target).unwrap(), PNG, "{format}");
    }
}

#[test]
fn insert_image_replaces_a_selection_and_keeps_the_container_rule() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path(), "replace.docx", &plain_body());
    let source = folder.path().join("replace.png");
    fs::write(&source, PNG).unwrap();
    let edit = execute(
        &bridge,
        id,
        json!({
            "action":"insert_image",
            "selection":{
                "anchor":{"paragraph":0,"offset_utf16":1},
                "head":{"paragraph":0,"offset_utf16":4}
            },
            "path": source.to_str().unwrap(),
            "mime":"image/png",
            "width_pt":40.0,
            "height_pt":30.0
        }),
    );
    assert_eq!(edit["selection"]["head"]["offset_utf16"], 2);
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
        "I\u{fffc}o"
    );
    let page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    let image = page["paragraphs"][0]["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .find(|inline| inline["kind"] == "image")
        .unwrap()
        .clone();
    assert_eq!(image["startUtf16"], 1);
    assert_eq!(image["endUtf16"], 2);

    // A selection that crosses table cells stays invalid for picture insertion.
    let body = format!(
        "{}{}{}",
        word_paragraph("Top"),
        merged_word_table(),
        word_paragraph("Bottom")
    );
    let (merged, merged_id) = open_docx(folder.path(), "cross.docx", &body);
    assert!(merged
        .execute(
            merged_id,
            &json!({
                "action":"insert_image",
                "selection":{
                    "anchor":{"paragraph":0,"offset_utf16":0},
                    "head":{"paragraph":2,"offset_utf16":0}
                },
                "path": source.to_str().unwrap(),
                "mime":"image/png",
                "width_pt":40.0,
                "height_pt":30.0
            })
            .to_string(),
        )
        .is_err());
}

#[test]
fn set_image_size_rewrites_native_dimensions() {
    for format in ["docx", "odt"] {
        let folder = tempdir().unwrap();
        let (bridge, id) = if format == "docx" {
            open_docx(folder.path(), "size.docx", &plain_body())
        } else {
            open_odt(folder.path(), "size.odt", &plain_odt_body())
        };
        insert_picture(&bridge, id, folder.path(), 0, 0);
        let edit = execute(
            &bridge,
            id,
            json!({"action":"set_image_size","paragraph":0,"offset_utf16":0,"width_pt":90.0,"height_pt":60.0}),
        );
        assert_eq!(edit["change"]["structural"], false, "{format}");
        assert_eq!(edit["change"]["startParagraph"], 0, "{format}");
        assert_eq!(edit["selection"]["anchor"]["offset_utf16"], 0, "{format}");
        assert_eq!(edit["selection"]["head"]["offset_utf16"], 1, "{format}");
        let page = read(
            &bridge,
            id,
            json!({"query":"paragraphs","offset":0,"limit":1}),
        );
        let image = page["paragraphs"][0]["inlines"]
            .as_array()
            .unwrap()
            .iter()
            .find(|inline| inline["kind"] == "image")
            .unwrap()
            .clone();
        assert_eq!(image["widthPt"], 90.0, "{format}");
        assert_eq!(image["heightPt"], 60.0, "{format}");

        let saved = folder.path().join(format!("size-saved.{format}"));
        execute(&bridge, id, json!({"action":"save_to","path":saved}));
        if format == "docx" {
            let xml = read_part(&saved, "word/document.xml");
            assert!(xml.contains(r#"cx="1143000""#), "{xml}");
            assert!(xml.contains(r#"cy="762000""#), "{xml}");
        } else {
            let xml = read_part(&saved, "content.xml");
            assert!(xml.contains(r#"svg:width="90pt""#), "{xml}");
            assert!(xml.contains(r#"svg:height="60pt""#), "{xml}");
        }
        execute(&bridge, id, json!({"action":"undo"}));
        let undone = read(
            &bridge,
            id,
            json!({"query":"paragraphs","offset":0,"limit":1}),
        );
        let restored = undone["paragraphs"][0]["inlines"]
            .as_array()
            .unwrap()
            .iter()
            .find(|inline| inline["kind"] == "image")
            .unwrap()
            .clone();
        assert_eq!(restored["widthPt"], 120.0, "{format}");
        assert_eq!(restored["heightPt"], 80.0, "{format}");
    }
}

fn insert_picture_file(
    bridge: &OfficeBridge,
    id: i64,
    path: &Path,
    paragraph: usize,
    offset: usize,
) -> Value {
    execute(
        bridge,
        id,
        json!({
            "action":"insert_image",
            "selection":{
                "anchor":{"paragraph":paragraph,"offset_utf16":offset},
                "head":{"paragraph":paragraph,"offset_utf16":offset}
            },
            "path": path.to_str().unwrap(),
            "mime":"image/png",
            "width_pt":60.0,
            "height_pt":40.0
        }),
    )
}

#[test]
fn two_pictures_keep_distinct_parts_relationships_and_bytes() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path(), "two.docx", &plain_body());
    let first = folder.path().join("first.png");
    let second = folder.path().join("second.png");
    const FIRST: &[u8] = b"\x89PNG\r\n\x1a\nfirst-picture";
    const SECOND: &[u8] = b"\x89PNG\r\n\x1a\nsecond-picture";
    fs::write(&first, FIRST).unwrap();
    fs::write(&second, SECOND).unwrap();

    let one = insert_picture_file(&bridge, id, &first, 0, 0);
    let two = insert_picture_file(&bridge, id, &second, 0, 6);
    let first_resource = one["resource"].as_str().unwrap().to_owned();
    let second_resource = two["resource"].as_str().unwrap().to_owned();
    assert_ne!(first_resource, second_resource, "parts never collide");

    let page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    let images: Vec<Value> = page["paragraphs"][0]["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|inline| inline["kind"] == "image")
        .cloned()
        .collect();
    assert_eq!(images.len(), 2);
    assert_eq!(images[0]["resource"], first_resource.as_str());
    assert_eq!(images[1]["resource"], second_resource.as_str());

    let saved = folder.path().join("two-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    assert_eq!(part_bytes(&saved, &first_resource), FIRST);
    assert_eq!(part_bytes(&saved, &second_resource), SECOND);
    let relationships = read_part(&saved, "word/_rels/document.xml.rels");
    assert!(
        relationships.contains(&r#"Id="rId1""#.to_owned()),
        "{relationships}"
    );
    assert!(
        relationships.contains(&r#"Id="rId2""#.to_owned()),
        "{relationships}"
    );
    assert!(
        relationships.contains("media/image1.png"),
        "{relationships}"
    );
    assert!(
        relationships.contains("media/image2.png"),
        "{relationships}"
    );
    let xml = read_part(&saved, "word/document.xml");
    assert_eq!(xml.matches("<w:drawing>").count(), 2);
    assert!(
        xml.contains("<a:stretch><a:fillRect/></a:stretch>"),
        "{xml}"
    );
    assert!(xml.contains(r#"<a:prstGeom prst="rect">"#), "{xml}");
    assert_eq!(
        xml.matches(r#"cx="762000""#).count(),
        4,
        "two extents per picture"
    );
    assert_eq!(xml.matches(r#"cy="508000""#).count(), 4);

    execute(&bridge, id, json!({"action":"undo"}));
    let undone_page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    assert_eq!(
        undone_page["paragraphs"][0]["inlines"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|inline| inline["kind"] == "image")
            .count(),
        1
    );
    execute(&bridge, id, json!({"action":"redo"}));

    let reopened = bridge.open(saved.to_str().unwrap()).unwrap();
    let reopened_page = read(
        &bridge,
        reopened,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    let resources: Vec<String> = reopened_page["paragraphs"][0]["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|inline| inline["kind"] == "image")
        .map(|inline| inline["resource"].as_str().unwrap().to_owned())
        .collect();
    assert_eq!(
        resources,
        vec![first_resource.clone(), second_resource.clone()]
    );
    let exported_first = folder.path().join("export-first.png");
    let exported_second = folder.path().join("export-second.png");
    execute(
        &bridge,
        reopened,
        json!({"action":"export_media","resource":first_resource,"path":exported_first}),
    );
    execute(
        &bridge,
        reopened,
        json!({"action":"export_media","resource":second_resource,"path":exported_second}),
    );
    assert_eq!(fs::read(exported_first).unwrap(), FIRST);
    assert_eq!(fs::read(exported_second).unwrap(), SECOND);
}

#[test]
fn picture_split_preserves_alias_run_properties_controls_and_unknown_markup() {
    let folder = tempdir().unwrap();
    let path = folder.path().join("alias.docx");
    let document = format!(
        r#"<x:document xmlns:x="{WORD_NS}" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><x:body><x:p><x:r x:rsidR="00AB"><x:rPr><x:b/></x:rPr><x:t>Ab</x:t><x:tab/><x:t>Cd</x:t><x:customSub/></x:r></x:p></x:body></x:document>"#
    );
    write_package(
        &path,
        &[
            ("[Content_Types].xml", DOCX_TYPES.as_bytes()),
            ("_rels/.rels", DOCX_ROOT_RELS.as_bytes()),
            ("word/document.xml", document.as_bytes()),
            ("word/_rels/document.xml.rels", DOCX_EMPTY_RELS.as_bytes()),
        ],
    );
    let bridge = OfficeBridge::default();
    let id = bridge.open(path.to_str().unwrap()).unwrap();
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
        "Ab\tCd"
    );
    let source = folder.path().join("alias.png");
    fs::write(&source, PNG).unwrap();
    insert_picture_file(&bridge, id, &source, 0, 1);
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
        "A\u{fffc}b\tCd"
    );
    let saved = folder.path().join("alias-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    let xml = read_part(&saved, "word/document.xml");
    roxmltree::Document::parse(&xml).expect("split run keeps valid XML");
    assert_eq!(
        xml.matches(r#"x:rsidR="00AB""#).count(),
        2,
        "run attributes kept"
    );
    assert_eq!(
        xml.matches("<x:rPr>").count(),
        2,
        "properties on both halves"
    );
    assert!(xml.contains("<x:tab/>"), "control element kept");
    assert!(xml.contains("<x:customSub/>"), "unknown child kept");
    let drawing = xml.find("<w:drawing>").expect("picture inserted");
    assert!(xml[..drawing].contains("<x:t>A</x:t>"));
    assert!(xml[drawing..].contains("<x:t>b</x:t>"));
    let reopened = bridge.open(saved.to_str().unwrap()).unwrap();
    assert_eq!(
        read(
            &bridge,
            reopened,
            json!({"query":"paragraph_text","paragraph":0})
        )["text"],
        "A\u{fffc}b\tCd"
    );
}

#[test]
fn resizing_updates_frame_and_picture_geometry_and_keeps_transforms() {
    let folder = tempdir().unwrap();
    let path = folder.path().join("geometry.docx");
    let document = format!(
        r#"<w:document {}><w:body><w:p><w:r><w:t>P</w:t></w:r><w:r><w:drawing><wp:inline><wp:extent cx="1524000" cy="1016000"/><wp:docPr id="7" name="Picture 7"/><a:graphic><a:graphicData><pic:pic><pic:nvPicPr><pic:cNvPr id="7" name="p.png"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="rId7"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill><pic:spPr><a:xfrm rot="1800000"><a:off x="0" y="0"/><a:ext cx="1524000" cy="1016000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p></w:body></w:document>"#,
        docx_namespaces()
    );
    write_package(
        &path,
        &[
            ("[Content_Types].xml", DOCX_TYPES.as_bytes()),
            ("_rels/.rels", DOCX_ROOT_RELS.as_bytes()),
            ("word/document.xml", document.as_bytes()),
            ("word/_rels/document.xml.rels", DOCX_EMPTY_RELS.as_bytes()),
        ],
    );
    let bridge = OfficeBridge::default();
    let id = bridge.open(path.to_str().unwrap()).unwrap();
    execute(
        &bridge,
        id,
        json!({"action":"set_image_size","paragraph":0,"offset_utf16":1,"width_pt":90.0,"height_pt":60.0}),
    );
    let saved = folder.path().join("geometry-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    let xml = read_part(&saved, "word/document.xml");
    assert_eq!(
        xml.matches(r#"cx="1143000""#).count(),
        2,
        "frame and picture width"
    );
    assert_eq!(
        xml.matches(r#"cy="762000""#).count(),
        2,
        "frame and picture height"
    );
    assert!(
        xml.contains(r#"rot="1800000""#),
        "other transform attributes kept"
    );
}

#[test]
fn undo_then_save_leaves_no_unreferenced_media_in_the_package() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path(), "leak.docx", &plain_body());
    let edit = insert_picture(&bridge, id, folder.path(), 0, 0);
    let resource = edit["resource"].as_str().unwrap().to_owned();
    execute(&bridge, id, json!({"action":"undo"}));

    let saved = folder.path().join("leak-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    let mut archive = zip::ZipArchive::new(fs::File::open(&saved).unwrap()).unwrap();
    let entry = archive.by_name(&resource);
    assert!(entry.is_err(), "undone picture leaves no media part");
    drop(entry);
    let relationships = read_part(&saved, "word/_rels/document.xml.rels");
    assert!(
        !relationships.contains("media/image1.png"),
        "no dangling relationship: {relationships}"
    );

    execute(&bridge, id, json!({"action":"redo"}));
    let restored = folder.path().join("leak-redo.docx");
    execute(&bridge, id, json!({"action":"save_to","path":restored}));
    assert_eq!(part_bytes(&restored, &resource), PNG);
}

fn assert_no_nested_runs(xml: &str) {
    let parsed = roxmltree::Document::parse(xml).expect("saved XML parses");
    for node in parsed
        .descendants()
        .filter(|node| node.has_tag_name((WORD_NS, "r")))
    {
        assert!(
            !node
                .ancestors()
                .skip(1)
                .any(|ancestor| ancestor.has_tag_name((WORD_NS, "r"))),
            "word runs must never nest"
        );
    }
}

#[test]
fn picture_edges_split_at_the_run_level_for_empty_controls_and_pictures() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path(), "edges.docx", "<w:p/>");
    let mut resources = Vec::new();
    for offset in [0usize, 1, 0, 2] {
        let edit = insert_picture(&bridge, id, folder.path(), 0, offset);
        resources.push(edit["resource"].as_str().unwrap().to_owned());
    }
    resources.sort_unstable();
    resources.dedup();
    assert_eq!(resources.len(), 4, "every picture owns a fresh part");
    let page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    assert_eq!(
        page["paragraphs"][0]["inlines"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|inline| inline["kind"] == "image")
            .count(),
        4
    );
    let empty_saved = folder.path().join("edges-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":empty_saved}));
    let xml = read_part(&empty_saved, "word/document.xml");
    assert_no_nested_runs(&xml);
    assert_eq!(xml.matches("<w:drawing>").count(), 4);

    let tab = open_docx(
        folder.path(),
        "tab.docx",
        "<w:p><w:r><w:t>A</w:t><w:tab/><w:t>B</w:t></w:r></w:p>",
    );
    insert_picture(&tab.0, tab.1, folder.path(), 0, 1);
    let after_tab = insert_picture(&tab.0, tab.1, folder.path(), 0, 3);
    assert!(after_tab["resource"].is_string());
    assert_eq!(
        read(
            &tab.0,
            tab.1,
            json!({"query":"paragraph_text","paragraph":0})
        )["text"],
        "A\u{fffc}\t\u{fffc}B"
    );
    let tab_saved = folder.path().join("tab-saved.docx");
    execute(&tab.0, tab.1, json!({"action":"save_to","path":tab_saved}));
    let tab_xml = read_part(&tab_saved, "word/document.xml");
    assert_no_nested_runs(&tab_xml);
    assert!(tab_xml.contains("<w:tab/>"), "tab element kept");
}

#[test]
fn picture_split_preserves_edge_spaces_with_xml_space() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(
        folder.path(),
        "space.docx",
        "<w:p><w:r><w:t>Hello world</w:t></w:r></w:p>",
    );
    insert_picture(&bridge, id, folder.path(), 0, 5);
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
        "Hello\u{fffc} world"
    );
    let saved = folder.path().join("space-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    let xml = read_part(&saved, "word/document.xml");
    assert!(
        xml.contains(r#"<w:t xml:space="preserve"> world</w:t>"#),
        "edge space keeps xml:space: {xml}"
    );
}

#[test]
fn undo_then_new_picture_never_reuses_a_cached_resource() {
    const FIRST: &[u8] = b"\x89PNG\r\n\x1a\nfirst-picture";
    const SECOND: &[u8] = b"\x89PNG\r\n\x1a\nsecond-picture";
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path(), "reuse.docx", &plain_body());
    let first_path = folder.path().join("first.png");
    fs::write(&first_path, FIRST).unwrap();
    let first = insert_picture_file(&bridge, id, &first_path, 0, 0);
    let first_resource = first["resource"].as_str().unwrap().to_owned();
    let exported = folder.path().join("first-out.png");
    execute(
        &bridge,
        id,
        json!({"action":"export_media","resource":first_resource,"path":exported}),
    );
    assert_eq!(fs::read(&exported).unwrap(), FIRST);

    execute(&bridge, id, json!({"action":"undo"}));
    let second_path = folder.path().join("second.png");
    fs::write(&second_path, SECOND).unwrap();
    let second = insert_picture_file(&bridge, id, &second_path, 0, 0);
    let second_resource = second["resource"].as_str().unwrap().to_owned();
    assert_ne!(
        second_resource, first_resource,
        "a cached resource URL must never point at different bytes"
    );
    let exported_second = folder.path().join("second-out.png");
    execute(
        &bridge,
        id,
        json!({"action":"export_media","resource":second_resource,"path":exported_second}),
    );
    assert_eq!(fs::read(&exported_second).unwrap(), SECOND);

    let saved = folder.path().join("reuse-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    assert_eq!(part_bytes(&saved, &second_resource), SECOND);
    let mut archive = zip::ZipArchive::new(fs::File::open(&saved).unwrap()).unwrap();
    let stale = archive.by_name(&first_resource);
    assert!(stale.is_err(), "the undone part stays out of the package");
}
