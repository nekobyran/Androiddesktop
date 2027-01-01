use crate::{jni_command_result, jni_string_arg, jni_string_result};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jstring};
use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::fmt;

const MAX_GOAL_CHARS: usize = 4_000;
const MAX_STEPS: usize = 32;
const MAX_STEP_CHARS: usize = 400;

// Wire format and transitions follow openai/codex rust-v0.169.0, ext/goal (Apache-2.0).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
enum GoalStatus {
    Active,
    Paused,
    Blocked,
    UsageLimited,
    BudgetLimited,
    Complete,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Lifecycle {
    status: GoalStatus,
    #[serde(skip_serializing_if = "Option::is_none")]
    token_budget: Option<i64>,
    tokens_used: i64,
    elapsed_ms: i64,
    created_at: u64,
    updated_at: u64,
}

fn timestamp() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

impl Lifecycle {
    fn new(token_budget: Option<i64>) -> Self {
        let now = timestamp();
        Self {
            status: GoalStatus::Active,
            token_budget,
            tokens_used: 0,
            elapsed_ms: 0,
            created_at: now,
            updated_at: now,
        }
    }

    fn account(&mut self, tokens: i64, elapsed_ms: i64) {
        if self.status != GoalStatus::Active || (tokens == 0 && elapsed_ms == 0) {
            return;
        }
        self.tokens_used = self.tokens_used.saturating_add(tokens);
        self.elapsed_ms = self.elapsed_ms.saturating_add(elapsed_ms);
        self.updated_at = timestamp();
        if self.token_budget.is_some_and(|budget| self.tokens_used >= budget) {
            self.status = GoalStatus::BudgetLimited;
        }
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct CreateGoal {
    objective: String,
    token_budget: Option<i64>,
}

fn lifecycle(raw: &str, request: &str) -> Result<String, String> {
    let mut state = parse_state(raw).map_err(|error| error.message)?;
    let request: Value = serde_json::from_str(request).map_err(|err| err.to_string())?;
    let args = &request["args"];
    let name = request["name"].as_str().ok_or("缺少目标操作")?;
    if let Some(meta) = &mut state.lifecycle {
        let tokens = request["tokens"].as_i64().ok_or("缺少目标用量")?;
        let elapsed = request["elapsed"].as_i64().ok_or("缺少目标用时")?;
        if tokens < 0 || elapsed < 0 {
            return Err("目标用量和用时不能为负".into());
        }
        meta.account(tokens, elapsed);
    }
    let mut completed = false;
    match name {
        "get_goal" | "account" => {
            if !args.as_object().is_some_and(|params| params.is_empty()) {
                return Err("读取目标不接受参数".into());
            }
        }
        "create_goal" => {
            let input: CreateGoal = serde_json::from_value(args.clone())
                .map_err(|_| "请提供 objective 字符串和可选的正整数 token_budget")?;
            let objective = normalize_goal(&input.objective).map_err(|error| error.message)?;
            if objective.is_empty() {
                return Err("目标不能为空".into());
            }
            if input.token_budget.is_some_and(|limit| limit <= 0) {
                return Err("token_budget 必须是正整数".into());
            }
            if state.lifecycle.as_ref().is_some_and(|meta| meta.status != GoalStatus::Complete) {
                return Err("当前会话已有未完成目标，不能覆盖".into());
            }
            state.revision = state.revision.checked_add(1).ok_or("计划版本号已达上限")?;
            state.goal = objective;
            state.lifecycle = Some(Lifecycle::new(input.token_budget));
        }
        "update_goal" => {
            if !args.as_object().is_some_and(|params| params.len() == 1) {
                return Err("update_goal 只能修改 status".into());
            }
            let meta = state.lifecycle.as_mut().ok_or("当前会话没有目标")?;
            let next = match args["status"].as_str() {
                Some("complete") => GoalStatus::Complete,
                Some("blocked") => GoalStatus::Blocked,
                Some("paused") => GoalStatus::Paused,
                _ => return Err("status 只允许 complete、blocked 或 paused".into()),
            };
            completed = next == GoalStatus::Complete;
            if completed || !matches!(meta.status, GoalStatus::BudgetLimited | GoalStatus::UsageLimited) {
                meta.status = next;
                meta.updated_at = timestamp();
            }
        }
        _ => return Err("未知目标操作".into()),
    }
    let mut response = json!({"goal": null, "remainingTokens": null, "completionBudgetReport": null});
    if let Some(meta) = &state.lifecycle {
        let seconds = meta.elapsed_ms / 1000;
        response["goal"] = json!({
            "threadId": request["sessionId"], "objective": state.goal, "status": meta.status,
            "tokensUsed": meta.tokens_used, "timeUsedSeconds": seconds,
            "createdAt": meta.created_at, "updatedAt": meta.updated_at,
        });
        if let Some(budget) = meta.token_budget {
            response["goal"]["tokenBudget"] = json!(budget);
            response["remainingTokens"] = json!((budget - meta.tokens_used).max(0));
        }
        if completed && (meta.token_budget.is_some() || seconds > 0) {
            response["completionBudgetReport"] = json!(
                "目标已完成。若有预算，请报告 goal.tokensUsed 和 goal.tokenBudget。用时大于零时，请简要报告 goal.timeUsedSeconds。"
            );
        }
    }
    Ok(json!({"state": state, "response": response}).to_string())
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiGoalsNative_lifecycle(
    mut env: JNIEnv,
    _class: JClass,
    state: JString,
    request: JString,
) -> jstring {
    let result = (|| {
        let state = jni_string_arg(&mut env, &state, "goal state")?;
        let request = jni_string_arg(&mut env, &request, "goal request")?;
        lifecycle(&state, &request)
    })();
    jni_command_result(&mut env, result, "goal lifecycle")
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GoalError {
    pub code: &'static str,
    pub message: String,
}

impl GoalError {
    fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
        }
    }
}

impl fmt::Display for GoalError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(&self.message)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
enum StepStatus {
    Pending,
    InProgress,
    Completed,
}

impl StepStatus {
    fn as_str(self) -> &'static str {
        match self {
            Self::Pending => "pending",
            Self::InProgress => "in_progress",
            Self::Completed => "completed",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
struct GoalStep {
    text: String,
    status: StepStatus,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
struct GoalState {
    goal: String,
    steps: Vec<GoalStep>,
    revision: i64,
    #[serde(skip_serializing_if = "Option::is_none")]
    lifecycle: Option<Lifecycle>,
}

impl Default for GoalState {
    fn default() -> Self {
        Self {
            goal: String::new(),
            steps: Vec::new(),
            revision: 0,
            lifecycle: None,
        }
    }
}

struct ApplyPayload {
    goal: String,
    steps: Vec<Value>,
    revision: i64,
}

fn normalize_goal(goal: &str) -> Result<String, GoalError> {
    let goal = goal.trim();
    let chars = goal.chars().count();
    if chars > MAX_GOAL_CHARS {
        return Err(GoalError::new(
            "goal_too_long",
            format!("目标内容过长，最多允许 {MAX_GOAL_CHARS} 个字符。"),
        ));
    }
    Ok(goal.to_string())
}

fn normalize_steps(values: &[Value]) -> Result<Vec<GoalStep>, GoalError> {
    if values.len() > MAX_STEPS {
        return Err(GoalError::new(
            "too_many_steps",
            format!("步骤过多，最多允许 {MAX_STEPS} 项。"),
        ));
    }
    let mut steps = Vec::with_capacity(values.len());
    let mut in_progress = 0usize;
    for (index, value) in values.iter().enumerate() {
        let object = value.as_object().ok_or_else(|| {
            GoalError::new(
                "invalid_step",
                format!("第 {} 个步骤格式不正确。", index + 1),
            )
        })?;
        if object
            .keys()
            .any(|key| !matches!(key.as_str(), "text" | "status"))
        {
            return Err(GoalError::new(
                "unexpected_field",
                format!("第 {} 个步骤包含不支持的字段。", index + 1),
            ));
        }
        let text = object.get("text").and_then(Value::as_str).ok_or_else(|| {
            GoalError::new(
                "invalid_step",
                format!("第 {} 个步骤缺少文字内容。", index + 1),
            )
        })?;
        let text = text.trim();
        if text.is_empty() {
            return Err(GoalError::new("blank_step", "步骤内容不能为空。"));
        }
        let chars = text.chars().count();
        if chars > MAX_STEP_CHARS {
            return Err(GoalError::new(
                "step_too_long",
                format!("步骤内容过长，最多允许 {MAX_STEP_CHARS} 个字符。"),
            ));
        }
        let status_text = object
            .get("status")
            .and_then(Value::as_str)
            .ok_or_else(|| {
                GoalError::new(
                    "invalid_step_status",
                    "步骤状态只能是 pending、in_progress 或 completed。",
                )
            })?;
        let status = match status_text {
            "pending" => StepStatus::Pending,
            "in_progress" => {
                in_progress += 1;
                StepStatus::InProgress
            }
            "completed" => StepStatus::Completed,
            _ => {
                return Err(GoalError::new(
                    "invalid_step_status",
                    "步骤状态只能是 pending、in_progress 或 completed。",
                ));
            }
        };
        if in_progress > 1 {
            return Err(GoalError::new(
                "multiple_in_progress",
                "最多只能有一个步骤处于进行中。",
            ));
        }
        steps.push(GoalStep {
            text: text.to_string(),
            status,
        });
    }
    Ok(steps)
}

fn parse_revision(value: Option<&Value>) -> Result<i64, GoalError> {
    let revision = value.and_then(Value::as_i64).ok_or_else(|| {
        GoalError::new("invalid_revision", "计划版本号必须是非负整数。")
    })?;
    if revision < 0 {
        return Err(GoalError::new(
            "invalid_revision",
            "计划版本号必须是非负整数。",
        ));
    }
    Ok(revision)
}

fn parse_state_revision(value: Option<&Value>) -> Result<i64, GoalError> {
    let revision = value.and_then(Value::as_i64).ok_or_else(|| {
        GoalError::new("invalid_state", "保存的计划版本号不正确。")
    })?;
    if revision < 0 {
        return Err(GoalError::new("invalid_state", "保存的计划版本号不正确。"));
    }
    Ok(revision)
}

fn parse_state(raw: &str) -> Result<GoalState, GoalError> {
    if raw.trim().is_empty() {
        return Ok(GoalState::default());
    }
    let value: Value = serde_json::from_str(raw).map_err(|_| {
        GoalError::new("invalid_state", "保存的会话目标状态已损坏，请重新设置。")
    })?;
    let object = value.as_object().ok_or_else(|| {
        GoalError::new("invalid_state", "保存的会话目标状态格式不正确。")
    })?;
    if object
        .keys()
        .any(|key| !matches!(key.as_str(), "goal" | "steps" | "revision" | "lifecycle"))
    {
        return Err(GoalError::new(
            "invalid_state",
            "保存的会话目标状态包含不支持的字段。",
        ));
    }
    let goal = object
        .get("goal")
        .and_then(Value::as_str)
        .ok_or_else(|| {
            GoalError::new("invalid_state", "保存的会话目标状态缺少目标内容。")
        })?;
    let revision = parse_state_revision(object.get("revision"))?;
    let steps = object
        .get("steps")
        .and_then(Value::as_array)
        .ok_or_else(|| {
            GoalError::new("invalid_state", "保存的会话目标状态缺少计划步骤。")
        })?;
    let goal = normalize_goal(goal)?;
    let lifecycle = match object.get("lifecycle") {
        Some(value) => Some(serde_json::from_value(value.clone()).map_err(|_| {
            GoalError::new("invalid_state", "保存的目标状态或用量无效。")
        })?),
        None if !goal.is_empty() => Some(Lifecycle::new(None)),
        None => None,
    };
    Ok(GoalState {
        goal,
        lifecycle,
        steps: normalize_steps(steps)?,
        revision,
    })
}

fn parse_apply_payload(raw: &str) -> Result<ApplyPayload, GoalError> {
    let value: Value = serde_json::from_str(raw).map_err(|_| {
        GoalError::new("invalid_payload", "提交的目标和计划格式不正确。")
    })?;
    let object = value.as_object().ok_or_else(|| {
        GoalError::new("invalid_payload", "提交的目标和计划格式不正确。")
    })?;
    if object
        .keys()
        .any(|key| !matches!(key.as_str(), "goal" | "steps" | "revision"))
    {
        return Err(GoalError::new(
            "unexpected_field",
            "提交的内容包含不支持的字段。",
        ));
    }
    let goal = object
        .get("goal")
        .and_then(Value::as_str)
        .ok_or_else(|| {
            GoalError::new("invalid_payload", "缺少目标内容。")
        })?;
    let revision = parse_revision(object.get("revision"))?;
    let steps = object
        .get("steps")
        .and_then(Value::as_array)
        .ok_or_else(|| {
            GoalError::new("invalid_payload", "缺少计划步骤。")
        })?;
    Ok(ApplyPayload {
        goal: goal.to_string(),
        steps: steps.clone(),
        revision,
    })
}

fn encode_state(state: &GoalState) -> Result<String, GoalError> {
    serde_json::to_string(state).map_err(|_| {
        GoalError::new("invalid_state", "暂时无法保存计划状态，请重试。")
    })
}

pub fn state(raw: &str) -> Result<String, GoalError> {
    encode_state(&parse_state(raw)?)
}

pub fn apply(raw: &str, payload_json: &str) -> Result<String, GoalError> {
    let current = parse_state(raw)?;
    let payload = parse_apply_payload(payload_json)?;
    if payload.revision != current.revision {
        return Err(GoalError::new(
            "revision_conflict",
            "计划已被其他窗口修改，请刷新后重试。",
        ));
    }
    let goal = normalize_goal(&payload.goal)?;
    let steps = normalize_steps(&payload.steps)?;
    let revision = current.revision.checked_add(1).ok_or_else(|| {
        GoalError::new("revision_overflow", "计划版本号已达到上限，无法继续修改。")
    })?;
    let lifecycle = if goal == current.goal {
        current.lifecycle
    } else if goal.is_empty() {
        None
    } else {
        Some(Lifecycle::new(None))
    };
    encode_state(&GoalState {
        goal,
        lifecycle,
        steps,
        revision,
    })
}

fn render_instructions(state: &GoalState, tools_available: bool) -> Option<String> {
    if state.goal.is_empty() && state.steps.is_empty() {
        return None;
    }
    let mut lines = Vec::new();
    if state.goal.is_empty() {
        lines.push("当前会话未设置目标。".to_string());
    } else if let Some(meta) = &state.lifecycle {
        if meta.status != GoalStatus::Active {
            lines.push(format!("会话目标状态为 {}，不要自动继续该目标。", json!(meta.status)));
        } else {
            lines.push("当前会话目标".to_string());
        }
        lines.push(state.goal.clone());
        if let Some(budget) = meta.token_budget {
            lines.push(format!("目标已使用 {} 个 token，预算为 {budget}。", meta.tokens_used));
        }
    } else {
        lines.push("当前会话目标".to_string());
        lines.push(state.goal.clone());
    }
    lines.push(String::new());
    if tools_available {
        lines.push(format!("当前计划版本为 {}。", state.revision));
    } else {
        lines.push("当前计划".to_string());
    }
    if state.steps.is_empty() {
        lines.push("当前暂无步骤。".to_string());
    } else {
        for (index, step) in state.steps.iter().enumerate() {
            lines.push(format!(
                "{}. [{}] {}",
                index + 1,
                step.status.as_str(),
                step.text
            ));
        }
    }
    if tools_available {
        lines.push(String::new());
        lines.push(
            "可使用 update_plan 更新计划，并传入当前 revision 和完整 steps。不要修改用户设定的目标，步骤只按真实进度修改，最多一个步骤处于进行中。"
                .to_string(),
        );
    }
    Some(lines.join("\n"))
}

pub fn instructions(raw: &str, tools_available: bool) -> Result<Option<String>, GoalError> {
    let state = parse_state(raw)?;
    Ok(render_instructions(&state, tools_available))
}

pub fn definition() -> String {
    json!({
        "type": "function",
        "name": "update_plan",
        "description": "更新当前会话的任务计划。只能替换 steps，不能修改用户设定的 goal。必须携带最新 revision，过期 revision 会被拒绝。最多一个步骤处于 in_progress，步骤文本不能为空。传入空 steps 可以清空计划。",
        "parameters": {
            "type": "object",
            "properties": {
                "revision": {
                    "type": "integer",
                    "description": "当前计划 revision，必须来自最新状态或 update_plan 的返回值。"
                },
                "steps": {
                    "type": "array",
                    "description": "完整的新步骤列表，最多 32 项。传入空数组可以清空计划。",
                    "items": {
                        "type": "object",
                        "properties": {
                            "text": {
                                "type": "string",
                                "description": "步骤内容不能为空，最多 400 个字符。"
                            },
                            "status": {
                                "type": "string",
                                "enum": ["pending", "in_progress", "completed"],
                                "description": "步骤状态。"
                            }
                        },
                        "required": ["text", "status"],
                        "additionalProperties": false
                    }
                }
            },
            "required": ["revision", "steps"],
            "additionalProperties": false
        },
        "strict": true
    })
    .to_string()
}

fn update_tool(current: &GoalState, args_json: &str) -> Result<GoalState, GoalError> {
    let value: Value = serde_json::from_str(args_json).map_err(|_| {
        GoalError::new("invalid_payload", "工具参数格式不正确。")
    })?;
    let object = value
        .as_object()
        .ok_or_else(|| GoalError::new("invalid_payload", "工具参数格式不正确。"))?;
    if object.contains_key("goal") {
        return Err(GoalError::new(
            "goal_readonly",
            "update_plan 不能修改用户设定的目标。",
        ));
    }
    if object
        .keys()
        .any(|key| !matches!(key.as_str(), "revision" | "steps"))
    {
        return Err(GoalError::new(
            "unexpected_argument",
            "update_plan 不支持这个参数。",
        ));
    }
    let revision = parse_revision(object.get("revision"))?;
    if revision != current.revision {
        return Err(GoalError::new(
            "revision_conflict",
            "计划已更新，请使用最新版本重试。",
        ));
    }
    let steps_value = object
        .get("steps")
        .and_then(Value::as_array)
        .ok_or_else(|| GoalError::new("invalid_payload", "缺少计划步骤。"))?;
    let steps = normalize_steps(steps_value)?;
    let revision = current.revision.checked_add(1).ok_or_else(|| {
        GoalError::new("revision_overflow", "计划版本号已达到上限，无法继续修改。")
    })?;
    Ok(GoalState {
        goal: current.goal.clone(),
        lifecycle: current.lifecycle.clone(),
        steps,
        revision,
    })
}

fn summarize(state: &GoalState) -> String {
    if state.steps.is_empty() {
        return "计划已清空。".to_string();
    }
    let completed = state
        .steps
        .iter()
        .filter(|step| step.status == StepStatus::Completed)
        .count();
    let active = state
        .steps
        .iter()
        .filter(|step| step.status == StepStatus::InProgress)
        .count();
    let pending = state
        .steps
        .iter()
        .filter(|step| step.status == StepStatus::Pending)
        .count();
    format!(
        "计划已更新，共 {} 步，其中 {} 步进行中，{} 步已完成，{} 步待办。",
        state.steps.len(),
        active,
        completed,
        pending
    )
}

fn tool_error(error: &GoalError, revision: Option<i64>) -> String {
    json!({
        "ok": false,
        "error": error.code,
        "message": error.message.as_str(),
        "revision": revision
    })
    .to_string()
}

pub fn invoke(raw: &str, args_json: &str) -> String {
    let current = match parse_state(raw) {
        Ok(state) => state,
        Err(error) => return tool_error(&error, None),
    };
    match update_tool(&current, args_json) {
        Ok(next) => {
            let message = summarize(&next);
            json!({
                "ok": true,
                "message": message,
                "state": next
            })
            .to_string()
        }
        Err(error) => tool_error(&error, Some(current.revision)),
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiGoalsNative_state(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "goals state")
        .and_then(|raw| state(&raw).map_err(|error| error.to_string()));
    jni_command_result(&mut env, result, "goals state")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiGoalsNative_apply(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    payload_json: JString,
) -> jstring {
    let result = (|| {
        let state_json = jni_string_arg(&mut env, &state_json, "goals state")?;
        let payload_json = jni_string_arg(&mut env, &payload_json, "goals payload")?;
        apply(&state_json, &payload_json).map_err(|error| error.to_string())
    })();
    jni_command_result(&mut env, result, "goals apply")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiGoalsNative_instructions(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    tools_available: jboolean,
) -> jstring {
    let result = jni_string_arg(&mut env, &state_json, "goals state")
        .and_then(|raw| {
            instructions(&raw, tools_available != 0).map_err(|error| error.to_string())
        });
    match result {
        Ok(Some(value)) => jni_string_result(&mut env, value, "goals instructions"),
        Ok(None) => std::ptr::null_mut(),
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalArgumentException", error);
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiGoalsNative_definition(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_string_result(&mut env, definition(), "goals definition")
}

#[no_mangle]
pub extern "system" fn Java_io_github_androiddesktop_HegimiGoalsNative_invoke(
    mut env: JNIEnv,
    _class: JClass,
    state_json: JString,
    args_json: JString,
) -> jstring {
    let result = (|| {
        let state_json = jni_string_arg(&mut env, &state_json, "goals state")?;
        let args_json = jni_string_arg(&mut env, &args_json, "goals args")?;
        Ok(invoke(&state_json, &args_json))
    })();
    jni_command_result(&mut env, result, "goals invoke")
}
