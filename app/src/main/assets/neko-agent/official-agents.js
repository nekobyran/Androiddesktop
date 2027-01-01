const levels={minimal:"最低",low:"低",medium:"中",high:"高",xhigh:"超高",max:"最高",none:"关闭"};
const icons=["✽","◎","◈","✣","✥","◉","✺","✤"];
export function agentMark(make,id) {
  const mark=make("span","agent-mark");
  const i=[...String(id)].reduce((n,c)=>(n*31+c.charCodeAt(0))%icons.length,0);
  mark.textContent=icons[i];
  mark.style.color=["#72bd58","#28b6a3","#489cdf","#a890dc","#cc874b","#ba659c","#4ca8a0","#7d83d5"][i];
  mark.setAttribute("aria-hidden","true");
  return mark;
}
export function agentInfo(item) {
  const model=String(item.agentModel||"").replace(/^gpt-/,"GPT-").replace(/-(astra|terra|sol|luna)$/i,(_,name)=>" "+name[0].toUpperCase()+name.slice(1));
  return [model,levels[item.agentEffort]||item.agentEffort,item.agentStatus|| (item.busy?"运行中":"空闲")].filter(Boolean).join(" · ");
}
export function installSummary({$,button,icon,make,getState,workspace,send,spawn}) {
  const control=button("",toggle,"icon-button");
  control.id="agent-summary";
  control.title="对话摘要";
  control.setAttribute("aria-label","对话摘要");
  control.setAttribute("aria-expanded","false");
  control.append(icon("detail"));
  $("details-toggle").before(control);
  const popup=make("dialog","agent-pop");
  popup.setAttribute("aria-label","对话摘要");
  document.body.append(popup);
  popup.onclose=()=>control.setAttribute("aria-expanded","false");
  popup.onclick=e=>{if(e.target===popup)popup.close();};
  function place(){
    const r=control.getBoundingClientRect();
    popup.style.top=Math.min(r.bottom+7,innerHeight*.25)+"px";
    popup.style.right=Math.min(Math.max(4,innerWidth-r.right-7),Math.max(4,innerWidth-popup.offsetWidth-6))+"px";
  }
  function toggle() {
    if(popup.open)return popup.close();
    render();
    window.showAppWindow(popup);
    place();
    control.setAttribute("aria-expanded","true");
  }
  function render(){
    const state=getState();
    const active=state.sessions.find(s=>s.id===state.sessionId);
    const parent=active?.parentSessionId||state.sessionId;
    const agents=state.sessions.filter(s=>s.parentSessionId===parent);
    const sources=state.workspace.artifacts.filter(a=>a.kind==="file" || a.kind==="browser");
    const list=make("div","agent-pop-list");
    const heading=make("div","summary-heading","子智能体");
    const create=button("",()=>{popup.close();spawn();},"icon-button");
    create.append(icon("plus"));
    create.title="创建子智能体";
    heading.append(create);
    list.append(heading);
    for(const item of agents) {
      const b=button("",()=>{popup.close();workspace.openAgent(String(item.id));},"summary-entry");
      b.dataset.agentId=item.id;
      b.title=agentInfo(item);
      b.append(agentMark(make,item.id),make("span","",item.title),make("small","",item.agentStatus));
      list.append(b);
    }
    if(!agents.length)list.append(button("查看子智能体",()=>{popup.close();workspace.openAgent("");},"summary-entry"));
    const sourceHeader=make("div","summary-heading","来源");
    const pick=button("",()=>{
      popup.close();
      workspace.open("files");
    },"icon-button");
    pick.title="添加来源";
    pick.append(icon("plus"));
    pick.disabled=!workspace.enabled("files");
    sourceHeader.append(pick);
    list.append(sourceHeader);
    for(const item of sources.slice(-3).reverse()) {
      const b=button("",()=>{
        popup.close();
        if(item.kind==="browser" && /^https?:/.test(item.subtitle))workspace.visit(item.subtitle);
        else { workspace.open("files",item);workspace.choose(item,"files"); }
      },"summary-entry");
      b.append(icon(item.kind==="browser"?"browser":"document"),make("span","",item.title));
      list.append(b);
    }
    const all=button("",()=>{popup.close();workspace.open("objects");},"summary-entry");
    all.append(icon("history"),make("span","","查看全部"));
    list.append(all);
    const top=popup.firstChild?.scrollTop||0;
    popup.replaceChildren(list);
    list.scrollTop=top;
  }
  window.addEventListener("resize",()=>{if(popup.open)place();});
  return state=>{
    control.hidden=!state.plugins.some(p=>p.id==="official-codex-agents" && p.enabled && p.official);
    const parent=state.sessions.find(s=>s.id===state.sessionId)?.parentSessionId || state.sessionId;
    const children=state.sessions.filter(s=>s.parentSessionId===parent);
    const active=children.filter(s=>s.busy);
    const complete=children.filter(s=>s.agentStatus==="已完成");
    const sample=(active.length?active:complete).slice(0,4);
    control.replaceChildren(icon("detail"));
    if(children.length){
      const badges=make("span","agent-badges");
      for(const item of sample)badges.append(agentMark(make,item.id));
      badges.append(make("small","",active.length+" / "+complete.length));
      control.prepend(badges);
      control.title="对话摘要 · 运行中 "+active.length+" · 已完成 "+complete.length;
    }
    if(control.hidden)popup.close();
    else if(popup.open)render();
  };
}

