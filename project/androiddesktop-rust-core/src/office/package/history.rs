use super::super::inline::OfficeImage;
use super::{OfficeDocument, OfficeError, OfficeInline, OfficeParagraph, OfficeResult, TextEdit};
use std::collections::BTreeMap;
use std::mem::size_of;
use std::sync::Arc;

pub(in crate::office) enum TextChange {
    Run {
        paragraph: usize,
        run: usize,
        start: usize,
        removed: String,
        inserted: String,
    },
    Structure {
        before: Box<TextCheckpoint>,
        after: Box<TextCheckpoint>,
    },
}

// Raw XML alone cannot restore runs split by materializing a lazy Tab/newline edit.
// The immutable ZIP and stylesheet remain owned by the document, outside history.
pub(in crate::office) struct TextCheckpoint {
    xml: String,
    paragraphs: Vec<OfficeParagraph>,
    structure: super::OfficeStructure,
    edits: BTreeMap<usize, TextEdit>,
    xml_changed: bool,
    media: Arc<super::MediaCatalog>,
    media_parts: Arc<BTreeMap<String, Arc<[u8]>>>,
    added_media: Arc<Vec<super::AddedMedia>>,
}

/// Picture ownership captured with a checkpoint so undo can drop new media.
#[derive(Clone)]
pub(in crate::office) struct MediaState {
    pub(in crate::office) media: Arc<super::MediaCatalog>,
    pub(in crate::office) parts: Arc<BTreeMap<String, Arc<[u8]>>>,
    pub(in crate::office) added: Arc<Vec<super::AddedMedia>>,
}

impl TextCheckpoint {
    pub(in crate::office) fn use_media_state(&mut self, state: &MediaState) {
        self.media = Arc::clone(&state.media);
        self.media_parts = Arc::clone(&state.parts);
        self.added_media = Arc::clone(&state.added);
    }
}

impl TextChange {
    pub(in crate::office) fn run(paragraph: usize, run: usize, before: &str, after: &str) -> Self {
        let start = before
            .char_indices()
            .zip(after.chars())
            .take_while(|((_, left), right)| left == right)
            .map(|((offset, character), _)| offset + character.len_utf8())
            .last()
            .unwrap_or(0);
        let suffix: usize = before[start..]
            .chars()
            .rev()
            .zip(after[start..].chars().rev())
            .take_while(|(left, right)| left == right)
            .map(|(character, _)| character.len_utf8())
            .sum();
        Self::Run {
            paragraph,
            run,
            start,
            removed: before[start..before.len() - suffix].to_owned(),
            inserted: after[start..after.len() - suffix].to_owned(),
        }
    }

    pub(in crate::office) fn retained_bytes(&self) -> usize {
        size_of::<Self>()
            + match self {
                Self::Run {
                    removed, inserted, ..
                } => removed.len() + inserted.len(),
                Self::Structure { before, after } => {
                    before.retained_bytes() + after.retained_bytes()
                }
            }
    }
}

impl TextCheckpoint {
    fn retained_bytes(&self) -> usize {
        fn optional(value: &Option<String>) -> usize {
            value.as_ref().map_or(0, String::len)
        }
        let paragraphs: usize = self
            .paragraphs
            .iter()
            .map(|paragraph| {
                let runs: usize = paragraph
                    .runs
                    .iter()
                    .map(|run| {
                        size_of::<super::OfficeTextRun>()
                            + run.text.len()
                            + optional(&run.style_name)
                            + optional(&run.formatting_xml)
                            + optional(&run.word_space)
                            + optional(&run.computed_style.font_family)
                            + optional(&run.computed_style.style_name)
                    })
                    .sum();
                let inlines: usize = paragraph
                    .inlines
                    .iter()
                    .map(|inline| {
                        size_of::<OfficeInline>()
                            + match inline {
                                OfficeInline::Text { .. } => 0,
                                OfficeInline::Control(control) => {
                                    size_of::<super::super::inline::OfficeControl>()
                                        + control.style_name().map_or(0, str::len)
                                        + control.formatting_xml().map_or(0, str::len)
                                }
                                OfficeInline::Image { .. } => size_of::<OfficeImage>(),
                            }
                    })
                    .sum();
                size_of::<OfficeParagraph>()
                    + optional(&paragraph.style_name)
                    + optional(&paragraph.formatting_xml)
                    + optional(&paragraph.computed_style.style_name)
                    + runs
                    + inlines
            })
            .sum();
        let edits: usize = self
            .edits
            .values()
            .map(|edit| {
                size_of::<TextEdit>()
                    + 4 * size_of::<usize>()
                    + edit.replacement.len()
                    + optional(&edit.word_space)
            })
            .sum();
        size_of::<Self>() + self.xml.len() + paragraphs + edits + self.structure.retained_bytes()
    }
}

