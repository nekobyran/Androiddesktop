"use strict";

window.addEventListener("message", function initialize(event) {
  if (event.source !== parent || event.data?.type !== "neko-plugin-init" || event.ports.length !== 1) return;
  window.removeEventListener("message", initialize);
  const port = event.ports[0];
  const { html, script, theme, declaredTools = [], officialPanel = false, officialPanelKind = "" } = event.data;
  const tools = new Map();
  const searches = new Map();
  let searchSequence = 0;
  let error = "";
  const installHooks = [];
  let officialStateHandler;
  const neko = {
    onInstall(handler) {
      if (typeof handler !== "function") throw new Error("安装钩子必须是函数");
      installHooks.push(handler);
    },
    registerTool(name, handler) {
      if (typeof handler !== "function" || tools.has(name)) throw new Error(`无效或重复的工具 ${name}`);
      tools.set(name, handler);
    },
  };
  if (officialPanel) {
    const setOfficialState = (handler) => {
      if (typeof handler !== "function") throw new Error("状态监听器必须是函数");
      officialStateHandler = handler;
    };
    const sendAction = (action) => port.postMessage({ type: "official-panel-action", action });
    if (officialPanelKind === "linux") {
      neko.onLinuxState = setOfficialState;
      neko.linuxSetup = () => sendAction("linux-setup");
    }
    if (officialPanelKind === "activity") {
      neko.onActivityState = setOfficialState;
      neko.openActivityTools = () => sendAction("open-tools");
    }
    if (officialPanelKind === "chatgpt") {
      neko.onChatgptState = setOfficialState;
      neko.chatgptAction = (action, params = {}) => {
        const allowed = ["chatgpt-connect", "chatgpt-import-file", "chatgpt-cancel", "chatgpt-select-account", "chatgpt-disconnect",
          "chatgpt-refresh-models", "chatgpt-select-model", "chatgpt-open-usage", "chatgpt-acknowledge-plan"];
        if (!allowed.includes(action) || !params || typeof params !== "object" || Array.isArray(params))
          throw new Error("不支持的账号操作");
        port.postMessage({ type: "official-panel-action", action, params });
      };
    }
    if (officialPanelKind === "extensions") {
      neko.onExtensionsState = setOfficialState;
      neko.extensionsAction = (action, params = {}) => {
        const allowed = ["models-refresh", "save-config", "opencode-status", "opencode-install", "opencode-verify",
          "open-url", "perf-refresh", "perf-reset"];
        if (!allowed.includes(action) || !params || typeof params !== "object" || Array.isArray(params))
          throw new Error("不支持的扩展操作");
        port.postMessage({ type: "official-panel-action", action, params });
      };
    }
  }
  Object.freeze(neko);
  const panel = document.getElementById("panel");
  for (const [key, value] of Object.entries(theme || {})) document.documentElement.style.setProperty(`--${key}`, value);
  panel.innerHTML = html || "";
  try {
    if (script) new Function("neko", `"use strict";\n${script}`)(neko);
  } catch (exception) {
    error = `插件初始化失败：${exception.message}`;
    const message = document.createElement("p");
    message.setAttribute("role", "alert");
    message.textContent = error;
    panel.append(message);
  }
  const reportOfficialSize = () => port.postMessage({ type: "official-panel-size", height: panel.scrollHeight });
  if (officialPanel) window.addEventListener("resize", () => requestAnimationFrame(reportOfficialSize));
  port.onmessage = async ({ data }) => {
    if (officialPanel && data.type === "official-panel-state") {
      for (const [key, value] of Object.entries(data.theme || {})) document.documentElement.style.setProperty(`--${key}`, value);
      document.documentElement.dataset.displayMode = data.displayMode;
      officialStateHandler?.(data.state);
      requestAnimationFrame(reportOfficialSize);
      return;
    }
    if (data.type === "search-result") {
      const pending = searches.get(data.requestId);
      if (!pending || pending.callId !== data.callId) return;
      searches.delete(data.requestId);
      if (data.success) pending.resolve(data.result);
      else pending.reject(new Error(data.error));
      return;
    }
    if (data.type !== "tool") return;
    let result;
    let active = true;
    try {
      if (error) throw new Error(error);
      const run = tools.get(data.name);
      if (!run) throw new Error(`插件未实现工具 ${data.name}`);
      const context = Object.freeze({
        searchWeb(query) {
          if (!active) return Promise.reject(new Error("插件工具调用已结束"));
          if (typeof query !== "string" || !query.trim()) return Promise.reject(new Error("搜索词不能为空"));
          const requestId = String(++searchSequence);
          return new Promise((resolve, reject) => {
            searches.set(requestId, { callId: data.callId, resolve, reject });
            port.postMessage({ type: "search", callId: data.callId, requestId, query });
          });
        },
      });
      const value = await run(data.arguments || {}, context);
      result = typeof value === "string" ? value : JSON.stringify(value ?? null) ?? "null";
    } catch (exception) {
      result = `插件错误：${exception.message}`;
    } finally {
      active = false;
      for (const [id, pending] of searches) {
        if (pending.callId === data.callId) {
          searches.delete(id);
          pending.reject(new Error("插件工具调用已结束"));
        }
      }
    }
    port.postMessage({ type: "result", callId: data.callId, result: result.slice(0, 28000) });
  };
  (async () => {
    try {
      if (error) throw new Error(error);
      for (const hook of installHooks) await hook();
      for (const name of declaredTools) {
        if (!tools.has(name)) throw new Error(`插件未实现工具 ${name}`);
      }
      port.postMessage({ type: "ready", success: true });
    } catch (exception) {
      port.postMessage({ type: "ready", success: false, error: String(exception.message || exception) });
    }
  })();
});
