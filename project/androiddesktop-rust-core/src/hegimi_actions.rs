//! Local, read-only queries over the snapshot supplied by a Hegimi plugin.
//! No filesystem paths, network handles or other sessions cross this boundary.
use crate::{jni_command_result, jni_string_arg};
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::Deserialize;
use serde_json::{json, Value};

#[derive(Deserialize, Default)]
#[serde(rename_all = "snake_case")]
enum Condition {
    #[default]
    Present,
    Focused,
    Visible,
    Minimized,
    Maximized,
    Restored,
    Absent,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct WindowFilter {
    window_id: Option<u32>,
    package: Option<String>,
    #[serde(default)]
    exclude_ids: Vec<u32>,
    #[serde(default)]
    state: Condition,
    timeout_ms: Option<u32>,
}

fn observe(args: Value, rows: &[Value]) -> Result<Value, String> {
    let filter: WindowFilter =
        serde_json::from_value(args).map_err(|_| "请检查窗口编号、包名、等待状态与超时参数")?;
    if filter.window_id == Some(0)
        || filter
            .package
            .as_deref()
            .is_some_and(|p| p.trim().is_empty())
    {
        return Err("请指定正整数应用窗口编号或完整包名".into());
    }
    if matches!(filter.state, Condition::Absent)
        && (filter.window_id.is_none()
            || !filter.exclude_ids.is_empty()
            || filter.package.is_some())
    {
        return Err("检查窗口消失时只传 window_id，不要同时筛选包名或排除编号".into());
    }
    let mut found = Vec::new();
    let mut matching = Vec::new();
    for row in rows {
        let id = row["window_id"].as_u64().ok_or("缺少窗口编号")? as u32;
        if filter.window_id.is_some_and(|wanted| wanted != id)
            || filter.exclude_ids.contains(&id)
            || filter
                .package
                .as_deref()
                .is_some_and(|p| row["package"] != p)
        {
            continue;
        }
        found.push(row);
        let visible = row["visible"] == true;
        let matches = match filter.state {
            Condition::Present => true,
            Condition::Visible => visible,
            Condition::Focused => visible && row["focused"] == true,
            Condition::Minimized => row["minimized"] == true,
            Condition::Maximized => visible && row["maximized"] == true,
            Condition::Restored => visible && row["maximized"] == false,
            Condition::Absent => false,
        };
        if matches {
            matching.push(id);
        }
    }
    let matched = if matches!(filter.state, Condition::Absent) {
        found.is_empty()
    } else {
        !matching.is_empty()
    };
    let limit = filter.timeout_ms.unwrap_or(0);
    if limit > 10000 {
        return Err("等待时间不能超过 10000 毫秒".into());
    }
    Ok(json!({"matched":matched, "matching_ids":matching, "windows":found, "timeout_ms":limit}))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Lookup {
    query: String,
}

fn search(args: Value, docs: &[Value]) -> Result<Value, String> {
    let filter: Lookup = serde_json::from_value(args).map_err(|_| "请传入搜索词 query")?;
    let lower = filter.query.to_lowercase();
    let terms: Vec<_> = lower.split_whitespace().collect();
    if terms.is_empty() || terms.len() > 8 || lower.chars().count() > 160 {
        return Err("请输入 1 到 8 个关键词，合计不超过 160 字".into());
    }
    let mut results = Vec::new();
    let mut count = 0;
    for doc in docs {
        let title = doc["title"]
            .as_str()
            .ok_or("资料标题不可用")?
            .to_lowercase();
        let text = doc["text"].as_str().ok_or("资料内容不可用")?;
        for (index, line) in text.split('\n').enumerate() {
            let body = line.to_lowercase();
            if !terms
                .iter()
                .all(|word| body.contains(word) || title.contains(word))
            {
                continue;
            }
            let hit = terms.iter().filter_map(|s| body.find(s)).min();
            if hit.is_none() && index != 0 {
                continue;
            }
            count += 1;
            if results.len() < 16 {
                let start = hit
                    .map(|n| body[..n].chars().count().saturating_sub(60))
                    .unwrap_or(0);
                results.push(json!({
                    "id":doc["id"], "title":doc["title"], "line":index+1,
                    "offset":start, "excerpt":line.chars().skip(start).take(240).collect::<String>()
                }));
            }
        }
    }
    Ok(json!({"total":count,"matches":results}))
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Selection {
    id: String,
    line: Option<usize>,
    #[serde(default)]
    offset: usize,
    lines: Option<usize>,
}

fn read(args: Value, docs: &[Value]) -> Result<Value, String> {
    let selection: Selection =
        serde_json::from_value(args).map_err(|_| "请传入资料 id 和有效行号")?;
    let doc = docs
        .iter()
        .find(|item| item["id"] == selection.id)
        .ok_or("资料不属于本会话或已被移除")?;
    let text = doc["text"].as_str().ok_or("资料内容不可用")?;
    let lines: Vec<_> = text.split('\n').collect();
    let first = selection.line.unwrap_or(1);
    let limit = selection.lines.unwrap_or(30);
    if first == 0 || first > lines.len() || !(1..=80).contains(&limit) {
        return Err("请检查起始行与读取行数，最多 80 行".into());
    }
    let mut budget = 5000;
    let mut out = vec![];
    let mut line = first;
    let mut offset = selection.offset;
    while line <= lines.len() && out.len() < limit && budget > 0 {
        let source = lines[line - 1];
        let length = source.chars().count();
        if offset > length {
            return Err("偏移超过行长".into());
        }
        let n = (length - offset).min(budget);
        let part: String = source.chars().skip(offset).take(n).collect();
        out.push(json!({"line":line, "offset":offset, "text":part}));
        budget -= n;
        offset += n;
        if offset == length {
            line += 1;
            offset = 0;
        }
    }
    let next =
        (line <= lines.len()).then(|| json!({"id":selection.id,"line":line,"offset":offset}));
    Ok(json!({"title":doc["title"], "content":out, "next":next}))
}

/// Preserve authorship, order and original messages. Only shorten the model's copy.
fn compact(args: Value, rows: &[Value]) -> Result<Value, String> {
    let keep = args["keep"].as_u64().ok_or("缺少完整保留轮数")? as usize;
    let budget = args["budget"].as_u64().ok_or("缺少上下文预算")?;
    let used = args["used"].as_u64().ok_or("缺少上下文用量")?;
    if args["auto"] == true && used.saturating_mul(100) < budget.saturating_mul(95) {
        return Ok(json!({"changed": []}));
    }
    let boundary = rows
        .iter()
        .enumerate()
        .rev()
        .filter(|(_, row)| row["role"] == "user")
        .nth(keep.saturating_sub(1))
        .map_or(0, |(index, _)| index);
    let mut changed = Vec::new();
    for (index, row) in rows[..boundary].iter().enumerate() {
        let source = row["text"].as_str().ok_or("缺少历史消息")?;
        let count = source.chars().count();
        if count > 360 {
            let start: String = source.chars().take(200).collect();
            let end: String = source.chars().skip(count - 100).collect();
            changed.push(json!({"index": index, "text":format!("{start}\n[…本地精简，省略 {} 字…]\n{end}", count - 300)}));
        }
    }
    Ok(json!({"changed": changed}))
}

fn query(raw: &str) -> Result<String, String> {
    let mut input: Value = serde_json::from_str(raw).map_err(|_| "工具请求格式无效")?;
    let args = input["args"].take();
    let rows = input["rows"].as_array().ok_or("缺少可查询的资料")?;
    let mut result = match input["name"].as_str() {
        Some("memory_local") => crate::hegimi_memory::query(args, rows)?,
        Some("compact_local") => compact(args, rows)?,
        Some("desktop_observe") => observe(args, rows)?,
        Some("reference_search") => search(args, rows)?,
        Some("reference_read") => read(args, rows)?,
        _ => return Err("未注册的查询".into()),
    };
    result["ok"] = Value::Bool(true);
    Ok(result.to_string())
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiActionNative_query(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &input, "action query").and_then(|raw| query(&raw));
    jni_command_result(&mut env, result, "action query")
}
