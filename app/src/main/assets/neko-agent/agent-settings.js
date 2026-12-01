import { changePage } from "./agent-motion.js";

const pages = [
  { title: "服务", items: [
    { id: "models", title: "模型与上下文", icon: "detail", terms: "API 上游 Token 图片 输入" },
    { id: "account", title: "ChatGPT 账号与用量", icon: "history", terms: "ChatGPT GPT 登录 授权 模型 用量 余额" },
  ] },
  { title: "工作区", items: [
    { id: "personalization", title: "个性化", icon: "compose", terms: "AGENT.md 人格 提示词 子代理" },
    { id: "extensions", title: "扩展", icon: "plugin", terms: "技能 插件 MCP 工具" },
  ] },
];

const formatTokens = new Intl.NumberFormat("zh-CN");

export function contextUsageText(usage) {
  const { used, limit } = usage || {};
  if (!Number.isFinite(used)) {
    return limit > 0 ? `用量未报告 · 上限 ${formatTokens.format(limit)} tokens` : "用量和上限未报告";
  }
  const amount = usage.source === "estimated" ? `约 ${formatTokens.format(used)}` : formatTokens.format(used);
  return limit > 0 ? `${amount} / ${formatTokens.format(limit)} tokens` : `${amount} tokens · 上限未报告`;
}

