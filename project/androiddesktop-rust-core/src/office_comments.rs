use html_escape::decode_html_entities;

pub(crate) fn comment_text_from_html(html: &str) -> String {
    decode_html_entities(&strip_lo_fragment(html)).into_owned()
}

fn strip_lo_fragment(html: &str) -> String {
    let mut text = String::with_capacity(html.len());
    let mut position = 0;

    while position < html.len() {
        let remainder = &html[position..];
        let Some(offset) = remainder.find('<') else {
            text.push_str(remainder);
            break;
        };
        text.push_str(&remainder[..offset]);

        let tag_start = position + offset;
        let Some(tag_end) = find_tag_end(html, tag_start) else {
            text.push_str(&html[tag_start..]);
            break;
        };
        let Some(tag) = Tag::parse(&html[tag_start + 1..tag_end]) else {
            text.push('<');
            position = tag_start + 1;
            continue;
        };
        if tag.is_line_break() || tag.is_block_end() {
            text.push('\n');
        }
        position = tag_end + 1;
    }

    text
}

fn find_tag_end(html: &str, start: usize) -> Option<usize> {
    let bytes = html.as_bytes();
    let mut quote = None;
    for (index, byte) in bytes.iter().enumerate().skip(start + 1) {
        match (quote, *byte) {
            (Some(expected), current) if expected == current => quote = None,
            (Some(_), _) => {}
            (None, b'\'' | b'"') => quote = Some(*byte),
            (None, b'>') => return Some(index),
            (None, _) => {}
        }
    }
    None
}

struct Tag<'a> {
    name: &'a str,
    closing: bool,
    self_closing: bool,
}

impl<'a> Tag<'a> {
    fn parse(raw: &'a str) -> Option<Self> {
        let raw = raw.trim_start();
        let (closing, body) = match raw.strip_prefix('/') {
            Some(body) => (true, body.trim_start()),
            None => (false, raw),
        };
        let name_end = body
            .find(|character: char| {
                !(character.is_ascii_alphanumeric() || character == '-' || character == ':')
            })
            .unwrap_or(body.len());
        let name = &body[..name_end];
        if !name.as_bytes().first().is_some_and(u8::is_ascii_alphabetic) {
            return None;
        }
        Some(Self {
            name,
            closing,
            self_closing: body.trim_end().ends_with('/'),
        })
    }

    fn is_line_break(&self) -> bool {
        self.name.eq_ignore_ascii_case("br")
    }

    fn is_block_end(&self) -> bool {
        (self.closing || self.self_closing)
            && (self.name.eq_ignore_ascii_case("div") || self.name.eq_ignore_ascii_case("p"))
    }
}

#[cfg(test)]
mod tests {
    use super::comment_text_from_html;

    #[test]
    fn comment_text_preserves_multi_line_lo_fragment_and_spaces() {
        let html = "<div>Writer 面板第一行 🐈</div><div>第二行：正文  双空格 与 emoji 🐾</div>";

        assert_eq!(
            "Writer 面板第一行 🐈\n第二行：正文  双空格 与 emoji 🐾\n",
            comment_text_from_html(html)
        );
    }

    #[test]
    fn comment_text_decodes_entities_once_after_stripping_tags() {
        let html = "<div>&lt;div&gt; &amp;nbsp; &nbsp;</div>";

        assert_eq!("<div> &nbsp; \u{00a0}\n", comment_text_from_html(html));
    }

    #[test]
    fn comment_text_preserves_real_nbsp_and_emoji() {
        let html = "🐈\u{00a0}  🐾";

        assert_eq!("🐈\u{00a0}  🐾", comment_text_from_html(html));
    }

    #[test]
    fn comment_text_converts_breaks_and_removes_inline_formatting() {
        let html = "<div><b>a</b><br><i>b</i></div><p><u>c</u></p>";

        assert_eq!("a\nb\nc\n", comment_text_from_html(html));
    }

    #[test]
    fn comment_text_ignores_greater_than_inside_quoted_attributes() {
        let html = r#"<span title="a > b" data-note='c > d'>x</span>"#;

        assert_eq!("x", comment_text_from_html(html));
    }

    #[test]
    fn comment_text_preserves_paragraph_boundaries_around_empty_blocks() {
        let html = "<p>a</p><p></p><p>b</p>";

        assert_eq!("a\n\nb\n", comment_text_from_html(html));
    }

    #[test]
    fn comment_text_does_not_trim_source_whitespace() {
        assert_eq!("  x  ", comment_text_from_html("  x  "));
    }
}
