/**
 * Built-in model UI plugin.
 *
 * Plugin contract
 * - id: "official-model-provider"
 * - page: settings navigation entry { id, title, icon, terms }
 * - createPage(host): { render(body) => (next, previous) => void }
 * - host: { make, icon, button, field, inputField, showDialog, notice, send,
 *   getState, actions, row, group, select }
 * - config.providerEnabled gates the compatible API source.
 * - config.chatgptEnabled gates the ChatGPT account source.
 * Missing flags mean enabled, so older hosts keep the previous behavior.
 */
export const OFFICIAL_MODEL_PROVIDER_ID = "official-model-provider";

const OFFICIAL_CHATGPT_ACCOUNT_ID = "official-chatgpt-account";

const sourceLabels = Object.freeze({
  api: "兼容 API",
  chatgpt: "ChatGPT 账号",
});

const formatTokens = new Intl.NumberFormat("zh-CN");

export const OFFICIAL_MODEL_PROVIDER_PAGE = Object.freeze({
  id: "models",
  title: "模型与上下文",
  icon: "detail",
  terms: "API 上游 Token 图片 输入 来源 连接 发现 模型 上下文 停用",
});

export function contextUsageText(usage) {
  const { used, limit } = usage || {};
  if (!Number.isFinite(used)) {
    return limit > 0 ? `用量未报告 · 上限 ${formatTokens.format(limit)} tokens` : "用量和上限未报告";
  }
  const amount = usage.source === "estimated" ? `约 ${formatTokens.format(used)}` : formatTokens.format(used);
  return limit > 0 ? `${amount} / ${formatTokens.format(limit)} tokens` : `${amount} tokens · 上限未报告`;
}

export function modelSourceEnabled(config, source = config?.chatgpt ? "chatgpt" : "api") {
  if (source === "api") return config?.providerEnabled !== false;
  if (source === "chatgpt") return config?.chatgptEnabled !== false;
  return false;
}

export const officialModelProvider = Object.freeze({
  id: OFFICIAL_MODEL_PROVIDER_ID,
  name: "模型与上下文",
  kind: "settings-page",
  page: OFFICIAL_MODEL_PROVIDER_PAGE,
  createPage: createModelProviderPage,
});

