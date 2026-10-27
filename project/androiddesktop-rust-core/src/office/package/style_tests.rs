use super::paragraph_tests::{fixture, main_xml};
use super::*;
use crate::office::style::STYLE_NS;
use tempfile::tempdir;

#[test]
fn word_selection_splits_native_run_without_losing_comments_or_other_properties() -> OfficeResult<()>
{
    let xml = format!(
        r#"<x:document xmlns:x="{WORD_NS}" xmlns:w="urn:foreign"><x:body><x:p>
        <x:r w:meta="a > b"><x:rPr><x:i/><x:dstrike/><w:opaque keep="yes"/></x:rPr>
        <x:t>A<!--keep-inline-->😀</x:t><!--keep-between--><x:tab/><x:t>B C</x:t><w:object/></x:r>
        </x:p></x:body></x:document>"#
    );
    let mut doc = fixture(OfficeFormat::Docx, &xml)?;
    assert_eq!(
        doc.computed_style(0, 0)?.strikeout,
        Some(true),
        "double strike is a strikeout"
    );
    doc.apply_text_style(
        0,
        1,
        5,
        &TextStylePatch {
            bold: Some(true),
            strikeout: Some(false),
            ..Default::default()
        },
    )?;
    assert_eq!(doc.paragraphs()[0].plain_text(), "A😀\tB C");
    for run in doc.paragraphs()[0].runs() {
        assert_eq!(run.computed_style().italic, Some(true));
        if run.text() == "😀" || run.text() == "B" {
            assert_eq!(run.computed_style().bold, Some(true));
            assert_eq!(run.computed_style().strikeout, Some(false));
        } else if !run.text().is_empty() {
            assert_ne!(run.computed_style().bold, Some(true));
            assert_eq!(run.computed_style().strikeout, Some(true));
        }
    }
    let folder = tempdir()?;
    let output = folder.path().join("styled.docx");
    doc.save_to(&output)?;
    let saved = main_xml(&output, OfficeFormat::Docx)?;
    assert!(saved.contains("<!--keep-inline-->"));
    assert!(saved.contains("<!--keep-between-->"));
    assert!(saved.contains("<w:object/>"));
    assert!(saved.contains(r#"<w:opaque keep="yes"/>"#));
    let parsed = Document::parse(&saved)?;
    let tab = parsed
        .descendants()
        .find(|node| node.has_tag_name((WORD_NS, "tab")))
        .unwrap();
    assert_eq!(
        doc.styles
            .resolve(
                OfficeFormat::Docx,
                tab.ancestors()
                    .find(|n| n.has_tag_name((WORD_NS, "p")))
                    .unwrap(),
                tab
            )
            .bold,
        Some(true)
    );
    assert_eq!(
        OfficeDocument::open(&output)?.paragraphs()[0].plain_text(),
        "A😀\tB C"
    );
    Ok(())
}

#[test]
fn odt_style_splits_counted_spaces_and_history_rebuilds_the_style_catalog() -> OfficeResult<()> {
    let xml = format!(
        r#"<o:document-content xmlns:o="{OFFICE_NS}" xmlns:t="{TEXT_NS}" xmlns:e="urn:keep">
        <o:body><o:text><t:p>A<t:s t:c="4" e:keep="yes"/>B</t:p></o:text></o:body></o:document-content>"#
    );
    let mut doc = fixture(OfficeFormat::Odt, &xml)?;
    let (_, change) = doc.recorded_edit(|doc| {
        doc.apply_text_style(
            0,
            2,
            4,
            &TextStylePatch {
                bold: Some(true),
                ..Default::default()
            },
        )
    })?;
    assert_eq!(doc.paragraphs()[0].plain_text(), "A    B");
    let rendered = doc.rendered_xml();
    let parsed = Document::parse(&rendered)?;
    let spaces: Vec<_> = parsed
        .descendants()
        .filter(|node| node.has_tag_name((TEXT_NS, "s")))
        .collect();
    assert_eq!(
        spaces
            .iter()
            .map(|node| node.attribute((TEXT_NS, "c")).unwrap())
            .collect::<Vec<_>>(),
        ["1", "2", "1"]
    );
    assert!(spaces
        .iter()
        .all(|node| node.attribute(("urn:keep", "keep")) == Some("yes")));
    assert!(spaces[1]
        .parent_element()
        .unwrap()
        .has_tag_name((TEXT_NS, "span")));
    doc.restore_change(&change.unwrap(), false)?;
    doc.apply_text_style(
        0,
        0,
        1,
        &TextStylePatch {
            italic: Some(true),
            ..Default::default()
        },
    )?;
    let rendered = doc.rendered_xml();
    let parsed = Document::parse(&rendered)?;
    assert!(parsed
        .descendants()
        .any(|node| node.has_tag_name((STYLE_NS, "style"))
            && node.attribute((STYLE_NS, "name")) == Some("ad-text-1")));
    assert!(!parsed
        .descendants()
        .any(|node| node.has_tag_name((STYLE_NS, "style"))
            && node.attribute((STYLE_NS, "name")) == Some("ad-text-2")));
    doc.append_paragraph("next")?;
    assert_eq!(doc.computed_style(0, 0)?.italic, Some(true));
    assert_eq!(doc.paragraphs()[0].plain_text(), "A    B");
    Ok(())
}

#[test]
fn odt_fonts_are_declared_and_reused_across_format_changes() -> OfficeResult<()> {
    let xml = format!(
        r#"<o:document-content xmlns:o="{OFFICE_NS}" xmlns:t="{TEXT_NS}" xmlns:s="{STYLE_NS}"
        xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0" xmlns:text="urn:foreign">
        <o:font-face-decls><s:font-face s:name="Face1" svg:font-family="Noto Sans"/></o:font-face-decls>
        <o:automatic-styles/><o:body><o:text><t:p>A😀B</t:p></o:text></o:body></o:document-content>"#
    );
    let mut doc = fixture(OfficeFormat::Odt, &xml)?;
    for bold in [true, false, true] {
        doc.apply_text_style(
            0,
            1,
            3,
            &TextStylePatch {
                bold: Some(bold),
                font_family: Some("Noto Sans".into()),
                ..Default::default()
            },
        )?;
    }
    let rendered = doc.rendered_xml();
    let parsed = Document::parse(&rendered)?;
    assert_eq!(
        parsed
            .descendants()
            .filter(|node| node.has_tag_name((STYLE_NS, "font-face")))
            .count(),
        1
    );
    assert_eq!(
        parsed
            .descendants()
            .filter(|node| node.has_tag_name((STYLE_NS, "style")))
            .count(),
        2,
        "style declarations are reused on toggles"
    );
    assert_eq!(doc.paragraphs()[0].plain_text(), "A😀B");
    let selected = doc.paragraphs()[0]
        .runs()
        .iter()
        .find(|run| run.text() == "😀")
        .unwrap();
    assert_eq!(
        selected.computed_style().font_family.as_deref(),
        Some("Noto Sans")
    );
    assert_eq!(selected.computed_style().bold, Some(true));
    Ok(())
}

#[test]
fn word_empty_properties_expand_and_invalid_styles_do_not_commit() -> OfficeResult<()> {
    let xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:r><w:rPr/><w:t>ABC</w:t></w:r></w:p></w:body></w:document>"#
    );
    let mut doc = fixture(OfficeFormat::Docx, &xml)?;
    doc.apply_text_style(
        0,
        1,
        2,
        &TextStylePatch {
            bold: Some(true),
            ..Default::default()
        },
    )?;
    assert_eq!(doc.paragraphs()[0].plain_text(), "ABC");
    assert_eq!(
        doc.paragraphs()[0]
            .runs()
            .iter()
            .find(|run| run.text() == "B")
            .unwrap()
            .computed_style()
            .bold,
        Some(true)
    );
    let before = doc.rendered_xml();
    let revision = doc.revision();
    for patch in [
        TextStylePatch {
            font_size_pt: Some(12.25),
            ..Default::default()
        },
        TextStylePatch {
            color_rgb: Some(0x1ffffff),
            ..Default::default()
        },
        TextStylePatch {
            font_family: Some("bad\0name".into()),
            ..Default::default()
        },
    ] {
        assert!(doc.apply_text_style(0, 0, 1, &patch).is_err());
        assert_eq!(doc.rendered_xml(), before);
        assert_eq!(doc.revision(), revision);
    }
    Ok(())
}

#[test]
fn word_single_and_double_strike_toggle_independently_in_style_chains() -> OfficeResult<()> {
    let xml = format!(
        r#"<w:document xmlns:w="{WORD_NS}"><w:body><w:p><w:pPr><w:pStyle w:val="Child"/></w:pPr><w:r><w:t>text</w:t></w:r></w:p></w:body></w:document>"#
    );
    let styles = format!(
        r#"<w:styles xmlns:w="{WORD_NS}"><w:style w:type="paragraph" w:styleId="Base"><w:rPr><w:strike/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Child"><w:basedOn w:val="Base"/><w:rPr><w:dstrike/></w:rPr></w:style></w:styles>"#
    );
    let parsed = Document::parse(&xml)?;
    let catalog = StyleCatalog::load(OfficeFormat::Docx, Some(&styles), &parsed)?;
    let paragraph = parsed
        .descendants()
        .find(|node| node.has_tag_name((WORD_NS, "p")))
        .unwrap();
    let text = parsed
        .descendants()
        .find(|node| node.has_tag_name((WORD_NS, "t")))
        .unwrap();
    assert_eq!(
        catalog
            .resolve(OfficeFormat::Docx, paragraph, text)
            .strikeout,
        Some(true),
        "the child double strike must not toggle off its parent's single strike"
    );
    Ok(())
}