export function installAgentSettings({ make, icon, button, field, inputField, showDialog, notice, send, getState, actions }) {
  let paintPage = () => {};

  function row(title, description, ...controls) {
    const label = make("div", "settings-row-label");
    label.append(make("strong", "", title));
    if (description) label.append(make("p", "muted", description));
    const line = make("div", "settings-row");
    line.append(label, ...controls);
    return line;
  }

  function group(title, ...contents) {
    const section = make("section", "settings-group");
    section.append(make("h4", "", title), ...contents);
    return section;
  }

  function select(label, options) {
    const control = make("select", "settings-select");
    control.setAttribute("aria-label", label);
    for (const [value, text] of options) {
      const option = make("option", "", text);
      option.value = value;
      control.append(option);
    }
    return control;
  }

  function modelPage(body) {
    const sourceOf = (config) => config.chatgpt ? "chatgpt" : "api";
    const source = select("对话方式", [["api", "兼容 API"], ["chatgpt", "ChatGPT 账号"]]);
    const endpoint = inputField("", "url");
    endpoint.autocomplete = "off";
    const apiKey = inputField("", "password");
    apiKey.autocomplete = "new-password";
    const model = inputField();
    model.autocomplete = "off";
    const endpointFields = make("div", "settings-fields");
    endpointFields.append(field("API 地址", endpoint), field("API 密钥", apiKey));
    const connectionFields = make("div", "settings-fields");
    connectionFields.append(field("当前模型 ID", model));
    const connectionEnabled = () => {
      endpointFields.hidden = source.value !== "api";
    };
    source.addEventListener("change", connectionEnabled);
    const saveConnection = button("保存连接设置", () => {
      const { config } = getState();
      const values = { chatgpt: source.value === "chatgpt", model: model.value.trim() };
      if (!values.chatgpt) {
        if (!endpoint.value.trim() || !values.model || !(config.hasKey || apiKey.value.trim())) {
          notice("填写 API 地址、模型 ID 和密钥。", true);
          return;
        }
        values.endpoint = endpoint.value.trim();
        if (apiKey.value.trim()) values.apiKey = apiKey.value.trim();
      }
      send("save-config", values);
      apiKey.value = "";
    }, "small primary");
    body.append(group("连接", row("对话方式", "选择兼容 API 或 ChatGPT 账号。", source), endpointFields, connectionFields,
      row("应用连接", "上游模型列表使用这里保存的连接。", saveConnection)));

    const refresh = button("从上游获取模型", () => send("refresh-models"), "small primary");
    const modelList = select("上游模型", []);
    const useModel = button("设为当前模型", () => {
      if (modelList.value) send("save-config", { model: modelList.value });
    });
    const listRow = row("可用模型", "", modelList, useModel);
    const status = make("p", "settings-status muted");
    status.setAttribute("role", "status");
    modelList.addEventListener("change", () => { useModel.disabled = !modelList.value || modelList.value === getState().config.model; });
    body.append(group("上游模型", row("模型列表", "读取当前服务可用的模型。", refresh), listRow, status));

    const context = inputField("", "number");
    context.min = "0";
    context.step = "1";
    context.placeholder = "自动";
    context.setAttribute("aria-label", "上下文上限（tokens）");
    const image = inputField("", "checkbox");
    image.setAttribute("role", "switch");
    image.setAttribute("aria-label", "允许图片输入");
    const imageSwitch = make("label", "settings-switch");
    imageSwitch.append(image, make("span"));
    const imageDescription = make("p", "settings-status muted");
    const usage = make("p", "settings-usage");
    const saveOptions = button("保存模型设置", () => {
      const contextTokens = context.value === "" ? 0 : Number(context.value);
      if (context.validity.badInput || !Number.isSafeInteger(contextTokens) || (contextTokens !== 0 && (contextTokens < 1024 || contextTokens > 2147483647))) {
        notice("上下文上限需为 0（自动）或至少 1,024 tokens。", true);
        return;
      }
      send("save-config", { contextTokens, imageInput: image.checked });
    }, "small primary");
    const options = group("模型设置", row("当前上下文", "当前聊天最近一次的服务数据。", usage),
      row("上下文上限", "按模型保存。留空或填 0 使用服务默认值。", context),
      row("允许图片输入", "图片随会话发送给所选模型。每轮最多 4 张，每张最大 16 MiB。", imageSwitch), imageDescription,
      row("应用设置", "", saveOptions));
    body.append(options);

    return (next, previous) => {
      const { config, models } = next;
      const before = previous?.config;
      const connectionChanged = !before || sourceOf(config) !== sourceOf(before) || config.endpoint !== before.endpoint || config.model !== before.model || config.hasKey !== before.hasKey;
      if (connectionChanged) {
        source.value = sourceOf(config);
        endpoint.value = config.endpoint || "";
        apiKey.placeholder = config.hasKey ? "已配置，留空沿用" : "";
        model.value = config.model || "";
        connectionEnabled();
      }
      if (connectionChanged || config.contextTokens !== before?.contextTokens || config.imageInput !== before?.imageInput) {
        context.value = config.contextTokens || "";
        image.checked = config.imageInput === true;
      }
      const items = models?.items || [];
      if (connectionChanged || JSON.stringify(items) !== JSON.stringify(previous?.models?.items || [])) {
        const selected = connectionChanged ? config.model : modelList.value;
        modelList.replaceChildren(...items.map((item) => {
          const capabilities = [
            item.contextTokens > 0 ? `${formatTokens.format(item.contextTokens)} tokens` : "",
            item.imageInput === true ? "图片" : "",
          ].filter(Boolean);
          const option = make("option", "", [item.name || item.id, ...capabilities].join(" · "));
          option.value = item.id;
          return option;
        }));
        if (items.some((item) => item.id === selected)) modelList.value = selected;
      }
      refresh.disabled = !!models?.loading;
      refresh.textContent = models?.loading ? "正在读取…" : "从上游获取模型";
      refresh.setAttribute("aria-busy", String(!!models?.loading));
      listRow.hidden = !items.length;
      useModel.disabled = !modelList.value || modelList.value === config.model;
      status.textContent = models?.error || (items.length ? `已获取 ${items.length} 个模型` : "");
      status.classList.toggle("settings-error", !!models?.error);
      status.hidden = !status.textContent;
      const providerAllowsImages = items.find((item) => item.id === config.model)?.imageInput !== false;
      image.disabled = !providerAllowsImages;
      if (!providerAllowsImages) image.checked = false;
      else if (connectionChanged || previous?.models?.items?.find((item) => item.id === config.model)?.imageInput === false) image.checked = config.imageInput === true;
      imageDescription.textContent = "上游标记该模型不支持图片输入。";
      imageDescription.hidden = providerAllowsImages;
      usage.textContent = contextUsageText(next.contextUsage);
    };
  }

  function pageContent(id, body) {
    if (id === "models") return modelPage(body);
    if (id === "account") {
      body.append(group("ChatGPT 账号", row("账号与用量", "连接 ChatGPT、选择模型并查看用量状态。",
        button("打开账号插件", actions.openChatgptAccount, "small primary"))));
      return () => {};
    }
    if (id === "personalization") {
      body.append(group("指令与角色", row("主代理人格与子代理", "编辑主代理的 AGENT.md 和子代理配置。", button("管理人格", actions.profiles))));
    } else {
      body.append(group("能力", row("技能库", "选择官方技能，或创建自定义技能。", button("管理技能", actions.skills)),
        row("插件", "查看、安装和配置 hegimi 插件。", button("管理插件", actions.plugins)),
        row("MCP 服务器", "管理工具连接。", button("管理连接", actions.mcp))));
    }
    return () => {};
  }

  function open(initial = "models") {
    if (!getState()) return;
    const shell = make("div", "settings-shell");
    const nav = make("nav", "settings-nav");
    nav.setAttribute("aria-label", "设置分类");
    const search = inputField("", "search");
    search.placeholder = "搜索设置";
    search.setAttribute("aria-label", "搜索设置");
    const searchBox = make("div", "settings-search");
    searchBox.append(icon("search"), search);
    const categories = make("div", "settings-categories");
    const body = make("section", "settings-body");
    body.setAttribute("aria-labelledby", "settings-page-title");
    const tabs = [];
    let selectedId = "";
    function selectPage(item) {
      if (selectedId === item.id) return;
      selectedId = item.id;
      changePage(body, () => {
        for (const tab of tabs) {
          if (tab.item.id === item.id) tab.control.setAttribute("aria-current", "page");
          else tab.control.removeAttribute("aria-current");
        }
        const title = make("h3", "", item.title);
        title.id = "settings-page-title";
        body.replaceChildren(title);
        paintPage = pageContent(item.id, body);
        paintPage(getState());
        body.scrollTop = 0;
        return body;
      });
    }
    for (const page of pages) {
      const category = make("div", "settings-category");
      category.append(make("div", "settings-category-label", page.title));
      for (const item of page.items) {
        const control = button("", () => selectPage(item), "settings-nav-tab");
        control.append(icon(item.icon), make("span", "", item.title));
        tabs.push({ item, control, category });
        category.append(control);
      }
      categories.append(category);
    }
    const empty = make("p", "settings-status muted", "没有匹配的设置");
    empty.hidden = true;
    search.addEventListener("input", () => {
      const query = search.value.trim().toLowerCase();
      for (const { control, item } of tabs) control.hidden = !`${item.title} ${item.terms}`.toLowerCase().includes(query);
      for (const category of categories.children) category.hidden = !tabs.some((tab) => tab.category === category && !tab.control.hidden);
      empty.hidden = tabs.some(({ control }) => !control.hidden);
    });
    search.addEventListener("keydown", (event) => {
      if (event.key === "Enter") tabs.find(({ control }) => !control.hidden)?.control.click();
    });
    nav.append(searchBox, categories, empty);
    shell.append(nav, body);
    selectPage(tabs.find(({ item }) => item.id === initial)?.item || tabs[0].item);
    showDialog("settings", "hegimi 设置", shell);
  }

  return { open, update: (next, previous) => paintPage(next, previous) };
}
