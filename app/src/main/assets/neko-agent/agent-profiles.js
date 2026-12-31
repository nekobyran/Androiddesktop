export function installAgentProfiles({ $, make, button, controls, send, showDialog, getState, activeSession }) {
  const select = make("select", "composer-control profile-select");
  select.setAttribute("aria-label", "当前主代理");
  select.title = "切换当前主代理";
  document.querySelector(".composer-actions .composer-spacer").before(select);
  select.addEventListener("change", () => send("select-profile", { id: select.value }));

  let settingsList;
  let renderedSelection = "";
  let renderedProfiles = "";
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
    if (settingsList?.isConnected && renderedProfiles !== JSON.stringify(available)) showSettings();
  }

  function showSettings() {
    const list = make("div", "list");
    settingsList = list;
    const available = profiles();
    renderedProfiles = JSON.stringify(available);
    for (const profile of available) {
      const row = make("div", "list-item");
      const builtin = profile.id === "default";
      const title = button("", () => editProfile(profile, builtin), "row-title");
      const detail = profile.kind === "primary" ? "主代理 · agent.md" : "子代理 · subagent.md";
      title.append(make("strong", "", profile.name), make("small", "", `${detail}${builtin ? " · 内置" : ""}`));
      row.append(title, button(builtin ? "创建副本" : "编辑", () => editProfile(profile, builtin)));
      if (!builtin) row.append(button("复制", () => editProfile(profile, true)));
      list.append(row);
    }
    showDialog("profiles", "代理设置", make("p", "muted", "管理主代理和子代理的 Markdown 指令。"), list,
      controls(button("新建主代理", () => editProfile(null, false, "primary"), "small primary"),
        button("新建子代理", () => editProfile(null, false, "subagent")), button("创建子代理对话", showSpawn)));
  }

  function editProfile(profile, copy = false, kind = profile?.kind || "primary") {
    const name = make("input");
    name.value = profile ? `${profile.name}${copy ? " 副本" : ""}` : "";
    name.required = true;
    const markdown = make("textarea", "code-input profile-markdown");
    markdown.value = profile?.markdown || "";
    markdown.spellcheck = false;
    const actions = [button("返回", showSettings)];
    if (profile && !copy) actions.push(button("删除", () => confirmDelete(profile), "small danger"));
    actions.push(button("保存", () => {
      name.value = name.value.trim();
      if (!name.reportValidity()) return;
      send("save-profile", { id: copy ? "" : profile?.id || "", kind, name: name.value.trim(), markdown: markdown.value });
      showSettings();
    }, "small primary"));
    showDialog("edit-profile", `${profile && !copy ? "编辑" : "新建"}${kind === "primary" ? "主代理" : "子代理"}`,
      field("名称", name), field(kind === "primary" ? "agent.md" : "subagent.md", markdown), controls(...actions));
  }

  function confirmDelete(profile) {
    showDialog("delete-profile", "删除代理", make("p", "", `确定删除「${profile.name}」？`),
      controls(button("取消", () => editProfile(profile)), button("删除", () => {
        send("delete-profile", { id: profile.id });
        showSettings();
      }, "small danger")));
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

  return { render, showSettings, showSpawn };
}
