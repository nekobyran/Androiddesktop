// Provider rows and the composer use the same scoped identities as Ainavol.
// Interaction reference: anomalyco/opencode v1.4.0, packages/app/src/components.
const formatTokens = new Intl.NumberFormat("zh-CN");
const providers = state => state?.models?.providers || [];
const ready = p => p.enabled && p.connected;
const isCurrent = (state, p, m) => state.config.providerId === p.id && state.config.model === m.id;
const matches = (query, ...parts) => parts.join(" ").toLocaleLowerCase().includes(query.trim().toLocaleLowerCase());
const metadata = m => [m.name !== m.id ? m.id : "", m.contextTokens > 0 ? formatTokens.format(m.contextTokens) + " tokens" : "",
  m.imageInput === true ? "可看图" : m.imageInput === false ? "仅文本" : ""].filter(Boolean).join(" · ");

export function contextUsageText(usage) {
  const { used, limit } = usage || {};
  if (!Number.isFinite(used)) return limit > 0 ? `上限 ${formatTokens.format(limit)} tokens` : "暂无用量数据";
  const amount = (usage.source === "estimated" ? "约 " : "") + formatTokens.format(used);
  return limit > 0 ? `${amount} / ${formatTokens.format(limit)} tokens` : `${amount} tokens`;
}

export const officialModelProvider = {
  id: "official-model-provider",
  pages: [
    { id: "providers", title: "供应商", icon: "plugin", terms: "服务商 登录 连接 密钥 provider connect OpenAI ChatGPT Codex auth.json Anthropic Claude OpenCode DeepSeek Kimi Moonshot 智谱 GLM Mistral 硅基流动 SiliconFlow Gemini OpenRouter Groq Ollama 本机 自定义 API 地址" },
    { id: "models", title: "模型管理", icon: "detail", terms: "模型列表 启用 停用 搜索 管理 models 上游" },
    { id: "context", title: "模型偏好", icon: "settings", terms: "Token 图片 输入 视觉 上下文 context" },
  ],
  createPage(host, id, body) {
    const send = (operation, params) => host.send("model-provider", { operation, ...params });
    const ui = { ...host, dispatch: send, body };
    if (id === "providers") return connectionPage(ui);
    if (id === "models") return modelsPage(ui);
    return optionsPage(ui);
  },
};

function searchBox({ make, icon, inputField }, hint) {
  const box = make("label", "provider-search");
  const input = inputField("", "search");
  input.placeholder = hint;
  input.setAttribute("aria-label", hint);
  box.append(icon("search"), input);
  return { box, input };
}

function switchFor({ make, inputField }, name, checked, apply) {
  const label = make("label", "settings-switch");
  const toggle = inputField("", "checkbox");
  toggle.setAttribute("role", "switch");
  toggle.setAttribute("aria-label", name);
  toggle.checked = checked;
  toggle.addEventListener("change", () => apply(toggle.checked));
  label.append(toggle, make("span"));
  return label;
}

function identity(ui, p) {
  const badge = ui.make("span", "provider-mark", p.name.slice(0, 1).toUpperCase());
  badge.setAttribute("aria-hidden", "true");
  return badge;
}