impl OfficeDocument {
    // Each supported high-level text edit commits once: one run delta or one
    // structure checkpoint. Standalone model callers do not allocate history.
    pub(in crate::office) fn recorded_edit<T>(
        &mut self,
        edit: impl FnOnce(&mut Self) -> OfficeResult<T>,
    ) -> OfficeResult<(T, Option<TextChange>)> {
        self.last_change = None;
        self.structural = false;
        self.recording_history = true;
        let result = edit(self);
        self.recording_history = false;
        let change = self.last_change.take();
        result.map(|value| (value, change))
    }

    pub(super) fn history_checkpoint(&self) -> TextCheckpoint {
        TextCheckpoint {
            xml: self.xml.clone(),
            paragraphs: self.paragraphs.clone(),
            structure: self.structure.clone(),
            edits: self.edits.clone(),
            xml_changed: self.xml_changed,
            media: Arc::clone(&self.media),
            media_parts: Arc::clone(&self.media_parts),
            added_media: Arc::clone(&self.added_media),
        }
    }

    pub(in crate::office) fn restore_change(
        &mut self,
        change: &TextChange,
        forward: bool,
    ) -> OfficeResult<()> {
        match change {
            TextChange::Run {
                paragraph,
                run,
                start,
                removed,
                inserted,
            } => {
                self.structural = false;
                let source = self
                    .paragraphs
                    .get(*paragraph)
                    .and_then(|p| p.runs.get(*run))
                    .ok_or(OfficeError::RunIndex {
                        paragraph: *paragraph,
                        run: *run,
                    })?
                    .text();
                let (old, new) = if forward {
                    (removed, inserted)
                } else {
                    (inserted, removed)
                };
                let mut restored = String::with_capacity(source.len() - old.len() + new.len());
                restored.push_str(&source[..*start]);
                restored.push_str(new);
                restored.push_str(&source[*start + old.len()..]);
                self.set_run_text(*paragraph, *run, restored, None)?;
            }
            TextChange::Structure { before, after } => {
                let checkpoint = if forward { after } else { before };
                // Automatic styles are derived from the checkpoint's XML, not
                // retained from whichever formatting command ran most recently.
                let refreshed = if self.format == super::OfficeFormat::Odt {
                    let parsed = roxmltree::Document::parse(&checkpoint.xml)?;
                    Some(super::StyleCatalog::load(
                        self.format,
                        self.stylesheet.as_deref(),
                        &parsed,
                    )?)
                } else {
                    None
                };
                self.xml = checkpoint.xml.clone();
                self.paragraphs = checkpoint.paragraphs.clone();
                self.structural = checkpoint.structure != self.structure;
                self.structure = checkpoint.structure.clone();
                self.edits = checkpoint.edits.clone();
                self.xml_changed = checkpoint.xml_changed;
                self.media = Arc::clone(&checkpoint.media);
                self.media_parts = Arc::clone(&checkpoint.media_parts);
                self.added_media = Arc::clone(&checkpoint.added_media);
                if let Some(styles) = refreshed {
                    self.styles = styles;
                }
                self.revision += 1;
            }
        }
        Ok(())
    }
}
