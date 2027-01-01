const groups = {
  inspect: "应用与窗口查询", plan: "更新计划", references: "会话资料", desktop: "桌面操作",
  browser: "浏览器与网页", files: "文件与图片", terminal: "终端与 ADB", management: "技能与插件管理",
  plugins: "扩展插件", mcp: "MCP 服务", system: "系统与其他",
};
const rules = [["allow", "允许"], ["ask", "每次询问"], ["deny", "拒绝"]];
const ruleText = value => rules.find(x => x[0] === value)?.[1] || "允许";
export const modeOptions = [["execute","执行"], ["plan","计划"], ["observe","只读"], ["chat","仅对话"]];
const accessEnabled = state => state.plugins.some(p => p.official && p.id === "official-tool-access" && p.enabled);
const ruleFor = (state, item) => {
  const rules = state.actions.policy.rules;
  return rules["tool:" + item.function.name] || rules["group:" + item.group] || "allow";
};
function listedTools(state) {
  const config = state.config;
  if (config.connected && config.imageInput) return state.tools;
  const unavailable = config.connected ? "图片输入已关闭" : "尚未连接模型";
  return state.tools.map(item => item.available && item.function.name === "view_images"
    ? { ...item, available: false, unavailable } : item);
}

export function permissionPage(ui) {
  const { make, inputField, button, row, group, select, getState, body, send } = ui;
  const apply = (operation, payload) => send("action-plugin", {
    plugin: "official-tool-access", sessionId: getState().sessionId, operation, ...payload,
  });
  const mode = select("新会话模式", modeOptions);
  mode.onchange = () => apply("default", { mode: mode.value });
  const search = inputField("", "search");
  search.className = "act-field";
  search.placeholder = "搜索工具或分类";
  search.setAttribute("aria-label", search.placeholder);
  const list = make("div", "pref-rule-list");
  const desc = make("p", "pref-muted");
  body.append(group("会话默认值", row("新会话模式", "不改变当前会话。子代理和分支沿用父会话的权限。", mode)),
    group("工具规则", desc, search, list));
  let signature;
  function render() {
    const state = getState();
    const active = accessEnabled(state);
    mode.value = state.actions.defaultMode;
    mode.disabled = !active || state.busy;
    desc.textContent = !active ? "工具权限插件已停用，保留已设限制。请重新启用后修改。" :
      state.busy ? "任务进行中，停止或完成后可修改规则。" :
      "规则保存在本机，作用于所有会话。单个工具的设置优先，不能突破会话模式或插件停用限制。";
    const items = listedTools(state);
    const policy = state.actions.policy.rules;
    const query = search.value.trim().toLowerCase();
    const key = JSON.stringify([query, active, state.busy, policy, items.map(x => [x.function.name, x.unavailable])]);
    if (key === signature) return;
    signature = key;
    const expanded = new Set([...list.querySelectorAll("details[open]")].map(n => n.dataset.group));
    const control = (key, name, inherit) => {
      const choices = key.startsWith("tool:") ? [["inherit", "随组 · " + ruleText(inherit)], ...rules] : rules;
      const input = select(name + " 权限", choices);
      input.value = policy[key] || choices[0][0];
      input.disabled = !active || state.busy;
      input.onchange = () => apply("rule", {key, value: input.value});
      return input;
    };
    list.replaceChildren();
    for (const [id, title] of Object.entries(groups)) {
      const section = items.filter(item => item.group === id &&
        [title, item.function.name, item.function.description].join(" ").toLowerCase().includes(query));
      if (!section.length) continue;
      const details = make("details", "pref-rule");
      details.dataset.group = id;
      details.open = !!query || expanded.has(id);
      const label = make("summary");
      label.append(make("strong", "", title), make("small", "", section.filter(x => x.available).length + "/" + section.length + " 可用"));
      details.append(label, row("整组", "仅作用于跟随分类的工具", control("group:" + id, title)));
      for (const item of section) {
        const tool = item.function;
        const hint = item.available ? tool.description : item.unavailable + " · " + tool.description;
        details.append(row(tool.name, hint, control("tool:" + tool.name, tool.name, policy["group:" + id])));
      }
      list.append(details);
    }
    if (!list.children.length) list.append(make("p", "pref-muted", "没有匹配项"));
  }
  search.oninput = render;
  return render;
}