export function createModelProviderPage(host) {
  const { make, button, field, inputField, notice, send, getState, actions, row, group, select } = host;

  const source = select("对话方式", []);
  let switchTarget = "";
  const switchButton = button("", () => {
    if (!switchTarget) return;
    source.value = switchTarget;
    syncSourceFields({ resetModel: true });
    source.focus();
  }, "small");
  switchButton.hidden = true;

  const sourceRow = row("对话方式", "选择可用的模型来源。已停用的来源不会保存或刷新。", source, switchButton);
  const sourceStatus = make("p", "settings-status muted");
  sourceStatus.setAttribute("role", "status");
  sourceStatus.hidden = true;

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

  const saveConnection = button("保存连接设置", connect, "small primary");
  const connectionGroup = group("连接", sourceRow, sourceStatus, endpointFields, connectionFields,
    row("应用连接", "保存后自动获取模型。兼容 API 可先留空模型 ID。", saveConnection));

  const refresh = button("从上游获取模型", refreshModels, "small primary");
  const modelList = select("上游模型", []);
  const useModel = button("设为当前模型", () => {
    const config = getState()?.config || {};
    if (!modelList.value || source.value !== sourceOf(config) || !modelSourceEnabled(config, sourceOf(config))) {
      notice("当前来源不可用，请先切换到可用来源并保存连接。", true);
      return;
    }
    send("save-config", { model: modelList.value });
  });
  const listRow = row("可用模型", "", modelList, useModel);
  endpoint.addEventListener("input", () => {
    const config = getState()?.config || {};
    const changed = endpoint.value.trim() !== (config.endpoint || "");
    if (changed) model.value = "";
    listRow.hidden = changed || source.value !== sourceOf(config) ||
      !modelList.options.length || !modelSourceEnabled(config, sourceOf(config));
  });
  const status = make("p", "settings-status muted");
  status.setAttribute("role", "status");
  modelList.addEventListener("change", () => {
    const config = getState()?.config || {};
    useModel.disabled = !modelList.value || modelList.value === config.model ||
      source.value !== sourceOf(config) || !modelSourceEnabled(config, sourceOf(config));
  });
  const modelsGroup = group("上游模型", row("模型列表", "读取当前服务可用的模型。", refresh), listRow, status);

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
    const config = getState()?.config || {};
    if (!modelSourceEnabled(config, sourceOf(config))) {
      notice("当前模型来源已停用，请先启用或切换来源。", true);
      return;
    }
    const contextTokens = context.value === "" ? 0 : Number(context.value);
    if (context.validity.badInput || !Number.isSafeInteger(contextTokens) ||
      (contextTokens !== 0 && (contextTokens < 1024 || contextTokens > 2147483647))) {
      notice("上下文上限需为 0（自动）或至少 1,024 tokens。", true);
      return;
    }
    send("save-config", { contextTokens, imageInput: image.checked });
  }, "small primary");
  const optionsGroup = group("模型设置", row("当前上下文", "当前聊天最近一次的服务数据。", usage),
    row("上下文上限", "按模型保存。留空或填 0 使用服务默认值。", context),
    row("允许图片输入", "图片随会话发送给所选模型。每轮最多 4 张，每张最大 16 MiB。", imageSwitch), imageDescription,
    row("应用设置", "", saveOptions));

  const openPlugins = typeof actions?.plugins === "function"
    ? actions.plugins
    : () => notice("请从左侧导航打开插件管理。", true);
  const unavailableText = make("p", "settings-status muted");
  const unavailableGroup = group("模型来源",
    row("启用模型来源", "两个来源都已停用。启用后即可配置连接、发现模型和上下文。",
      button("打开插件管理", openPlugins, "small primary")),
    unavailableText);

  let sourceOptionsKey = "";

  function sourceOf(config) {
    return config?.chatgpt ? "chatgpt" : "api";
  }

  function sourceText(value) {
    return sourceLabels[value] || "模型来源";
  }

  function renderSourceOptions(config) {
    const current = sourceOf(config);
    const api = modelSourceEnabled(config, "api");
    const chatgpt = modelSourceEnabled(config, "chatgpt");
    const key = `${api}:${chatgpt}:${current}`;
    if (key === sourceOptionsKey) return;
    sourceOptionsKey = key;
    const previous = source.value;
    const entries = [];
    if (api || current === "api") entries.push(["api", api ? sourceLabels.api : `${sourceLabels.api}（已停用）`, api]);
    if (chatgpt || current === "chatgpt") {
      entries.push(["chatgpt", chatgpt ? sourceLabels.chatgpt : `${sourceLabels.chatgpt}（已停用）`, chatgpt]);
    }
    source.replaceChildren(...entries.map(([value, text, enabled]) => {
      const option = make("option", "", text);
      option.value = value;
      option.disabled = !enabled;
      return option;
    }));
    const values = entries.map(([value]) => value);
    if (values.includes(previous)) source.value = previous;
    else if (values.includes(current)) source.value = current;
    else source.value = entries.find(([, , enabled]) => enabled)?.[0] || values[0] || "";
    source.disabled = !entries.some(([, , enabled]) => enabled);
  }

  function syncSourceFields({ resetModel = false } = {}) {
    const config = getState()?.config || {};
    const current = sourceOf(config);
    const selected = source.value;
    const selectedApi = selected === "api";
    const selectedEnabled = modelSourceEnabled(config, selected);
    const currentEnabled = modelSourceEnabled(config, current);
    const hasSource = modelSourceEnabled(config, "api") || modelSourceEnabled(config, "chatgpt");
    const modelsLoading = getState()?.models?.loading === true;
    if (resetModel) model.value = selected === current ? (config.model || "") : "";
    endpointFields.hidden = !selectedApi;
    connectionFields.hidden = !selectedApi;
    endpoint.disabled = !selectedApi || !modelSourceEnabled(config, "api");
    apiKey.disabled = !selectedApi || !modelSourceEnabled(config, "api");
    model.disabled = !selectedApi || !modelSourceEnabled(config, "api");
    saveConnection.disabled = !selectedEnabled;
    saveConnection.title = selectedEnabled ? "" : "当前来源已停用，无法保存";
    listRow.hidden = selected !== current || !modelList.options.length || !currentEnabled;
    modelList.disabled = selected !== current || !currentEnabled;
    refresh.disabled = !selectedEnabled || !hasSource || modelsLoading;
    useModel.disabled = !modelList.value || modelList.value === config.model || selected !== current || !currentEnabled;

    const alternative = ["api", "chatgpt"].find((value) => value !== current && modelSourceEnabled(config, value));
    switchTarget = alternative || "";
    switchButton.hidden = currentEnabled || !alternative || selected === alternative;
    if (alternative && selected !== alternative) switchButton.textContent = `切换到 ${sourceText(alternative)}`;

    const messages = [];
    if (!hasSource) messages.push(`当前保存的来源「${sourceText(current)}」已停用。`);
    else if (!currentEnabled) messages.push(`当前来源「${sourceText(current)}」已停用，保存和刷新不会使用它。`);
    if (hasSource && selected !== current) messages.push(`尚未应用：保存连接后切换到「${sourceText(selected)}」。`);
    sourceStatus.textContent = messages.join("");
    sourceStatus.hidden = !messages.length;
    sourceStatus.classList.toggle("settings-error", !hasSource);

    unavailableGroup.hidden = hasSource;
    connectionGroup.hidden = !hasSource;
    modelsGroup.hidden = !hasSource || !currentEnabled;
    optionsGroup.hidden = !hasSource || !currentEnabled;
    unavailableText.textContent = !hasSource
      ? `当前保存的来源「${sourceText(current)}」已停用。在插件管理中启用「模型提供方」（${OFFICIAL_MODEL_PROVIDER_ID}）或「ChatGPT 账号」（${OFFICIAL_CHATGPT_ACCOUNT_ID}），然后返回此页配置连接。`
      : "";
    return { config, selected, hasSource };
  }

  function connect() {
    const { config, selected, hasSource } = syncSourceFields();
    if (!hasSource || !modelSourceEnabled(config, selected)) {
      notice("当前模型来源已停用，请先启用或切换来源。", true);
      return;
    }
    const values = { chatgpt: selected === "chatgpt", model: selected === "api" ? model.value.trim() : "", discover: true };
    if (!values.chatgpt) {
      if (!endpoint.value.trim() || !(config.hasKey || apiKey.value.trim())) {
        notice("填写 API 地址和密钥后即可获取模型。", true);
        return;
      }
      values.endpoint = endpoint.value.trim();
      if (apiKey.value.trim()) values.apiKey = apiKey.value.trim();
    }
    send("save-config", values);
    apiKey.value = "";
  }

  function refreshModels() {
    const { config, selected } = syncSourceFields();
    if (!modelSourceEnabled(config, selected)) {
      notice("当前模型来源已停用，请先启用或切换来源。", true);
      return;
    }
    if (selected !== sourceOf(config) || (selected === "api" && (apiKey.value || endpoint.value.trim() !== config.endpoint))) connect();
    else send("refresh-models");
  }

  return {
    render(body) {
      body.append(unavailableGroup, connectionGroup, modelsGroup, optionsGroup);
      return (next, previous) => {
        const config = next?.config || {};
        renderSourceOptions(config);
        const before = previous?.config;
        const connectionChanged = !before || sourceOf(config) !== sourceOf(before) ||
          config.endpoint !== before.endpoint || config.model !== before.model || config.hasKey !== before.hasKey;
        if (connectionChanged) {
          source.value = sourceOf(config);
          endpoint.value = config.endpoint || "";
          apiKey.placeholder = config.hasKey ? "已配置，留空沿用" : "";
          model.value = config.model || "";
        }
        syncSourceFields();
        if (connectionChanged || config.contextTokens !== before?.contextTokens || config.imageInput !== before?.imageInput) {
          context.value = config.contextTokens || "";
          image.checked = config.imageInput === true;
        }
        const items = next?.models?.items || [];
        const previousItems = previous?.models?.items || [];
        if (connectionChanged || JSON.stringify(items) !== JSON.stringify(previousItems)) {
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
        const currentEnabled = modelSourceEnabled(config, sourceOf(config));
        refresh.disabled = !!next?.models?.loading || !modelSourceEnabled(config, source.value);
        refresh.textContent = next?.models?.loading ? "正在读取…" : "从上游获取模型";
        refresh.setAttribute("aria-busy", String(!!next?.models?.loading));
        listRow.hidden = source.value !== sourceOf(config) || !items.length || !currentEnabled;
        useModel.disabled = !modelList.value || modelList.value === config.model ||
          source.value !== sourceOf(config) || !currentEnabled;
        status.textContent = next?.models?.error || (items.length ? `已获取 ${items.length} 个模型` : "");
        status.classList.toggle("settings-error", !!next?.models?.error);
        status.hidden = !status.textContent;
        const providerAllowsImages = items.find((item) => item.id === config.model)?.imageInput !== false;
        image.disabled = !providerAllowsImages || !currentEnabled;
        if (!providerAllowsImages) image.checked = false;
        else if (connectionChanged || previousItems.find((item) => item.id === config.model)?.imageInput === false) {
          image.checked = config.imageInput === true;
        }
        imageDescription.textContent = "上游标记该模型不支持图片输入。";
        imageDescription.hidden = providerAllowsImages;
        usage.textContent = contextUsageText(next?.contextUsage);
        syncSourceFields();
      };
    },
  };
}
