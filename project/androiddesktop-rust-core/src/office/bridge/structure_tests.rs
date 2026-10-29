//! Block structure, image atom and media export contract tests.
//!
//! Images occupy one UTF-16 object character so a caret before and after a
//! picture are different positions. Structure output names real XML containers
//! and resolves merged cells into `colSpan`/`rowSpan` plus covered cells.

use super::super::package::{TEXT_NS, WORD_NS};
use super::*;

const ODT_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
use serde_json::json;
use std::fs;
use std::io::Write;
use std::path::Path;
use tempfile::tempdir;
use zip::write::SimpleFileOptions;
use zip::ZipWriter;

const PNG: &[u8] = b"\x89PNG\r\n\x1a\nfixture-media-bytes";

const CONTENT_TYPES: &str = r#"<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="png" ContentType="image/png"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"#;

const ROOT_RELS: &str = r#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"#;

const DOCX_RELS: &str = r#"<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId7" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/image1.png"/></Relationships>"#;

const ODT_MANIFEST: &str = r#"<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3"><manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text"/><manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/><manifest:file-entry manifest:full-path="Pictures/1000.png" manifest:media-type="image/png"/></manifest:manifest>"#;

fn write_package(path: &Path, parts: &[(&str, &[u8])]) {
    let mut archive = ZipWriter::new(fs::File::create(path).unwrap());
    let options = SimpleFileOptions::default();
    for (name, bytes) in parts {
        archive.start_file(*name, options).unwrap();
        archive.write_all(bytes).unwrap();
    }
    archive.finish().unwrap();
}

fn docx_document() -> String {
    format!(
        r#"<w:document xmlns:w="{WORD_NS}" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><w:body><w:p><w:r><w:t>Intro</w:t></w:r><w:r><w:drawing><wp:inline><wp:extent cx="1524000" cy="1016000"/><wp:docPr id="1" name="Picture 1" descr="示例图片"/><a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic><pic:nvPicPr><pic:cNvPr id="1" name="image1.png"/><pic:cNvPicPr/></pic:nvPicPr><pic:blipFill><a:blip r:embed="rId7"/></pic:blipFill><pic:spPr/></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r><w:r><w:t>Tail</w:t></w:r><w:r><w:pict><w:txbxContent><w:p><w:r><w:t>Box</w:t></w:r></w:p></w:txbxContent></w:pict></w:r></w:p><w:tbl><w:tblGrid><w:gridCol/><w:gridCol/><w:gridCol/></w:tblGrid><w:tr><w:tc><w:tcPr><w:gridSpan w:val="1"/><w:vMerge w:val="restart"/></w:tcPr><w:p><w:r><w:t>A</w:t></w:r></w:p><w:p><w:r><w:t>B</w:t></w:r></w:p></w:tc><w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr><w:p><w:r><w:t>C</w:t></w:r></w:p></w:tc></w:tr><w:tr><w:tc><w:tcPr><w:vMerge/></w:tcPr><w:p><w:r><w:t>D</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>E</w:t></w:r></w:p></w:tc></w:tr></w:tbl><w:p><w:r><w:t>Last</w:t></w:r></w:p></w:body></w:document>"#
    )
}

fn open_docx(folder: &Path) -> (OfficeBridge, i64) {
    let path = folder.join("structure.docx");
    let document = docx_document();
    write_package(
        &path,
        &[
            ("[Content_Types].xml", CONTENT_TYPES.as_bytes()),
            ("_rels/.rels", ROOT_RELS.as_bytes()),
            ("word/document.xml", document.as_bytes()),
            ("word/_rels/document.xml.rels", DOCX_RELS.as_bytes()),
            ("word/media/image1.png", PNG),
            ("word/media/unused.bin", b"unused"),
        ],
    );
    let bridge = OfficeBridge::default();
    let id = bridge.open(path.to_str().unwrap()).unwrap();
    (bridge, id)
}

fn open_docx_with(
    folder: &Path,
    name: &str,
    document: &str,
    relationships: &str,
) -> (OfficeBridge, i64) {
    let path = folder.join(name);
    write_package(
        &path,
        &[
            ("[Content_Types].xml", CONTENT_TYPES.as_bytes()),
            ("_rels/.rels", ROOT_RELS.as_bytes()),
            ("word/document.xml", document.as_bytes()),
            ("word/_rels/document.xml.rels", relationships.as_bytes()),
            ("word/media/image1.png", PNG),
        ],
    );
    let bridge = OfficeBridge::default();
    let id = bridge.open(path.to_str().unwrap()).unwrap();
    (bridge, id)
}