function connectionPage(ui) {
  const { make, button, group, field, inputField, row, actions, getState, dispatch, body, selectPage } = ui;
  const search = searchBox(ui, "搜索供应商");
  const pane = make("div", "provider-connections");
  const form = make("form", "provider-form");
  form.autocomplete = "off";
  const add = button("添加自定义供应商", () => edit(), "small primary");
  const bar = make("div", "provider-bar");
  bar.append(search.box, add);
  body.append(bar, form, pane);
  let editing;
  let previous = "";
  let pending;
  function reset() {
    form.replaceChildren();
    form.onsubmit = null;
    editing = undefined;
    pending = undefined;
  }
  function edit(p) {
    reset();
    editing = p?.id || "";
    const custom = !p || p.custom;
    const name = inputField(p?.name || "");
    name.placeholder = "例如 工作服务";
    name.maxLength = 64;
    const address = inputField(p?.endpoint || "", "url");
    address.placeholder = "https://example.com/v1";
    address.autocomplete = "off";
    address.spellcheck = false;
    address.readOnly = !custom;
    const secret = inputField("", "password");
    secret.placeholder = p?.connected ? "已配置，留空沿用" : "填入此服务的密钥";
    secret.autocomplete = "new-password";
    const manual = inputField((p?.manual || []).join(", "));
    manual.spellcheck = false;
    manual.placeholder = "可选，用逗号分隔多个模型 ID";
    const fields = make("div", "provider-fields");
    if (custom) fields.append(field("供应商名称", name));
    fields.append(field("服务地址", address));
    if (!p?.local) fields.append(field("API 密钥", secret));
    fields.append(field("手动添加模型", manual));
    const submit = make("button", "small primary", "保存并获取模型");
    submit.type = "submit";
    form.onsubmit = event => {
      event.preventDefault();
      if (custom && !name.value.trim()) return name.focus();
      if (!address.value.trim() || !address.validity.valid) return address.focus();
      if (!p?.local && !secret.value.trim() && (!p?.connected || address.value.trim() !== p.endpoint)) return secret.focus();
      pending = { id: editing, ids: providers(getState()).map(x => x.id) };
      dispatch("connect", { provider: editing, name: name.value.trim(), endpoint: address.value.trim(),
        apiKey: secret.value.trim(), manual: [...new Set(manual.value.split(/[,，\s]+/).filter(Boolean))] });
      secret.value = "";
    };
    const footer = make("div", "provider-bar provider-end");
    footer.append(button("取消", reset), submit);
    form.append(group(p?.name || "自定义兼容 API", fields,
      make("p", "muted settings-status", p?.local
        ? "请先在此设备上启动 Ollama。此连接不会附带密钥。"
        : "密钥由设备保管，插件无法读取。仅连接你信任的服务。"), footer));
    form.scrollIntoView({ block: "nearest" });
    (custom ? name : p?.local ? manual : secret).focus();
  }

  function openAI(api, account) {
    const lines = make("div", "openai-methods");
    lines.dataset.provider = "official-openai";
    if (!api.enabled) {
      lines.append(row("OpenAI", "插件已停用", button("启用插件", () =>
        ui.send("toggle-plugin", { id: api.plugin, enabled: true }))));
      return lines;
    }
    const login = button(account.connected ? "账号与用量" : "登录 ChatGPT", actions.openChatgptAccount, "small primary");
    const file = button("导入 Codex", () => {
      if (!actions.openChatgptAccount()) return;
      ui.send("plugin-chatgpt-action", { operation: "chatgpt-import-file", params: {} });
    });
    const methods = [login, file];
    if (account.connected) methods.push(button("管理模型", () => selectPage("models", account.id)));
    const title = row("OpenAI", account.error || (account.connected
      ? account.name + " · " + account.items.filter(item => item.enabled).length + " 个模型已启用"
      : "使用 ChatGPT 账号或 Codex 的 auth.json"), ...methods);
    title.prepend(identity(ui, api));
    lines.append(title, connection({ ...api, name: "API 密钥" }),
      row("兼容接口", "使用独立地址与密钥", button("添加连接", () => edit())));
    return lines;
  }

  function connection(p) {
    const count = p.items.filter(item => item.enabled).length;
    const description = !p.enabled ? "插件已停用" : p.loading ? "正在获取模型…" :
      p.error || (p.connected ? `${count} 个模型已启用` : p.endpoint);
    const controls = [];
    if (!p.enabled) controls.push(button("启用插件", () => ui.send("toggle-plugin", { id: p.plugin, enabled: true })));
    else {
      if (p.connected) controls.push(button("管理模型", () => selectPage("models", p.id)));
      controls.push(button(p.connected ? "编辑" : "连接", () => edit(p)));
      if (p.connected) controls.push(button("断开", () => {
        reset();
        form.append(group("断开 " + p.name, row(p.local ? "移除此设备上的连接" : "移除此连接和保存在设备上的密钥", "不会删除对话记录。",
          button("取消", reset), button("确认断开", () => { dispatch("disconnect", { provider: p.id }); reset(); }, "small danger"))));
        form.scrollIntoView({ block: "nearest" });
      }, "small provider-quiet"));
    }
    const line = row(p.name, description, ...controls);
    if (p.id !== "official-openai") line.prepend(identity(ui, p));
    if (p.error) line.classList.add("provider-error");
    return line;
  }
  function render(state) {
    const all = providers(state);
    const account = all.find(p => p.chatgpt);
    const rows = all.filter(p => !p.chatgpt && matches(search.input.value, p.name, p.endpoint, p.plugin,
      p.id === "official-openai" ? "ChatGPT Codex auth.json 登录 账号 密钥 用量" : ""));
    const connected = p => ready(p) || (p.id === "official-openai" && account && ready(account));
    const sets = [rows.filter(connected), rows.filter(p => !connected(p))];
    pane.replaceChildren();
    sets.forEach((list, i) => {
      if (list.length) pane.append(group(i ? "更多供应商" : "已连接", ...list.map(p => p.id === "official-openai" && account ? openAI(p, account) : connection(p))));
    });
    if (!rows.length) pane.append(make("p", "muted", "没有匹配的供应商"));
    add.disabled = !state.models.customEnabled;
    if (add.disabled) pane.append(row("自定义兼容 API 已停用", "", button("插件管理", actions.plugins)));
    if (pending && all.some(p => p.connected && (pending.id ? pending.id === p.id : !pending.ids.includes(p.id)))) reset();
    else if (editing !== undefined && (editing ? !all.some(p => p.id === editing && p.enabled) : add.disabled)) reset();
  }
  if (ui.provider === officialModelProvider.id && getState().models.customEnabled) edit();
  else if (ui.provider === "official-openai") search.input.value = "OpenAI";
  else if (ui.provider) {
    const selected = providers(getState()).find(p => p.id === ui.provider);
    if (selected?.enabled && !selected.chatgpt) edit(selected);
  }
  search.input.addEventListener("input", () => render(getState()));
  return state => {
    const key = JSON.stringify(state.models);
    if (key !== previous || pending) render(state);
    previous = key;
  };
}

