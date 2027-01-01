const windows = { id: "official-window-check", key: "windows", title: "窗口核验", short: "窗口", icon: "side" };
const references = { id: "official-references", key: "references", title: "会话资料", short: "资料", icon: "book",
  count: state => state.actions?.documents?.length };
const journal = { id: "official-run-journal", key: "journal", title: "执行记录", short: "记录", icon: "history" };
const access = { id: "official-tool-access", key: "access", title: "工具权限" };
export const actionModules = [windows, references, journal];
const modes = [
  ["chat", "仅对话", "只回复消息，不调用工具。"],
  ["observe", "只读", "仅查看应用和窗口列表、核验窗口、查阅本会话已添加的资料。"],
  ["plan", "计划", "只查询信息、制订和更新计划，不执行设备操作。"],
  ["execute", "执行", "允许调用所有已启用的工具，可能操作窗口、文件或终端。"],
];
const enabled = (state, id) => state.plugins.some(p => p.official && p.id === id && p.enabled);
const messages = state => state.sessions.find(s => String(s.id) === String(state.sessionId))?.messages || [];
const names = {
  settings_read:"读取独立设置", settings_update:"修改独立设置", get_context_remaining:"查看上下文余量",
  new_context:"开始新上下文", wait_for_environment:"等待运行环境", sleep:"等待新输入",
  request_user_input_async:"发送问题", send_message_to_user_async:"发送进展", request_permissions:"请求目录权限",
  list_available_plugins_to_install:"查找可安装插件", request_plugin_install:"确认插件安装",
  list_agents:"查看子代理", send_message:"传递消息", followup_task:"追加任务", interrupt_agent:"中断子代理",
  desktop_settings_get:"读取桌面配置", desktop_settings_set:"修改桌面配置", settings_catalog:"查找设置项",
  settings_open:"打开设置", settings_controls:"查看设置控件", settings_apply:"调整设置",
  ide_open_project:"打开工程", ide_open_file:"打开源码", ide_read_file:"读取源码", ide_write_file:"写入源码",
  ide_build:"构建工程", ide_build_result:"查看构建结果",
  read_file:"读取文件", list_dir:"查看目录", grep_files:"搜索代码", apply_patch:"修改文件",
  exec_command:"执行命令", write_stdin:"跟进终端任务", terminal_run:"运行终端命令",
  spawn_agent:"分配子任务", send_input:"补充子任务", wait_agent:"等待子代理", close_agent:"关闭子代理",
  resume_agent:"恢复子代理", request_user_input:"等待你的回答", manage_sidebar:"调整侧边栏",
  tool_search:"查找工具", wait:"等待任务", delay:"等待", clock:"查询时间", web_search:"联网搜索",
  view_image:"查看图片", view_images:"查看图片", files_list:"查看文件", files_search:"搜索文件",
  window_background_browser: "后台浏览器", window_background_create: "创建后台窗口",
  window_background_list: "查询后台窗口", window_background_close: "关闭后台窗口",
  window_background_observe: "查看后台窗口", window_background_tap: "点击后台窗口",
  desktop_permissions: "检查窗口授权", desktop_observe: "核验窗口", app_launch: "启动应用", app_list: "查询应用", window_list: "列出窗口",
  window_maximize: "切换最大化", window_focus: "聚焦窗口", window_minimize: "最小化窗口",
  window_close: "关闭窗口", browser_action: "浏览网页", update_plan: "更新计划",
  reference_read: "读取资料", reference_list: "列出资料", reference_search: "检索资料",
};

function activity(state, source = messages(state)) {
  const rows = [];
  const pending = [];
  let turn = 0;
  for (const m of source) {
    if (m.role === "user") {
      pending.length = 0;
      turn++;
    } else if (m.role === "tool") {
      if (!m.toolArgs && !/^调用\s/.test(m.text || "") &&
          pending.some(row=>m.callId ? row.callId===m.callId : row.name===m.toolName)) continue;
      const row = { name: m.toolName, callId:m.callId, input: m.toolArgs, turn, status: "未返回" };
      pending.push(row);
      rows.push(row);
    } else if (m.role === "tool_result") {
      const index = pending.findIndex(row=>m.callId ? row.callId===m.callId : row.name===m.toolName);
      const row = index < 0 ? {name:m.toolName,turn} : pending.splice(index,1)[0];
      if (index < 0) rows.push(row);
      row.output = m.text || "";
      row.status = resultStatus(row.output);
    } else if (m.role === "error") {
      rows.push({ name: "对话请求", turn, output: m.text, status: "异常" });
      pending.length = 0;
    }
  }
  if (state.busy) for (const row of pending) row.status = "运行中";
  return rows;
}

