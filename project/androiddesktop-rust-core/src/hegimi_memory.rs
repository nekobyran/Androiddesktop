use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::sync::OnceLock;

const MAX_ITEMS: usize = 64;
const MAX_CHARS: usize = 240;
const DAY: u64 = 86_400_000;

#[derive(Deserialize, Serialize, PartialEq, Clone)]
#[serde(rename_all = "camelCase")]
struct Item {
    id: String,
    text: String,
    explicit: bool,
    weight: u32,
    hits: u32,
    updated_at: u64,
    last_used_at: u64,
}

impl Item {
    // Adapted conceptually from openai/codex state/src/runtime/memories.rs
    // (Apache-2.0). Only actual retrievals advance last_used_at.
    fn idle_days(&self, now: u64) -> u64 {
        now.saturating_sub(self.updated_at.max(self.last_used_at)) / DAY
    }

    fn score(&self, now: u64) -> u64 {
        let base = self.weight as u64 + self.hits.min(20) as u64 * 2;
        base * 30 / (30 + self.idle_days(now))
    }
}

fn sensitive(text: &str) -> bool {
    static PATTERN: OnceLock<Regex> = OnceLock::new();
    PATTERN.get_or_init(|| Regex::new(concat!(
        r"(?i)密码|口令|密[钥鑰]|私钥|秘钥|验证码|凭据|助记词|令牌|银行卡|身份证|通行码|授权码|恢复码|",
        r"password|passphrase|passwd|pwd\s*[:=]|api[ _-]?key|private[ _-]?key|",
        r"access[ _-]?key|secret|token|bearer|authorization|cookie|session[ _-]?id|",
        r"credential|otp\b|recovery code|seed phrase|-----BEGIN|://|passcode|pin\s*[:=]|",
        r"(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-|AKIA)[a-z0-9_-]+|",
        r"[\w.+-]+@[\w.-]+\.[a-z]+|[a-z0-9_+/=-]{24,}|(?:\d[ -]?){8,}"
    )).expect("memory filter")).is_match(text)
}

fn normalize(text: &str) -> String {
    text.split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .trim_matches(['。', '.', '！', '!', ' '])
        .to_owned()
}

// Screen the entire envelope before splitting it. A selection, tool transcript or
// delegated prompt may itself contain lines beginning with "remember".
fn imported(text: &str) -> bool {
    static ENVELOPE: OnceLock<Regex> = OnceLock::new();
    const MARKERS: &str = concat!(
        r"(?im)```|~~~|<[/!]?[a-z][^>]*>|^\s*(?:>|/tool\b|[\[{])|",
        r"来自网页|页面地址|选中内容|web_app_action|网页(?:原文|内容|摘录|选区)|",
        r"子(?:会话|代理)(?:任务|提示|指令)|工具(?:调用|输出|结果|原文|返回)|",
        r"\b(?:tool[_ -]?(?:call|output|result)|function_call_output|subagent[_ -]?task)\b|",
        r"^\s*(?:tool|assistant|system|developer|网页|工具|子代理|子会话|任务提示)\s*[:：]"
    );
    ENVELOPE
        .get_or_init(|| Regex::new(MARKERS).expect("memory envelope"))
        .is_match(text)
}

fn candidate(line: &str) -> Option<(String, bool)> {
    static EXPLICIT: OnceLock<Regex> = OnceLock::new();
    static PREFERENCE: OnceLock<Regex> = OnceLock::new();
    let line = line.trim();
    let explicit = EXPLICIT.get_or_init(|| Regex::new(
        r"(?i)^(?:(?:请|帮我|请帮我)?(?:记住|记下|牢记|长期记住)|(?:please )?remember\b(?: that\b)?)[\s，,:：]*"
    ).expect("explicit memory"));
    let preference = PREFERENCE.get_or_init(|| Regex::new(
        r"(?i)^(?:我(?:更?喜欢|偏好|习惯|希望以后|不喜欢|通常使用|习惯使用)|(?:以后|今后|默认)(?:请|都|一律|使用|用|不要|优先)|本项目(?:默认|使用|采用)|i (?:prefer|always use|usually use|dislike)\b|from now on\b|always (?:use|reply|answer)\b)"
    ).expect("memory preference"));
    if line.ends_with(['?', '？']) || line.contains("不要记") || line.contains("别记") {
        return None;
    }
    let prefix = explicit.find(line);
    let body = &line[prefix.map_or(0, |m| m.end())..];
    if prefix.is_none() && !preference.is_match(body) {
        return None;
    }
    let text = normalize(body);
    if text.is_empty() || text.chars().count() > MAX_CHARS {
        return None;
    }
    Some((text, prefix.is_some()))
}

