//! File container signatures used before handing a file to a parser.
//!
//! Only the first eight bytes are inspected: this is the cheap, deterministic
//! classification that catches missing or renamed suffixes without reading the
//! whole file.

use std::io::Read;

/// Returns the container suffix inferred from the leading bytes, if known.
pub fn file_signature(path: &str) -> Option<&'static str> {
    let mut header = [0u8; 8];
    let mut file = std::fs::File::open(path).ok()?;
    let read = file.read(&mut header).ok()?;
    if read >= 4 && &header[..4] == b"%PDF" {
        return Some("pdf");
    }
    if read >= 2 && &header[..2] == b"PK" {
        return Some("zip");
    }
    if read >= 7
        && &header[..4] == b"Rar!"
        && header[4] == 0x1A
        && header[5] == 0x07
        && (header[6] == 0 || header[6] == 1)
    {
        return Some("rar");
    }
    if read >= 6 && header[..6] == [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C] {
        return Some("7z");
    }
    None
}

#[cfg(test)]
mod tests {
    use super::file_signature;
    use std::sync::atomic::{AtomicU32, Ordering};

    static NEXT: AtomicU32 = AtomicU32::new(0);

    fn detect(bytes: &[u8]) -> Option<&'static str> {
        let base = std::env::var_os("ANDROIDDESKTOP_TEST_TMP")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(std::env::temp_dir);
        std::fs::create_dir_all(&base).unwrap();
        let path = base.join(format!(
            "androiddesktop-signature-{}-{}.bin",
            std::process::id(),
            NEXT.fetch_add(1, Ordering::Relaxed)
        ));
        std::fs::write(&path, bytes).unwrap();
        let result = file_signature(path.to_str().unwrap());
        let _ = std::fs::remove_file(&path);
        result
    }

    #[test]
    fn detects_pdf() {
        assert_eq!(detect(b"%PDF-1.7\n"), Some("pdf"));
    }

    #[test]
    fn detects_zip_container() {
        assert_eq!(detect(b"PK\x03\x04rest"), Some("zip"));
    }

    #[test]
    fn detects_rar5() {
        assert_eq!(detect(b"Rar!\x1a\x07\x01\x00rest"), Some("rar"));
    }

    #[test]
    fn detects_7z() {
        assert_eq!(detect(b"7z\xbc\xaf\x27\x1crest"), Some("7z"));
    }

    #[test]
    fn ignores_unknown_and_short_headers() {
        assert_eq!(detect(b"\x00\x01"), None);
        assert_eq!(detect(b"hello world"), None);
    }

    #[test]
    fn missing_path_is_none() {
        assert_eq!(file_signature(r"H:\vibecoding\definitely-missing-file.bin"), None);
    }
}
