//! Embedded media parts referenced by document pictures.
//!
//! Word keeps image bytes in package parts reached through relationship ids;
//! ODF keeps them in plain parts listed by the package manifest. Both forms
//! resolve to one part name (`word/media/image1.png`, `Pictures/1000.png`) that
//! survives the whole document lifetime, so exported media never depends on the
//! current text revision.

use super::package::{OfficeError, OfficeFormat, OfficeResult};
use roxmltree::Document;
use std::collections::BTreeMap;
use std::io::{Cursor, Read};
use zip::{result::ZipError, ZipArchive};

pub(super) const RELATIONSHIPS_NS: &str =
    "http://schemas.openxmlformats.org/package/2006/relationships";
pub(super) const MANIFEST_NS: &str = "urn:oasis:names:tc:opendocument:xmlns:manifest:1.0";
pub(super) const OFFICE_RELATIONSHIPS_NS: &str =
    "http://schemas.openxmlformats.org/officeDocument/2006/relationships";

/// One package part an image relationship points at.
#[derive(Debug, Clone)]
pub(super) struct MediaEntry {
    pub(super) resource: String,
    pub(super) mime: Option<String>,
    pub(super) external: bool,
}

#[derive(Debug, Clone, Default)]
pub(super) struct MediaCatalog {
    entries: Vec<MediaEntry>,
    by_relation: BTreeMap<String, usize>,
    by_resource: BTreeMap<String, usize>,
}

impl MediaCatalog {
    pub(super) fn load(format: OfficeFormat, package: &[u8]) -> OfficeResult<Self> {
        let mut archive = ZipArchive::new(Cursor::new(package))?;
        match format {
            OfficeFormat::Docx => Self::load_docx(&mut archive),
            OfficeFormat::Odt => Self::load_odt(&mut archive),
        }
    }

    fn load_docx(archive: &mut ZipArchive<Cursor<&[u8]>>) -> OfficeResult<Self> {
        let mut catalog = Self::default();
        let Some(relationships) = read_part(archive, "word/_rels/document.xml.rels")? else {
            return Ok(catalog);
        };
        // Media metadata is best effort: a document with an unreadable
        // relationship part still opens, and its pictures report as missing.
        let Ok(parsed) = Document::parse(&relationships) else {
            return Ok(catalog);
        };
        for relationship in parsed
            .descendants()
            .filter(|node| node.has_tag_name((RELATIONSHIPS_NS, "Relationship")))
        {
            let Some(id) = relationship.attribute("Id") else {
                continue;
            };
            let target = relationship.attribute("Target").unwrap_or_default();
            let external = relationship.attribute("TargetMode") == Some("External");
            let resource = if external {
                target.to_owned()
            } else {
                resolve_part("word", target)?
            };
            let mime = (!external).then(|| mime_for(&resource)).flatten();
            let index = catalog.insert(MediaEntry {
                resource,
                mime,
                external,
            });
            catalog.by_relation.insert(id.to_owned(), index);
        }
        Ok(catalog)
    }

    fn load_odt(archive: &mut ZipArchive<Cursor<&[u8]>>) -> OfficeResult<Self> {
        let mut catalog = Self::default();
        let Some(manifest) = read_part(archive, "META-INF/manifest.xml")? else {
            return Ok(catalog);
        };
        let Ok(parsed) = Document::parse(&manifest) else {
            return Ok(catalog);
        };
        for entry in parsed
            .descendants()
            .filter(|node| node.has_tag_name((MANIFEST_NS, "file-entry")))
        {
            let Some(path) = entry.attribute((MANIFEST_NS, "full-path")) else {
                continue;
            };
            if path.is_empty() || path == "/" || path.ends_with('/') {
                continue;
            }
            let mime = entry
                .attribute((MANIFEST_NS, "media-type"))
                .map(str::to_owned)
                .or_else(|| mime_for(path));
            catalog.insert(MediaEntry {
                resource: path.trim_start_matches('/').to_owned(),
                mime,
                external: false,
            });
        }
        Ok(catalog)
    }

    fn insert(&mut self, entry: MediaEntry) -> usize {
        if let Some(index) = self.by_resource.get(&entry.resource) {
            return *index;
        }
        let index = self.entries.len();
        self.by_resource.insert(entry.resource.clone(), index);
        self.entries.push(entry);
        index
    }

    pub(super) fn relation(&self, id: &str) -> Option<&MediaEntry> {
        self.by_relation.get(id).map(|index| &self.entries[*index])
    }

    pub(super) fn resource(&self, resource: &str) -> Option<&MediaEntry> {
        self.by_resource
            .get(resource)
            .map(|index| &self.entries[*index])
    }

    /// Registers a part this session just created.
    pub(super) fn add(&mut self, relation: Option<String>, resource: String, mime: &str) -> usize {
        let index = self.insert(MediaEntry {
            resource,
            mime: Some(mime.to_owned()),
            external: false,
        });
        if let Some(relation) = relation {
            self.by_relation.insert(relation, index);
        }
        index
    }

    /// ODF hrefs are part names, sometimes written relative to the package root.
    pub(super) fn href(&self, href: &str) -> OfficeResult<Option<&MediaEntry>> {
        if let Some(entry) = self.resource(href) {
            return Ok(Some(entry));
        }
        let normalized = resolve_part("", href)?;
        Ok(self.resource(&normalized))
    }
}

fn read_part(archive: &mut ZipArchive<Cursor<&[u8]>>, name: &str) -> OfficeResult<Option<String>> {
    let mut text = String::new();
    match archive.by_name(name) {
        Ok(mut entry) => {
            entry.read_to_string(&mut text)?;
            Ok(Some(text))
        }
        Err(ZipError::FileNotFound) => Ok(None),
        Err(error) => Err(error.into()),
    }
}

/// Resolves a relationship target to a package part name.
///
/// Absolute targets drop their leading slash, relative targets are joined to
/// the part's directory, and `..` never escapes the package root.
pub(super) fn resolve_part(base: &str, target: &str) -> OfficeResult<String> {
    let mut parts: Vec<&str> = Vec::new();
    let joined = if target.starts_with('/') || base.is_empty() {
        target.trim_start_matches('/').to_owned()
    } else {
        format!("{base}/{target}")
    };
    for segment in joined.split('/') {
        match segment {
            "" | "." => {}
            ".." => {
                if parts.pop().is_none() {
                    return Err(OfficeError::Media(format!(
                        "media target escapes the package: {target}"
                    )));
                }
            }
            segment => parts.push(segment),
        }
    }
    if parts.is_empty() {
        return Err(OfficeError::Media(format!(
            "media target is not a package part: {target}"
        )));
    }
    Ok(parts.join("/"))
}

pub(super) fn mime_for(resource: &str) -> Option<String> {
    let extension = resource.rsplit('.').next()?.to_ascii_lowercase();
    let mime = match extension.as_str() {
        "png" => "image/png",
        "jpg" | "jpeg" | "jpe" => "image/jpeg",
        "gif" => "image/gif",
        "bmp" => "image/bmp",
        "tif" | "tiff" => "image/tiff",
        "svg" => "image/svg+xml",
        "webp" => "image/webp",
        "emf" => "image/emf",
        "wmf" => "image/wmf",
        _ => return None,
    };
    Some(mime.to_owned())
}
