import { preferencePages, preferencePage } from "./official-preferences.js";
import { revealPage } from "./agent-motion.js";
import { contextUsageText, officialModelProvider } from "./official-model-provider.js";

export { contextUsageText };

const pages = [
  { title: "偏好", items: preferencePages.slice(0,3) },
  { title: "服务", items: [
    ...officialModelProvider.pages,
    ...preferencePages.slice(3),
  ] },
  { title: "工作区", items: [
    { id: "skills", title: "能力", icon: "book", terms: "工具 插件 MCP 技能库 安装 启用 停用 试用 skills" },
    { id: "personalization", title: "个性化", icon: "compose", terms: "AGENT.md 人格 提示词 主代理 子代理 子智能体 模板 默认模型 档位 profile agent subagent" },
    { id: "memory", title: "项目记忆", icon: "book", terms: "记忆 偏好 清空 memory" },
    { id: "archive", title: "已归档的聊天", icon: "archive", terms: "归档 恢复 聊天 archive" },
  ] },
];

export function installAgentSettings({ make, icon, button, field, inputField, showDialog, notice, send, getState, actions }) {
  let paintPage = () => {};
  let active = null;
  const descriptions = {
    general:"输入、发送与提示", appearance:"壁纸、模糊与配色", keys:"键盘操作与按键绑定",
    providers:"账号、密钥与连接", models:"选择和管理模型", context:"思考档位与上下文",
    permissions:"执行模式与审批规则", history:"历史保留与自动精简", desktop:"窗口状态与设备权限",
    memory:"查看和管理长期偏好", skills:"技能、工具、插件与 MCP", personalization:"主代理与子代理", archive:"查找与恢复聊天"
  };
  function close() {
    if (!active) return;
    const previous = active.previous;
    active.unwatch();
    active.shell.remove();
    active=null;
    paintPage=()=>{};
    const workbench=document.getElementById("workbench");
    workbench.hidden=false;
    previous?.focus({preventScroll:true});
  }
  document.addEventListener("keydown",event=>{
    if (!active || event.key!=="Escape" || event.defaultPrevented || document.querySelector("dialog[open]")) return;
    event.preventDefault();
    active.back();
  });

  function row(title, description, ...controls) {
    const label = make("div", "settings-row-label");
    label.append(make("strong", "", title));
    if (description) label.append(make("p", "muted", description));
    const line = make("div", "settings-row");
    line.append(label);
    for(const control of controls) {
      if (control?.matches?.("select.settings-select")) {
        const pill=make("div","settings-choice");
        pill.append(control,icon("down"));
        line.append(pill);
      } else line.append(control);
    }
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
    if (id === "skills") return actions.renderSkills(body, provider);
    if (id === "personalization") return actions.profilePage(body);
    if (id === "memory") {
      const zone=make("section","memory-pane");
      body.append(zone);
      const draft=make("input");
      draft.placeholder="添加项目偏好";
      draft.setAttribute("aria-label",draft.placeholder);
      let rendered;
      return state => {
        const memory=state.memory;
        const key=JSON.stringify([state.sessionId,memory]);
        if (rendered===key) return;
        rendered=key;
        zone.replaceChildren();
        if (!memory || memory.error) {
          zone.append(make("p","muted",memory?.error || "项目记忆插件已停用"));
          return;
        }
        draft.maxLength=memory.maxChars;
        const dispatch=(operation, data={})=>send("memory",{sessionId:state.sessionId,operation,...data});
        const items=memory.items;
        const toggle=button(memory.enabled?"停用":"启用",()=>dispatch("enable",{enabled:!memory.enabled}));
        const add=button("添加",()=>{
          if (!draft.value.trim()) return draft.focus();
          dispatch("add",{text:draft.value.trim()});
        });
        const list=group("项目记忆 · "+items.length+" / "+memory.maxItems,
          row("自动记忆","仅在当前项目中使用。按相关性、权重和使用时间筛选，过期自动淘汰。",toggle),
          row("手动添加","每条最多 "+memory.maxChars+" 字",draft,add));
        for (const item of items) list.append(row(item.text,
          (item.explicit?"明确偏好":"自动提取")+" · 权重 "+item.weight+" · 召回 "+item.hits+" 次",
          button("删除",()=>actions.confirmAction("删除记忆",item.text,()=>dispatch("delete",{id:item.id})))));
        if (items.length) list.append(row("清空项目记忆","聊天消息和附件将保留。",
          button("清空",()=>actions.confirmAction("清空项目记忆","当前项目的全部记忆将被删除，无法撤销。",()=>dispatch("clear")),"small danger")));
        zone.append(list);
      };
    }
    if (id === "archive") return actions.archivePage(body);
    return () => {};
  }

  function open(initial = "models", provider) {
    if (!getState()) return;
    const previous=active?.previous || document.activeElement;
    active?.unwatch();
    active?.shell.remove();
    const workbench=document.getElementById("workbench");
    const dialog=document.getElementById("dialog");
    if (dialog.open) dialog.close();
    workbench.hidden=true;
    const shell = make("main", "settings-shell settings-page");
    shell.setAttribute("aria-label","hegimi 设置");
    const back=button("",close,"settings-back");
    back.setAttribute("aria-label","返回聊天");
    back.append(icon("back"),make("span","","设置"));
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
    function goBack() {
      if (shell.hasAttribute("data-detail") && shell.hasAttribute("data-compact")) {
        shell.removeAttribute("data-detail");
        nav.querySelector('[aria-current=page]')?.focus();
      } else close();
    }
    const viewport=window.visualViewport;
    function fitSettings() {
      const width=Math.floor(Math.min(innerWidth,viewport?.width || innerWidth));
      const height=Math.floor(Math.min(innerHeight,viewport?.height || innerHeight));
      if (!width || !height) return;
      shell.style.width=width+"px";
      shell.style.height=height+"px";
      shell.toggleAttribute("data-compact",width<=545);
      shell.toggleAttribute("data-tight",width<=440 || height<=420);
    }
    window.addEventListener("resize",fitSettings);
    viewport?.addEventListener("resize",fitSettings);
    active={shell,previous,back:goBack,unwatch(){
      window.removeEventListener("resize",fitSettings);
      viewport?.removeEventListener("resize",fitSettings);
    }};
    function selectPage(item, provider) {
      shell.setAttribute("data-detail","");
      if (selectedId === item.id && !provider) return;
      selectedId = item.id;
      {
        for (const tab of tabs) {
          if (tab.item.id === item.id) tab.control.setAttribute("aria-current", "page");
          else tab.control.removeAttribute("aria-current");
        }
        const title = make("h3", "", item.title);
        title.id = "settings-page-title";
        const returnButton=button("",goBack,"settings-up");
        returnButton.setAttribute("aria-label","返回设置分类");
        returnButton.append(icon("back"));
        const heading=make("header","settings-heading");
        heading.append(returnButton,title);
        body.replaceChildren(heading);
        paintPage = pageContent(item.id, body, (name, id) =>
          selectPage(tabs.find(x => x.item.id === name).item, id), provider);
        paintPage(getState());
        body.scrollTop = 0;
        revealPage(body);
      }
    }
    for (const page of pages) {
      const category = make("div", "settings-category");
      category.setAttribute("aria-label",page.title);
      for (const item of page.items) {
        const control = button("", () => selectPage(item), "settings-nav-tab");
        const badge=make("span","settings-badge");
        badge.append(icon(item.icon));
        const text=make("span","settings-nav-copy");
        text.append(make("span","",item.title),make("small","",descriptions[item.id]));
        control.append(badge,text);
        control.setAttribute("aria-label",item.title);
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
    nav.append(back,searchBox, categories, empty);
    shell.append(nav, body);
    selectPage(tabs.find(({ item }) => item.id === initial)?.item || tabs[0].item, provider);
    if (initial==="general") shell.removeAttribute("data-detail");
    document.body.append(shell);
    fitSettings();
    revealPage(shell);
    (back.getClientRects().length ? back : body.querySelector(".settings-up"))?.focus({preventScroll:true});
  }

  return { open, close, get visible() { return !!active; }, update: (next, previous) => paintPage(next, previous) };
}
