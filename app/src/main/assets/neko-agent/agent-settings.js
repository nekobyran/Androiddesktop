import { preferencePages, preferencePage } from "./official-preferences.js";
import { changePage } from "./agent-motion.js";
import { contextUsageText, officialModelProvider } from "./official-model-provider.js";

export { contextUsageText };

const pages = [
  { title: "偏好", items: preferencePages.slice(0,3) },
  { title: "服务", items: [
    ...officialModelProvider.pages,
    ...preferencePages.slice(3),
  ] },
  { title: "工作区", items: [
    { id: "personalization", title: "个性化", icon: "compose", terms: "AGENT.md 人格 提示词 主代理 子代理 profile agent subagent" },
    { id: "extensions", title: "扩展", icon: "plugin", terms: "技能 插件 MCP 工具 extensions skills plugins tools" },
  ] },
];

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

  function pageContent(id, body, selectPage, provider) {
    if (preferencePages.some(item => item.id === id)) {
      return preferencePage(id,{make,icon,button,field,inputField,showDialog,notice,send,getState,actions,row,group,select,body});
    }
    if (officialModelProvider.pages.some(item => item.id === id)) {
      return officialModelProvider.createPage({
        make, icon, button, field, inputField, showDialog, notice, send, getState, actions, row, group, select,
        selectPage, provider,
      }, id, body);
    }
    if (id === "personalization") {
      body.append(group("指令与角色", row("主代理人格与子代理", "编辑主代理的 AGENT.md 和子代理配置。", button("管理人格", actions.profiles))));
    } else {
      body.append(group("能力", row("技能库", "桌面技能默认加载，其他技能按任务自动读取。", button("管理技能", actions.skills)),
        row("工具列表", "按名称和用途查看已注册与可用工具。", button("查看工具", actions.tools)),
        row("插件", "查看、安装和配置 hegimi 插件。", button("管理插件", actions.plugins)),
        row("MCP 服务器", "管理工具连接。", button("管理连接", actions.mcp))));
    }
    return () => {};
  }

  function open(initial = "models", provider) {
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
    function selectPage(item, provider) {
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
        paintPage = pageContent(item.id, body, (name, id) =>
          selectPage(tabs.find(x => x.item.id === name).item, id), provider);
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
        control.append(icon(item.icon), make("span", item.short ? "nav-full" : "", item.title));
        if (item.short) {
          control.setAttribute("aria-label", item.title);
          control.append(make("span", "nav-short", item.short));
        }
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
    selectPage(tabs.find(({ item }) => item.id === initial)?.item || tabs[0].item, provider);
    showDialog("settings", "hegimi 设置", shell);
  }

  return { open, update: (next, previous) => paintPage(next, previous) };
}
