use super::super::{escape_xml, range_edit, OfficeResult, StyleCatalog, OFFICE_NS, TEXT_NS};
use super::{
    add_insertion, apply_edits, text_pieces, Segment, SourceToken, TextStylePatch, XmlEdit,
};
use crate::office::style::STYLE_NS;
use roxmltree::Node;

const SVG_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0";

pub(super) fn rewrite(
    root: Node<'_, '_>,
    xml: &str,
    segments: &[Segment<'_, '_>],
    patch: &TextStylePatch,
    styles: &StyleCatalog,
) -> OfficeResult<String> {
    let mut edits = Vec::new();
    let style = style_name(root, xml, patch, styles, &mut edits)?;
    edits.extend(fragment_edits(xml, segments, &style));
    apply_edits(xml, edits)
}

pub(super) fn style_name(
    root: Node<'_, '_>,
    xml: &str,
    patch: &TextStylePatch,
    styles: &StyleCatalog,
    edits: &mut Vec<XmlEdit>,
) -> OfficeResult<String> {
    let mut properties = patch.odt_properties_xml();
    if let Some(family) = &patch.font_family {
        let face = font_face(root, xml, family, styles, edits);
        let face = escape_xml(&face);
        let attributes = format!(
            r#" style:font-name="{face}" style:font-name-asian="{face}" style:font-name-complex="{face}""#
        );
        properties.insert_str(properties.len() - 2, &attributes);
    }
    Ok(automatic_style(root, xml, &properties, styles, edits))
}

pub(super) fn fragment_edits(xml: &str, segments: &[Segment<'_, '_>], style: &str) -> Vec<XmlEdit> {
    let mut edits = Vec::new();
    let wrap = |payload: &str| {
        format!(
            r#"<text:span xmlns:text="{TEXT_NS}" text:style-name="{}">{payload}</text:span>"#,
            escape_xml(style)
        )
    };
    for segment in segments {
        let replacement = match segment.token {
            SourceToken::Text { .. } => text_pieces(segment)
                .into_iter()
                .map(|piece| {
                    if piece.styled {
                        wrap(&piece.xml)
                    } else {
                        piece.xml
                    }
                })
                .collect::<String>(),
            SourceToken::Control { node, control } => {
                let before = range_edit::control_element(*node, xml, control, segment.from);
                let selected =
                    range_edit::control_element(*node, xml, control, segment.to - segment.from);
                let after =
                    range_edit::control_element(*node, xml, control, control.count() - segment.to);
                format!("{before}{}{after}", wrap(&selected))
            }
            SourceToken::Image { .. } => continue,
        };
        edits.push((segment.token.raw_range(), replacement));
    }
    edits
}

fn font_face(
    root: Node<'_, '_>,
    xml: &str,
    family: &str,
    styles: &StyleCatalog,
    edits: &mut Vec<XmlEdit>,
) -> String {
    if let Some(name) = styles.font_face_for_family(family) {
        return name.to_owned();
    }
    let mut sequence = 1;
    let name = loop {
        let candidate = format!("ad-font-{sequence}");
        if !styles.has_font_face(&candidate)
            && !root.descendants().any(|node| {
                node.has_tag_name((STYLE_NS, "font-face"))
                    && node.attribute((STYLE_NS, "name")) == Some(candidate.as_str())
            })
        {
            break candidate;
        }
        sequence += 1;
    };
    let face = format!(
        r#"<style:font-face xmlns:style="{STYLE_NS}" xmlns:svg="{SVG_NS}" style:name="{name}" svg:font-family="{}"/>"#,
        escape_xml(family)
    );
    add_definition(root, xml, "font-face-decls", face, edits);
    name
}

fn automatic_style(
    root: Node<'_, '_>,
    xml: &str,
    properties: &str,
    styles: &StyleCatalog,
    edits: &mut Vec<XmlEdit>,
) -> String {
    let automatic = root
        .children()
        .find(|node| node.has_tag_name((OFFICE_NS, "automatic-styles")));
    if let Some(container) = automatic {
        for definition in container
            .children()
            .filter(|node| node.has_tag_name((STYLE_NS, "style")))
        {
            if definition.attribute((STYLE_NS, "family")) == Some("text")
                && definition.attributes().len() == 2
            {
                let mut children = definition.children().filter(Node::is_element);
                if let Some(child) = children.next() {
                    if children.next().is_none()
                        && child.has_tag_name((STYLE_NS, "text-properties"))
                        && &xml[child.range()] == properties
                    {
                        if let Some(name) = definition.attribute((STYLE_NS, "name")) {
                            return name.to_owned();
                        }
                    }
                }
            }
        }
    }
    let mut sequence = 1;
    let name = loop {
        let candidate = format!("ad-text-{sequence}");
        if !styles.has_character_style(&candidate)
            && !root.descendants().any(|node| {
                node.has_tag_name((STYLE_NS, "style"))
                    && node.attribute((STYLE_NS, "name")) == Some(candidate.as_str())
            })
        {
            break candidate;
        }
        sequence += 1;
    };
    let definition = format!(
        r#"<style:style xmlns:style="{STYLE_NS}" style:name="{name}" style:family="text">{properties}</style:style>"#
    );
    add_definition(root, xml, "automatic-styles", definition, edits);
    name
}

fn add_definition(
    root: Node<'_, '_>,
    xml: &str,
    name: &str,
    content: String,
    edits: &mut Vec<XmlEdit>,
) {
    if let Some(container) = root
        .children()
        .find(|node| node.has_tag_name((OFFICE_NS, name)))
    {
        if super::super::empty_element_text_start(container, xml).is_some() {
            add_insertion(
                edits,
                range_edit::closing_tag_start(container, xml),
                content,
            );
        } else {
            let opening =
                range_edit::opening_tag(container, xml).expect("parsed container has an opening");
            let qname = range_edit::start_tag_name(&opening);
            edits.push((container.range(), format!("{opening}{content}</{qname}>")));
        }
    } else {
        let anchor = root
            .children()
            .find(|node| {
                node.has_tag_name((OFFICE_NS, "body"))
                    || (name == "font-face-decls"
                        && node.has_tag_name((OFFICE_NS, "automatic-styles")))
            })
            .expect("parsed document-content has a body");
        add_insertion(
            edits,
            anchor.range().start,
            format!(r#"<office:{name} xmlns:office="{OFFICE_NS}">{content}</office:{name}>"#),
        );
    }
}