fn open_odt(folder: &Path) -> (OfficeBridge, i64) {
    let path = folder.join("structure.odt");
    let document = format!(
        r#"<office:document-content xmlns:office="{ODT_NS}" xmlns:text="{TEXT_NS}" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0" xmlns:xlink="http://www.w3.org/1999/xlink"><office:body><office:text><text:p>Intro<draw:frame svg:width="4cm" svg:height="2cm"><svg:title>图</svg:title><draw:image xlink:href="Pictures/1000.png"/></draw:frame>Tail</text:p><table:table><table:table-column table:number-columns-repeated="2"/><table:table-row><table:table-cell table:number-rows-spanned="2"><text:p>M</text:p><text:p>N</text:p></table:table-cell><table:table-cell table:number-columns-spanned="2"><text:p>O</text:p></table:table-cell></table:table-row><table:table-row><table:covered-table-cell><text:p>P</text:p></table:covered-table-cell><table:table-cell><text:p>Q</text:p></table:table-cell></table:table-row></table:table><text:p>Box<draw:frame><draw:text-box><text:p>Inner</text:p></draw:text-box></draw:frame></text:p></office:text></office:body></office:document-content>"#
    );
    write_package(
        &path,
        &[
            ("mimetype", b"application/vnd.oasis.opendocument.text"),
            ("content.xml", document.as_bytes()),
            ("META-INF/manifest.xml", ODT_MANIFEST.as_bytes()),
            ("Pictures/1000.png", PNG),
        ],
    );
    let bridge = OfficeBridge::default();
    let id = bridge.open(path.to_str().unwrap()).unwrap();
    (bridge, id)
}

fn read(bridge: &OfficeBridge, id: i64, request: Value) -> Value {
    serde_json::from_str(&bridge.query(id, &request.to_string()).unwrap()).unwrap()
}

fn execute(bridge: &OfficeBridge, id: i64, request: Value) -> Value {
    serde_json::from_str(&bridge.execute(id, &request.to_string()).unwrap()).unwrap()
}

/// Every paragraph index in the document must appear in the block tree once.
fn paragraph_indices(blocks: &Value, found: &mut Vec<u64>) {
    for block in blocks.as_array().expect("blocks array") {
        match block["kind"].as_str().expect("block kind") {
            "paragraph" => found.push(block["paragraph"].as_u64().expect("paragraph index")),
            "table" => {
                for row in block["rows"].as_array().expect("rows") {
                    for cell in row["cells"].as_array().expect("cells") {
                        paragraph_indices(&cell["blocks"], found);
                    }
                }
            }
            other => {
                assert_eq!(other, "container", "unexpected block kind");
                assert!(block["role"].is_string(), "container keeps its role");
                paragraph_indices(&block["blocks"], found);
            }
        }
    }
}

#[test]
fn structure_reports_docx_table_merge_textbox_and_image_atom() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path());
    let structure = read(&bridge, id, json!({"query":"structure"}));
    let blocks = &structure["blocks"];
    assert_eq!(structure["revision"], 0);
    assert_eq!(
        blocks,
        &json!([
            {"kind":"paragraph","paragraph":0},
            {"kind":"container","role":"textBox","ownerParagraph":0,"blocks":[{"kind":"paragraph","paragraph":1}]},
            {"kind":"table","rows":[
                {"cells":[
                    {"colSpan":1,"rowSpan":2,"blocks":[{"kind":"paragraph","paragraph":2},{"kind":"paragraph","paragraph":3}]},
                    {"colSpan":2,"rowSpan":1,"blocks":[{"kind":"paragraph","paragraph":4}]}
                ]},
                {"cells":[
                    {"colSpan":1,"rowSpan":1,"covered":true,"blocks":[{"kind":"paragraph","paragraph":5}]},
                    {"colSpan":1,"rowSpan":1,"blocks":[{"kind":"paragraph","paragraph":6}]}
                ]}
            ]},
            {"kind":"paragraph","paragraph":7}
        ])
    );

    let total = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":100}),
    )["total"]
        .as_u64()
        .unwrap();
    let mut found = Vec::new();
    paragraph_indices(blocks, &mut found);
    found.sort_unstable();
    assert_eq!(found, (0..total).collect::<Vec<_>>());

    let page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    let first = &page["paragraphs"][0];
    assert_eq!(first["utf16Length"], 10);
    assert_eq!(first["runs"].as_array().unwrap().len(), 3);
    let image = first["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .find(|inline| inline["kind"] == "image")
        .expect("paragraph exposes its image inline")
        .clone();
    assert_eq!(image["startUtf16"], 5);
    assert_eq!(image["endUtf16"], 6);
    assert_eq!(image["resource"], "word/media/image1.png");
    assert_eq!(image["run"], 1);
    assert_eq!(image["mime"], "image/png");
    assert_eq!(image["widthPt"], 120.0);
    assert_eq!(image["heightPt"], 80.0);
    assert_eq!(image["alt"], "示例图片");
    assert_eq!(image["missing"], false);
    let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(text, "Intro\u{fffc}Tail");
}

