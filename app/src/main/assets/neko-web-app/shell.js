"use strict";

const $ = (id) => document.getElementById(id);
const shell = $("shell");
const controls = ["back", "send", "reload", "log", "register", "install", "plugins", "desktop"];
const busy = new Set();
let bridge = null;
let nativePort = null;
let state = {};
let drawerKind = "";
let drawerRevision = 0;
let activePlugin = null;
let stagedPlugin = null;
let failedPlugin = null;
let pluginRevision = 0;
let callSequence = 0;
const agentResults = [];
let lastHeight = 0;
let lastViewportWidth = 0;
let noticeTimer;

const themeKeys = {
  surface: "--surface", surfaceContainer: "--surface-container", surfaceContainerHigh: "--surface-high",
  onSurface: "--on-surface", onSurfaceVariant: "--on-surface-variant", primary: "--primary",
  onPrimary: "--on-primary", primaryContainer: "--primary-container", onPrimaryContainer: "--on-primary-container",
  outline: "--outline", error: "--error",
};

function applyTheme(theme) {
  if (!theme || typeof theme !== "object") return;
  for (const [key, cssName] of Object.entries(themeKeys)) {
    if (typeof theme[key] === "string" && /^#[0-9a-f]{6}(?:[0-9a-f]{2})?$/i.test(theme[key])) {
      document.documentElement.style.setProperty(cssName, theme[key]);
    }
  }
  if (typeof theme.dark === "boolean") document.documentElement.style.colorScheme = theme.dark ? "dark" : "light";
}

function showNotice(message, error = false) {
  clearTimeout(noticeTimer);
  const notice = $("notice");
  notice.textContent = message;
  notice.classList.toggle("error", error);
  notice.setAttribute("role", error ? "alert" : "status");
  notice.hidden = !message;
  if (message && !error) noticeTimer = setTimeout(() => { notice.hidden = true; }, 5000);
}

function updateButtons() {
  const connected = !!bridge;
  $("back").disabled = !connected || !state.canGoBack || busy.has("web.back");
  $("send").disabled = !connected || (state.mode === "browser" && !state.canSend) || busy.has("web.sendToAgent");
  $("reload").disabled = !connected || busy.has("web.reload");
  $("log").disabled = !connected || busy.has("web.log");
  $("register").disabled = !connected || !state.canRegister || busy.has("web.register");
  $("install").hidden = !state.canInstallContainer;
  $("install").disabled = !connected || busy.has("web.installContainer");
  $("desktop").hidden = !state.showDesktop;
  $("desktop").disabled = !connected || busy.has("web.desktop");
  $("plugins").disabled = !connected || busy.has("plugins.list");
  $("plugins").setAttribute("aria-expanded", String(drawerKind === "plugins"));
}

function updateState(next) {
  if (!next || typeof next !== "object") return;
  const previousInstance = state.instanceId;
  state = { ...state, ...next };
  if (previousInstance && state.instanceId && previousInstance !== state.instanceId) clearAgentResults();
  $("title").textContent = state.title || "Web 应用";
  document.title = state.title || "Web 应用";
  $("url").textContent = state.url || "";
  $("status").textContent = state.status || "已连接";
  $("permission-hint").textContent = state.permissionHint || "";
  $("permission-hint").hidden = !state.permissionHint;
  document.documentElement.classList.toggle("reduce-motion", state.reducedMotion === true);
  const progress = Number(state.progress);
  $("progress").hidden = !Number.isFinite(progress) || progress <= 0 || progress >= 100;
  if (!$("progress").hidden) {
    $("progress").setAttribute("aria-valuenow", String(Math.round(progress)));
    $("progress-bar").style.width = `${progress}%`;
  }
  applyTheme(state.theme);
  updateButtons();
  window.renderBrowserState?.(state);
}

async function request(method, params = {}) {
  if (!bridge) throw new Error("桌面服务尚未连接");
  return bridge.request(method, params);
}

async function action(method, success, params) {
  if (busy.has(method)) return;
  busy.add(method);
  updateButtons();
  try {
    const result = await request(method, params);
    if (success) success(result);
  } catch (error) {
    showNotice(error.message || String(error), true);
  } finally {
    busy.delete(method);
    updateButtons();
  }
}

function destroyPluginInstance(instance) {
  if (!instance) return;
  clearTimeout(instance.timer);
  instance.pending.clear();
  instance.port?.close();
  instance.container.remove();
}

function cancelStagedPlugin() {
  const candidate = stagedPlugin;
  stagedPlugin = null;
  destroyPluginInstance(candidate);
}

