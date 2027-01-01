import { copyText } from "./agent-clipboard.js";

const shapes = {
  share:"M12 15V3m-4 4 4-4 4 4M5 12v7a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-7",
  copy:"M5 7h9a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2Zm3 0V5a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2h-3",
  read:"M2 12Q12 -3 22 12Q12 27 2 12Zm13 0a3 3 0 1 1-6 0 3 3 0 0 1 6 0",
  fork:"M4 5h4q3 0 5 6l2 5q1 3 5 3m-4-4 4 4-4 4M4 19h4q3 0 5-6l2-5q1-3 5-3m-4-4 4 4-4 4",
  speaker:"M3 9h4l5-5v16l-5-5H3Zm13-1q4 4 0 8m3-11q7 7 0 14",
  thumb:"M6 10v11H3V10zm3 0 4-7q3 0 2 5l-.4 2h5q2 0 1 3l-2 7q-.3 1-2 1H9z",
  group:"M3 5h1m4 0h13M3 12h1m4 0h13M3 19h1m4 0h13",
  newWindow:"M14 3h7v7m0-7L11 13m-1-8H4v15h15v-6",
  patch:"M5 2h14a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2ZM9 9h6m-3-3v6m-3 4h6",
};
let popup;
function dismiss() {
  popup?.close();
  popup?.remove();
  popup = null;
}
export function symbol(name,icon) {
  if (!shapes[name]) return icon(name);
  const svg=document.createElementNS("http://www.w3.org/2000/svg","svg");
  svg.setAttribute("viewBox","0 0 24 24");
  svg.setAttribute("aria-hidden","true");
  const path=document.createElementNS(svg.namespaceURI,"path");
  path.setAttribute("d",shapes[name]);
  svg.append(path);
  return svg;
}
export function menuAt(ui,x,y,rows) {
  const {make,button,icon}=ui;
  dismiss();
  const menu=make("dialog","thread-pop");
  popup=menu;
  menu.setAttribute("aria-label","操作菜单");
  const keys = new Map();
  function paint(list) {
    keys.clear();
    menu.replaceChildren();
    for (const row of list) {
      if (!row) { menu.append(make("hr")); continue; }
      const [label,image,work,hint,off]=row;
      const b=button("",()=>{
        if(Array.isArray(work)) {
          paint([["返回","back",list],null,...work]);
          return;
        }
        dismiss();
        work();
      },"thread-option");
      b.disabled=!!off;
      if (image==="delete") b.classList.add("danger");
      b.append(symbol(image,icon),make("span","",label));
      if (label==="没有帮助")b.firstChild.classList.add("negative");
      if (Array.isArray(work)) b.append(icon("chevron"));
      else if(hint) { b.append(make("kbd","",hint)); keys.set(hint,b); }
      menu.append(b);
    }
    menu.scrollTop=0;
    if(menu.open) place();
  }
  function place() {
    menu.style.left=Math.max(6,Math.min(x,innerWidth-menu.offsetWidth-6))+"px";
    menu.style.top=Math.max(6,Math.min(y,innerHeight-menu.offsetHeight-6))+"px";
    menu.querySelector("button:not(:disabled)")?.focus({preventScroll:true});
  }
  menu.onkeydown=e=>{
    const key=e.key.toUpperCase();
    if(keys.has(key) && !e.ctrlKey && !e.altKey && !e.metaKey) {
      e.preventDefault();
      keys.get(key).click();
    }
    if(key==="ARROWDOWN"||key==="ARROWUP") {
      e.preventDefault();
      const buttons=[...menu.querySelectorAll("button:enabled")];
      buttons[(buttons.indexOf(document.activeElement)+(key==="ARROWDOWN"?1:-1)+buttons.length)%buttons.length]?.focus();
    }
    e.stopPropagation();
  };
  menu.onclick=e=>{if(e.target===menu) dismiss();};
  menu.onclose=()=>{menu.remove();if(popup===menu)popup=null;};
  paint(rows);
  document.body.append(menu);
  window.showAppWindow(menu);
  place();
}