#[test]
fn structure_reports_odt_covered_cells_repeat_metadata_and_image() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_odt(folder.path());
    let structure = read(&bridge, id, json!({"query":"structure"}));
    assert_eq!(
        structure["blocks"],
        json!([
            {"kind":"paragraph","paragraph":0},
            {"kind":"table","rows":[
                {"cells":[
                    {"colSpan":1,"rowSpan":2,"blocks":[{"kind":"paragraph","paragraph":1},{"kind":"paragraph","paragraph":2}]},
                    {"colSpan":2,"rowSpan":1,"blocks":[{"kind":"paragraph","paragraph":3}]}
                ]},
                {"cells":[
                    {"colSpan":1,"rowSpan":1,"covered":true,"blocks":[{"kind":"paragraph","paragraph":4}]},
                    {"colSpan":1,"rowSpan":1,"blocks":[{"kind":"paragraph","paragraph":5}]}
                ]}
            ]},
            {"kind":"paragraph","paragraph":6},
            {"kind":"container","role":"textBox","ownerParagraph":6,"blocks":[{"kind":"paragraph","paragraph":7}]}
        ])
    );
    let total = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":100}),
    )["total"]
        .as_u64()
        .unwrap();
    let mut found = Vec::new();
    paragraph_indices(&structure["blocks"], &mut found);
    found.sort_unstable();
    assert_eq!(found, (0..total).collect::<Vec<_>>());

    let page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    let first = &page["paragraphs"][0];
    assert_eq!(first["utf16Length"], 10);
    let image = first["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .find(|inline| inline["kind"] == "image")
        .expect("ODT frame is an image inline")
        .clone();
    assert_eq!(image["startUtf16"], 5);
    assert_eq!(image["endUtf16"], 6);
    assert_eq!(image["resource"], "Pictures/1000.png");
    assert_eq!(image["mime"], "image/png");
    assert!((image["widthPt"].as_f64().unwrap() - 113.39).abs() < 0.05);
    assert!((image["heightPt"].as_f64().unwrap() - 56.69).abs() < 0.05);
    assert_eq!(image["alt"], "图");
    assert_eq!(image["missing"], false);

    let target = folder.path().join("1000.png");
    let exported = execute(
        &bridge,
        id,
        json!({"action":"export_media","resource":"Pictures/1000.png","path":target}),
    );
    assert_eq!(exported["bytes"], PNG.len());
    assert_eq!(exported["mime"], "image/png");
    assert_eq!(fs::read(&target).unwrap(), PNG);
}