function destroyPlugin() {
  pluginRevision++;
  cancelStagedPlugin();
  failedPlugin = null;
  const instance = activePlugin;
  activePlugin = null;
  destroyPluginInstance(instance);
}

function closeDrawer() {
  const wasOpen = !!drawerKind;
  destroyPlugin();
  drawerKind = "";
  $("drawer").hidden = true;
  $("drawer-body").replaceChildren();
  updateButtons();
  if (wasOpen) setNativeDrawer(false);
  window.browserDrawerChanged?.("");
}

function showDrawer(kind, title) {
  const wasOpen = !!drawerKind;
  destroyPlugin();
  drawerKind = kind;
  $("drawer-title").textContent = title;
  $("drawer-body").replaceChildren();
  $("drawer").hidden = false;
  updateButtons();
  if (!wasOpen) setNativeDrawer(true);
  window.browserDrawerChanged?.(kind);
  return $("drawer-body");
}

function setNativeDrawer(open) {
  const revision = ++drawerRevision;
  request("shell.drawer", { open }).then(() => {
    if (!open && revision === drawerRevision) {
      lastHeight = 0;
      reportSize();
    }
  }).catch(error => {
    if (revision !== drawerRevision) return;
    if (open) closeDrawer();
    showNotice(error.message || String(error), true);
  });
}