function modelsPage(ui) {
  const { make, button, select, row, group, getState, dispatch, body, selectPage } = ui;
  const search = searchBox(ui, "搜索模型 ID、名称或供应商");
  const filter = select("按供应商筛选", []);
  const bar = make("div", "provider-bar");
  let imageOnly = false;
  const imageFilter = button("支持图片", () => {
    imageOnly = !imageOnly;
    imageFilter.setAttribute("aria-pressed", String(imageOnly));
    render(getState());
  }, "small catalog-image-filter");
  imageFilter.setAttribute("aria-pressed", "false");
  bar.append(search.box, filter, imageFilter);
  const list = make("div", "provider-list");
  const connect = button("连接供应商", () => selectPage("providers"));
  const catalog = make("div", "model-catalog");
  const confirm = make("div", "catalog-confirm");
  const selection = make("strong");
  selection.setAttribute("role", "status");
  let candidate = null;
  const use = button("使用此模型", () => {
    if (candidate) dispatch("select", { provider: candidate.provider, model: candidate.model });
  }, "small primary");
  confirm.append(selection, use);
  catalog.append(bar, list, connect, confirm);
  body.append(catalog);

  function paintSelection() {
    let selected = null;
    for (const choice of list.querySelectorAll("button[data-model-id]")) {
      const active = !choice.disabled && choice.dataset.providerId === candidate?.provider &&
        choice.dataset.modelId === candidate?.model;
      if (active) selected = choice;
      choice.setAttribute("aria-pressed", String(active));
      if (!choice.classList.contains("model-current")) choice.textContent = active ? "已选择" : "选择";
    }
    if (!selected) candidate = null;
    selection.textContent = candidate?.title || "";
    confirm.hidden = !candidate;
    use.disabled = !candidate;
  }
  let previous = "";
  let focused = ui.provider || "";
  function render(state) {
    const all = providers(state).filter(ready);
    if (!all.some(p => p.id === focused)) focused = "";
    filter.replaceChildren(new Option("全部供应商", ""), ...all.map(p => new Option(p.name, p.id)));
    filter.value = focused;
    filter.disabled = !all.length;
    const nodes = [];
    const focusedKey = document.activeElement?.closest("[data-model-key]")?.dataset.modelKey;
    const before = body.scrollTop;
    const terms = search.input.value.trim().split(/\s+/).filter(Boolean);
    for (const p of all) {
      if (focused && focused !== p.id) continue;
      const items = p.items.filter(m => (!imageOnly || m.imageInput === true) &&
        terms.every(term => matches(term, p.name, m.id, m.name)));
      if (!items.length && (terms.length || imageOnly)) continue;
      const count = items.filter(m => m.enabled).length;
      const refresh = button(p.loading ? "获取中…" : "刷新", () => dispatch("refresh", { provider: p.id }));
      refresh.disabled = p.loading;
      const controls = [refresh];
      if (items.length) controls.unshift(button(count === items.length ? "全部停用" : "全部启用", () =>
        dispatch("set-enabled", { provider: p.id, models: items.map(m => m.id), enabled: count !== items.length })));
      const header = row(p.name, items.length ? `已启用 ${count} / ${items.length}` : "尚未获取模型", ...controls);
      header.prepend(identity(ui, p));
      header.classList.add("provider-heading");
      const section = make("section", "model-group");
      section.append(header);
      if (p.error) section.append(make("p", "settings-error settings-status", p.error));
      for (const m of items) {
        const current = isCurrent(state, p, m);
        const choose = button(current ? "当前模型" : "选择", () => {
          candidate = { provider: p.id, model: m.id, title: p.name + " · " + (m.name || m.id) };
          paintSelection();
        }, current ? "small model-current" : "small");
        choose.dataset.providerId = p.id;
        choose.dataset.modelId = m.id;
        choose.setAttribute("aria-label", (current ? "当前模型 " : "选择 ") + p.name + " " + m.id);
        choose.disabled = !m.enabled || current;
        const toggle = switchFor(ui, p.name + " " + m.id, m.enabled, enabled =>
          dispatch("set-enabled", { provider: p.id, models: [m.id], enabled }));
        const line = row(m.name || m.id, metadata(m), choose, toggle);
        line.dataset.modelKey = JSON.stringify([p.id, m.id]);
        line.classList.add("model-setting");
        section.append(line);
      }
      nodes.push(section);
    }
    if (!nodes.length) nodes.push(make("p", "provider-empty", all.length ? "没有匹配的模型" : "先连接供应商，再选择要在输入框中显示的模型。"));
    list.replaceChildren(...nodes);
    paintSelection();
    body.scrollTop = before;
    if (focusedKey) Array.from(list.querySelectorAll("[data-model-key]")).find(x => x.dataset.modelKey === focusedKey)
      ?.querySelector("input")?.focus({ preventScroll: true });
  }
  search.input.addEventListener("input", () => render(getState()));
  filter.addEventListener("change", () => { focused = filter.value; render(getState()); });
  return state => {
    const key = JSON.stringify([state.models, state.config.providerId, state.config.model]);
    if (key !== previous) render(state);
    previous = key;
  };
}

