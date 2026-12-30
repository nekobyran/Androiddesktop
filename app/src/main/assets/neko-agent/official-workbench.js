import { createActions, actionModules } from "./official-actions.js";
import { createGoals, goalPlugin } from "./official-goals.js";

const browser = { id: "official-browser", key: "browser", short: "网页", title: "浏览器", icon: "browser" };
const files = { id: "official-files", key: "files", short: "文件", title: "文件预览", icon: "document",
  count: state => state.workspace.artifacts.filter(x => x.kind === "file").length };
const notes = { id: "official-annotations", key: "notes", short: "批注", title: "批注", icon: "notes",
  count: state => state.workspace.notes.length };
const modules = [browser, files, notes, goalPlugin, ...actionModules];

export function installWorkbench(ui) {
  const { el, button, icon, send, getState, choose, fill, open, notice, context } = ui;
  const goals = createGoals(ui);
  const actions = createActions(ui);
  const nav = document.getElementById("workspace-tools");
  const enabled = key => {
    const mod = modules.find(x => x.key === key);
    return !mod || !!getState()?.plugins.some(x => x.id === mod.id && x.official && x.enabled);
  };
  const invoke = (mod, operation, data = {}) => send("workspace-plugin", {
    plugin: mod.id, operation, sessionId: getState().sessionId, ...data,
  });
  const welcome = document.getElementById("welcome-tools");
  let navKey;
  let welcomeKey;
  function update(section) {
    const state = getState();
    if (!state) return;
    goals.update(state, enabled("goals"));
    actions.update(state);
    const shown = modules.filter(x => enabled(x.key));
    const connect = !state.config.connected;
    const connected = state.models.providers.some(p => p.enabled && p.connected);
    const welcomeState = JSON.stringify([connect, connected, !!state.goals?.goal, shown.map(x => x.key)]);
    if (welcomeKey !== welcomeState) {
      welcomeKey = welcomeState;
      welcome.replaceChildren();
      if (connect) welcome.append(control(connected ? "选择模型" : "连接供应商", "plugin", () => {
        if (connected) document.getElementById("model-picker-trigger").click();
        else ui.connect();
      }, true));
      for (const mod of [goalPlugin, files, browser]) {
        if (!enabled(mod.key)) continue;
        const label = mod === goalPlugin ? (state.goals?.goal ? "查看计划" : "制定计划") : mod.title;
        welcome.append(control(label, mod.icon, () => open(mod.key)));
      }
    }
    const key = JSON.stringify(shown.map(x => [x.key, x.count?.(state), section === x.key]));
    if (key === navKey) return;
    navKey = key;
    nav.hidden = !shown.length;
    nav.replaceChildren(...shown.map(mod => {
      const item = button("", () => open(mod.key), "sidebar-action workspace-link");
      item.dataset.workspace = mod.key;
      item.setAttribute("aria-current", String(section === mod.key));
      const count = mod.count?.(state);
      item.title = mod.title;
      item.setAttribute("aria-label", count ? mod.title + " " + count : mod.title);
      item.append(icon(mod.icon), el("span", "", count ? mod.short : mod.title));
      if (count) item.append(el("small", "", String(count)));
      return item;
    }));
  }

  // Native browser content is a sibling of the trusted shell. Hide it whenever
  // the shell shows a dialog or floating navigation over the browser rectangle.
  let surface;
  let lastLayout = "";
  let scheduled = false;
  function layout() {
    if (scheduled) return;
    scheduled = true;
    requestAnimationFrame(() => {
      scheduled = false;
      const rect = surface?.isConnected && surface.getBoundingClientRect();
      const blocked = document.querySelector("dialog[open], .model-picker:not([hidden]), #sidebar-scrim:not([hidden])");
      const bounds = rect?.width && rect.height && !blocked && enabled("browser") ?
        { x: rect.x / innerWidth, y: rect.y / innerHeight, w: rect.width / innerWidth, h: rect.height / innerHeight } : null;
      const key = bounds ? JSON.stringify([getState().sessionId, bounds]) : "";
      if (key === lastLayout) return;
      lastLayout = key;
      invoke(browser, bounds ? "layout" : "hide", bounds ? { rect: bounds } : {});
    });
  }
  const observer = new ResizeObserver(layout);
  const modals = new MutationObserver(layout);
  for (const item of document.querySelectorAll("dialog, #sidebar-scrim, #sidebar, #model-picker")) {
    modals.observe(item, { attributes: true, attributeFilter: ["open", "hidden"] });
  }
  window.addEventListener("resize", layout);
  function mounted(container) {
    const next = container?.querySelector(".aw-browser-surface");
    if (surface !== next) {
      observer.disconnect();
      surface = next;
      if (surface) observer.observe(surface);
    }
    layout();
  }
  function header(title, ...controls) {
    const row = el("div", "aw-section-heading");
    row.append(el("strong", "", title), ...controls);
    return row;
  }
  function control(title, name, callback, accent = false) {
    const item = button(title, callback, accent ? "aw-button aw-accent" : "aw-button");
    item.prepend(icon(name));
    return item;
  }
  function empty(container, name, title, description) {
    const node = el("div", "aw-welcome");
    const mark = el("div", "aw-welcome-icon");
    mark.append(icon(name));
    node.append(mark, el("strong", "", title), el("p", "", description));
    container.append(node);
  }

  function renderBrowser(container) {
    container.classList.add("aw-browser-pane");
    const actions = el("div", "aw-browser-actions");
    actions.append(control("引用网页", "compose", () => invoke(browser, "share")));
    if (enabled("notes")) actions.append(control("批注当前画面", "notes", () => invoke(browser, "capture"), true));
    const slot = el("div", "aw-browser-surface");
    slot.setAttribute("aria-label", "当前会话的浏览器");
    container.append(slot, actions);
  }

  function renderFiles(container, state) {
    const entries = state.workspace.artifacts.filter(x => x.kind === "file").reverse();
    container.append(header("会话文件", control("选择文件", "plus", () => invoke(files, "pick"), true)));
    if (!entries.length) {
      empty(container, "document", "在这里预览文件", "支持文本、代码、图片和 PDF。预览不会发送给模型。");
      return;
    }
    const list = el("div", "aw-list");
    entries.forEach(item => {
      const row = button("", () => choose(item, "files"), "aw-item");
      const copy = el("span", "aw-item-copy");
      copy.append(el("strong", "", item.title), el("small", "", item.subtitle));
      row.append(icon(item.format === "image" ? "image" : "document"), copy, icon("chevron"));
      list.append(row);
    });
    container.append(list);
  }

  function renderNotes(container, state) {
    const all = state.workspace.notes;
    container.append(header("本次对话的批注", el("span", "", String(all.length))));
    if (!all.length) {
      empty(container, "notes", "还没有批注", "在网页或图片上标记位置，也可以选中文本后添加批注。");
      const actions = el("div", "aw-empty-actions");
      if (enabled("browser")) actions.append(control("浏览网页", "browser", () => open("browser")));
      if (enabled("files")) actions.append(control("预览文件", "document", () => open("files")));
      container.append(actions);
      return;
    }
    const search = el("input", "annotation-search");
    search.type = "search";
    search.placeholder = "搜索批注、来源或摘录";
    search.setAttribute("aria-label", search.placeholder);
    const list = el("div", "aw-list");
    const rows = [];
    [...all].reverse().forEach(note => {
      const item = state.workspace.artifacts.find(x => x.id === note.artifactId);
      const card = el("article", "aw-note note-overview");
      const origin = note.noteTitle || item?.title || "来源未启用";
      const anchor = note.line ? " · 第 " + note.line + " 行" :
        item?.format === "pdf" ? " · 第 " + (note.page + 1) + " 页" : "";
      card.append(el("small", "aw-note-page", origin + anchor));
      if (note.quote) card.append(el("blockquote", "", note.quote));
      card.append(el("p", "", note.text));
      const actions = el("div", "aw-note-actions");
      if (item) actions.append(button("定位", () => choose(item, "notes", note)));
      actions.append(button("引用", () => fill(context(item || {}, note)), "aw-button aw-accent"),
        button("删除", () => send("workspace-note-delete", { sessionId: state.sessionId, id: note.id })));
      card.append(actions);
      rows.push({ card, text: [origin, note.noteUrl, note.quote, note.text].join(" ").toLowerCase() });
      list.append(card);
    });
    const noMatch = el("p", "aw-empty", "没有匹配的批注");
    noMatch.hidden = true;
    search.addEventListener("input", () => {
      const query = search.value.trim().toLowerCase();
      for (const row of rows) row.card.hidden = !row.text.includes(query);
      noMatch.hidden = rows.some(row => !row.card.hidden);
    });
    container.append(search, list, noMatch);
  }

  function renderText(container, item, preview, annotate, line) {
    const code = el("pre", "aw-code");
    code.tabIndex = 0;
    code.textContent = preview.text;
    const bar = el("div", "aw-text-actions");
    const quote = () => {
      const selection = window.getSelection();
      if (!selection?.rangeCount || selection.isCollapsed || !code.contains(selection.anchorNode) ||
          !code.contains(selection.focusNode)) return null;
      const range = selection.getRangeAt(0);
      return { line: preview.text.slice(0, range.startOffset).split("\n").length, text: selection.toString() };
    };
    const add = (gesture, fn) => {
      const b = control(gesture, gesture === "引用选区" ? "compose" : "notes", fn);
      b.addEventListener("mousedown", e => e.preventDefault());
      bar.append(b);
    };
    add("引用选区", () => {
      const selected = quote();
      if (!selected) return notice("请先选中要引用的文字。", true);
      fill(item.title + " · 第 " + selected.line + " 行\n" + selected.text.slice(0, 12000));
    });
    if (enabled("references")) add("加入资料", () => {
      const selected = quote();
      if (!selected) return notice("请先选中要加入资料的文字。", true);
      actions.stage(item.title + " · 第 " + selected.line + " 行", selected.text);
    });
    if (enabled("notes")) add("添加批注", () => {
      const selection = quote();
      annotate({ line: selection?.line || 1, quote: selection?.text.slice(0, 4000) || "", x: 0, y: 0 });
    });
    container.append(bar, code);
    if (preview.truncated) container.append(el("p", "aw-empty", "内容较长，仅预览前 128 KiB。"));
    if (line) requestAnimationFrame(() => {
      const start = preview.text.split("\n", line - 1).reduce((n, s) => n + s.length + 1, 0);
      if (start >= preview.text.length || !code.firstChild) return;
      const range = document.createRange();
      range.setStart(code.firstChild, start);
      range.setEnd(code.firstChild, Math.min(start + 1, preview.text.length));
      code.scrollTop += range.getBoundingClientRect().top - code.getBoundingClientRect().top - 12;
    });
  }

  return {
    enabled, update, mounted, renderText, modules, saved: goals.saved, actions,
    plan(steps) { goals.importSteps(getState(), steps); },
    goal(text) { goals.goal(getState(), text); },
    read(item, page) { invoke(item.snapshot ? browser : files, item.snapshot ? "snapshot" : "read", { artifactId: item.id, page }); },
    visit(url) { open("browser"); invoke(browser, "navigate", { url }); },
    render(key, container, state) {
      actions.render(key, container, state);
      if (key === "goals") goals.render(container, state);
      if (key === "browser") renderBrowser(container);
      if (key === "files") renderFiles(container, state);
      if (key === "notes") renderNotes(container, state);
    },
  };
}