#[test]
fn image_object_character_keeps_caret_positions_and_undo_restores_picture() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path());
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
    let start = image["startUtf16"].as_u64().unwrap() as usize;
    let end = image["endUtf16"].as_u64().unwrap() as usize;
    assert_eq!(end - start, 1, "the picture owns one object character");

    execute(
        &bridge,
        id,
        json!({"action":"replace_text_range","paragraph":0,"start_utf16":start,"end_utf16":start,"text":"X"}),
    );
    let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(text, "IntroX\u{fffc}Tail");

    execute(
        &bridge,
        id,
        json!({"action":"replace_text_range","paragraph":0,"start_utf16":end + 1,"end_utf16":end + 1,"text":"Y"}),
    );
    let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(text, "IntroX\u{fffc}YTail");

    let saved = folder.path().join("edited.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    let xml = read_part(&saved, "word/document.xml");
    let opening = xml.find("<w:drawing").expect("drawing kept");
    let closing = xml.find("</w:drawing>").expect("drawing closed") + "</w:drawing>".len();
    assert!(
        xml[..opening].contains('X'),
        "typing before the picture stays left"
    );
    assert!(
        xml[closing..].contains('Y'),
        "typing after the picture stays right"
    );

    execute(
        &bridge,
        id,
        json!({"action":"replace_text_range","paragraph":0,"start_utf16":start + 1,"end_utf16":end + 1,"text":""}),
    );
    let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(text, "IntroXYTail");
    execute(&bridge, id, json!({"action":"undo"}));
    let restored = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    assert!(restored["paragraphs"][0]["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .any(|inline| inline["kind"] == "image"));
    let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(text, "IntroX\u{fffc}YTail");

    let final_path = folder.path().join("final.docx");
    execute(&bridge, id, json!({"action":"save_to","path":final_path}));
    let mut archive = zip::ZipArchive::new(fs::File::open(&final_path).unwrap()).unwrap();
    let mut media = Vec::new();
    std::io::Read::read_to_end(
        &mut archive.by_name("word/media/image1.png").unwrap(),
        &mut media,
    )
    .unwrap();
    assert_eq!(media, PNG);
}

fn read_part(path: &Path, part: &str) -> String {
    let mut archive = zip::ZipArchive::new(fs::File::open(path).unwrap()).unwrap();
    let mut text = String::new();
    std::io::Read::read_to_string(&mut archive.by_name(part).unwrap(), &mut text).unwrap();
    text
}

#[test]
fn export_media_writes_referenced_bytes_without_touching_document_state() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path());
    let before = read(&bridge, id, json!({"query":"info"}));
    let target = folder.path().join("image1.png");
    let response = execute(
        &bridge,
        id,
        json!({"action":"export_media","resource":"word/media/image1.png","path":target}),
    );
    assert_eq!(response["ok"], true);
    assert_eq!(response["resource"], "word/media/image1.png");
    assert_eq!(response["mime"], "image/png");
    assert_eq!(response["bytes"], PNG.len());
    assert_eq!(response["dirty"], before["dirty"]);
    assert_eq!(response["revision"], before["revision"]);
    assert_eq!(response["path"], before["path"]);
    assert_eq!(fs::read(&target).unwrap(), PNG);
    assert_eq!(read(&bridge, id, json!({"query":"info"})), before);
}

#[test]
fn export_media_rejects_unreferenced_traversal_missing_and_external_resources() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path());
    let target = folder.path().join("out.bin");
    for resource in [
        "word/media/unused.bin",
        "word/document.xml",
        "../escape.png",
        "word/../word/media/image1.png",
        "word/media/missing.png",
        "https://example.com/image.png",
    ] {
        let error = bridge
            .execute(
                id,
                &json!({"action":"export_media","resource":resource,"path":target}).to_string(),
            )
            .expect_err(resource);
        assert!(!error.is_empty(), "{resource} is rejected");
        assert!(!target.exists(), "{resource} never writes");
    }
}

#[test]
fn command_responses_report_whether_the_block_tree_changed() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path());
    let text = execute(
        &bridge,
        id,
        json!({"action":"replace_run_text","paragraph":7,"run":0,"text":"Changed"}),
    );
    assert_eq!(text["change"]["structural"], false);
    let inserted = execute(
        &bridge,
        id,
        json!({"action":"insert_paragraph_before","paragraph":7,"text":"New"}),
    );
    assert_eq!(inserted["change"]["structural"], true);
    let structural = read(&bridge, id, json!({"query":"structure"}));
    assert_eq!(
        structural["revision"].as_u64().unwrap(),
        inserted["revision"].as_u64().unwrap()
    );
    let undo = execute(&bridge, id, json!({"action":"undo"}));
    assert_eq!(undo["change"]["structural"], true);
}

fn docx_namespaces() -> String {
    format!(
        r#"xmlns:w="{WORD_NS}" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture""#
    )
}

fn drawing(extent: (&str, &str), description: &str) -> String {
    format!(
        r#"<w:drawing><wp:inline><wp:extent cx="{}" cy="{}"/><wp:docPr id="1" name="Picture 1" descr="{}"/><a:graphic><a:graphicData><pic:pic><pic:blipFill><a:blip r:embed="rId7"/></pic:blipFill></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing>"#,
        extent.0, extent.1, description
    )
}

