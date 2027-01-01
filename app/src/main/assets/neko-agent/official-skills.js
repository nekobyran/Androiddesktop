// Only emit text and fixed elements. Never load document links, images or HTML.
function renderInstructions(article, source, make) {
  function inline(parent, text) {
    const tokens = /\x60([^\x60\n]+)\x60|\*\*([^*\n]+)\*\*|__([^_\n]+)__|!?\[([^\]\n]+)\]\(([^)\n]+)\)|\*([^*\n]+)\*/g;
    let start = 0;
    for (const match of text.matchAll(tokens)) {
      parent.append(text.slice(start, match.index));
      const [, code, bold, emphasis, label, target, italic] = match;
      if (label) {
        const reference = make("span", "skill-reference", label);
        reference.title = target;
        parent.append(reference);
      } else {
        parent.append(make(code ? "code" : italic ? "em" : "strong", "", code || bold || emphasis || italic));
      }
      start = match.index + match[0].length;
    }
    parent.append(text.slice(start));
  }

  article.replaceChildren();
  let paragraph, fence, code;
  const lists = [];
  for (const line of source.split(/\r?\n/)) {
    if (fence) {
      if (line.trim().startsWith(fence)) fence = null;
      else code.append(line, "\n");
      continue;
    }
    const marker = line.match(/^\s*(\x60{3,}|~{3,})/);
    const heading = line.match(/^#{1,6}\s+(.+)/);
    const item = line.match(/^(\s*)(?:(\d+)[.)]|[-+*])\s+(.+)/);
    if (item) {
      paragraph = null;
      const depth = item[1].length;
      const type = item[2] ? "ol" : "ul";
      while (lists.length && lists.at(-1).depth > depth) lists.pop();
      if (lists.at(-1)?.depth === depth && lists.at(-1).type !== type) lists.pop();
      if (lists.at(-1)?.depth !== depth) {
        const node = make(type);
        if (item[2]) node.start = Number(item[2]);
        (lists.at(-1)?.node.lastElementChild || article).append(node);
        lists.push({depth, type, node});
      }
      const li = make("li");
      inline(li, item[3]);
      lists.at(-1).node.append(li);
      continue;
    }
    if (!line.trim()) {
      paragraph = null;
      continue;
    }
    lists.length = 0;
    if (marker) {
      fence = marker[1];
      const pre = make("pre");
      code = make("code");
      pre.append(code);
      article.append(pre);
      paragraph = null;
    } else if (heading || line.startsWith(">")) {
      const block = make(heading ? "h3" : "blockquote");
      inline(block, heading ? heading[1] : line.replace(/^>\s?/, ""));
      article.append(block);
      paragraph = null;
    } else {
      if (!paragraph) {
        paragraph = make("p");
        article.append(paragraph);
      } else paragraph.append("\n");
      inline(paragraph, line);
    }
  }
}

