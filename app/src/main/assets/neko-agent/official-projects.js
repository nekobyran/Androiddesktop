import { installOrganizer, symbol } from "./official-thread-actions.js";

export function installProjects(ui) {
  const { $, button, icon, make, send, getState, confirmAction, renderSessions }=ui;
  const directory = $("session-list");
  const collapsed = new Set(JSON.parse(localStorage.getItem("hegimi.project.closed") || "[]"));
  let ticket = 0, receive;
  const dispatch = (operation, data={}) => send("project",{operation,...data});
  function action(label, image, fn) {
    const b = button("",fn,"project-action");
    b.title = label;
    b.setAttribute("aria-label",label);
    b.append(symbol(image,icon));
    return b;
  }
  function expand(id, yes) {
    if (yes) collapsed.delete(id); else collapsed.add(id);
    localStorage.setItem("hegimi.project.closed",JSON.stringify([...collapsed]));
  }
  function disclosure(id, title, image, body, search) {
    const b = button("",()=>set(b.getAttribute("aria-expanded")!=="true",true),"project-label");
    b.append(icon(image),make("span","",title));
    const inner=make("div","project-contents");
    inner.append(...body.childNodes);
    body.append(inner);
    body.classList.add("project-fold");
    function set(open,save=false) {
      b.setAttribute("aria-expanded",String(open));
      body.classList.toggle("expanded",open);
      body.inert=!open;
      if (image==="folder") b.classList.toggle("folder-open",open);
      else b.firstChild.style.transform = open ? "rotate(90deg)" : "";
      if (save) expand(id,open);
    }
    set(search || !collapsed.has(id));
    return b;
  }
  function edit(project, attach) {
    const modal = make("section","project-dialog");
    const previous = document.activeElement;
    const close = () => {
      receive = null;
      modal.remove();
      {
        directory.hidden = false;
        previous?.focus({preventScroll:true});
      }
    };
    const name = make("input");
    name.placeholder = "输入项目名称";
    name.maxLength = 80;
    name.value = project?.name || "";
    name.setAttribute("aria-label","项目名称");
    const paths = new Set(project?.folders || []);
    const stack = [];
    const area = make("div","project-folders");
    const header = make("div","project-heading");
    const title = attach ? "文件和文件夹" : project ? "项目设置" : "创建项目";
    header.append(make("h2","",title),action("返回",attach?"close":"back",close));
    const save = button(attach ? "添加到对话" : project ? "保存" : title,()=>{
      if (attach) {
        if (!paths.size) return;
        attach([...paths]);
        close();
        return;
      }
      if (!name.value.trim()) return name.focus();
      dispatch("save",{id:project?.id || "",name:name.value.trim(),folders:[...paths]});
    },"small primary");
    function row(text, handler) {
      const b = button("",handler,"project-folder-row");
      b.append(icon("folder"),make("span","",text));
      return b;
    }
    function home() {
      ++ticket;
      stack.length = 0;
      area.replaceChildren();
      for (const path of paths) {
        const line = make("div","project-heading");
        line.append(make("span","",path),action("移除文件夹","close",()=>{paths.delete(path);home();}));
        area.append(line);
      }
      area.append(make("span","muted","在此手机上添加文件夹"),button("＋ 添加",()=>browse("")));
    }
    function browse(path) {
      area.replaceChildren(make("span","muted","正在读取文件夹…"),button("返回",home));
      dispatch("folders",{path,ticket:++ticket,files:!!attach});
    }
    receive = event=>{
      if (event.event==="project-saved") {
        expand("root",true);
        expand(event.id,true);
        close();
        return;
      }
      if (event.ticket!==ticket) return;
      if (event.error) {
        area.replaceChildren(make("span","",event.error),button("返回",()=>stack.length ? browse(stack.pop()) : home()));
        return;
      }
      const bar = make("div","project-heading");
      bar.append(action("返回","back",()=>stack.length ? browse(stack.pop()) : home()),
        make("span","",event.path || "选择位置"));
      if(event.path && event.selectable !== false)bar.append(button("选用此文件夹",()=>{paths.add(event.path);home();}));
      area.replaceChildren(bar);
      for (const child of event.children) {
        if (child.ideProject) area.append(button("授权 IDE 工程 · " + child.name,()=>{paths.add(child.path);home();},"project-folder-row"));
        else if (child.directory) area.append(row(child.name,()=>{stack.push(event.path);browse(child.path);}));
        else area.append(button(child.name,()=>{paths.add(child.path);home();},"project-folder-row"));
      }
      area.scrollTop=0;
    };
    home();
    const field=make("label","project-name");
    field.append(icon("folder"),name);
    modal.append(header);
    if (!attach) modal.append(make("label","","项目名称"),field,make("label","","源文件夹"));
    modal.append(area,save);
    {
      if(attach && $("sidebar").hidden)ui.showSidebar();
      directory.hidden=true;
      directory.before(modal);
      modal.addEventListener("keydown",event=>{
        if (event.key==="Escape") {
          event.stopPropagation();
          close();
        }
      });
    }
    if(attach)browse("");else name.focus();
  }
  const pinned=new Set(JSON.parse(localStorage.getItem("hegimi.pinned")||"[]"));
  const archived=new Set(JSON.parse(localStorage.getItem("hegimi.archived")||"[]"));
  const archivedAt = new Map(JSON.parse(localStorage.getItem("hegimi.archivedAt") || "[]"));
  const deleting = new Set();
  function setArchived(id, value) {
    if (value) {
      archived.add(id);
      archivedAt.set(id, Date.now());
    } else {
      archived.delete(id);
      archivedAt.delete(id);
    }
    localStorage.setItem("hegimi.archived", JSON.stringify([...archived]));
    localStorage.setItem("hegimi.archivedAt", JSON.stringify([...archivedAt]));
  }

  function clearDeleted(sessions) {
    for (const id of deleting) {
      if (sessions.some(item => String(item.id) === id)) continue;
      deleting.delete(id);
      setArchived(id, false);
      if (pinned.delete(id)) localStorage.setItem("hegimi.pinned", JSON.stringify([...pinned]));
    }
  }

  function archivePage(body) {
    const page = make("div", "archive-page");
    const filters = make("div", "archive-filters");
    const search = make("input");
    search.type = "search";
    search.placeholder = "搜索聊天标题";
    search.setAttribute("aria-label", search.placeholder);
    const type = make("select", "settings-select");
    type.setAttribute("aria-label", "聊天类型");
    type.append(new Option("全部类型", ""), new Option("主代理", "primary"), new Option("子代理", "subagent"));
    const project = make("select", "settings-select");
    project.setAttribute("aria-label", "筛选项目");
    filters.append(search, type, project);
    const list = make("div", "archive-list");
    page.append(make("p", "muted", "归档的聊天不会显示在侧边栏。取消归档后，聊天会回到原项目。"), filters, list);
    body.append(page);
    let groups;
    let previous;
    function paint() {
      const query = search.value.trim().toLocaleLowerCase();
      list.replaceChildren();
      for (const [key, group] of groups) {
        if (project.value && project.value !== key) continue;
        const matches = group.items.filter(item =>
          (!type.value || type.value === (item.subagent ? "subagent" : "primary")) &&
          item.title.toLocaleLowerCase().includes(query));
        if (!matches.length) continue;
        const section = make("section", "settings-group");
        const title = make("h4", "", group.name);
        title.append(make("span", "archive-count", String(matches.length)));
        section.append(title);
        for (const item of matches) {
          const id = String(item.id);
          const row = make("div", "settings-row");
          const label = make("div", "settings-row-label");
          const at = archivedAt.get(id);
          const time = at ? "归档于 " + new Date(at).toLocaleString("zh-CN") : "归档时间未知";
          label.append(make("strong", "", item.title), make("p", "muted", (item.subagent ? "子代理" : "主代理") + " · " + time));
          const restore = button("取消归档", () => {
            setArchived(id, false);
            expand("root", true);
            expand(key, true);
            delete directory.dataset.rendered;
            renderSessions();
            update(getState());
          });
          const remove = button("删除", () => confirmAction("删除会话", "删除「" + item.title + "」及其记录？此操作无法撤销。", () => {
            deleting.add(id);
            send("delete-session", { id });
          }), "small danger");
          row.append(label, restore, remove);
          section.append(row);
        }
        list.append(section);
      }
      if (!list.childElementCount) list.append(make("p", "muted", groups.size ? "没有匹配的聊天" : "暂无已归档的聊天"));
    }
    function update(next) {
      clearDeleted(next.sessions);
      const entries = next.sessions.filter(item => archived.has(String(item.id)));
      const signature = JSON.stringify([next.projects, entries.map(item => [item.id, item.projectId, item.title, item.subagent])]);
      if (signature === previous) return;
      previous = signature;
      const names = new Map(next.projects.map(p => [String(p.id), p.name]));
      groups = new Map();
      entries.sort((a, b) => (archivedAt.get(String(b.id)) || 0) - (archivedAt.get(String(a.id)) || 0));
      for (const item of entries) {
        const key = String(item.projectId || "default");
        if (!groups.has(key)) groups.set(key, { name: names.get(key) || "未关联项目", items: [] });
        groups.get(key).items.push(item);
      }
      const selected = project.value;
      project.replaceChildren(new Option("全部项目", ""));
      for (const [key, group] of groups) project.append(new Option(group.name, key));
      if (groups.has(selected)) project.value = selected;
      paint();
    }
    search.oninput = type.onchange = project.onchange = paint;
    return update;
  }

  const organizer=installOrganizer({...ui,pinned,archive:id=>setArchived(id,true),expand});
  window.addEventListener("storage",e=>{
    const target=e.key==="hegimi.pinned"?pinned:e.key==="hegimi.archived"?archived:null;
    if(!target)return;
    target.clear();
    for(const id of JSON.parse(e.newValue||"[]"))target.add(id);
    directory.dataset.rendered="";
    renderSessions();
  });
  let sorted = localStorage.getItem("hegimi.project.sort")==="name";
  function render(entries, rows, search) {
    clearDeleted(getState().sessions);
    const projects = [...getState().projects];
    if (sorted) projects.sort((a,b)=>a.name.localeCompare(b.name,"zh-CN"));
    const body=make("div","project-groups");
    const top=make("div","project-line project-root");
    const sort=action(sorted?"按创建顺序":"按名称排序","detail",()=>{
      sorted=!sorted;
      localStorage.setItem("hegimi.project.sort",sorted?"name":"created");
      render(entries,rows,search);
    });


    function entryRow(entry,index) {
      const item=make("div","session-item");
      const controls=make("div","session-actions");
      const open=organizer.row(rows[index],entry);
      const more=action("对话菜单","more",e=>{
        const rect=e.currentTarget.getBoundingClientRect();
        open(rect.left,rect.bottom);
      });
      if(pinned.has(String(entry.id)))controls.append(icon("pin"));
      controls.append(more);
      item.append(rows[index],controls);
      return item;
    }
    const sessions=entries.map((entry,i)=>({entry,i})).filter(({entry})=>!archived.has(String(entry.id))).sort((a,b)=>
      Number(pinned.has(String(b.entry.id)))-Number(pinned.has(String(a.entry.id))));
    function buildProject(p,container) {
      const list=make("div","project-sessions");
      list.dataset.dropProject=p.id;
      for(const {entry,i} of sessions) {
        if((entry.projectId||"default")!==p.id || organizer.group("threads",entry.id)) continue;
        list.append(entryRow(entry,i));
      }
      if(search && !list.childElementCount)return;
      const line=make("div","project-line");
      line.dataset.dropProject=p.id;
      const label=disclosure(p.id,p.name,"folder",list,search);
      const open=organizer.project(label,p,()=>edit(p));
      line.append(label,action("项目设置与分区","more",e=>{
        const rect=e.currentTarget.getBoundingClientRect();
        open(rect.left,rect.bottom);
      }),action("在此项目中新聊天","plus",()=>{
        expand(p.id,true);
        dispatch("start",{id:p.id});
      }));
      container.append(line,list);
    }
    for (const group of organizer.groups()) {
      const block=make("section","project-section");
      const section=make("div","section-threads");
      const line=make("div","project-line section-header");
      line.dataset.dropSection=group.id;
      section.dataset.dropSection=group.id;
      for (const p of projects) if(organizer.group("projects",p.id)===group.id)buildProject(p,section);
      for (const {entry,i} of sessions) if(organizer.group("threads",entry.id)===group.id)section.append(entryRow(entry,i));
      if(search && !section.childElementCount)continue;
      line.append(disclosure("group-"+group.id,group.name,"chevron",section,search),
        action("分区设置","more",e=>{
          const rect=e.currentTarget.getBoundingClientRect();
          organizer.groupMenu(group,rect.left,rect.bottom);
        }));
      block.append(line,section);
      body.append(block);
    }
    for (const p of projects) if(!organizer.group("projects",p.id))buildProject(p,body);
    if (search && !body.childElementCount) body.append(make("div","session-empty","没有匹配的会话"));
    top.dataset.dropSection="";
    top.append(disclosure("root","项目","chevron",body,search),sort,
      action("新建分区","group",()=>organizer.newGroup()),action("创建项目","plus",()=>edit()));
    directory.replaceChildren(top,body);
  }
  function reveal(id) {
    expand("root",true);
    const section=organizer.group("projects",id);
    if(section)expand("group-"+section,true);
    expand(id,true);
  }
  return {render, reveal, archivePage, pick:attach=>edit(null,attach), receive:event=>receive?.(event)};
}