export function createApproval({ make, button, send }) {
  const modal = make("dialog", "pref-dialog");
  modal.setAttribute("aria-label", "工具请求确认");
  document.body.append(modal);
  let current = null;
  let signature;
  function decide(request, allow) {
    if (!request || request !== current) return;
    current = null;
    modal.close();
    send("action-plugin", {
      plugin: "official-tool-access", operation: "decide", sessionId: request.sessionId,
      targetSessionId: request.targetSessionId, requestId: request.id, allow,
    });
  }
  modal.oncancel = event => {
    event.preventDefault();
    decide(current, false);
  };
  return state => {
    const policy = state.actions.policy;
    const requests = policy.approvals ?? (policy.approval ? [policy.approval] : []);
    if (!requests.length || !accessEnabled(state)) {
      if (modal.open) modal.close();
      current = null;
      signature = null;
      return;
    }
    const sessionId = state.sessionId;
    const entries = requests.map(request => {
      const targetSessionId = request.sessionId ?? sessionId;
      const owner = state.sessions.find(item => String(item.id) === String(targetSessionId));
      const child = owner?.subagent || String(targetSessionId) !== String(sessionId);
      const label = child ? "子代理 · " + (owner?.title || targetSessionId) : "当前会话";
      return { ...request, sessionId, targetSessionId, label };
    });
    const key = JSON.stringify([sessionId, entries.map(item => [item.id, item.targetSessionId, item.label])]);
    if (current && key === signature) return;
    signature = key;
    const pane = make("div", "act-body");
    const picker = make("select", "profile-picker");
    picker.setAttribute("aria-label", "选择待审批请求");
    entries.forEach((entry, index) => {
      picker.append(new Option((index + 1) + ". " + entry.label + " · " + entry.name, entry.id));
    });
    const detail = make("div");
    function show(request) {
      current = request;
      picker.value = request.id;
      const buttons = make("div", "act-bar");
      buttons.append(button("拒绝", () => decide(request, false), "small"),
        button("仅允许这一次", () => decide(request, true), "small primary"));
      detail.replaceChildren(make("h3", "", "允许调用 " + request.name + "？"),
        make("p", "pref-muted", request.label + " · " + request.targetSessionId),
        make("p", "pref-muted", "请核对参数。两分钟内未确认，本次操作将被拒绝。"),
        make("pre", "act-output", request.arguments), buttons);
    }
    if (entries.length > 1) {
      picker.onchange = () => show(entries[picker.selectedIndex]);
      pane.append(make("p", "pref-muted", entries.length + " 条待审批请求"), picker);
    }
    pane.append(detail);
    show(entries.find(item => item.id === current?.id) || entries[0]);
    modal.replaceChildren(pane);
    if (!modal.open) window.showAppWindow(modal);
  };
}

export function toolLibrary({ make, button, controls, showDialog, inputField, getState, openSettings, fill, close, showMcp }) {
  const state = getState();
  const items = listedTools(state);
  const list = make("div", "list pref-tools");
  const search = inputField("", "search");
  search.className = "act-field";
  search.placeholder = "搜索工具名、用途或分类";
  search.setAttribute("aria-label", search.placeholder);
  let only = false;
  const toggle = button("仅当前可用", () => {
    only = !only;
    toggle.setAttribute("aria-pressed", String(only));
    render();
  }, "small");
  function render() {
    list.replaceChildren();
    const query = search.value.trim().toLowerCase();
    for (const item of items) {
      const tool = item.function;
      const group = groups[item.group] || "其他";
      if ((only && !item.available) || ![tool.name, tool.description, group].join(" ").toLowerCase().includes(query)) continue;
      const detail = make("details", "tool-definition");
      const label = make("summary");
      label.append(make("span", "", tool.name), make("small", "", group + " · " +
        (item.available ? ruleText(ruleFor(state,item)) : item.unavailable)));
      detail.append(label, make("p","muted",tool.description));
      if (tool.parameters) detail.append(make("pre","detail-code",JSON.stringify(tool.parameters,null,2)));
      if (item.available) detail.append(controls(button("放入输入框", () => {
        close(); fill("/tool " + tool.name + " {}");
      })));
      list.append(detail);
    }
    if (!list.children.length) list.append(make("p","pref-muted","没有匹配的工具"));
  }
  search.oninput = render;
  render();
  showDialog("tools", "工具 · " + items.filter(x=>x.available).length + " 可用 / " + items.length + " 已注册",
    search, controls(toggle, button("权限规则", () => openSettings("permissions")), button("MCP 服务",showMcp)), list);
}