fn terms(text: &str) -> HashSet<String> {
    let mut terms = HashSet::new();
    let mut previous = None;
    let lower = text.to_lowercase();
    for word in lower.split(|c: char| !c.is_ascii_alphanumeric()) {
        if word.len() >= 3 {
            terms.insert(word.to_owned());
        }
    }
    for c in lower.chars() {
        if c.is_alphanumeric() && !c.is_ascii() {
            if let Some(last) = previous {
                terms.insert(format!("{last}{c}"));
            }
            previous = Some(c);
        } else {
            previous = None;
        }
    }
    terms
}

fn save(items: &mut Vec<Item>, text: String, explicit: bool, id: String, now: u64) {
    let key = text.to_lowercase();
    if let Some(old) = items
        .iter_mut()
        .find(|item| item.text.to_lowercase() == key)
    {
        old.explicit |= explicit;
        old.weight = old
            .weight
            .max(if explicit { 90 } else { 55 })
            .saturating_add(5)
            .min(100);
        old.updated_at = now;
        return;
    }
    items.push(Item {
        id,
        text,
        explicit,
        weight: if explicit { 90 } else { 55 },
        hits: 0,
        updated_at: now,
        last_used_at: 0,
    });
}

fn recall(items: &mut [Item], prompt: &str, now: u64, track: bool) -> Vec<String> {
    let words = terms(prompt);
    let mut ranked = Vec::new();
    for (index, item) in items.iter().enumerate() {
        let overlap = terms(&item.text).intersection(&words).count();
        let general =
            now.saturating_sub(item.updated_at) < 30 * DAY && candidate(&item.text).is_some();
        if overlap == 0 && !general {
            continue;
        }
        let score = item.score(now) + overlap.min(10) as u64 * 30;
        ranked.push((score, item.updated_at, index));
    }
    ranked.sort_unstable_by(|a, b| b.cmp(a));
    let mut recalled = Vec::new();
    for (_, _, index) in ranked.into_iter().take(5) {
        let item = &mut items[index];
        if track {
            item.hits = item.hits.saturating_add(1);
            item.last_used_at = now;
        }
        recalled.push(item.text.clone());
    }
    recalled
}

pub(crate) fn query(args: Value, rows: &[Value]) -> Result<Value, String> {
    let now = args["now"].as_u64().ok_or("缺少记忆时间")?;
    let mut enabled = args["enabled"].as_bool().ok_or("缺少记忆开关")?;
    let original: Vec<Item> = rows
        .iter()
        .map(|row| serde_json::from_value(row.clone()))
        .collect::<Result<_, _>>()
        .map_err(|_| "记忆记录无法读取")?;
    let mut items: Vec<_> = original
        .iter()
        .filter(|item| item.idle_days(now) < (if item.explicit { 365 } else { 90 }))
        .cloned()
        .collect();
    let mut recalled = Vec::new();
    let text = args["text"].as_str().unwrap_or_default();
    let seed = args["seed"].as_str().unwrap_or_default();
    match args["operation"].as_str() {
        Some("state") => {}
        Some("enable") => enabled = args["value"].as_bool().ok_or("请选择记忆开关")?,
        Some("clear") => items.clear(),
        Some("delete") => {
            let id = args["id"].as_str().ok_or("请选择要删除的记忆")?;
            items.retain(|item| item.id != id);
        }
        Some("add") => {
            if !enabled {
                return Err("当前项目未启用记忆".into());
            }
            let content = normalize(text);
            if content.is_empty() || content.chars().count() > MAX_CHARS {
                return Err("记忆须为 1 到 240 个字符".into());
            }
            if sensitive(text) || sensitive(&content) {
                return Err("可能含有凭据或敏感信息，未保存".into());
            }
            save(&mut items, content, true, seed.to_owned(), now);
        }
        Some("prepare") => {
            if !enabled || text.len() > 32_768 || text.trim().is_empty() {
                return Ok(json!({"changed": false, "recalled": []}));
            }
            let learn =
                args["learn"].as_bool() == Some(true) && !imported(text) && !sensitive(text);
            recalled = recall(&mut items, text, now, learn);
            if !learn {
                return Ok(json!({"changed": false, "recalled": recalled}));
            }
            // Only a leading series of direct user declarations is eligible.
            // Never scan a pasted response for embedded memory instructions.
            for (i, (content, explicit)) in text
                .split(['\n', '。', '！', '；'])
                .filter(|line| !line.trim().is_empty())
                .map_while(candidate)
                .take(4)
                .enumerate()
            {
                if !sensitive(&content) {
                    save(&mut items, content, explicit, format!("{seed}-{i}"), now);
                }
            }
        }
        _ => return Err("未知记忆操作".into()),
    }
    items.sort_by_key(|item| std::cmp::Reverse((item.score(now), item.updated_at)));
    items.truncate(MAX_ITEMS);
    let changed = items != original || args["enabled"].as_bool() != Some(enabled);
    Ok(json!({
        "enabled": enabled, "items": items, "maxItems": MAX_ITEMS, "maxChars": MAX_CHARS,
        "changed": changed, "recalled": recalled,
    }))
}
