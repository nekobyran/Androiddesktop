use super::*;

impl Spreadsheet {
    pub fn save_to(&self, path: impl AsRef<Path>) -> SpreadsheetResult<()> {
        let target = path.as_ref();
        let mut replacements: HashMap<String, String> =
            self.part_edits.clone().into_iter().collect();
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
                let rels = match replacements.get(rel_path) {
                    Some(value) => value.clone(),
                    None => read_required_part(&mut source, rel_path)?,
                };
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
                let types = match replacements.get(types_path) {
                    Some(value) => value.clone(),
                    None => read_required_part(&mut source, types_path)?,
                };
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
            let new_sheets: Vec<_> = self
                .sheets
                .iter()
                .filter(|sheet| sheet.modified && !replacements_seen.contains(&sheet.part_name))
                .map(|sheet| sheet.part_name.clone())
                .collect();
            for part in new_sheets {
                writer.start_file(
                    &part,
                    SimpleFileOptions::default()
                        .compression_method(zip::CompressionMethod::Deflated),
                )?;
                writer.write_all(replacements[&part].as_bytes())?;
                replacements_seen.insert(part);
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