export function modelOrder({make,button,state,profile,change}) {
  const initial=profile?.routes||[];
  const routes=initial.map(r=>({...r}));
  const box=make("section","model-order");
  const provider=state.models.providers.find(p=>p.id===state.config.providerId);
  const models=provider?.items.filter(item=>item.enabled)||[];
  function paint() {
    const head=make("div","model-order-heading");
    head.append(make("strong","","默认模型与档位"));
    const more=button("添加候选",()=>{
      const model=models.find(m=>!routes.some(r=>r.providerId===provider.id && r.model===m.id))||models[0];
      if(!model)return;
      routes.push({providerId:provider.id,model:model.id,effort:""});
      paint();
      change();
    });
    more.disabled=!models.length;
    head.append(more);
    box.replaceChildren(head);
    const info=routes.length?"按顺序尝试当前供应商的候选。回复已开始或工具已调用时不再切换。":
      "未指定时跟随主智能体的模型和档位。";
    box.append(make("p","",models.length?info:"先在模型管理中启用模型，再配置候选。"));
    routes.forEach((r,i)=>{
      const line=make("div","model-order-row");
      const model=make("select","settings-select");
      model.setAttribute("aria-label","候选模型 "+(i+1));
      const choices=models.map(m=>new Option(m.name||m.id,m.id));
      const selected=provider?.id===r.providerId && models.find(m=>m.id===r.model);
      if(!selected)choices.unshift(new Option("不可用 · "+r.model,""));
      model.append(...choices);
      model.value=selected?r.model:"";
      model.onchange=()=>{
        if(!model.value)return;
        Object.assign(r,{providerId:provider.id,model:model.value,effort:""});
        paint();
        change();
      };
      const effort=make("select","settings-select");
      effort.setAttribute("aria-label","推理档位 "+(i+1));
      const values=selected?.reasoningEfforts || (r.model===state.config.model?state.config.reasoningEfforts:[])||[];
      effort.append(new Option("模型默认",""),...values.map(v=>new Option(levels[v]||v,v)));
      if(r.effort && !values.includes(r.effort))effort.append(new Option("不可用 · "+r.effort,r.effort));
      effort.value=r.effort;
      effort.onchange=()=>{r.effort=effort.value;change();};
      const up=button("↑",()=>{
        [routes[i-1],routes[i]]=[routes[i],routes[i-1]];
        paint();
        change();
      });
      up.disabled=!i;
      up.title="上移模型";
      const remove=button("×",()=>{routes.splice(i,1);paint();change();});
      remove.title="移除模型";
      line.append(make("span","",String(i+1)),model,effort,up,remove);
      box.append(line);
    });
  }
  paint();
  return {box,routes,dirty:()=>JSON.stringify(initial)!==JSON.stringify(routes)};
}