function element(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function showLog(result) {
  const body = showDrawer("log", "后端日志");
  body.append(element("pre", "", result?.text || "当前没有后端输出"));
}

function resultText(value) {
  if (typeof value === "string") return value;
  if (value === undefined) return "";
  return JSON.stringify(value, null, 2);
}

function showAgentResult() {
  if (!agentResults.length) return;
  const body = showDrawer("agent-result", "hegimi 结果");
  const list = element("div", "agent-results");
  for (const entry of agentResults) {
    const item = element("section", "agent-result");
    item.append(element("h3", "", entry.title || "hegimi"));
    item.append(element("pre", entry.ok === false ? "error" : "", resultText(entry.text)));
    list.append(item);
  }
  const clear = element("button", "quiet", "清除结果");
  clear.type = "button";
  clear.addEventListener("click", clearAgentResults);
  body.append(list, clear);
}

function receiveAgentResult(result) {
  if (!result || typeof result !== "object") return;
  agentResults.unshift(result);
  $("agent-result").hidden = false;
  $("agent-result").textContent = `hegimi 结果 · ${agentResults.length}`;
  if (!drawerKind || drawerKind === "agent-result") showAgentResult();
  else showNotice(result.ok === false ? "hegimi 返回了错误" : "hegimi 已返回结果", result.ok === false);
}

function clearAgentResults() {
  agentResults.length = 0;
  $("agent-result").hidden = true;
  $("agent-result").textContent = "hegimi 结果";
  if (drawerKind === "agent-result") closeDrawer();
}

async function showPlugins() {
  if (drawerKind === "plugins") { closeDrawer(); return; }
  showDrawer("plugins", "插件");
  await refreshPluginList();
}

async function refreshPluginList() {
  const body = $("drawer-body");
  const revision = ++pluginRevision;
  body.replaceChildren(element("p", "empty", "正在加载"));
  busy.add("plugins.list");
  updateButtons();
  try {
    const plugins = await request("plugins.list");
    if (revision !== pluginRevision || drawerKind !== "plugins") return;
    body.replaceChildren();
    const list = element("div", "plugin-list");
    if (!Array.isArray(plugins) || plugins.length === 0) list.append(element("p", "empty", "没有已启用的插件"));
    for (const plugin of Array.isArray(plugins) ? plugins : []) {
      const button = element("button", "plugin-item");
      button.type = "button";
      button.append(element("span", "", plugin.name || plugin.id), element("small", "", plugin.version || ""));
      button.addEventListener("click", () => openPlugin(plugin.id));
      list.append(button);
    }
    const manage = element("button", "quiet", "管理插件");
    manage.type = "button";
    manage.addEventListener("click", () => action("plugins.manage"));
    body.append(list, manage);
  } catch (error) {
    if (revision === pluginRevision && drawerKind === "plugins") {
      const manage = element("button", "quiet", "管理插件");
      manage.type = "button";
      manage.addEventListener("click", () => action("plugins.manage"));
      body.replaceChildren(element("p", "error", error.message || String(error)), manage);
    }
  } finally {
    busy.delete("plugins.list");
    updateButtons();
  }
}

function stable(value) {
  if (Array.isArray(value)) return value.map(stable);
  if (value && typeof value === "object") return Object.fromEntries(Object.keys(value).sort().map(key => [key, stable(value[key])]));
  return value;
}

function pluginFingerprint(plugin) { return JSON.stringify(stable(plugin)); }

async function syncPlugins() {
  if (drawerKind === "plugins") return refreshPluginList();
  const id = activePlugin?.id;
  if (drawerKind !== "plugin" || !id) return;
  const revision = ++pluginRevision;
  try {
    const current = await request("plugins.open", { id });
    if (revision !== pluginRevision || drawerKind !== "plugin" || activePlugin?.id !== id) return;
    const instance = activePlugin;
    const fingerprint = pluginFingerprint(current);
    if (fingerprint === instance.fingerprint) {
      cancelStagedPlugin();
      failedPlugin = null;
    } else if (stagedPlugin?.base !== instance || stagedPlugin.fingerprint !== fingerprint) {
      cancelStagedPlugin();
      failedPlugin = null;
      stagePlugin(instance, current, fingerprint);
    }
  } catch (error) {
    if (revision !== pluginRevision || drawerKind !== "plugin" || activePlugin?.id !== id) return;
    closeDrawer();
    showNotice(error.message || String(error), true);
  }
}

async function openPlugin(id) {
  const revision = ++pluginRevision;
  try {
    const plugin = await request("plugins.open", { id });
    if (revision !== pluginRevision || drawerKind !== "plugins") return;
    displayPlugin(id, plugin);
  } catch (error) {
    if (revision === pluginRevision) showNotice(error.message || String(error), true);
  }
}

function pluginError(instance, message) {
  if (activePlugin !== instance) return;
  clearTimeout(instance.timer);
  instance.output.textContent = message;
  instance.output.classList.add("error");
  instance.output.hidden = false;
  if (!instance.ready && instance.run) instance.run.disabled = true;
}

function createPluginInstance(id, plugin) {
  const container = element("section", "plugin-instance");
  const back = element("button", "quiet", "返回插件列表");
  back.type = "button";
  back.addEventListener("click", showPlugins);
  const frame = element("iframe", "plugin-frame");
  frame.title = plugin.name || id;
  frame.setAttribute("sandbox", "allow-scripts");
  frame.setAttribute("referrerpolicy", "no-referrer");
  frame.src = "plugin-frame.html";
  const output = element("pre", "result");
  output.hidden = true;
  const instance = { id, plugin, fingerprint: pluginFingerprint(plugin), container, frame, port: null, pending: new Map(), output, ready: false, timer: null };
  container.append(back);
  if (plugin.html) container.append(frame);
  else frame.hidden = true;
  const tools = Array.isArray(plugin.tools) ? plugin.tools : [];
  if (tools.length) addPluginToolControls(container, instance, tools);
  if (!plugin.html && !tools.length) container.append(element("p", "empty", "此插件没有可显示的面板或工具"));
  container.append(output);
  instance.timer = setTimeout(() => {
    if (stagedPlugin === instance) failStagedPlugin(instance, "初始化超时");
    else pluginError(instance, "插件初始化超时");
  }, 20000);
  frame.addEventListener("load", () => {
    if (activePlugin !== instance && stagedPlugin !== instance) return;
    const channel = new MessageChannel();
    instance.port = channel.port1;
    instance.port.onmessage = ({ data }) => handlePluginMessage(instance, data);
    frame.contentWindow.postMessage({
      type: "neko-plugin-init", html: plugin.html || "", script: plugin.script || "", theme: plugin.theme || {},
      declaredTools: tools.map(tool => typeof tool === "string" ? tool : tool.name),
    }, "*", [channel.port2]);
  }, { once: true });
  if (!frame.parentNode) container.append(frame);
  return instance;
}

function displayPlugin(id, plugin) {
  const body = showDrawer("plugin", plugin.name || id);
  const instance = createPluginInstance(id, plugin);
  activePlugin = instance;
  body.append(instance.container);
}

function stagePlugin(base, plugin, fingerprint) {
  const candidate = createPluginInstance(base.id, plugin);
  candidate.base = base;
  candidate.fingerprint = fingerprint;
  candidate.container.hidden = true;
  stagedPlugin = candidate;
  $("drawer-body").append(candidate.container);
}

function failStagedPlugin(candidate, reason) {
  if (stagedPlugin !== candidate) return;
  stagedPlugin = null;
  failedPlugin = { base: candidate.base, fingerprint: candidate.fingerprint };
  destroyPluginInstance(candidate);
  showNotice(`插件更新失败：${reason}`, true);
}

function promoteStagedPlugin(candidate) {
  if (stagedPlugin !== candidate || activePlugin !== candidate.base) return;
  const previous = activePlugin;
  stagedPlugin = null;
  failedPlugin = null;
  activePlugin = candidate;
  candidate.container.hidden = false;
  $("drawer-title").textContent = candidate.plugin.name || candidate.id;
  destroyPluginInstance(previous);
}

function addPluginToolControls(body, instance, tools) {
  const box = element("div", "tool-controls");
  const label = element("label", "", "工具");
  const select = element("select");
  select.setAttribute("aria-label", "选择插件工具");
  for (const tool of tools) {
    const name = typeof tool === "string" ? tool : tool.name;
    if (!name) continue;
    const option = element("option", "", name);
    option.value = name;
    select.append(option);
  }
  const args = element("textarea");
  args.value = "{}";
  args.setAttribute("aria-label", "工具参数 JSON");
  const run = element("button", "filled", "运行工具");
  run.type = "button";
  run.disabled = true;
  instance.run = run;
  run.addEventListener("click", async () => {
    if (activePlugin !== instance || !instance.ready || instance.pending.size) return;
    let parsed;
    try {
      parsed = JSON.parse(args.value);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error("参数需要是 JSON 对象");
    } catch (error) { pluginError(instance, `参数错误：${error.message}`); return; }
    run.disabled = true;
    try {
      const current = await request("plugins.open", { id: instance.id });
      if (activePlugin !== instance) return;
      const fingerprint = pluginFingerprint(current);
      const retained = (stagedPlugin?.base === instance && stagedPlugin.fingerprint === fingerprint) ||
        (failedPlugin?.base === instance && failedPlugin.fingerprint === fingerprint);
      if (fingerprint !== instance.fingerprint && !retained) {
        showNotice("插件正在同步，请稍后重试", true);
        syncPlugins();
        return;
      }
      const callId = String(++callSequence);
      instance.output.hidden = true;
      instance.pending.set(callId, run);
      instance.port.postMessage({ type: "tool", callId, name: select.value, arguments: parsed });
    } catch (error) {
      if (activePlugin === instance) {
        closeDrawer();
        showNotice(`${error.message || String(error)}，请重新打开插件`, true);
      }
    } finally {
      if (activePlugin === instance && !instance.pending.size) run.disabled = false;
    }
  });
  label.append(select);
  box.append(label, args, run);
  body.append(box);
}

async function handlePluginMessage(instance, data) {
  if (!data || typeof data !== "object") return;
  if (stagedPlugin === instance) {
    if (data.type !== "ready") return;
    if (data.success !== true) return failStagedPlugin(instance, data.error || "初始化失败");
    clearTimeout(instance.timer);
    instance.ready = true;
    if (instance.run) instance.run.disabled = false;
    promoteStagedPlugin(instance);
    return;
  }
  if (activePlugin !== instance) return;
  if (data.type === "ready") {
    clearTimeout(instance.timer);
    instance.ready = data.success === true;
    if (!instance.ready) pluginError(instance, data.error || "插件初始化失败");
    else {
      instance.output.hidden = true;
      if (instance.run) instance.run.disabled = false;
    }
    return;
  }
  if (data.type === "result") {
    const button = instance.pending.get(data.callId);
    if (!button) return;
    instance.pending.delete(data.callId);
    button.disabled = false;
    instance.output.textContent = typeof data.result === "string" ? data.result : "插件返回格式错误";
    instance.output.classList.toggle("error", typeof data.result !== "string" || instance.output.textContent.startsWith("插件错误："));
    instance.output.hidden = false;
    return;
  }
  if (data.type !== "search" || !instance.pending.has(data.callId)) return;
  const reply = { type: "search-result", callId: data.callId, requestId: data.requestId };
  try {
    if (!instance.plugin.webSearch) throw new Error("插件未获联网搜索授权");
    reply.result = await request("plugins.search", { id: instance.id, callId: data.callId, query: data.query });
    reply.success = true;
  } catch (error) {
    reply.success = false;
    reply.error = error.message || String(error);
  }
  if (activePlugin === instance && instance.pending.has(data.callId)) instance.port.postMessage(reply);
}

function reportSize() {
  if (!bridge) return;
  const height = Math.ceil(shell.getBoundingClientRect().height);
  const viewportWidth = Number(window.visualViewport?.width || window.innerWidth);
  if (!height || !Number.isFinite(viewportWidth) || viewportWidth <= 0) return;
  if (height === lastHeight && viewportWidth === lastViewportWidth) return;
  lastHeight = height;
  lastViewportWidth = viewportWidth;
  request("shell.resize", { height, viewportWidth }).catch(error => showNotice(error.message || String(error), true));
}

window.addEventListener("message", event => {
  if (bridge || event.source !== null || event.ports.length !== 1) return;
  let init;
  try { init = typeof event.data === "string" ? JSON.parse(event.data) : event.data; } catch { return; }
  if (init?.type !== "ainavol:init" || typeof init.session !== "string" || !init.session) return;
  if (!globalThis.AinavolWebBridge || AinavolWebBridge.VERSION !== "1.0.0") {
    showNotice("桌面服务组件不可用", true);
    return;
  }
  nativePort = event.ports[0];
  bridge = AinavolWebBridge.create({ sessionId: init.session, send: raw => nativePort.postMessage(raw) });
  bridge.on("web.state", updateState);
  bridge.on("web.agentResult", receiveAgentResult);
  bridge.on("plugins.changed", syncPlugins);
  bridge.on("shell.back", () => { if (drawerKind) closeDrawer(); window.dispatchEvent(new CustomEvent("browser-back")); });
  bridge.on("browser.find", detail => window.dispatchEvent(new CustomEvent("browser-find", { detail })));
  bridge.on("browser.findCount", detail => window.dispatchEvent(new CustomEvent("browser-find-count", { detail })));
  bridge.on("browser.searchTabs", () => window.dispatchEvent(new CustomEvent("browser-search-tabs")));
  bridge.on("browser.focusAddress", () => { const input = $("browser-address"); if (input) { input.focus(); input.select(); } });
  bridge.on("browser.bookmarksChanged", detail => window.dispatchEvent(new CustomEvent("browser-bookmarks-changed", { detail })));
  bridge.on("browser.openLibrary", detail => window.dispatchEvent(new CustomEvent("browser-open-library", { detail })));
  bridge.on("browser.openDownloads", () => window.dispatchEvent(new CustomEvent("browser-open-downloads")));
  bridge.on("browser.foreground", detail => window.dispatchEvent(new CustomEvent("browser-foreground", { detail })));
  nativePort.onmessage = ({ data }) => bridge.receive(data);
  nativePort.start?.();
  updateButtons();
  reportSize();
});

$("back").addEventListener("click", () => action("web.back"));
$("desktop").addEventListener("click", () => action("web.desktop"));
$("reload").addEventListener("click", () => action("web.reload"));
$("log").addEventListener("click", () => action("web.log", showLog));
$("register").addEventListener("click", () => action("web.register", result => showNotice(result?.message || "已请求注册到桌面")));
$("install").addEventListener("click", () => action("web.installContainer"));
const sendButton = $("send");
let pressedSendPointer = null;
let releasedSendPointer = null;
document.addEventListener("pointerdown", event => {
  pressedSendPointer = event.isTrusted && sendButton.contains(event.target) ? event.pointerId : null;
  releasedSendPointer = null;
}, true);
document.addEventListener("pointerup", event => {
  releasedSendPointer = pressedSendPointer === event.pointerId && sendButton.contains(event.target) ? event.pointerId : null;
  pressedSendPointer = null;
}, true);
document.addEventListener("pointercancel", () => {
  pressedSendPointer = null;
  releasedSendPointer = null;
}, true);
sendButton.addEventListener("click", event => {
  const pointer = event.isTrusted && releasedSendPointer !== null && event.pointerId === releasedSendPointer;
  releasedSendPointer = null;
  action("web.sendToAgent", result => showNotice(result?.message || "已在 hegimi 创建未发送草稿"), { pointer });
});
$("plugins").addEventListener("click", showPlugins);
$("agent-result").addEventListener("click", showAgentResult);
$("close-drawer").addEventListener("click", closeDrawer);
document.addEventListener("keydown", event => {
  if (event.key === "Escape" && drawerKind) {
    event.preventDefault();
    event.stopPropagation();
    closeDrawer();
  }
});
new ResizeObserver(reportSize).observe(shell);
window.addEventListener("resize", reportSize);
window.visualViewport?.addEventListener("resize", reportSize);
window.addEventListener("pagehide", () => {
  destroyPlugin();
  bridge?.close("页面已关闭");
  nativePort?.close();
  bridge = null;
  for (const id of controls) $(id).disabled = true;
});