function gesture(node,title,options,drop) {
  let press, ghost, destination, timer, frame;
  const clear=()=>{
    clearTimeout(timer);
    cancelAnimationFrame(frame);
    ghost?.remove();
    ghost=null;
    node.classList.remove("thread-held");
    destination?.classList.remove("thread-over");
    destination=null;
    press=null;
  };
  let skipClick=false;
  node.addEventListener("click",e=>{
    if(skipClick && e.detail) {e.preventDefault(); e.stopImmediatePropagation();}
    skipClick=false;
  },true);
  node.addEventListener("contextmenu",e=>{
    e.preventDefault();
    if(press || ghost || skipClick) return;
    clear();
    options(e.clientX,e.clientY);
  });
  function hover() {
    if(!press || !ghost) return;
    const {x,y}=press;
    const scroll=document.querySelector(".session-directory");
    const rect=scroll.getBoundingClientRect();
    if (y<rect.top+28) scroll.scrollTop-=9;
    else if(y>rect.bottom-28) scroll.scrollTop+=9;
    const next=document.elementFromPoint(x,y)?.closest("[data-drop-project],[data-drop-section]");
    if(next!==destination) {
      destination?.classList.remove("thread-over");
      destination=next;
      next?.classList.add("thread-over");
    }
    frame=requestAnimationFrame(hover);
  }
  function move(x,y) {
    if(!press) return;
    if(!ghost && Math.hypot(x-press.startX,y-press.startY)>7) {
      if(!press.held && !press.mouse) return clear();
      clearTimeout(timer);
      skipClick=true;
      ghost=document.createElement("div");
      ghost.className="thread-ghost";
      ghost.textContent=title;
      document.body.append(ghost);
      node.classList.add("thread-held");
      frame=requestAnimationFrame(hover);
    }
    press.x=x;
    press.y=y;
    if(ghost) ghost.style.transform="translate("+x+"px,"+y+"px) translate(-20%,-115%)";
  }
  node.addEventListener("pointerdown",e=>{
    if(e.button===2)skipClick=false;
    if(e.button!==0 || !e.isPrimary) return;
    clear();
    skipClick=false;
    if(node.hasPointerCapture(e.pointerId) || e.isTrusted)node.setPointerCapture(e.pointerId);
    press={startX:e.clientX,startY:e.clientY,x:e.clientX,y:e.clientY,mouse:e.pointerType==="mouse"};
    timer=setTimeout(()=>{
      press.held=true;
      skipClick=true;
      node.classList.add("thread-held");
    },410);
  });
  node.addEventListener("touchmove",e=>{
    if(press?.held || ghost) {
      if(e.cancelable) e.preventDefault();
      move(e.touches[0].clientX,e.touches[0].clientY);
    }
  },{passive:false});
  node.addEventListener("pointermove",e=>move(e.clientX,e.clientY));
  function finish(e) {
    if(!press) return;
    if(press.held) move(e.clientX,e.clientY);
    const held=press.held;
    const dragging=!!ghost;
    const hit=dragging && document.elementFromPoint(e.clientX,e.clientY)?.closest("[data-drop-project],[data-drop-section]");
    clear();
    if(dragging && hit) drop(hit.dataset);
    else if(held && !dragging) options(e.clientX,e.clientY);
  }
  node.addEventListener("pointerup",finish);
  node.addEventListener("touchend",e=>{
    if(press?.held && e.changedTouches.length) finish(e.changedTouches[0]);
  });
  node.addEventListener("touchcancel",clear);
  function releasePointer(e) {
    if(e.pointerType!=="touch" || !press?.held) clear();
  }
  node.addEventListener("pointercancel",releasePointer);
  node.addEventListener("lostpointercapture",releasePointer);
}

