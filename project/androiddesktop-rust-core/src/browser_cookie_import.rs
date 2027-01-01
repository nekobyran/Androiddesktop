use crate::{jni_command_result, jni_string_arg};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use serde::{Deserialize, Serialize};
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Cookie {
    domain: String,
    name: String,
    value: String,
    secure: bool,
    #[serde(default = "root")]
    path: String,
    #[serde(default)]
    http_only: bool,
    host_only: Option<bool>,
    same_site: Option<String>,
    #[serde(alias = "expires")]
    expiration_date: Option<f64>,
    session: Option<bool>,
    url: Option<String>,
    #[serde(rename = "storeId")]
    _store_id: Option<String>,
    #[serde(rename = "id")]
    _id: Option<u64>,
}

fn root() -> String {
    "/".into()
}

fn flag(value: &str) -> Option<bool> {
    match value {
        "TRUE" => Some(true),
        "FALSE" => Some(false),
        _ => None,
    }
}

fn netscape(line: &str) -> Option<Cookie> {
    let fields = line
        .strip_prefix("#HttpOnly_")
        .unwrap_or(line)
        .split('\t')
        .collect::<Vec<_>>();
    let [domain, subdomains, path, secure, expiry, name, value] = fields.as_slice() else {
        return None;
    };
    if !expiry.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let seconds = expiry.parse::<u64>().ok()?;
    Some(Cookie {
        domain: domain.to_string(),
        name: name.to_string(),
        value: value.to_string(),
        secure: flag(secure)?,
        path: path.to_string(),
        http_only: line.starts_with("#HttpOnly_"),
        host_only: Some(!flag(subdomains)?),
        same_site: None,
        expiration_date: (seconds != 0).then_some(seconds as f64),
        session: None,
        url: None,
        _store_id: None,
        _id: None,
    })
}

fn host_valid(host: &str) -> bool {
    host.len() <= 253
        && host.contains('.')
        && host.split('.').all(|part| {
            (1..=63).contains(&part.len())
                && !part.starts_with('-')
                && !part.ends_with('-')
                && part.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
        })
        && !host
            .rsplit('.')
            .next()
            .unwrap_or_default()
            .bytes()
            .all(|b| b.is_ascii_digit())
}

#[derive(Serialize)]
struct Write {
    header: String,
    expires: u64,
}

impl Cookie {
    fn validate(self, host: &str) -> Option<Write> {
        let domain = self.domain.strip_prefix('.').unwrap_or(&self.domain);
        let name = self.name.as_str();
        let lower = name.to_ascii_lowercase();
        if !self.secure
            || !domain.eq_ignore_ascii_case(host)
            || self.host_only == Some(true) && self.domain.starts_with('.')
            || self
                ._store_id
                .as_ref()
                .is_some_and(|id| id.chars().any(char::is_control))
            || name.is_empty()
            || !name
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"!#$%&'*+-.^_`|~".contains(&b))
            || !self
                .value
                .bytes()
                .all(|b| matches!(b, 0x21 | 0x23..=0x2b | 0x2d..=0x3a | 0x3c..=0x5b | 0x5d..=0x7e))
            || !self.path.starts_with('/')
            || !self.path.bytes().all(|b| b.is_ascii_graphic() && b != b';')
            || lower.starts_with("__host-")
                && (self.path != "/"
                    || self.host_only == Some(false)
                    || self.domain.starts_with('.'))
            || (lower.starts_with("__http-") || lower.starts_with("__host-http-"))
                && !self.http_only
        {
            return None;
        }
        if let Some(url) = self.url {
            let authority = url
                .strip_prefix("https://")?
                .split(['/', '?', '#'])
                .next()?;
            if url
                .chars()
                .any(|c| c.is_control() || c.is_whitespace() || c == '\\')
                || !authority
                    .strip_suffix(":443")
                    .unwrap_or(authority)
                    .eq_ignore_ascii_case(host)
            {
                return None;
            }
        }
        let expires = match self.expiration_date {
            None | Some(-1.0) if self.session != Some(false) => 0,
            Some(n) if (1.0..=253402300799.0).contains(&n) && self.session != Some(true) => {
                n as u64
            }
            Some(0.0) if self.session != Some(true) => 1,
            _ => return None,
        };
        // Always narrow accepted domain cookies to the confirmed host.
        let mut header = format!("{name}={}; Path={}; Secure", self.value, self.path);
        if self.http_only {
            header.push_str("; HttpOnly");
        }
        match self
            .same_site
            .as_deref()
            .map(str::to_ascii_lowercase)
            .as_deref()
        {
            None | Some("unspecified") => (),
            Some("lax") => header.push_str("; SameSite=Lax"),
            Some("strict") => header.push_str("; SameSite=Strict"),
            Some("none" | "no_restriction") => header.push_str("; SameSite=None"),
            _ => return None,
        }
        (header.len() <= 4064).then_some(Write { header, expires })
    }
}

#[derive(Serialize, Default)]
struct Plan {
    writes: Vec<Write>,
    expired: usize,
    rejected: usize,
}

fn parse(input: &str, host: &str) -> Result<String, String> {
    if !host_valid(host) {
        return Err("请选择有效的 HTTPS 站点".into());
    }
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_err(|_| "系统时间无效")?
        .as_secs();
    let input = input.strip_prefix('\u{feff}').unwrap_or(input);
    let mut plan = Plan::default();
    let mut accept = |cookie: Option<Cookie>| match cookie.and_then(|c| c.validate(host)) {
        Some(item) if item.expires != 0 && item.expires <= now => plan.expired += 1,
        Some(item) => plan.writes.push(item),
        None => plan.rejected += 1,
    };
    if input.trim_start().starts_with('[') {
        let items: Vec<Cookie> =
            serde_json::from_str(input).map_err(|_| "Cookie JSON 格式或属性无效")?;
        for item in items {
            accept(Some(item));
        }
    } else {
        for line in input.lines() {
            if !line.is_empty() && (!line.starts_with('#') || line.starts_with("#HttpOnly_")) {
                accept(netscape(line));
            }
        }
    }
    serde_json::to_string(&plan).map_err(|_| "无法生成 Cookie 预览".into())
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_browser_BrowserCookieImport_parseNative(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
    host: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &input, "cookies").and_then(|text| {
        let domain = jni_string_arg(&mut env, &host, "host")?;
        parse(&text, &domain)
    });
    jni_command_result(&mut env, result, "cookies")
}
