/* Screenshot markers use normalized positions, as in Easy Annotation:
 * https://github.com/emagarotto/easy-annotation */
import { revealPage } from "./agent-motion.js";
import { agentInfo, agentMark } from "./official-agents.js";
import { renderReply } from "./official-replies.js";
import { decorateReply } from "./official-reply-tools.js";
import { installWorkbench } from "./official-workbench.js";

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
  const labels = { browser: "网页", window: "应用", command: "任务", file: "文件" };
  const status = { running: "运行中", completed: "已完成", failed: "失败", closed: "已关闭" };
  const pageUrl = (item) => item.kind === "browser" && /^https?:\/\//i.test(item.subtitle) ? item.subtitle : "";

  function create({ send, icon, notice, confirmAction, connect, switchConversation, fill, spawn, imageViewsNode, sidebarToggle, isSidebarOpen = () => false, onOpenChange = () => {} }) {
    const workspace = document.querySelector(".workspace");
    const panel = el("aside", "agent-workspace");
    panel.setAttribute("aria-label", "工作区");
    panel.hidden = true;
    workspace.append(panel);
    let opened = false;
    let state = null;
    let selected = "";
    let selectedAgent = "";
    let completedPage=1;
    let section = "objects";
    let editing = null;
    let adding = false;
    let renderKey = "";
    const previews = new Map();
    const requested = new Set();
    let origin = "objects";
    let focusLine = 0;
    const plugins = installWorkbench({ el, icon, button, send, connect, getState: () => state,
      choose, fill, open, notice, context });

    function open(key = "objects", file) {
      if (key === "access") return plugins.actions.access();
      if (!plugins.enabled(key)) return;
      section = key;
      plugins.actions.opened(key);
      selected = "";
      editing = null;
      adding = false;
      setOpen(true, file);
    }

    function setOpen(value, file) {
      opened = value;
      panel.hidden = !value;
      workspace.classList.toggle("agent-workspace-open", value && panel.parentNode === workspace);
      onOpenChange(value, section, file);
      if (value) render();
      else { plugins.mounted(null); plugins.update(""); }
    }
    function artifacts() { return state?.workspace?.artifacts || []; }
    function notes() { return state?.workspace?.notes || []; }
    function current() { return artifacts().find((item) => String(item.id) === selected); }
    function refresh(item, page = 0) {
      if (!item) return;
      const id = String(item.id);
      requested.add(id);
      previews.set(id, { loading: true, pageUrl: pageUrl(item), page });
      if (item.kind === "file" || item.snapshot) plugins.read(item, page);
      else send("workspace-refresh", { artifactId: id });
      render();
    }
    function choose(item, from = "objects", note) {
      origin = from;
      selected = String(item.id);
      editing = null;
      adding = false;
      section = "objects";
      focusLine = note?.line || 0;
      const preview = previews.get(selected);
      const page = note?.page ?? preview?.page ?? 0;
      if (item.kind !== "command" && (preview?.loading || preview?.pageUrl !== pageUrl(item) || (preview.page || 0) !== page)) refresh(item, page);
      else render();
      if (note && preview && !preview.loading) panel.querySelector("[data-note-id='" + note.id + "']")?.scrollIntoView({ block: "nearest" });
    }
    function context(item, note) {
      const where = note.line ? "第 " + note.line + " 行" : [
        item.format === "pdf" ? "第 " + (note.page + 1) + " 页" : "",
        Math.round(Number(note.x) * 100) + "%, " + Math.round(Number(note.y) * 100) + "%",
      ].filter(Boolean).join(" · ");
      return [note.noteTitle || item.title, note.noteUrl, where, note.quote, note.text].filter(Boolean).join("\n");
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
      const active = selected ? origin : section;
      const entries = [{ key: "objects", short: "活动", title: "会话活动", icon: "detail" },
        ...plugins.modules.filter(x => plugins.enabled(x.key)),
        { key: "agents", short: "子代理", title: "子代理", icon: "plugin" }];
      tabs.setAttribute("role", "tablist");
      for (const entry of entries) {
        const tab = button("", () => open(entry.key), "aw-tab");
        tab.setAttribute("role", "tab");
        tab.setAttribute("aria-selected", String(active === entry.key));
        tab.setAttribute("aria-label", entry.title);
        tab.title = entry.title;
        tab.append(icon(entry.icon), el("span", "", entry.short));
        tabs.append(tab);
      }
      plugins.update(active);
      top.append(tabs, button("返回对话", () => setOpen(false), "aw-close"));
      const content = el("div", "aw-body");
      if (section === "agents") renderAgents(content);
      else if (section === "objects") renderObjects(content);
      else plugins.render(section, content, state);
      content.dataset.view = section + ":" + (section === "agents" ? selectedAgent : selected);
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
      plugins.mounted(content);
      content.scrollTop = previousScroll;
      const activeTab = tabs.querySelector('[aria-selected="true"]');
      if (activeTab) tabs.scrollLeft = activeTab.offsetLeft - tabs.offsetLeft - (tabs.clientWidth - activeTab.offsetWidth) / 2;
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
        title.querySelector("small").textContent=agentInfo(selectedSession);
        bar.append(agentMark(el,selectedSession.id),title, button("打开完整对话", () => { setOpen(false); switchConversation(String(selectedSession.id)); }));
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
          } else if(message.role==="assistant") {
            const helpers={make:el,button,icon,notice};
            entry=message.presentation?.length?renderReply(message,helpers):el("article","message message-assistant",message.text);
            decorateReply({...helpers,send,confirmAction},entry,selectedSession,index);
          } else {
            entry = el("article", `aw-agent-message aw-agent-${message.role}`);
            entry.append(el("span", "aw-agent-role", message.role === "user" ? "用户" : "子代理"), el("p", "", message.text));
          }
          entry.dataset.messageKey = `${index}:${message.role}`;
          entry.dataset.messageValue = JSON.stringify(message);
          messages.append(entry);
        }
        if(selectedSession.busy && selectedSession.partial) {
          const live=el("article","aw-agent-live",selectedSession.partial);
          live.dataset.messageKey="live";
          live.dataset.messageValue=selectedSession.partial;
          messages.append(live);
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
      const completed=sessions.filter(s=>!s.busy && ["已完成","运行失败","已中断"].includes(s.agentStatus));
      const ongoing=sessions.filter(s=>!completed.includes(s));
      for(const [name,items] of [["活动",ongoing],["已完成",completed]]) {
        if(!items.length)continue;
        list.append(el("strong","aw-section-heading",name+" · "+items.length));
        const visible=items===completed?items.slice(0,completedPage*12):items;
        for(const item of visible) {
          const row=button("",()=>{selectedAgent=String(item.id);render();},"aw-item");
          const text=el("span","aw-item-copy");
          text.append(el("strong","",item.title||"子智能体"),el("small","",agentInfo(item)));
          row.append(agentMark(el,item.id),text,el("span","aw-chevron","›"));
          list.append(row);
        }
        if(visible.length<items.length)list.append(button("显示更多",()=>{completedPage++;render();},"aw-button"));
      }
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
          row.append(icon(({ browser: "browser", window: "side", command: "term", file: "document" })[entry.kind]));
          const text = el("span", "aw-item-copy");
          text.append(el("strong", "", entry.title || labels[entry.kind] || "对象"), el("small", "", [labels[entry.kind], entry.subtitle || status[entry.status]].filter(Boolean).join(" · ")));
          row.append(text, el("span", "aw-chevron", "›")); list.append(row);
        });
        container.append(list); return;
      }
      const bar = el("div", "aw-object-bar");
      const back = button("", () => open(plugins.enabled(origin) ? origin : "objects"), "icon-button");
      back.setAttribute("aria-label", "返回列表");
      back.append(icon("back"));
      bar.append(back);
      const title = el("div", "aw-object-title");
      title.append(el("strong", "", item.title || labels[item.kind]), el("small", "", item.subtitle || status[item.status] || labels[item.kind]));
      bar.append(title);
      if (item.snapshot) {
        if (pageUrl(item)) bar.append(button("打开网页", () => plugins.visit(pageUrl(item))));
      } else if (item.kind === "file") {
        bar.append(button("刷新", () => refresh(item, previews.get(selected)?.page || 0)));
      } else if (item.kind !== "command") {
        bar.append(button("刷新", () => refresh(item)), button("打开", () => send("workspace-open", { artifactId: selected })));
      }
      container.append(bar);
      if (item.kind === "command") {
        const output = el("pre", "aw-output", item.output || status[item.status] || "暂无输出");
        container.append(output);
        return;
      }
      renderPreview(container, item);
      if (plugins.enabled("notes")) renderNotes(container, item);
    }
    function renderPreview(container, item) {
      const preview = previews.get(selected);
      const info = preview?.pageUrl === pageUrl(item) ? preview : undefined;
      if (info?.kind === "text") {
        plugins.renderText(container, item, info, values => {
          editing = { artifactId: selected, text: "", ...values };
          render();
          panel.querySelector(".aw-note-editor textarea")?.focus();
        }, focusLine);
        focusLine = 0;
        return;
      }
      if (info?.pages > 1) {
        const pages = el("div", "aw-page-actions");
        const prev = button("上一页", () => { adding = false; editing = null; refresh(item, info.page - 1); });
        const next = button("下一页", () => { adding = false; editing = null; refresh(item, info.page + 1); });
        prev.disabled = info.page === 0;
        next.disabled = info.page + 1 >= info.pages;
        pages.append(prev, el("span", "", (info.page + 1) + " / " + info.pages), next);
        container.append(pages);
      }
      const viewport = el("div", "aw-preview-scroll");
      if (info?.image) {
        const surface = el("div", "aw-preview");
        const image = el("img", "aw-image");
        image.src = info.image; image.alt = `${item.title || "对象"}预览`;
        image.draggable = false;
        surface.append(image);
        notes().filter((note) => String(note.artifactId) === selected).forEach((note, index) => {
          if (!plugins.enabled("notes") || (note.page || 0) !== (info.page || 0)) return;
          if (item.kind === "browser" && note.noteUrl !== undefined && note.noteUrl !== info.pageUrl) return;
          const marker = button(String(index + 1), (event) => { event.stopPropagation(); editing = { ...note }; adding = false; render(); }, "aw-marker");
          marker.style.left = `${Number(note.x) * 100}%`; marker.style.top = `${Number(note.y) * 100}%`;
          marker.setAttribute("aria-label", `批注 ${index + 1}：${note.text}`); surface.append(marker);
        });
        if (adding) surface.classList.add("aw-placing");
        surface.addEventListener("click", (event) => {
          if (!adding || !plugins.enabled("notes")) return;
          const rect = surface.getBoundingClientRect();
          editing = { artifactId: selected, text: "", page: info.page || 0, x: (event.clientX - rect.left) / rect.width, y: (event.clientY - rect.top) / rect.height };
          adding = false; render(); panel.querySelector(".aw-note-editor textarea")?.focus();
        });
        viewport.append(surface);
      } else {
        const empty = el("div", "aw-preview-empty");
        empty.append(icon(item.kind === "file" ? "document" : "image"), el("p", "", info?.loading ? "正在获取预览…" : info?.error || "预览尚未加载"));
        if (!info?.loading) empty.append(button("获取预览", () => refresh(item)));
        viewport.append(empty);
      }
      container.append(viewport);
      if (info?.image && plugins.enabled("notes")) {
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
          send("workspace-note-save", { ...editing, text: input.value.trim(), sessionId: state.sessionId }); editing = null; render();
        }, "aw-button aw-accent"));
        editor.addEventListener("submit", (event) => event.preventDefault()); editor.append(input, actions); area.append(editor);
      }
      if (!list.length && !editing) area.append(el("p", "aw-empty", "还没有批注。"));
      list.forEach((note, index) => {
        const card = el("div", "aw-note");
        card.dataset.noteId = note.id;
        const text = el("div");
        if (note.line) text.append(el("small", "aw-note-page", "第 " + note.line + " 行"));
        if (item.format === "pdf") text.append(button("第 " + (note.page + 1) + " 页", () => choose(item, origin, note)));
        if (note.quote) text.append(el("blockquote", "", note.quote));
        text.append(el("p", "", note.text));
        if (note.noteUrl && note.noteUrl !== pageUrl(item)) text.append(el("small", "aw-note-page", note.noteUrl));
        const body = el("div", "aw-note-text");
        body.append(el("span", "aw-note-number", String(index + 1)), text);
        const actions = el("div", "aw-note-actions");
        actions.append(
          button("编辑", () => { editing = { ...note }; render(); }),
          button("删除", () => send("workspace-note-delete", { sessionId: state.sessionId, id: note.id })),
          button("放入输入框", () => fill(context(item, note))),
          button("发送给 Agent", () => send("workspace-note-send", {
            sessionId: state.sessionId, id: note.id, mode: state.actions?.mode, provider: state.config.providerId, model: state.config.model,
          }), "aw-button aw-accent"),
        );
        card.append(body, actions); area.append(card);
      });
      container.append(area);
    }
    return {
      receipt: (item, busy) => plugins.enabled("journal") ? plugins.actions.toolReceipt(item, busy) : null,
      moduleFor: id => plugins.actions.destination(id) || plugins.modules.find(entry => entry.id === id),
      enabled: plugins.enabled, visit: plugins.visit, plan: plugins.plan, goal: plugins.goal,
      event(event) {
        if (String(event.sessionId) !== String(state?.sessionId)) return;
        if (event.event === "goal-saved") {
          plugins.saved(state.sessionId);
          notice("计划已保存", false);
        } else if (event.event === "workspace-browser-closed") {
          setOpen(false);
        } else if (event.event === "workspace-share") {
          fill(event.text);
        } else if (event.event === "workspace-file") {
          const id = event.artifactId || selected;
          if (!id || (!event.show && !requested.has(id))) return;
          requested.delete(id);
          const item = artifacts().find(x => String(x.id) === id);
          if (!item) return;
          // Hold only the current document or snapshot in JS. The host owns the originals.
          for (const [key, value] of previews) if (value.kind) previews.delete(key);
          previews.set(id, { ...event, pageUrl: pageUrl(item) });
          if (event.show) {
            if (item.kind === "file") open("files",item);
            selected = id;
            section = "objects";
            origin = item.snapshot ? "browser" : "files";
            adding = !!event.annotate && plugins.enabled("notes");
            editing = null;
          }
          render();
        }
      },
      update(next) {
        if (state && String(state.sessionId) !== String(next.sessionId)) {
          selected = ""; selectedAgent = ""; editing = null; adding = false;
          previews.clear(); requested.clear();
        }
        const sessionPreviews = next.sessions?.map(({ id, title, parentSessionId, subagent, busy, messages, agentModel, agentEffort, agentStatus }) =>
          [id,title,parentSessionId,subagent,busy,agentModel,agentEffort,agentStatus,String(id)===selectedAgent?messages:null]);
        state = next;
        if (!plugins.enabled(section) || (selected && !current())) {
          section = "objects";
          selected = "";
        }
        if (!plugins.enabled("notes")) { editing = null; adding = false; }
        if (!plugins.enabled("files") || !plugins.enabled("browser")) {
          for (const key of previews.keys()) if (!artifacts().some(x => x.id === key)) previews.delete(key);
        }
        plugins.update(opened ? (selected ? origin : section) : "");
        const enabled = plugins.modules.map(m => plugins.enabled(m.key));
        const key = JSON.stringify([next.sessionId, next.workspace, sessionPreviews, next.goals, enabled,
          plugins.actions.key(section, next), section === "goals" && next.busy]);
        if (key !== renderKey) { renderKey = key; render(); }
      },
      preview(event) {
        const id = String(event.artifactId);
        if (String(event.sessionId) !== String(state?.sessionId) || !requested.delete(id)) return;
        previews.set(id, { pageUrl: previews.get(id)?.pageUrl, image: event.image || "", error: event.error || "" });
        render();
      },
      openAgent(id) { selectedAgent=id; open("agents"); },
      agentDelta(event) {
        const child=state.sessions.find(s=>s.id===event.sessionId);
        if(!child?.busy)return;
        child.partial=(child.partial||"").slice(0,event.start)+event.delta;
        if(section!=="agents"||!opened||selectedAgent!==event.sessionId)return;
        const text=panel.querySelector(".aw-agent-live");
        if(text)text.textContent=child.partial;else render();
      },
      panel, choose, open, close() { setOpen(false); }, toggle() { setOpen(!opened); },
    };
  }
  window.NekoWorkspace = { create };
})();