#[test]
fn picture_and_text_share_one_run_without_losing_atomic_edits() {
    let folder = tempdir().unwrap();
    let document = format!(
        r#"<w:document {}><w:body><w:p><w:r><w:t>A</w:t>{}</w:r><w:r><w:t>B</w:t></w:r></w:p></w:body></w:document>"#,
        docx_namespaces(),
        drawing(("12700", "25400"), "混排")
    );
    let (bridge, id) = open_docx_with(folder.path(), "mixed.docx", &document, DOCX_RELS);
    let page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    let paragraph = &page["paragraphs"][0];
    assert_eq!(paragraph["utf16Length"], 3);
    assert_eq!(paragraph["runs"].as_array().unwrap().len(), 3);
    assert_eq!(paragraph["runs"][1]["text"], "");
    let image = paragraph["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .find(|inline| inline["kind"] == "image")
        .expect("shared-run picture")
        .clone();
    assert_eq!(image["run"], 1);
    assert_eq!(image["startUtf16"], 1);
    assert_eq!(image["endUtf16"], 2);
    assert_eq!(image["widthPt"], 1.0);
    assert_eq!(image["heightPt"], 2.0);
    assert_eq!(image["alt"], "混排");

    execute(
        &bridge,
        id,
        json!({"action":"replace_text_range","paragraph":0,"start_utf16":1,"end_utf16":1,"text":"X"}),
    );
    execute(
        &bridge,
        id,
        json!({"action":"replace_text_range","paragraph":0,"start_utf16":3,"end_utf16":3,"text":"Y"}),
    );
    let text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"]
        .as_str()
        .unwrap()
        .to_owned();
    assert_eq!(text, "AX\u{fffc}YB");
    let saved = folder.path().join("mixed-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    let xml = read_part(&saved, "word/document.xml");
    let opening = xml.find("<w:drawing").unwrap();
    let closing = xml.find("</w:drawing>").unwrap() + "</w:drawing>".len();
    assert!(xml[..opening].contains("AX"));
    assert!(
        xml[closing..].contains(">Y<"),
        "typing after the picture stays right"
    );
}

#[test]
fn missing_picture_resource_stays_a_placeholder_without_network_access() {
    let folder = tempdir().unwrap();
    let document = format!(
        r#"<w:document {}><w:body><w:p><w:r><w:t>Intro</w:t></w:r><w:r><w:drawing><wp:inline><wp:extent cx="1524000" cy="1016000"/><wp:docPr id="1" name="Picture 1" descr="丢失"/><a:graphic><a:graphicData><pic:pic><pic:blipFill><a:blip r:embed="rId99"/></pic:blipFill></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p></w:body></w:document>"#,
        docx_namespaces()
    );
    let (bridge, id) = open_docx_with(folder.path(), "missing.docx", &document, DOCX_RELS);
    let page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    let paragraph = &page["paragraphs"][0];
    assert_eq!(paragraph["utf16Length"], 6);
    let image = paragraph["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .find(|inline| inline["kind"] == "image")
        .expect("unresolved drawing is still an object character")
        .clone();
    assert_eq!(image["startUtf16"], 5);
    assert_eq!(image["endUtf16"], 6);
    assert_eq!(image["resource"], Value::Null);
    assert_eq!(image["missing"], true);
    let target = folder.path().join("missing.png");
    assert!(bridge
        .execute(
            id,
            &json!({"action":"export_media","resource":"word/media/image1.png","path":target})
                .to_string(),
        )
        .is_err());
    let saved = folder.path().join("missing-saved.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    assert!(read_part(&saved, "word/document.xml").contains(r#"r:embed="rId99""#));
}

#[test]
fn splitting_a_paragraph_with_a_text_box_reports_the_real_caret_paragraph() {
    let folder = tempdir().unwrap();
    let document = format!(
        r#"<w:document {}><w:body><w:p><w:r><w:pict><w:txbxContent><w:p><w:r><w:t>Box</w:t></w:r></w:p></w:txbxContent></w:pict></w:r><w:r><w:t>Intro</w:t></w:r></w:p><w:p><w:r><w:t>Second</w:t></w:r></w:p></w:body></w:document>"#,
        docx_namespaces()
    );
    let (bridge, id) = open_docx_with(folder.path(), "textbox-split.docx", &document, DOCX_RELS);
    let before = read(&bridge, id, json!({"query":"structure"}));
    assert_eq!(
        before["blocks"],
        json!([
            {"kind":"paragraph","paragraph":0},
            {"kind":"container","role":"textBox","ownerParagraph":0,"blocks":[{"kind":"paragraph","paragraph":1}]},
            {"kind":"paragraph","paragraph":2}
        ])
    );
    let edit = execute(
        &bridge,
        id,
        json!({
            "action":"replace_selection",
            "selection":{
                "anchor":{"paragraph":0,"offset_utf16":2},
                "head":{"paragraph":0,"offset_utf16":2}
            },
            "text":"A\nB"
        }),
    );
    assert_eq!(edit["change"]["structural"], true);
    assert_eq!(edit["change"]["startParagraph"], 0);
    assert_eq!(edit["change"]["insertedParagraphs"], 2);
    // The text box paragraph keeps index 1, so the caret belongs to paragraph 2.
    assert_eq!(edit["selection"]["head"]["paragraph"], 2);
    assert_eq!(edit["selection"]["head"]["offset_utf16"], 1);
    let after = read(&bridge, id, json!({"query":"structure"}));
    assert_eq!(
        after["blocks"],
        json!([
            {"kind":"paragraph","paragraph":0},
            {"kind":"container","role":"textBox","ownerParagraph":0,"blocks":[{"kind":"paragraph","paragraph":1}]},
            {"kind":"paragraph","paragraph":2},
            {"kind":"paragraph","paragraph":3}
        ])
    );
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":2}))["text"],
        "Btro"
    );
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
        "InA"
    );
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":1}))["text"],
        "Box"
    );
}

#[test]
fn selection_style_crosses_cells_and_body_without_changing_topology() {
    let folder = tempdir().unwrap();
    let (bridge, id) = open_docx(folder.path());
    let before = read(&bridge, id, json!({"query":"structure"}));
    let body_text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"]
        .as_str()
        .unwrap()
        .to_owned();
    let cell_text = read(&bridge, id, json!({"query":"paragraph_text","paragraph":4}))["text"]
        .as_str()
        .unwrap()
        .to_owned();
    let styled = execute(
        &bridge,
        id,
        json!({
            "action":"apply_selection_style",
            "selection":{
                "anchor":{"paragraph":0,"offset_utf16":0},
                "head":{"paragraph":4,"offset_utf16":1}
            },
            "style":{"bold":true}
        }),
    );
    assert_eq!(styled["change"]["structural"], false);
    assert_eq!(styled["change"]["removedParagraphs"], 0);
    assert_eq!(styled["change"]["insertedParagraphs"], 0);
    let after = read(&bridge, id, json!({"query":"structure"}));
    assert_eq!(
        after["blocks"], before["blocks"],
        "table and paragraph topology"
    );
    let page = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    assert_eq!(
        page["paragraphs"][0]["runs"][0]["computedStyle"]["bold"],
        true
    );
    let cell = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":4,"limit":1}),
    );
    assert_eq!(
        cell["paragraphs"][0]["runs"][0]["computedStyle"]["bold"],
        true
    );
    let image = page["paragraphs"][0]["inlines"]
        .as_array()
        .unwrap()
        .iter()
        .find(|inline| inline["kind"] == "image")
        .expect("picture survives formatting")
        .clone();
    assert_eq!(image["startUtf16"], 5);
    assert_eq!(image["endUtf16"], 6);
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":0}))["text"],
        body_text
    );
    assert_eq!(
        read(&bridge, id, json!({"query":"paragraph_text","paragraph":4}))["text"],
        cell_text
    );

    // Text replacement keeps the stricter same-container rule.
    assert!(bridge
        .execute(
            id,
            &json!({
                "action":"replace_selection",
                "selection":{
                    "anchor":{"paragraph":0,"offset_utf16":0},
                    "head":{"paragraph":4,"offset_utf16":1}
                },
                "text":"X"
            })
            .to_string(),
        )
        .is_err());

    let saved = folder.path().join("styled.docx");
    execute(&bridge, id, json!({"action":"save_to","path":saved}));
    let reopened = bridge.open(saved.to_str().unwrap()).unwrap();
    let reopened_page = read(
        &bridge,
        reopened,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    assert_eq!(
        reopened_page["paragraphs"][0]["runs"][0]["computedStyle"]["bold"],
        true
    );
    assert_eq!(
        read(&bridge, reopened, json!({"query":"structure"}))["blocks"],
        before["blocks"]
    );
    bridge.close(reopened).unwrap();

    execute(&bridge, id, json!({"action":"undo"}));
    let undone = read(
        &bridge,
        id,
        json!({"query":"paragraphs","offset":0,"limit":1}),
    );
    assert_ne!(
        undone["paragraphs"][0]["runs"][0]["computedStyle"]["bold"],
        true
    );
}
