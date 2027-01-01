import { modelOrder } from "./official-agents.js";
export function installAgentProfiles({ $, make, button, controls, send, showDialog, getState, activeSession, openSettings }) {
  const select = make("select", "composer-control profile-select");
  select.setAttribute("aria-label", "当前主代理");
  select.title = "切换当前主代理";
  document.querySelector(".composer-actions .composer-spacer").before(select);
  select.addEventListener("change", () => send("select-profile", { id: select.value }));


  let renderedSelection = "";

  const profiles = () => getState()?.profiles || [];
  const field = (label, input) => {
    const wrapper = make("label", "field");
    wrapper.append(make("span", "", label), input);
    return wrapper;
  };
  const option = (value, label) => {
    const item = make("option", "", label);
    item.value = value;
    return item;
  };

  function render() {
    const session = activeSession();
    const available = profiles();
    const selection = JSON.stringify([session?.id, session?.profileId, available.map(({ id, name, kind }) => [id, name, kind])]);
    if (selection !== renderedSelection) {
      const choices = available.filter((profile) => profile.kind === "primary");
      const selected = available.find((profile) => profile.id === session?.profileId);
      const isChild = !!session?.subagent;
      select.replaceChildren(...choices.map((profile) => option(profile.id, profile.name)));
      if (isChild && selected) select.prepend(option(selected.id, selected.name));
      select.value = selected?.id || "";
      select.disabled = !session || isChild || choices.length === 0;
      select.setAttribute("aria-label", isChild ? "当前子代理" : "当前主代理");
      select.title = isChild ? "当前子代理" : "切换当前主代理";
      if (!select.value && choices.length) select.selectedIndex = 0;
      renderedSelection = selection;
    }
  }

  function showSettings() {
    openSettings("personalization");
  }

  function previewMarkdown(source, target) {
    const content = document.createDocumentFragment();
    let list;
    let code;
    for (const line of source.split("\n")) {
      if (line.startsWith("```")) {
        list = null;
        if (code) code = null;
        else {
          code = make("pre");
          content.append(code);
        }
        continue;
      }
      if (code) {
        code.append(line + "\n");
        continue;
      }
      const heading = line.match(/^(#{1,6})\s+(.+)/);
      const bullet = line.match(/^\s*([-*+]|\d+\.)\s+(.+)/);
      const kind = bullet && (/^\d/.test(bullet[1]) ? "ol" : "ul");
      if (!kind) list = null;
      else if (list?.localName !== kind) {
        list = make(kind);
        if (kind === "ol") list.start = parseInt(bullet[1], 10);
        content.append(list);
      }
      if (!line.trim()) continue;
      const block = make(heading ? "h" + heading[1].length : bullet ? "li" : "p");
      const text = heading?.[2] || bullet?.[2] || line;
      for (const part of text.split(/(`[^`]+`|\*\*.+?\*\*)/g)) {
        if (part.startsWith("`") && part.endsWith("`") && part.length > 2) block.append(make("code", "", part.slice(1, -1)));
        else if (part.startsWith("**") && part.endsWith("**") && part.length > 4) block.append(make("strong", "", part.slice(2, -2)));
        else block.append(part);
      }
      (list || content).append(block);
    }
    target.replaceChildren(content);
  }

  function settingsPage(body) {
    const mount = make("div", "profile-page");
    body.append(mount);
    let kind = "primary";
    let state = getState();
    let rendered;
    let editing;
    const listKey = () => JSON.stringify([state.sessionId, state.sessions.map(s => [s.id, s.profileId]), state.profiles]);

    function viewSystemPrompt() {
      const dialog = make("dialog", "profile-system");
      dialog.setAttribute("aria-label", "hegimi.md 只读");
      const header = make("header", "profile-toolbar");
      header.append(make("strong", "profile-filename", "hegimi.md · 只读"), button("关闭", () => dialog.close()));
      const content = make("pre", "profile-system-text", getState().systemPrompt || "暂无系统提示词");
      content.tabIndex = 0;
      dialog.append(header, content);
      dialog.onclose = () => dialog.remove();
      document.body.append(dialog);
      window.showAppWindow(dialog);
    }

    function listProfiles(notice = "") {
      editing = null;
      rendered = listKey();
      const group = make("section", "settings-group");
      const tabs = make("div", "profile-tabs");
      for (const [key, label] of [["primary", "主代理"], ["subagent", "子智能体模板"]]) {
        const tab = button(label, () => {
          kind = key;
          listProfiles();
        });
        tab.setAttribute("aria-pressed", String(key === kind));
        tabs.append(tab);
      }
      tabs.append(button("查看 hegimi.md", viewSystemPrompt));
      const primary = kind === "primary";
      tabs.append(button(primary ? "新建主代理" : "新建子代理", () => edit(), "small primary"));
      if (!primary) tabs.append(button("创建子代理对话", showSpawn));
      const current = state.sessions.find(item => String(item.id) === String(state.sessionId));
      const available = state.profiles.filter(item => item.kind === kind);
      for (const profile of available) {
        const builtin = profile.id === "default";
        const selected = current?.profileId === profile.id;
        const row = make("div", "settings-row profile-row");
        const label = button("", () => edit(profile, builtin), "settings-row-label");
        label.append(make("strong", "", profile.name), make("p", "muted",
          (primary ? "AGENTS.md" : "subagent.md") + (builtin ? " · 内置" : "") + (selected ? " · 当前使用" : "")));
        if (!primary) {
          const chain=profile.routes?.map(r=>[r.model,r.effort].filter(Boolean).join(" · ")).join(" → ");
          label.querySelector("p").textContent=chain || "继承主智能体的模型和档位";
        }
        row.append(label);
        if (primary && current && !current.subagent && !selected) {
          row.append(button("使用", () => send("select-profile", { id: profile.id })));
        }
        if (!builtin) row.append(button("编辑", () => edit(profile)));
        row.append(button(builtin ? "创建副本" : "复制", () => edit(profile, true)));
        if (!builtin) row.append(button("删除", () => {
          const confirm = button("确认删除", () => send("delete-profile", { id: profile.id }), "small danger");
          confirm.disabled = state.sessions.some(session => session.profileId === profile.id);
          row.replaceChildren(make("span", "settings-row-label", confirm.disabled ?
            "该人格仍有会话在使用，无法删除" : "删除「" + profile.name + "」？"), button("取消", () => listProfiles()), confirm);
        }));
        group.append(row);
      }
      if (!available.length) group.append(make("p", "muted", primary ? "暂无主代理" : "暂无子代理"));
      mount.replaceChildren(tabs, group);
      if (notice) {
        const saved = make("div", "profile-status");
        saved.setAttribute("role", "status");
        tabs.after(saved);
        saved.textContent = notice;
      }
      body.scrollTop = 0;
    }

    function edit(profile, copy = false) {
      const id = copy ? "" : profile?.id || "";
      const filename = kind === "primary" ? "AGENTS.md" : "subagent.md";
      const editor = make("section", "profile-editor");
      const bar = make("header", "profile-toolbar");
      const back = button("返回", () => listProfiles(), "profile-back");
      const arrow = body.querySelector(".settings-up svg");
      if (arrow) back.prepend(arrow.cloneNode(true));
      const name = make("input", "profile-name");
      name.placeholder = "人格名称";
      name.setAttribute("aria-label", name.placeholder);
      name.value = profile ? profile.name + (copy ? " 副本" : "") : "";
      const source = make("textarea", "profile-source");
      source.setAttribute("aria-label", filename + " 源代码");
      source.spellcheck = false;
      source.value = profile?.markdown || "";
      const initial = source.value;
      const order=kind==="subagent"?modelOrder({make,button,state,profile,change:()=>changed()}):null;
      const preview = make("article", "profile-preview");
      const scroll = make("div", "profile-scroll");
      const toggle = button("", () => display(source.hidden));
      function display(showSource) {
        source.hidden = !showSource;
        preview.hidden = showSource;
        name.hidden = !showSource;
        toggle.textContent = showSource ? "查看预览" : "查看源代码";
        if (showSource) (name.value ? source : name).focus();
        else previewMarkdown(source.value, preview);
      }
      const status = make("div", "profile-status");
      const message = make("span");
      message.setAttribute("role", "status");
      const duplicate = button("另存副本", () => {
        name.value = name.value.trim() + " 副本";
        submit("");
      });
      status.append(message, duplicate, button("查看 hegimi.md", viewSystemPrompt));
      let conflict = "";
      let pending;
      function submit(target) {
        pending = {
          id: target, kind, name: name.value.trim(), markdown: source.value,
          known: new Set(state.profiles.map(item => item.id)),
        };
        changed();
        send("save-profile", { id: target, kind, name: pending.name, markdown: pending.markdown,routes:order?.routes||[] });
      }
      const save = button("保存", () => submit(id), "small primary");
      function changed() {
        const dirty = !id || name.value.trim() !== profile.name || source.value !== initial || order?.dirty();
        save.disabled = !!pending || !!conflict || !dirty || !name.value.trim();
        duplicate.hidden = !conflict || !!pending;
        duplicate.disabled = !name.value.trim();
        source.readOnly = name.readOnly = !!pending;
        status.classList.toggle("profile-conflict", !!conflict && !pending);
        const text = pending ? "正在保存…" : conflict || (dirty
          ? "未保存 · 保存后从使用该人格的下一轮对话生效"
          : "已保存 · 当前任务将在下次模型请求时读取修改");
        if (message.textContent !== text) message.textContent = text;
      }
      window.addEventListener("profile-save-failed",()=>{
        if(!editor.isConnected)return;
        pending=null;
        changed();
        message.textContent="保存失败，请检查候选模型与档位";
      },{once:true});
      editing = next => {
        if (pending && next.profiles.some(item =>
          (pending.id ? item.id === pending.id : !pending.known.has(item.id)) &&
          item.kind === pending.kind && item.name === pending.name && item.markdown === pending.markdown)) {
          listProfiles(filename + " 已保存 · 使用该人格的后续轮次生效");
          return;
        }
        if (!id) return;
        const latest = next.profiles.find(item => item.id === id);
        conflict = !latest ? "保存冲突 · 该人格已删除，草稿未保存" :
          latest.name !== profile.name || latest.markdown !== profile.markdown || latest.kind !== profile.kind || JSON.stringify(latest.routes)!==JSON.stringify(profile.routes)
            ? "保存冲突 · 该人格已在其他位置修改，草稿未保存。返回列表可查看最新版本" : "";
        if (conflict && pending?.id) pending = null;
        changed();
      };
      source.oninput = name.oninput = changed;
      bar.append(back, make("span", "profile-filename", filename), name, toggle, button("取消", () => listProfiles()), save);
      if(order)scroll.append(order.box);
      scroll.append(source, preview);
      editor.append(bar, status, scroll);
      mount.replaceChildren(editor);
      body.scrollTop = 0;
      changed();
      display(!initial);
    }

    return next => {
      state = next;
      if (editing) {
        editing(next);
        return;
      }
      if (listKey() !== rendered) listProfiles();
    };
  }

  function showSpawn() {
    const choices = profiles().filter((profile) => profile.kind === "subagent");
    const picker = make("select", "profile-picker");
    picker.append(...choices.map((profile) => option(profile.id, profile.name)));
    const title = make("input");
    title.placeholder = "可选";
    const task = make("textarea");
    task.placeholder = "可选，描述要交给子代理的任务";
    const create = button("创建对话", () => {
      send("create-subagent-session", { profileId: picker.value, title: title.value.trim(), task: task.value.trim() });
      $("dialog").close();
    }, "small primary");
    create.disabled = choices.length === 0;
    showDialog("spawn-profile", "创建子代理对话", choices.length ? field("子代理", picker) : make("p", "muted", "请先创建子代理定义。"),
      field("对话标题", title), field("任务", task), controls(button("代理设置", showSettings), create));
  }

  return { render, showSettings, settingsPage, showSpawn };
}
