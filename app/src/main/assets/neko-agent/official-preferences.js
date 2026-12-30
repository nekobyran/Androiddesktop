import { permissionPage, modeOptions } from "./official-permissions.js";

const id = "official-preferences";
const key = "hegimi.plugin." + id;
const shortcuts = [
  ["palette","快捷操作","Ctrl+K"], ["models","切换模型","Ctrl+M"], ["effort","思考档位","Ctrl+Shift+E"],
  ["goals","目标与计划","Ctrl+Shift+P"], ["settings","打开设置","Ctrl+,"],
  ["new","新聊天","Ctrl+Alt+N"], ["tools","工具列表","Ctrl+Shift+T"],
  ["skills","技能库","Ctrl+Shift+S"], ["windows","窗口状态","Ctrl+Shift+W"],
  ["history","上下文精简","Ctrl+Alt+C"],
];
const initial = {
  theme:"dark", tint:"system", size:"14", width:"normal", code:"mono", spacing:"normal",
  motion:"system", enter:"enter", suggestions:"on", details:"closed", follow:"on", completion:"off",
  keys:Object.fromEntries(shortcuts.map(([k,,v]) => [k,v])),
};
let stored;
let live = initial;
let enabled = false;
const on = (state, name) => state?.plugins?.some(p => p.official && p.enabled && p.id === name);
const read = () => {
  if (!stored) {
    const saved = JSON.parse(localStorage.getItem(key) || "{}");
    stored = { ...initial, ...saved, keys: { ...initial.keys, ...saved.keys } };
  }
  return stored;
};
const paint = () => {
  live = enabled ? read() : initial;
  const root = document.documentElement;
  for (const k of ["theme","tint","width","code","spacing","motion","size"]) {
    if (enabled) root.dataset["pref"+k[0].toUpperCase()+k.slice(1)] =
      k === "theme" && live.theme === "system" ? (matchMedia("(prefers-color-scheme: light)").matches ? "light" : "dark") : live[k];
    else delete root.dataset["pref"+k[0].toUpperCase()+k.slice(1)];
  }
};
const save = patch => {
  const next = { ...read(), ...patch };
  localStorage.setItem(key, JSON.stringify(next));
  stored = next;
  paint();
};
const toggle = [["on","开启"],["off","关闭"]];
const names = {
  general: [
    ["enter","发送方式","中文输入法确认候选时不发送。",[["enter","Enter 发送"],["mod","Ctrl / ⌘ + Enter"],["button","仅按钮发送"]]],
    ["suggestions","输入建议","输入 / 查看操作，输入 @ 选择技能。",toggle],
    ["details","工具输出","新出现的工具记录如何展开。",[["closed","折叠"],["errors","仅异常"],["open","展开"]]],
    ["follow","跟随新消息","滚动到历史消息时暂停跟随。",toggle],
    ["completion","完成提示","当前会话结束时在应用内提示。",toggle],
  ],
  appearance: [
    ["theme","主题","跟随系统时按设备色彩模式切换。",[["system","跟随系统"],["light","浅色"],["dark","深色"]]],
    ["tint","强调色","保留现有插件配色，或指定强调色。",[["system","默认"],["teal","青绿"],["blue","蓝色"],["amber","琥珀"]]],
    ["size","消息字号","作用于对话正文。",["13","14","16","18","20"].map(x=>[x,x+" px"])],
    ["width","阅读宽度","窄窗口自动适应可用空间。",[["narrow","紧凑"],["normal","标准"],["wide","宽屏"]]],
    ["spacing","消息间距","调整对话内容的密度。",[["compact","紧凑"],["normal","标准"],["airy","宽松"]]],
    ["code","代码字体","用于代码块与工具输出。",[["mono","等宽"],["body","正文字体"]]],
    ["motion","动效","减少列表、面板和弹窗动画。",[["system","默认"],["reduce","减少动效"]]],
  ],
};
export const preferencePages = [
  {id:"general", title:"常规", icon:"settings", terms:"发送 Enter 补全 输入 提示 通知 跟随 工具 输出 general send suggestions notification"},
  {id:"appearance", title:"外观", icon:"image", terms:"字号 主题 颜色 浅色 深色 代码 动效 宽度 字体 appearance color theme font motion"},
  {id:"keys", title:"快捷键", icon:"term", terms:"键盘 改键 Ctrl 快捷操作 keyboard shortcuts keybinds"},
  {id:"permissions", title:"工具权限", icon:"check", terms:"工具 计划 执行 只读 询问 拒绝 规则 tools permissions plan allow ask deny"},
  {id:"history", title:"上下文精简", icon:"history", terms:"压缩 记录 自动 保留 history context compaction"},
  {id:"desktop", title:"Androiddesktop", icon:"side", terms:"窗口 授权 状态 ADB Shizuku 技能 设备 权限 Root CORE window status skills"},
];
function combination(e) {
  if (["Shift","Alt","Control","Meta"].includes(e.key) || e.isComposing || !e.key) return "";
  return [e.ctrlKey || e.metaKey ? "Ctrl" : "",e.altKey ? "Alt" : "",e.shiftKey ? "Shift" : "",
    e.key.length === 1 ? e.key.toUpperCase() : e.key].filter(Boolean).join("+");
}