export function installOrganizer(ui) {
  const {make,button,icon,getState,send,notice,confirmAction,pinned,archive,expand}=ui;
  const key="hegimi.organization.v1";
  const read=()=>JSON.parse(localStorage.getItem(key)||'{"groups":[],"projects":{},"threads":{},"unread":{}}');
  let data=read();
  const redraw=()=>{
    document.getElementById("session-list").dataset.rendered="";
    ui.renderSessions();
  };
  const save=()=>{
    localStorage.setItem(key,JSON.stringify(data));
    redraw();
  };
  window.addEventListener("storage",e=>{if(e.key===key){data=read();redraw();}});
  function nameDialog(title,initial,apply) {
    const input=ui.inputField(initial);
    input.maxLength=80;
    const submit=()=>{if(input.value.trim()) {document.getElementById("dialog").close();apply(input.value.trim());}};
    ui.showDialog("thread-title",title,input,button("保存",submit,"small primary"));
    input.onkeydown=e=>{if(e.key==="Enter"&&!e.isComposing)submit();};
    input.focus();
    input.select();
  }
  function newGroup(done) {
    nameDialog("新建分区","",name=>{
      if(data.groups.some(g=>g.name===name)) return notice("分区名称已存在",true);
      const group={id:crypto.randomUUID(),name};
      data.groups.push(group);
      done?.(group.id);
      save();
    });
  }
  function assign(kind,id,group) {
    if(group) {data[kind][id]=group;expand("group-"+group,true);}
    else delete data[kind][id];
    save();
  }
  function options(kind,id) {
    const choices=data.groups.map(g=>[g.name,data[kind][id]===g.id?"check":"group",()=>assign(kind,id,g.id)]);
    if(data[kind][id]) choices.push(["移出分区","back",()=>assign(kind,id,"")]);
    choices.push(["新建分区","plus",()=>newGroup(group=>assign(kind,id,group))]);
    return choices;
  }
  function project(node,p,edit) {
    const open=(x,y)=>menuAt(ui,x,y,[["项目设置","settings",edit],["移至分区","group",options("projects",p.id)]]);
    gesture(node,p.name,open,hit=>{if(hit.dropSection!==undefined)assign("projects",p.id,hit.dropSection);});
    return open;
  }
  function groupMenu(g,x,y) {
    menuAt(ui,x,y,[
      ["重命名","edit",()=>nameDialog("重命名分区",g.name,name=>{g.name=name;save();})],
      ["移除分区","delete",()=>confirmAction("移除分区","项目和对话都会保留。",()=>{
        data.groups=data.groups.filter(item=>item!==g);
        for(const dest of [data.projects,data.threads]) for(const id in dest) if(dest[id]===g.id)delete dest[id];
        save();
      })],
    ]);
  }
  function row(node,entry) {
    const id=String(entry.id);
    const act=(operation,extra={})=>send("thread-action",{operation,id,...extra});
    const unavailable=entry.busy || entry.subagent;
    const move=projectId=>{
      if(unavailable)return notice("请先结束运行，子代理随主对话一起移动",true);
      delete data.threads[id];
      expand(projectId,true);
      const group=data.projects[projectId];
      if(group) expand("group-"+group,true);
      act("move",{projectId});
      save();
    };
    const open=(x,y)=>menuAt(ui,x,y,[
      [pinned.has(id)?"取消置顶":"置顶","pin",()=>{
        if(pinned.has(id))pinned.delete(id);else pinned.add(id);
        localStorage.setItem("hegimi.pinned",JSON.stringify([...pinned]));
        redraw();
      },"P"],
      ["重命名","edit",()=>nameDialog("重命名对话",entry.title,title=>send("rename-session",{id,title})),"R"],
      ["分享","share",()=>act("share")],
      ["复制","copy",[
        ["复制对话","copy",()=>act("copy")],
        ["复制标题","document",()=>copyText(document.body,entry.title,notice,"已复制标题")],
        ["复制对话 ID","detail",()=>copyText(document.body,id,notice,"已复制对话 ID")],
      ]],
      null,
      [data.unread[id]?"标记为已读":"标记为未读","read",()=>{
        if(data.unread[id])delete data.unread[id];else data.unread[id]=true;
        save();
      },"U"],
      ["移至项目","folder",getState().projects.map(p=>[p.name,p.id===entry.projectId?"check":"folder",()=>move(p.id)]),"",unavailable],
      ["移至分区","group",options("threads",id)],
      null,
      ["分叉","fork",()=>act("fork"),"",entry.busy],
      ["创建新对话（归档原对话）","compose",()=>{archive(id);act("new");},"",entry.busy],
      ["创建新聊天（保留原对话）","compose",()=>act("new")],
      null,
      ["在新窗口中打开","newWindow",()=>act("window"),"W"],
      null,
      ["归档","archive",()=>{archive(id);redraw();},"A"],
      ["删除","delete",()=>confirmAction("删除对话","删除「"+entry.title+"」及其记录？",()=>send("delete-session",{id})),"",entry.busy],
    ]);
    node.classList.toggle("thread-unread",!!data.unread[id]);
    node.addEventListener("click",()=>{if(data.unread[id]){delete data.unread[id];save();}});
    gesture(node,entry.title,open,hit=>{
      if(hit.dropProject)move(hit.dropProject);
      else if(hit.dropSection!==undefined)assign("threads",id,hit.dropSection);
    });
    return open;
  }
  return {project,row,groupMenu,newGroup,group:(kind,id)=>data[kind][id],groups:()=>data.groups};
}