export function runningSummary(state, session) {
  if (!session?.busy) return "";
  const log = session.messages || [];
  let start = log.length;
  while (start && log[start - 1].role !== "user") start--;
  const rows = activity({busy:true}, log.slice(start));
  if (!rows.length) return "";
  const running = rows.filter(row=>row.status === "运行中");
  const finished = rows.filter(row=>row.status !== "运行中");
  const issues = finished.filter(issue);
  const parts = [];
  if (finished.length) {
    const recent = [...new Set(finished.map(row=>names[row.name] || row.name))].slice(-2);
    const label = recent.join("、") + (finished.length > recent.length ? "等" : "");
    parts.push(label + " " + finished.length + " 项已返回");
  }
  if (issues.length) parts.push(issues.length + " 项需检查");
  if (state.actions?.policy?.approvals?.length) parts.push("等待审批");
  else if (state.question) parts.push("等待你的回答");
  else if (running.length) {
    const tasks = [...new Set(running.map(row=>names[row.name] || row.name))];
    parts.push("正在" + tasks.slice(0,2).join("、") + (running.length > 1 ? "（并行 " + running.length + " 项）" : ""));
  }
  return parts.join(" · ");
}

function resultStatus(text) {
  if (/^\s*\{/.test(text)) {
    try {
      const value = JSON.parse(text);
      if (value.timed_out) return "超时";
      if (value.ok === false || value.error || (typeof value.exit_code === "number" && value.exit_code !== 0)) return "异常";
      if (value.matched === false) return "未匹配";
      if (value.matched === true) return "已匹配";
    } catch (error) {
      if (!(error instanceof SyntaxError)) throw error;
    }
  }
  return /^\s*(错误|失败|操作失败|请求失败|error\b|failed\b)/i.test(text) ? "异常" : "已返回";
}

const issue = row => ["超时", "异常", "未返回", "未匹配"].includes(row.status);
export function toolReceipt(item, busy) {
  const result = item.messages.find(m => m.role === "tool_result");
  const status = result ? resultStatus(result.text || "") : busy ? "运行中" : "未返回";
  const name = names[item.toolName] || item.toolName || "工具";
  return { label: name + " · " + status, issue: issue({ status }), status };
}

const summary = row => (names[row.name] || row.name) + " · " + row.status;

export function createActions({ el, icon, button, send, getState, fill, open, notice }) {
  const drafts = new Map();
  const pending = new Map();
  const searches = new Map();
  let active;
  const emit = (plugin, operation, payload = {}) => send("action-plugin", {
    sessionId: getState().sessionId, plugin: plugin.id, operation, ...payload,
  });
  const bar = (...items) => {
    const wrap = el("div", "act-bar");
    wrap.append(...items);
    return wrap;
  };
  const title = (label, extra) => {
    const node = el("div", "aw-section-heading");
    node.append(el("strong", "", label), extra);
    return node;
  };
  const note = text => el("p", "act-note", text);
  const primary = (label, fn) => button(label, fn, "aw-button aw-accent");
  const field = (label, value = "", multiline = false) => {
    const input = el(multiline ? "textarea" : "input", "act-field");
    input.placeholder = label;
    input.setAttribute("aria-label", label);
    input.value = value;
    return input;
  };
  const card = (heading, caption) => {
    const node = el("section", "act-card");
    node.append(el("strong", "", heading), note(caption));
    return node;
  };
  const dialog = el("dialog", "act-dialog");
  dialog.setAttribute("aria-label", "工具权限");
  document.body.append(dialog);

  function showAccess() {
    const state = getState();
    if (!enabled(state, access.id)) return notice("请到插件管理启用「工具权限」后再修改。", true);
    const pane = el("div", "act-body");
    pane.append(title("本会话的工具权限", button("关闭", () => dialog.close())));
    for (const [id, label, description] of modes) {
      const item = button("", () => {
        if (state.sessionId === getState().sessionId) emit(access, "change", { mode: id });
        dialog.close();
      }, "act-choice");
      item.disabled = state.busy;
      item.setAttribute("aria-pressed", String(state.actions.mode === id));
      const copy = el("span");
      copy.append(el("strong", "", label), note(description));
      item.append(icon("check"), copy);
      pane.append(item);
    }
    pane.append(note(state.busy ? "先停止当前任务，才能切换权限。" : "分支和子代理继承当前权限。你主动发送的文字和图片仍会交给所选模型。"));
    dialog.replaceChildren(pane);
    window.showAppWindow(dialog);
  }

  function update(state) {
    const on = enabled(state, access.id);
    if (dialog.open && (active !== state.sessionId || !on || state.busy)) dialog.close();
    active = state.sessionId;
    for (const map of [drafts, pending, searches]) {
      for (const key of map.keys()) if (!state.sessions.some(s => s.id === key)) map.delete(key);
    }
    const waiting = pending.get(active);
    if (waiting && state.actions?.documents?.some(doc => !waiting.ids.has(doc.id) && doc.title === waiting.title)) {
      if (drafts.get(active)?.text === waiting.text) drafts.delete(active);
      pending.delete(active);
    }
  }

  function windowPanel(container, state) {
    const snapshot = state.actions?.snapshot;
    if (!enabled(state, "official-desktop")) {
      container.append(note("请先在插件管理启用「桌面与浏览器」。"));
      return;
    }
    const refresh = () => emit(windows, "refresh");
    container.append(title("当前桌面", button("刷新", refresh)));
    if (enabled(state, "official-background-windows")) {
      const draft = (tool, args) => fill("/tool window_background_" + tool + " " + JSON.stringify(args));
      const buttons = bar(button("查看后台窗口", () => draft("list", {})));
      if (state.actions.mode === "execute") {
        if (enabled(state, "official-browser")) {
          buttons.append(button("新建后台浏览器", () => draft("browser", {action:"create"})),
            button("关闭后台浏览器", () => draft("browser", {action:"close"})));
        }
        buttons.append(button("新建后台应用", () => draft("create", {package:""})));
      }
      container.append(buttons, note("后台窗口仅供当前会话使用。操作先放入输入框，确认发送后生效。"));
    }
    if (!snapshot) {
      container.append(note("刷新后可查看应用窗口，不读取屏幕内容。"));
      return;
    }
    const auth = snapshot.permissions;
    if (auth) {
      const unknown = new Set(auth.unknownFields);
      const flag = (key,yes,no) => unknown.has(key) ? "未知" : auth[key] ? yes : no;
      const hints = {Auto:"自动", ShizukuSui:"Shizuku / Sui", WirelessAdb:"无线 ADB", Root:"Root", Stellar:"Stellar"};
      const panel = el("details","act-card desk-status");
      panel.open = true;
      panel.append(el("summary","", "窗口授权 · CORE " + flag("coreReady","就绪","未就绪")));
      const values = [
        ["通道偏好",unknown.has("preferredChannel")?"未知":hints[auth.preferredChannel]||auth.preferredChannel],
        ["桌面会话",auth.desktopStarted ? "已启动" : "未启动"],
        ["后台会话",flag("backgroundSession","已请求","未请求")],
        ["锁屏",flag("locked","已锁定","未锁定")],
        ["Shizuku 服务",flag("shizukuAlive","在线","离线")],
        ["Shizuku 授权",auth.shizukuAlive ? flag("shizukuGranted","已授权","未授权") : "未连接"],
        ["Shizuku 特权后端",flag("shizukuPrivileged","可用","不可用")],
        ["Root 授权记录",flag("rootAuthorizationRecorded","已记录","无记录")],
        ["ADB",flag("adbConnected","已连接","未连接")],
        ["悬浮窗",flag("overlayGranted","已允许","未允许")],
      ];
      const info = el("dl");
      for (const [label,value] of values) info.append(el("dt","",label),el("dd","",value));
      panel.append(info,note("查询不会发起授权。通道偏好和 Root 授权记录不代表当前连接。内置窗口可独立运行。"));
      container.append(panel);
    } else container.append(note(snapshot.probeError || "正在检查授权和服务状态…"));
    const items = snapshot.windows;
    container.append(note(new Date(snapshot.time).toLocaleTimeString() + " · " + items.length + " 个应用窗口"));
    const list = el("div", "act-list");
    for (const w of items) {
      const bounds = w.bounds;
      const tags = [w.minimized ? "已最小化" : w.visible ? "已显示" : "未显示",
        w.maximized && !w.minimized && "最大化", w.focused && "当前焦点",
        bounds && (bounds[2] - bounds[0]) + " × " + (bounds[3] - bounds[1])].filter(Boolean);
      const row = card((w.app || w.package) + " · #" + w.window_id, w.package);
      row.dataset.focused = String(w.focused);
      const status = el("div", "act-tags");
      for (const tag of tags) status.append(el("span", "", tag));
      const cite = button("引用状态", () => fill("窗口 #" + w.window_id + " " + w.package + "，" + tags.join("，")));
      const tools = bar(cite);
      if (state.actions.mode !== "chat") tools.append(button("请求核验", () =>
        fill("请用 desktop_observe 核验窗口 " + w.window_id + "（" + w.package + "）的当前状态，不要修改窗口。")));
      row.append(status, tools);
      list.append(row);
    }
    if (!items.length) list.append(note("还没有应用窗口。"));
    container.append(list);
  }

  function stage(title, text) {
    const id = getState().sessionId;
    if (text.length > 24000) return notice("选区超过 24000 字，请缩小范围。", true);
    if (drafts.get(id)?.text) return notice("会话资料里还有草稿，请先保存或清空。", true);
    drafts.set(id, { title: title.slice(0, 80), text });
    open("references");
  }

  function library(container, state) {
    const session = state.sessionId;
    const docs = state.actions.documents || [];
    if (state.actions.error) return container.append(note(state.actions.error));
    const draft = drafts.get(session);
    container.append(title("会话资料", el("span", "", docs.length + " / 12")));
    container.append(note("仅保存到本会话。加入后，允许当前模型按需检索原文。请勿加入密钥等敏感信息。"));
    const editor = el("details", "act-editor");
    editor.open = !!draft || !docs.length;
    editor.append(el("summary", "", "添加文字资料"));
    const name = field("资料标题", draft?.title);
    name.maxLength = 80;
    const body = field("粘贴文字，或从文件预览选中一段加入", draft?.text, true);
    body.maxLength = 24000;
    const save = primary("允许本会话检索", () => {
      const title = name.value.trim();
      pending.set(session, { title, ids: new Set(docs.map(d => d.id)), text: body.value });
      emit(references, "add", { title, text: body.value });
    });
    const sync = () => {
      drafts.set(session, { title: name.value, text: body.value });
      save.disabled = !name.value.trim() || !body.value.trim() || docs.length >= 12;
    };
    save.disabled = !name.value.trim() || !body.value.trim() || docs.length >= 12;
    name.oninput = body.oninput = sync;
    editor.append(name, body, bar(button("清空草稿", () => {
      drafts.delete(session);
      name.value = body.value = "";
      save.disabled = true;
    }), save));
    container.append(editor);
    if (!docs.length) return;
    const query = field("搜索资料正文", searches.get(session));
    query.type = "search";
    query.oninput = () => searches.set(session, query.value);
    const search = () => {
      if (query.value.trim()) emit(references, "search", { args: { query: query.value.trim() } });
      else emit(references, "dismiss");
    };
    query.onkeydown = e => { if (e.key === "Enter") { e.preventDefault(); search(); } };
    container.append(bar(query, button("搜索", search)));
    const read = args => emit(references, "read", { args });
    const preview = state.actions.preview;
    const list = el("div", "act-list");
    if (preview) {
      list.append(title(preview.title || ("匹配 " + preview.total + " 行"), button("返回资料", () => {
        searches.delete(session); emit(references, "dismiss");
      })));
      if (preview.matches) {
        for (const hit of preview.matches) {
          const row = card(hit.title + " · 第 " + hit.line + " 行", hit.excerpt);
          row.append(button("查看原文", () => read({ id: hit.id, line: hit.line, offset: hit.offset })));
          list.append(row);
        }
        if (preview.total > preview.matches.length) list.append(note("显示前 16 条，请增加关键词缩小范围。"));
      } else {
        const text = preview.content.map(line => line.line + "  " + line.text).join("\n");
        const controls = bar(button("引用这段", () => fill(preview.title + "\n" + text)));
        if (preview.next) controls.append(button("下一段", () => read(preview.next)));
        list.append(el("pre", "act-output", text), controls);
      }
    } else {
      for (const doc of docs) {
        const row = card(doc.title, doc.lines + " 行 · " + doc.length + " 字");
        const remove = button("移除", () => {
          const ask = bar(note("移除后，已有消息中的引用仍保留。"),
            button("取消", () => ask.replaceWith(controls)), button("确认移除", () => emit(references, "remove", { id: doc.id })));
          controls.replaceWith(ask);
        });
        const controls = bar(button("查看", () => read({ id: doc.id })), remove);
        row.append(controls);
        list.append(row);
      }
    }
    container.append(list);
  }

  function review(container, state) {
    const rows = activity(state);
    const failed = rows.filter(issue);
    const counts = new Map();
    for (const row of rows) counts.set(row.name, (counts.get(row.name) || 0) + 1);
    container.append(title("执行记录", el("span", "", rows.length + " 条 · " + failed.length + " 条待检查")));
    if (!rows.length) return container.append(note("调用工具或请求出错后，记录会按轮次显示在这里。"));
    const search = field("查找工具名或输出");
    search.type = "search";
    const list = el("div", "act-list");
    let issuesOnly = false;
    const toggle = button("仅待检查", () => {
      issuesOnly = !issuesOnly;
      toggle.setAttribute("aria-pressed", String(issuesOnly));
      paint();
    });
    const brief = button("整理交接", () => {
      const plan = state.goals;
      const lines = ["当前任务", plan?.goal || state.sessions.find(s => s.id === state.sessionId)?.title];
      if (plan?.steps?.length) lines.push("计划", ...plan.steps.map(s => (s.status === "completed" ? "[x] " : "[ ] ") + s.text));
      lines.push("最近活动", ...rows.slice(-10).map(row => "第 " + row.turn + " 轮 · " + summary(row)));
      if (failed.length) lines.push("待检查", ...failed.slice(-5).map(row => "第 " + row.turn + " 轮 · " + summary(row)));
      if (failed.length) lines.push("请先核对标为待检查的操作，不要重复有副作用的步骤。");
      fill(lines.join("\n"));
    });
    const paint = () => {
      const term = search.value.trim().toLowerCase();
      list.replaceChildren();
      for (const row of [...rows].reverse()) {
        if (issuesOnly && !issue(row)) continue;
        if (term && ![row.name, summary(row), row.output].join(" ").toLowerCase().includes(term)) continue;
        const detail = el("details", "act-entry");
        detail.dataset.issue = String(issue(row));
        const header = el("summary");
        header.append(el("span", "", "第 " + row.turn + " 轮"), el("strong", "", names[row.name] || row.name),
          el("span", "", row.status));
        detail.append(header);
        detail.ontoggle = () => {
          if (!detail.open || detail.children.length > 1) return;
          if (row.input) detail.append(note("请求参数"), el("pre", "act-output", row.input));
          if (row.output) detail.append(note("原始结果"), el("pre", "act-output", row.output));
          if (issue(row)) detail.append(button("拟写排查请求", () =>
            fill("请先排查第 " + row.turn + " 轮的 " + row.name + "（" + row.status + "），核对现状后再建议下一步，不要直接重试。")));
        };
        list.append(detail);
      }
      if (!list.children.length) list.append(note("没有匹配的记录。"));
    };
    search.oninput = paint;
    const filters = bar();
    for (const [name, count] of [...counts].sort((a,b) => b[1] - a[1]).slice(0, 4)) {
      filters.append(button((names[name] || name) + " · " + count, () => {
        search.value = search.value === name ? "" : name;
        paint();
      }, "act-filter"));
    }
    container.append(bar(search, toggle), filters, bar(brief),
      note("已返回只表示收到结果。交接草稿不包含工具参数和原始输出。"), list);
    paint();
  }

  return {
    update, stage, access: showAccess, toolReceipt,
    destination: id => id === access.id ? access : null,
    opened(key) {
      if (key === windows.key && enabled(getState(), "official-desktop")) emit(windows, "refresh");
    },
    key(section, state) {
      if (section === journal.key) return [messages(state).length, state.busy];
      if (section === references.key) return [state.actions?.documents, state.actions?.preview, state.actions?.error];
      if (section === windows.key) return [state.actions?.snapshot, enabled(state, "official-desktop"), state.actions?.mode];
      return null;
    },
    render(key, container, state) {
      if (key === windows.key) windowPanel(container, state);
      if (key === references.key) library(container, state);
      if (key === journal.key) review(container, state);
    },
  };
}