export function skillsPage(ui) {
  const {make,button,icon,send,getState,showDialog,showPlugins,showMcp,showPluginMarket,editSkill,confirmAction,fill} = ui;
  const panel=make("div","skill-center");
  const header=make("div","skill-line");
  const heading=make("div");
  if (!ui.body) heading.append(make("h2","","能力"));
  heading.append(make("p","muted","管理技能、插件、MCP 和工具"));
  const bar=make("div","skill-line skill-tabs");
  const search=make("input");
  search.type="search";
  const list=make("div","skill-list");
  const categories = {
    skills: ["技能","book","添加技能",()=>editSkill()],
    plugins: ["插件","plugin","管理插件",showPlugins],
    mcp: ["MCP","term","添加服务器",()=>ui.editMcp()],
    tools: ["工具","settings","权限规则",openPermissions]
  };
  let current = Object.hasOwn(categories,ui.initialTab) ? ui.initialTab : "skills";
  const queries = new Map();
  const tabs = new Map();
  for (const key of Object.keys(categories)) {
    const tab = button("",()=>select(key),"skill-tab");
    tabs.set(key,tab);
    bar.append(tab);
  }
  function select(key) {
    queries.set(current,search.value);
    current = key;
    const [name,,action,open] = categories[key];
    search.value = queries.get(key) || "";
    search.placeholder = "搜索"+name;
    search.setAttribute("aria-label",search.placeholder);
    for (const [id,tab] of tabs) {
      if (id === key) tab.setAttribute("aria-current","page");
      else tab.removeAttribute("aria-current");
    }
    header.replaceChildren(heading);
    if (key === "plugins") header.append(button("插件市场",()=>showPluginMarket(true)));
    if (key === "tools") header.append(button("工具库",ui.showTools));
    if (key === "mcp") header.append(button("管理服务器",showMcp));
    header.append(button(action,open,"small primary"));
    render();
  }
  function mark(name="plugin") {
    const circle=make("span","skill-mark");
    circle.append(icon(name));
    return circle;
  }
  function edit(skill) {
    editSkill(skill.official ? {
      title: skill.title+" 副本", description: skill.description, instructions: skill.instructions
    } : skill);
  }
  function toggle(item,kind="skill") {
    const control=button("",()=>{
      const enabled=control.getAttribute("aria-checked")!=="true";
      send("toggle-"+kind,{id:item.id,enabled});
    },"pref-switch");
    control.setAttribute("role","switch");
    control.setAttribute("aria-label",item.title || item.name);
    control.setAttribute("aria-checked",String(item.enabled));
    control.dataset[kind+"Id"]=item.id;
    return control;
  }
  function openPermissions() {
    if (!ui.body) document.getElementById("dialog").close();
    ui.openSettings("permissions");
  }
  function insert(text) {
    document.getElementById("dialog").close();
    ui.backToChat();
    fill(text);
    document.getElementById("input").focus();
  }
  function details(skill) {
    const dialog=make("dialog","skill-details");
    const tools=make("div","skill-line");
    const close=button("",()=>dialog.close(),"icon-button");
    close.setAttribute("aria-label","关闭");
    close.append(icon("close"));
    tools.append(mark(),toggle(skill));
    const options = make("details","skill-options");
    const more = make("summary","icon-button");
    more.setAttribute("aria-label","更多操作");
    more.append(icon("more"));
    const menu = make("div");
    menu.append(button(skill.official?"编辑副本":"编辑",()=>{
      dialog.close();
      edit(skill);
    }));
    const view = button("查看原文",()=>{
      options.open = false;
      const raw = instructions.classList.toggle("skill-source");
      if (raw) instructions.textContent = skill.instructions;
      else renderInstructions(instructions,skill.instructions,make);
      instructions.scrollTop = 0;
      view.textContent = raw ? "查看排版" : "查看原文";
    });
    menu.append(view);
    options.append(more,menu);
    dialog.addEventListener("click",event=>{
      if (!options.contains(event.target)) options.open = false;
    });
    tools.append(options);
    tools.append(close);
    const footer=make("div","skill-line");
    if (!skill.official) footer.append(button("卸载",()=>{
      dialog.close();
      confirmAction("卸载技能","确认卸载「"+skill.title+"」？",()=>send("delete-skill",{id:skill.id}));
    },"small danger"));
    const use=button("立即试用",()=>{
      dialog.close();
      insert("请使用「"+skill.title+"」技能（"+skill.id+"），");
    },"small primary");
    use.prepend(icon("compose"));
    use.dataset.trySkill=skill.id;
    use.disabled=!skill.enabled;
    footer.append(use);
    const instructions=make("article","skill-instructions");
    instructions.tabIndex = 0;
    renderInstructions(instructions,skill.instructions,make);
    const title = make("h2");
    title.append(make("strong","",skill.title)," Skill");
    dialog.setAttribute("aria-label",skill.title);
    dialog.append(tools,title,make("p","",skill.description),instructions,footer);
    dialog.onclose=()=>dialog.remove();
    document.body.append(dialog);
    window.showAppWindow(dialog);
  }
  function rows(state) {
    switch (current) {
      case "skills":
        return state.skills.map(item=>[item,item.title,item.description,item.official?"内置":"个人"]);
      case "plugins":
        return state.plugins.map(item=>[item,item.name,item.description || item.version,item.official?"内置":"个人"]);
      case "mcp":
        return state.mcp.map(item=>[item,item.id,item.url,item.status]);
      case "tools":
        return state.tools.map(item=>{
          const tool = item.function;
          let reason = item.available ? "" : item.unavailable || "不可用";
          if (item.available && tool.name==="view_images" && !(state.config.connected && state.config.imageInput)) {
            reason = state.config.connected ? "图片输入已关闭" : "尚未连接模型";
          }
          return [item,tool.name,tool.description,reason || "可用",!reason];
        });
    }
  }
  function editButton(label,open) {
    const control = button("",open,"icon-button");
    control.append(icon("edit"));
    control.title=label;
    control.setAttribute("aria-label",label);
    return control;
  }
  function toolInfo(tool,status,available) {
    const dialog=make("dialog","skill-details");
    const top=make("div","skill-line");
    top.append(make("strong","",tool.name),button("关闭",()=>dialog.close()));
    const content=make("article","skill-instructions");
    content.append(make("p","",tool.description),make("p","muted",status));
    if (tool.parameters) content.append(make("pre","",JSON.stringify(tool.parameters,null,2)));
    const footer=make("div","skill-line");
    footer.append(button("权限规则",()=>{
      dialog.close();
      openPermissions();
    }));
    if (available) footer.append(button("放入输入框",()=>{
      dialog.close();
      insert("/tool "+tool.name+" {}");
    },"small primary"));
    dialog.setAttribute("aria-label",tool.name);
    dialog.append(top,content,footer);
    dialog.onclose=()=>dialog.remove();
    document.body.append(dialog);
    window.showAppWindow(dialog);
  }
  let previous;
  function render() {
    const state=getState();
    for (const [key,tab] of tabs) {
      tab.textContent=categories[key][0]+" "+state[key].length;
    }
    const term=search.value.trim().toLowerCase();
    const items=rows(state);
    const signature=JSON.stringify([current,term,items.map(([item,title,desc,status])=>
      [item.id,title,desc,status,item.version,item.hasToken,item.available])]);
    if (signature!==previous) {
      previous=signature;
      list.replaceChildren();
      for (const [item,title,desc,status,available] of items) {
        if (![title,item.id,desc,status,item.group,item.version].join(" ").toLowerCase().includes(term)) continue;
        const line=make("div","skill-line skill-item");
        const category=current;
        const open=()=>{
          if (category==="skills") details(getState().skills.find(s=>s.id===item.id));
          if (category==="plugins") ui.showPlugin(getState().plugins.find(p=>p.id===item.id));
          if (category==="mcp") ui.editMcp(item);
          if (category==="tools") toolInfo(getState().tools.find(t=>t.function.name===title).function,status,available);
        };
        const entry=button("",open,"skill-entry");
        const copy=make("span");
        const hint=category==="tools" || category==="mcp" ? [status,desc].filter(Boolean).join(" · ") : desc;
        copy.append(make("strong","",title),make("small","",hint));
        entry.append(mark(categories[category][1]),copy);
        entry.title=hint || title;
        line.append(entry);
        if (category==="skills") {
          line.append(make("span","muted",status),editButton((item.official?"编辑副本":"编辑")+" "+title,
            ()=>edit(getState().skills.find(s=>s.id===item.id))),toggle(item));
        } else if (category==="plugins") {
          line.append(make("span","muted",status),toggle(item,"plugin"));
        } else if (category==="mcp") {
          line.append(editButton("配置 "+title,open),
            button("检查",()=>send("check-mcp",{id:item.id})),
            button("删除",()=>confirmAction("删除服务器","确认删除「"+title+"」？",
              ()=>send("remove-mcp",{id:item.id})),"small danger"));
        } else if (available) {
          line.append(button("放入输入框",()=>insert("/tool "+title+" {}")));
        } else {
          line.append(button("详情",open));
        }
        list.append(line);
      }
      if (!list.children.length) list.append(make("p","muted",(term?"没有匹配的":"暂无")+categories[current][0]));
    }
    if (current!=="skills" && current!=="plugins") return;
    const indexed=new Map(state[current].map(item=>[item.id,item]));
    const controls=panel.querySelectorAll(".pref-switch");
    const detailControls=document.querySelectorAll(".skill-details [data-skill-id],.skill-details [data-try-skill]");
    for (const control of [...controls,...(current==="skills" ? detailControls : [])]) {
      const {skillId,trySkill,pluginId}=control.dataset;
      const item=indexed.get(pluginId || skillId || trySkill);
      if (!item) continue;
      if (trySkill) control.disabled=!item.enabled;
      else control.setAttribute("aria-checked",String(item.enabled));
    }
  }
  const field=make("label","skill-search");
  field.append(icon("search"),search);
  bar.append(field);
  search.oninput=render;
  panel.append(header,bar,list);
  if (ui.body) ui.body.append(panel);
  else showDialog("skills","能力",panel);
  select(current);
  return render;
}
