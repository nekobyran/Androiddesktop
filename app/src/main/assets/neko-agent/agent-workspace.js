/* Screenshot markers use normalized positions, as in Easy Annotation:
 * https://github.com/emagarotto/easy-annotation */
import { revealPage } from "./agent-motion.js";

(() => {
  "use strict";
  const el = (tag, cls, text) => {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text) node.textContent = text;
    return node;
  };
  const button = (label, fn, cls = "aw-button") => {
    const node = el("button", cls, label);
    node.type = "button";
    node.addEventListener("click", fn);
    return node;
  };
  const labels = { browser: "网页", window: "应用", command: "任务" };
  const status = { running: "运行中", completed: "已完成", failed: "失败", closed: "已关闭" };
  const pageUrl = (item) => item.kind === "browser" && /^https?:\/\//i.test(item.subtitle) ? item.subtitle : "";

  function create({ send, switchConversation, fill, spawn, imageViewsNode, sidebarToggle, isSidebarOpen = () => false, onOpenChange = () => {} }) {
    const workspace = document.querySelector(".workspace");
    const header = workspace.querySelector(".workspace-header");
    const toggle = button("工作区", () => setOpen(!opened), "aw-toggle");
    toggle.setAttribute("aria-expanded", "false");
    header.append(toggle);
    const panel = el("aside", "agent-workspace");
    panel.setAttribute("aria-label", "工作区");
    panel.hidden = true;
    workspace.append(panel);
    let opened = false;
    let state = null;
    let selected = "";
    let selectedAgent = "";
    let section = "objects";
    let editing = null;
    let adding = false;
    let renderKey = "";
    const previews = new Map();
    const requested = new Set();

    function setOpen(value) {
      opened = value;
      panel.hidden = !value;
      workspace.classList.toggle("agent-workspace-open", value);
      toggle.setAttribute("aria-expanded", String(value));
      onOpenChange(value);
      if (value) render();
    }
    function artifacts() { return state?.workspace?.artifacts || []; }
    function notes() { return state?.workspace?.notes || []; }
    function current() { return artifacts().find((item) => String(item.id) === selected); }
    function refresh(item) {
      if (!item) return;
      const id = String(item.id);
      requested.add(id);
      previews.set(id, { loading: true, pageUrl: pageUrl(item) });
      send("workspace-refresh", { artifactId: id });
      render();
    }
    function choose(item) {
      selected = String(item.id);
      editing = null;
      adding = false;
      section = "objects";
      if (item.kind !== "command" && previews.get(selected)?.pageUrl !== pageUrl(item)) refresh(item);
      else render();
    }
    function context(item, note) {
      const where = `${Math.round(Number(note.x) * 100)}%, ${Math.round(Number(note.y) * 100)}%`;
      const title = note.noteTitle || item.title;
      const location = note.noteUrl ?? item.subtitle;
      return `关于${labels[item.kind] || "工作区对象"}「${title}」${location ? `（${location}）` : ""}的位置 ${where}：\n${note.text}`;
    }
    function render() {
      if (!opened) return;
      const top = el("div", "aw-top");
      if (sidebarToggle) {
        const chat = button("聊天", sidebarToggle, "aw-chat-toggle");
        chat.setAttribute("aria-controls", "sidebar");
        chat.setAttribute("aria-expanded", String(isSidebarOpen()));
        top.append(chat);
      }
      const tabs = el("div", "aw-tabs");
      const objectTab = button("工作区", () => { section = "objects"; render(); }, "aw-tab");
      const sessionTab = button("子代理", () => { section = "agents"; render(); }, "aw-tab");
      objectTab.setAttribute("aria-selected", String(section === "objects"));
      sessionTab.setAttribute("aria-selected", String(section === "agents"));
      tabs.setAttribute("role", "tablist");
      objectTab.setAttribute("role", "tab"); sessionTab.setAttribute("role", "tab");
      tabs.append(objectTab, sessionTab);
      top.append(tabs, button("返回对话", () => setOpen(false), "aw-close"));
      const content = el("div", "aw-body");
      if (section === "agents") renderAgents(content);
      else renderObjects(content);
      content.dataset.view = section === "agents" ? `agent:${selectedAgent}` : `object:${selected}`;
      const previous = panel.querySelector(".aw-body");
      const sameView = previous?.dataset.view === content.dataset.view;
      if (sameView && section === "agents" && selectedAgent) {
        const oldBar = previous.querySelector(".aw-object-title");
        const newBar = content.querySelector(".aw-object-title");
        oldBar.querySelector("strong").textContent = newBar.querySelector("strong").textContent;
        oldBar.querySelector("small").textContent = newBar.querySelector("small").textContent;
        const oldMessages = previous.querySelector(".aw-agent-messages");
        const newMessages = content.querySelector(".aw-agent-messages");
        const entries = Array.from(newMessages.children);
        entries.forEach((entry, index) => {
          const existing = oldMessages.children[index];
          if (existing?.dataset.messageKey === entry.dataset.messageKey) {
            if (entry.classList.contains("aw-agent-tool") && !entry.classList.contains("message-viewed-images")) {
              existing.querySelector("summary").textContent = entry.querySelector("summary").textContent;
              existing.querySelector("pre").textContent = entry.querySelector("pre").textContent;
            } else if (existing.dataset.messageValue !== entry.dataset.messageValue) existing.replaceWith(entry);
          } else if (existing) existing.replaceWith(entry);
          else oldMessages.append(entry);
        });
        while (oldMessages.children.length > entries.length) oldMessages.lastElementChild.remove();
        return;
      }
      const previousScroll = sameView ? previous.scrollTop : 0;
      panel.replaceChildren(top, content);
      content.scrollTop = previousScroll;
      if (previous && !sameView) revealPage(content);
    }
    function renderAgents(container) {
      const sessionId = String(state?.sessionId || "");
      const active = (state?.sessions || []).find((item) => String(item.id) === sessionId);
      const parentId = String(active?.parentSessionId || sessionId);
      const sessions = (state?.sessions || []).filter((item) => item.subagent && String(item.parentSessionId) === parentId);
      const selectedSession = sessions.find((item) => String(item.id) === selectedAgent);
      if (selectedSession) {
        const bar = el("div", "aw-object-bar");
        bar.append(button("‹", () => { selectedAgent = ""; render(); }, "aw-back"));
        const title = el("div", "aw-object-title");
        title.append(el("strong", "", selectedSession.title || "子代理"), el("small", "", selectedSession.busy ? "运行中" : "空闲"));
        bar.append(title, button("打开完整对话", () => { setOpen(false); switchConversation(String(selectedSession.id)); }));
        container.append(bar);
        const messages = el("div", "aw-agent-messages");
        const sessionMessages = selectedSession.messages || [];
        let manualToolTurn = false;
        for (let index = 0; index < sessionMessages.length; index++) {
          const message = sessionMessages[index];
          if (message.role === "user") manualToolTurn = /^\s*\/tool(?:\s|$)/.test(message.text || "");
          const previous = sessionMessages[index - 1];
          if (manualToolTurn && message.role === "assistant" && previous?.role === "tool_result" && message.text === previous.text) continue;
          let entry;
          if (message.role === "image_views") {
            entry = imageViewsNode(message, String(selectedSession.id));
            entry.classList.add("aw-agent-tool");
          } else if (message.role === "tool" || message.role === "tool_result") {
            const detail = el("details", "aw-agent-tool");
            detail.append(el("summary", "", `${message.role === "tool_result" ? "工具结果" : "工具活动"}${message.toolName ? ` · ${message.toolName}` : ""}`));
            detail.append(el("pre", "aw-agent-tool-output", [message.toolArgs, message.text].filter(Boolean).join("\n")));
            entry = detail;
          } else {
            entry = el("article", `aw-agent-message aw-agent-${message.role}`);
            entry.append(el("span", "aw-agent-role", message.role === "user" ? "用户" : "子代理"), el("p", "", message.text));
          }
          entry.dataset.messageKey = `${index}:${message.role}`;
          entry.dataset.messageValue = JSON.stringify(message);
          messages.append(entry);
        }
        if (!messages.childElementCount) {
          const empty = el("p", "aw-empty", "暂无消息。");
          empty.dataset.messageKey = "empty";
          messages.append(empty);
        }
        container.append(messages);
        return;
      }
      selectedAgent = "";
      const heading = el("div", "aw-section-heading");
      heading.append(el("strong", "", "子代理"), el("span", "", String(sessions.length)));
      container.append(heading);
      if (spawn) container.append(button("新建子代理", spawn, "aw-button aw-agent-spawn"));
      if (!sessions.length) { container.append(el("p", "aw-empty", "此对话暂无子代理。")); return; }
      const list = el("div", "aw-list");
      sessions.forEach((item) => {
        const row = button("", () => { selectedAgent = String(item.id); render(); }, "aw-item");
        row.append(el("span", "aw-item-icon", "◉"));
        const text = el("span", "aw-item-copy");
        text.append(el("strong", "", item.title || "子代理"), el("small", "", item.busy ? "运行中" : "空闲"));
        row.append(text, el("span", "aw-chevron", "›")); list.append(row);
      });
      container.append(list);
    }
    function renderObjects(container) {
      const items = artifacts();
      const item = current();
      if (!item) {
        selected = "";
        const heading = el("div", "aw-section-heading");
        heading.append(el("strong", "", "当前对话"), el("span", "", `${items.length} 个对象`));
        container.append(heading);
        if (!items.length) {
          const empty = el("div", "aw-welcome");
          empty.append(el("strong", "", "暂无工作区对象"));
          container.append(empty); return;
        }
        const list = el("div", "aw-list");
        items.forEach((entry) => {
          const row = button("", () => choose(entry), "aw-item");
          row.append(el("span", "aw-item-icon", entry.kind === "browser" ? "◎" : entry.kind === "window" ? "▣" : "›_"));
          const text = el("span", "aw-item-copy");
          text.append(el("strong", "", entry.title || labels[entry.kind] || "对象"), el("small", "", [labels[entry.kind], entry.subtitle || status[entry.status]].filter(Boolean).join(" · ")));
          row.append(text, el("span", "aw-chevron", "›")); list.append(row);
        });
        container.append(list); return;
      }
      const bar = el("div", "aw-object-bar");
      bar.append(button("‹", () => { selected = ""; editing = null; adding = false; render(); }, "aw-back"));
      const title = el("div", "aw-object-title");
      title.append(el("strong", "", item.title || labels[item.kind]), el("small", "", item.subtitle || status[item.status] || labels[item.kind]));
      bar.append(title);
      if (item.kind !== "command") bar.append(button("刷新", () => refresh(item)), button("打开", () => send("workspace-open", { artifactId: selected })));
      container.append(bar);
      if (item.kind === "command") {
        const output = el("pre", "aw-output", item.output || status[item.status] || "暂无输出");
        container.append(output);
        return;
      }
      renderPreview(container, item);
      renderNotes(container, item);
    }
    function renderPreview(container, item) {
      const preview = previews.get(selected);
      const info = preview?.pageUrl === pageUrl(item) ? preview : undefined;
      const viewport = el("div", "aw-preview-scroll");
      if (info?.image) {
        const surface = el("div", "aw-preview");
        const image = el("img", "aw-image");
        image.src = info.image; image.alt = `${item.title || "对象"}预览`;
        image.draggable = false;
        surface.append(image);
        notes().filter((note) => String(note.artifactId) === selected).forEach((note, index) => {
          if (item.kind === "browser" && note.noteUrl !== undefined && note.noteUrl !== info.pageUrl) return;
          const marker = button(String(index + 1), (event) => { event.stopPropagation(); editing = { ...note }; adding = false; render(); }, "aw-marker");
          marker.style.left = `${Number(note.x) * 100}%`; marker.style.top = `${Number(note.y) * 100}%`;
          marker.setAttribute("aria-label", `批注 ${index + 1}：${note.text}`); surface.append(marker);
        });
        if (adding) surface.classList.add("aw-placing");
        surface.addEventListener("click", (event) => {
          if (!adding) return;
          const rect = surface.getBoundingClientRect();
          editing = { artifactId: selected, text: "", x: (event.clientX - rect.left) / rect.width, y: (event.clientY - rect.top) / rect.height };
          adding = false; render(); panel.querySelector(".aw-note-editor textarea")?.focus();
        });
        viewport.append(surface);
      } else {
        const empty = el("div", "aw-preview-empty");
        empty.append(el("span", "aw-preview-symbol", "▣"), el("p", "", info?.loading ? "正在获取预览…" : info?.error || "预览尚未加载"));
        if (!info?.loading) empty.append(button("获取预览", () => refresh(item)));
        viewport.append(empty);
      }
      container.append(viewport);
      if (info?.image) {
        const tools = el("div", "aw-preview-tools");
        if (adding) tools.append(el("span", "", "点击预览中的位置添加批注"));
        tools.append(button(adding ? "取消" : "添加批注", () => { adding = !adding; editing = null; render(); }, "aw-button aw-accent"));
        container.append(tools);
      }
    }
    function renderNotes(container, item) {
      const list = notes().filter((note) => String(note.artifactId) === selected);
      const area = el("section", "aw-notes");
      const heading = el("div", "aw-section-heading");
      heading.append(el("strong", "", "批注"), el("span", "", String(list.length))); area.append(heading);
      if (editing) {
        const editor = el("form", "aw-note-editor");
        const input = el("textarea"); input.rows = 3; input.placeholder = "描述这个位置需要调整的内容"; input.value = editing.text || "";
        input.setAttribute("aria-label", "批注内容");
        input.addEventListener("input", () => { editing.text = input.value; });
        const actions = el("div", "aw-note-actions");
        actions.append(button("取消", () => { editing = null; render(); }), button("保存", () => {
          if (!input.value.trim()) { input.focus(); return; }
          send("workspace-note-save", { ...editing, text: input.value.trim() }); editing = null; render();
        }, "aw-button aw-accent"));
        editor.addEventListener("submit", (event) => event.preventDefault()); editor.append(input, actions); area.append(editor);
      }
      if (!list.length && !editing) area.append(el("p", "aw-empty", "还没有批注。"));
      list.forEach((note, index) => {
        const card = el("div", "aw-note");
        const text = el("div");
        text.append(el("p", "", note.text));
        if (note.noteUrl && note.noteUrl !== pageUrl(item)) text.append(el("small", "aw-note-page", note.noteUrl));
        const body = el("div", "aw-note-text");
        body.append(el("span", "aw-note-number", String(index + 1)), text);
        const actions = el("div", "aw-note-actions");
        actions.append(button("编辑", () => { editing = { ...note }; render(); }), button("删除", () => send("workspace-note-delete", { id: note.id })), button("放入输入框", () => fill(context(item, note))), button("发送给 Agent", () => send("workspace-note-send", { id: note.id }), "aw-button aw-accent"));
        card.append(body, actions); area.append(card);
      });
      container.append(area);
    }
    return {
      update(next) {
        if (state && String(state.sessionId) !== String(next.sessionId)) {
          selected = ""; selectedAgent = ""; editing = null; adding = false;
          previews.clear(); requested.clear();
        }
        const sessionPreviews = next.sessions?.map(({ id, title, parentSessionId, subagent, busy, messages }) =>
          [id, title, parentSessionId, subagent, busy, String(id) === selectedAgent ? messages : null]);
        const key = JSON.stringify([next.sessionId, next.workspace, sessionPreviews]);
        state = next;
        if (key !== renderKey) { renderKey = key; render(); }
      },
      preview(event) {
        const id = String(event.artifactId);
        if (String(event.sessionId) !== String(state?.sessionId) || !requested.delete(id)) return;
        previews.set(id, { pageUrl: previews.get(id)?.pageUrl, image: event.image || "", error: event.error || "" });
        render();
      },
      open() { setOpen(true); }, close() { setOpen(false); }, toggle() { setOpen(!opened); },
    };
  }
  window.NekoWorkspace = { create };
})();