export function preferencePage(page, ui) {
  const { body, group, row, getState, actions, make, button, notice, select, send } = ui;
  if (page === "permissions") return permissionPage(ui);
  if (page === "desktop") {
    const state = getState();
    const active = state.skills.find(s=>s.id==="androiddesktop");
    body.append(group("桌面能力",
      row("窗口授权与状态","查看桌面会话、锁屏、CORE 服务、ADB 与 Shizuku，以及每个窗口的焦点和尺寸。",button("检查窗口",actions.windows,"small primary")),
      row("Androiddesktop 技能",active?.description || "内置技能不可用",button("管理技能",actions.skills)),
      row("执行范围","工具权限不会代替 Android 系统授权。检查状态不发起配对或提权。",button("工具列表",actions.tools))));
    return () => {};
  }
  if (page === "history") {
    const auto = select("自动精简",toggle);
    const keep = select("完整保留轮数",[1,2,3,4,5,6,8,10,12,16,20].map(x=>[String(x),x+" 轮"]));
    const mode = select("本会话精简方式",[["default","跟随全局"],["compact","始终精简"],["full","不精简"]]);
    const info = make("p","pref-muted");
    const update = patch => send("history-options",{sessionId:getState().sessionId,...patch});
    auto.onchange = () => update({auto:auto.value==="on"});
    keep.onchange = () => update({keep:Number(keep.value)});
    mode.onchange = () => update({mode:mode.value});
    body.append(group("本地历史处理", info, row("自动精简","历史文本估算达到可用预算的 80% 时，缩短较早的长消息。",auto),
      row("完整保留轮数","最近这些轮次不参与精简。模型的上下文与历史上限仍有效。",keep),
      row("当前会话","仅影响后续请求，不删除原消息。",mode)),
      make("p","pref-muted","仅保留较早长消息的开头和结尾，可能遗漏中间细节。不额外调用模型。"));
    return state => {
      const c = state.historySettings;
      auto.disabled = keep.disabled = mode.disabled = !c || state.busy;
      if (!c) {info.textContent="上下文精简插件已停用。";return;}
      auto.value=c.auto?"on":"off"; keep.value=String(c.keep); mode.value=c.mode;
      info.textContent = c.changed ? "上次请求精简了 "+c.changed+" 条历史消息" : "当前没有已精简的消息";
    };
  }
  if (!on(getState(),id)) {
    body.append(row("对话偏好插件已停用","原有设置仍保留。",button("插件管理",actions.plugins)));
    return () => {};
  }
  if (page === "keys") {
    const pane = group("点击组合键后按下新键");
    function draw() {
      pane.replaceChildren(make("h4","","自定义快捷键"));
      for (const [action,title] of shortcuts) {
        const edit=button(read().keys[action] || "未绑定",()=>{edit.textContent="等待按键…";edit.dataset.edit="1";},"small key-binding");
        edit.onblur=()=>{edit.textContent=read().keys[action]||"未绑定";delete edit.dataset.edit;};
        edit.onkeydown=e=>{
          if (!edit.dataset.edit) return;
          e.stopPropagation(); e.preventDefault();
          if (e.key==="Escape") return edit.blur();
          const key=e.key==="Backspace"?"":combination(e);
          if (key && !e.ctrlKey && !e.metaKey && !e.altKey) return notice("请同时使用 Ctrl、⌘ 或 Alt。",true);
          if (key && (key === "Ctrl+B" || shortcuts.some(([other])=>other!==action && read().keys[other]===key)))
            return notice("该快捷键已被占用。",true);
          if (!key && e.key!=="Backspace") return;
          save({keys:{...read().keys,[action]:key}});
          edit.blur();
        };
        pane.append(row(title,"",edit));
      }
      pane.append(row("恢复默认","Esc 取消，退格键清空。Ctrl+B 用于侧栏。",button("重置快捷键",()=>{save({keys:initial.keys});draw();})));
    }
    draw(); body.append(pane);
    return () => {};
  }
  const pane = group(page==="appearance"?"阅读与显示":"输入与反馈");
  const inputs = new Map();
  for (const [name,title,description,choices] of names[page]) {
    const control=select(title,choices);
    control.value=read()[name];
    control.onchange=()=>save({[name]:control.value});
    inputs.set(name,control);
    pane.append(row(title,description,control));
  }
  pane.append(row("本页偏好","更改会自动保存在此设备。",button("恢复默认",()=>{
    const values={};
    for (const [key,control] of inputs) control.value=values[key]=initial[key];
    save(values);
  })));
  body.append(pane);
  return () => {};
}