function optionsPage(ui) {
  const { make, button, inputField, group, row, body, dispatch, getState, selectPage } = ui;
  const context = inputField("", "number");
  context.min = "0";
  context.placeholder = "自动";
  context.setAttribute("aria-label", "上下文上限");
  const image = switchFor(ui, "允许图片输入", false, () => {});
  const stream = switchFor(ui, "流式回复", true, () => {});
  const streaming = row("流式回复", "边生成边显示。服务不支持时可以关闭。", stream);
  const title = make("p", "settings-usage");
  const usage = make("p", "settings-usage");
  const save = button("保存偏好", () => {
    const limit = Number(context.value);
    if (!context.validity.valid || !Number.isSafeInteger(limit) || (limit && limit < 1024) || limit > 2147483647) {
      ui.notice("请填 0 使用自动上限，或填入至少 1,024 的整数。", true);
      return;
    }
    const config = getState().config;
    dispatch("options", { provider: config.providerId, model: config.model, contextTokens: limit,
      imageInput: image.querySelector("input").checked, streamReplies: stream.querySelector("input").checked });
  }, "small primary");
  const settings = group("按供应商和模型保存", title, row("本次对话用量", "", usage),
    row("上下文上限", "按 token 计算，留空使用服务提供的上限。", context),
    row("允许图片输入", "每轮最多 4 张，模型也需支持图片。", image), streaming, row("应用设置", "", save));
  const empty = row("还没有选择模型", "", button("管理模型", () => selectPage("models")));
  body.append(empty, settings);
  let key;
  return state => {
    const c = state.config;
    empty.hidden = c.connected;
    settings.hidden = !c.connected;
    usage.textContent = contextUsageText(state.contextUsage);
    if (key === JSON.stringify(c)) return;
    key = JSON.stringify(c);
    title.textContent = c.providerName + " · " + c.model;
    context.value = c.contextTokens || "";
    const item = providers(state).find(p => p.id === c.providerId)?.items.find(m => m.id === c.model);
    streaming.hidden = c.chatgpt;
    stream.querySelector("input").checked = c.streamReplies !== false;
    image.querySelector("input").checked = !!c.imageInput;
    image.querySelector("input").disabled = item?.imageInput === false;
  };
}

