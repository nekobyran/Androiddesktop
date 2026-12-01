use super::package::TextChange;
use super::spreadsheet::dimensions::DimensionDelta;
use super::spreadsheet::sheets::SheetDelta;
use super::spreadsheet::CellDelta;
use std::collections::VecDeque;
use std::mem::size_of;

const MAX_ENTRIES: usize = 128;
const RETAINED_BYTES: usize = 8 * 1024 * 1024;

pub(super) enum Change {
    Text(TextChange),
    Cells {
        sheet: String,
        cells: Vec<CellDelta>,
    },
    Dimensions {
        sheet: String,
        delta: DimensionDelta,
    },
    Sheets {
        delta: SheetDelta,
    },
}

struct Entry {
    before: u64,
    after: u64,
    change: Change,
    retained: usize,
}

impl Entry {
    fn new(before: u64, after: u64, change: Change) -> Self {
        let retained = size_of::<Self>()
            + match &change {
                Change::Text(change) => change.retained_bytes() - size_of::<TextChange>(),
                Change::Cells { sheet, cells } => {
                    sheet.capacity()
                        + cells.capacity() * size_of::<CellDelta>()
                        + cells
                            .iter()
                            .map(|cell| cell.before.heap_bytes() + cell.after.heap_bytes())
                            .sum::<usize>()
                }
                Change::Dimensions { sheet, delta } => sheet.capacity() + delta.heap_bytes(),
                Change::Sheets { delta } => delta.heap_bytes(),
            };
        Self {
            before,
            after,
            change,
            retained,
        }
    }

    fn retained_bytes(&self) -> usize {
        self.retained
    }
}

#[derive(Default)]
pub(super) struct History {
    undo: VecDeque<Entry>,
    redo: Vec<Entry>,
    retained: usize,
    current: u64,
    saved: u64,
    next: u64,
    revision: u64,
}

impl History {
    pub(super) fn record(&mut self, change: Change) {
        self.retained -= self.redo.iter().map(Entry::retained_bytes).sum::<usize>();
        self.redo.clear();
        self.next += 1;
        let entry = Entry::new(self.current, self.next, change);
        self.current = self.next;
        self.revision += 1;
        self.retained += entry.retained_bytes();
        self.undo.push_back(entry);
        // The most recent edit remains undoable even if that edit alone exceeds
        // the payload budget. This is a soft limit, not a total process RAM cap.
        while self.undo.len() > 1
            && (self.undo.len() > MAX_ENTRIES || self.retained > RETAINED_BYTES)
        {
            self.retained -= self.undo.pop_front().unwrap().retained_bytes();
        }
    }

    pub(super) fn undo_change(&self) -> Option<&Change> {
        self.undo.back().map(|entry| &entry.change)
    }
    pub(super) fn redo_change(&self) -> Option<&Change> {
        self.redo.last().map(|entry| &entry.change)
    }

    pub(super) fn commit_undo(&mut self) {
        let entry = self.undo.pop_back().unwrap();
        self.current = entry.before;
        self.revision += 1;
        self.redo.push(entry);
    }

    pub(super) fn commit_redo(&mut self) {
        let entry = self.redo.pop().unwrap();
        self.current = entry.after;
        self.revision += 1;
        self.undo.push_back(entry);
    }

    pub(super) fn saved(&mut self) {
        self.saved = self.current;
    }
    pub(super) fn dirty(&self) -> bool {
        self.current != self.saved
    }
    pub(super) fn revision(&self) -> u64 {
        self.revision
    }
    pub(super) fn can_undo(&self) -> bool {
        !self.undo.is_empty()
    }
    pub(super) fn can_redo(&self) -> bool {
        !self.redo.is_empty()
    }
    #[cfg(test)]
    pub(super) fn retained_bytes(&self) -> usize {
        self.retained
    }
}