export function installPreferences({getState, make, button, send, open, choices, notice, input}) {
  matchMedia("(prefers-color-scheme: light)").addEventListener("change",()=>{if (live.theme==="system") paint();});
  const menu=make("div","pref-suggestions");
  menu.hidden=true;
  menu.setAttribute("role","listbox");
  menu.setAttribute("aria-label","输入建议");
  menu.id = "composer-suggestions";
  input.setAttribute("aria-controls", menu.id);
  input.setAttribute("aria-autocomplete", "list");
  input.before(menu);
  const hide=()=>{menu.hidden=true;menu.replaceChildren();input.removeAttribute("aria-activedescendant");};
  let index=0;
  function highlight(next) {
    index=(next+menu.children.length)%menu.children.length;
    [...menu.children].forEach((node,i)=>node.setAttribute("aria-selected",String(i===index)));
    const active=menu.children[index];
    if (active) {input.setAttribute("aria-activedescendant",active.id); active.scrollIntoView({block:"nearest"});}
  }
  function suggest() {
    hide();
    const state=getState();
    if (!enabled || !state || live.suggestions==="off" || state.busy || document.activeElement!==input) return;
    const match = input.value.match(/^([/@])([^\s]*)$/);
    if (!match) return;
    const skills=match[1]==="@";
    const items = skills ? state.skills.map(skill => ({
      name: skill.id, label: skill.title, terms: skill.description,
      run() { send("select-skill", {id: skill.id}); input.focus(); },
    })) : choices().filter(item => item.shortcut);
    const query = match[2].toLowerCase();
    const matches = items.filter(item => [item.name, item.label, item.terms].join(" ").toLowerCase().includes(query));
    const rank = item => item.name === query ? 0 : item.name.startsWith(query) ? 1 : 2;
    matches.sort((a, b) => rank(a) - rank(b));
    for (const item of matches) {
      const node=button("",()=>{
        hide();
        input.value="";
        input.dispatchEvent(new Event("input",{bubbles:true}));
        item.run();
      },"pref-suggestion");
      node.id="suggest-"+menu.children.length;
      node.setAttribute("role","option");
      node.onmousedown=e=>e.preventDefault();
      node.append(make("strong","",skills ? "@"+item.label : "/"+item.name),make("small","",skills?item.terms:item.label));
      menu.append(node);
    }
    menu.hidden=!menu.childElementCount;
    if (!menu.hidden) highlight(0);
  }
  input.addEventListener("input",suggest);
  input.addEventListener("compositionend",suggest);
  document.addEventListener("pointerdown",e=>{if(!menu.contains(e.target) && e.target!==input) hide();});
  input.addEventListener("keydown",e=>{
    if (e.isComposing || e.keyCode===229 || menu.hidden || e.ctrlKey || e.metaKey || e.altKey) return;
    if (!["Escape","ArrowDown","ArrowUp","Enter","Tab"].includes(e.key) || e.shiftKey) return;
    e.preventDefault();e.stopImmediatePropagation();
    if (e.key==="Escape") hide();
    else if (e.key==="ArrowDown"||e.key==="ArrowUp") highlight(index+(e.key==="ArrowDown"?1:-1));
    else menu.children[index]?.click();
  },true);
  document.addEventListener("keydown",e=>{
    if (!enabled || e.isComposing || e.repeat || document.querySelector("dialog[open]")) return;
    const combo=combination(e);
    const key=combo && shortcuts.find(([key])=>live.keys[key]===combo)?.[0];
    if (!key) return;
    e.preventDefault();e.stopImmediatePropagation();hide();open(key);
  },true);
  return {
    update(state,prev) {
      const next=on(state,id);
      if (next!==enabled || !prev) {enabled=next;paint();}
      if (!enabled || state.busy || prev?.sessionId!==state.sessionId) hide();
      if (enabled && live.completion==="on" && prev?.busy && !state.busy && prev.sessionId===state.sessionId)
        notice("本轮已结束");
    },
    enter(e) {return live.enter==="enter"?!e.shiftKey:live.enter==="mod"&&(e.ctrlKey||e.metaKey);},
    enabled:()=>enabled,
    follow:()=>live.follow==="on",
    expand:issue=>live.details==="open" || (issue && live.details==="errors"),
  };
}