// A non-modal popover keeps the conversation visible, including in compact windows.
export function installModelPicker({ make, icon, button, inputField, getState, send, anchor, openSettings }) {
  const ui = { make, icon, inputField };
  const menu = make("section", "model-picker");
  menu.id = "model-picker";
  menu.setAttribute("role", "dialog");
  menu.setAttribute("aria-label", "选择模型");
  menu.hidden = true;
  const search = searchBox(ui, "搜索模型或供应商");
  const list = make("div", "picker-list");
  const footer = make("div", "picker-footer");
  const settings = id => { close(false); openSettings(id); };
  footer.append(button("管理模型", () => settings("models")), button("连接供应商", () => settings("providers")));
  menu.append(search.box, list, footer);
  document.body.append(menu);
  anchor.setAttribute("aria-controls", menu.id);
  anchor.setAttribute("aria-haspopup", "dialog");
  anchor.setAttribute("aria-expanded", "false");

  function position() {
    if (menu.hidden) return;
    const rect = anchor.getBoundingClientRect();
    const vw = document.documentElement.clientWidth;
    const vh = window.visualViewport?.height || window.innerHeight;
    const offset = window.visualViewport?.offsetTop || 0;
    const bottom = Math.min(rect.top - 8, offset + vh - 8);
    menu.style.maxHeight = Math.max(0, vh - 16) + "px";
    menu.style.left = Math.max(8, Math.min(rect.right - menu.offsetWidth, vw - menu.offsetWidth - 8)) + "px";
    menu.style.top = Math.max(offset + 8, bottom - menu.offsetHeight) + "px";
  }
  function close(focus = true) {
    menu.hidden = true;
    anchor.setAttribute("aria-expanded", "false");
    if (focus) anchor.focus();
  }
  const recentKey = "hegimi.plugin.models.recent";
  const pair = (p, m) => JSON.stringify([p.id, m.id]);
  function pick(p, m) {
    const chosen = pair(p, m);
    const recent = JSON.parse(localStorage.getItem(recentKey) || "[]").filter(x => x !== chosen);
    localStorage.setItem(recentKey, JSON.stringify([chosen, ...recent].slice(0, 4)));
    send("model-provider", { operation: "select", provider: p.id, model: m.id });
    close();
  }
  function render() {
    const state = getState();
    if (!state) return;
    const query = search.input.value;
    const recent = query ? [] : JSON.parse(localStorage.getItem(recentKey) || "[]");
    const groups = new Map();
    const entries = [];
    for (const p of providers(state).filter(ready)) {
      const group = p.items.filter(m => m.enabled && matches(query, p.name, m.id, m.name)).map(m => ({ p, m }));
      entries.push(...group);
      if (group.length) groups.set(p, group);
    }
    const focusKey = document.activeElement?.dataset.choice;
    const scroll = list.scrollTop;
    list.replaceChildren();
    function choice({ p, m }, showSource) {
      const current = isCurrent(state, p, m);
      const control = button("", () => pick(p, m), "picker-choice");
      control.dataset.choice = pair(p, m);
      control.setAttribute("aria-pressed", String(current));
      control.setAttribute("aria-label", p.name + " " + m.id);
      const label = make("span", "picker-label");
      label.append(make("strong", "", m.name || m.id));
      const info = [showSource ? p.name : "", metadata(m)].filter(Boolean).join(" · ");
      if (info) label.append(make("small", "", info));
      control.append(label);
      if (current) control.append(icon("check"));
      list.append(control);
    }
    const last = recent.map(id => entries.find(({p, m}) => pair(p, m) === id)).filter(Boolean);
    if (last.length && entries.length > 4) {
      list.append(make("h4", "", "最近使用"));
      last.forEach(item => choice(item, true));
    }
    for (const [p, group] of groups) {
      const title = make("h4");
      title.append(identity(ui, p), make("span", "", p.name), make("small", "", String(group.length)));
      list.append(title);
      group.forEach(item => choice(item, false));
    }
    if (!entries.length) {
      const any = providers(state).some(ready);
      const empty = make("div", "provider-empty");
      empty.append(make("strong", "", query ? "没有匹配的模型" : any ? "还没有可选模型" : "尚未连接供应商"),
        make("p", "", query ? "试试模型 ID 或供应商名称" : any ? "在模型管理中刷新目录或启用模型" : "登录 ChatGPT 或连接兼容 API"));
      list.append(empty);
    }
    list.scrollTop = scroll;
    if (focusKey) Array.from(list.querySelectorAll("button")).find(x => x.dataset.choice === focusKey)?.focus();
    position();
  }
  anchor.addEventListener("click", event => {
    if (!menu.hidden) return close();
    if (!getState()) return;
    menu.hidden = false;
    anchor.setAttribute("aria-expanded", "true");
    search.input.value = "";
    render();
    list.scrollTop = 0;
    const touch = event.pointerType === "touch" || (event.detail > 0 && matchMedia("(pointer: coarse)").matches);
    if (touch) anchor.focus({ preventScroll: true });
    else search.input.focus({ preventScroll: true });
  });
  search.input.addEventListener("input", render);
  menu.addEventListener("keydown", e => {
    if (e.isComposing) return;
    if (e.key === "Escape") { e.preventDefault(); close(); return; }
    const items = Array.from(list.querySelectorAll("button"));
    if (e.key === "Enter" && e.target === search.input) { e.preventDefault(); items[0]?.click(); return; }
    if (!items.length || !["ArrowUp", "ArrowDown"].includes(e.key)) return;
    e.preventDefault();
    const index = items.indexOf(document.activeElement);
    if (e.key === "ArrowUp" && index === 0) search.input.focus();
    else items[(index + (e.key === "ArrowDown" ? 1 : index === -1 ? 0 : -1) + items.length) % items.length].focus();
  });
  document.addEventListener("pointerdown", e => {
    if (!menu.hidden && !menu.contains(e.target) && !anchor.contains(e.target)) close(false);
  }, true);
  document.addEventListener("focusin", e => {
    if (!menu.hidden && !menu.contains(e.target) && !anchor.contains(e.target)) close(false);
  });
  new ResizeObserver(position).observe(anchor);
  window.addEventListener("resize", position);
  window.visualViewport?.addEventListener("resize", position);
  window.visualViewport?.addEventListener("scroll", position);
  return {
    update(state, previous) {
      const c = state.config;
      const p = providers(state).find(x => x.id === c.providerId);
      const m = p?.items.find(x => x.id === c.model);
      const display = c.connected ? m?.name || c.model : "选择模型";
      anchor.querySelector("#model-label").textContent = display;
      const source = anchor.querySelector("#model-source");
      source.textContent = c.providerName || "";
      source.hidden = !c.connected || providers(state).filter(ready).length < 2;
      anchor.title = c.connected ? c.providerName + " · " + c.model : "选择模型或连接供应商";
      anchor.setAttribute("aria-label", "选择模型，" + anchor.title);
      anchor.querySelector(".connection-dot").classList.toggle("online", c.connected);
      if (!menu.hidden && (JSON.stringify(previous?.models) !== JSON.stringify(state.models) ||
          previous?.config.providerId !== c.providerId || previous?.config.model !== c.model)) render();
    },
  };
}
