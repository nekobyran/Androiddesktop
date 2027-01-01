import { installVoice } from "./official-voice.js";
export function installAdd({getDraft,submitTask,fill,notice,spawn,workspace,make,icon,button,send,showDialog,getState,openAction,pluginDestination,showPlugin,showCommands,pickFiles}) {
  const anchor=document.getElementById("quick-actions");
  const menu=make("div","add-menu");
  menu.hidden=true;
  menu.setAttribute("aria-label","添加");
  menu.id="composer-add";
  anchor.setAttribute("aria-controls",menu.id);
  anchor.setAttribute("aria-label","添加");
  anchor.title="添加";
  document.querySelector(".composer").append(menu);
  function close(){
    menu.hidden=true;
    anchor.setAttribute("aria-expanded","false");
  }
  function entry(title,description,image,run,key) {
    const b=button("",()=>{close();run();},"add-entry");
    b.append(icon(image),make("span","",title));
    if(description)b.append(make("small","",description));
    if(key)b.append(make("kbd","",key));
    menu.append(b);
  }
  function sketch(){
    const pad=make("canvas","sketch-pad");
    pad.width=1000;
    pad.height=600;
    const ctx=pad.getContext("2d");
    function clear() {
      ctx.fillStyle="#fff";
      ctx.fillRect(0,0,pad.width,pad.height);
    }
    clear();
    ctx.lineWidth=4;
    ctx.lineCap="round";
    ctx.strokeStyle="#1c2638";
    let active=false;
    function draw(event){
      const box=pad.getBoundingClientRect();
      const x=(event.clientX-box.left)*pad.width/box.width;
      const y=(event.clientY-box.top)*pad.height/box.height;
      if(event.type==="pointerdown") {
        active=true;
        if(event.isTrusted)pad.setPointerCapture(event.pointerId);
        ctx.beginPath();
        ctx.moveTo(x,y);
      }
      if(!active)return;
      ctx.lineTo(x,y);
      ctx.stroke();
      if(["pointerup","pointercancel"].includes(event.type))active=false;
    }
    for(const name of ["pointerdown","pointermove","pointerup","pointercancel"]) pad.addEventListener(name,draw);
    const bar=make("div","controls");
    bar.append(button("清空",clear),button("添加草图",()=>{
      send("attach-sketch",{sessionId:getState().sessionId,jpeg:pad.toDataURL("image/jpeg",.9).split(",")[1]});
      document.getElementById("dialog").close();
    },"small primary"));
    showDialog("sketch","绘制草图",pad,bar);
  }
  anchor.addEventListener("click",()=>{
    if(!menu.hidden)return close();
    const state=getState();
    const has=id=>state.plugins.some(p=>p.id===id&&p.enabled);
    menu.replaceChildren(make("div","add-section","添加"));
    if(has("official-chat-layout"))entry("文件和文件夹","添加手机上的路径","document",pickFiles,"Ctrl+U");
    if(state.config.imageInput)entry("添加图片","","image",()=>send("pick-user-image",{sessionId:state.sessionId}));
    if(has("official-goals"))entry("目标","设置并跟踪长时间任务","goal",()=>openAction("goals"));
    if(has("official-tool-access"))entry("计划","切换到计划模式","plan",()=>openAction("plan"));
    if(state.config.imageInput&&has("official-chat-layout"))entry("绘图","绘制草图","edit",sketch);
    entry("快捷操作","搜索命令和工具","term",showCommands,"Ctrl+K");
    menu.append(make("div","add-section","插件"));
    for(const plugin of state.plugins.filter(p=>p.enabled)) {
      const destination=pluginDestination(plugin);
      if(destination.group==="模型供应商")continue;
      entry(plugin.name,plugin.description,"plugin",destination.open || (()=>showPlugin(plugin)));
    }
    menu.hidden=false;
    menu.scrollTop=0;
    anchor.setAttribute("aria-expanded","true");
  });
  document.addEventListener("click",e=>{
    if(!menu.hidden&&!menu.contains(e.target)&&!anchor.contains(e.target))close();
  });
  document.addEventListener("keydown",e=>{
    if(e.key==="Escape"&&!menu.hidden){close();anchor.focus();e.preventDefault();}
    if((e.ctrlKey||e.metaKey)&&e.key.toLowerCase()==="u"&&!document.querySelector("dialog[open],.settings-page")
        &&getState()?.plugins.some(p=>p.id==="official-chat-layout"&&p.enabled)){
      e.preventDefault();
      close();
      pickFiles();
    }
  });
  const bar = document.querySelector(".composer-shortcuts");
  const [goal, plan, tasks, polish, cluster, predict, resume] = bar.querySelectorAll("button");
  const input = document.getElementById("input");
  const form = input.form;
  const voice = installVoice({ input, send, notice, getState });
  const panel = make("section", "ca-panel");
  const dialog = document.getElementById("dialog");
  panel.hidden = true;
  form.append(panel);
  const session = (id = getState().sessionId) => getState().sessions.find(s => String(s.id) === String(id));
  const attached = s => s?.pendingImageLoading || s?.pendingImages?.length;
  const enabled = id => getState().plugins.some(p => p.official && p.enabled && p.id === id);
  const selection = () => {
    const { providerId, model, reasoningEffort } = getState().config;
    return { providerId, model, effort:reasoningEffort || "" };
  };
  const context = () => JSON.stringify([getState().sessionId, selection(), getState().actions.mode]);
  const controls = (...items) => {
    const row = make("div", "task-plan-panel-actions");
    row.append(...items);
    return row;
  };
  function symbol(name, title, fn) {
    const b = button("", fn, "ca-icon");
    b.title = title;
    b.setAttribute("aria-label", title);
    b.append(icon(name));
    return b;
  }
  let current, pending, batch, revision = 0;
  const newId = () => crypto.randomUUID?.() || Date.now().toString(36)+"-"+Math.random().toString(36).slice(2);
  const snapshots = new Map();
  const snapshot = () => ({ key:context(), text:input.value, revision });
  const same = saved => saved.key === context() && saved.text === input.value && saved.revision === revision;
  function cancelAssist() {
    if (!pending) return;
    const {sessionId, requestId, control, timer} = pending;
    pending = null;
    clearTimeout(timer);
    control.removeAttribute("aria-busy");
    send("composer-assist", {operation:"cancel", sessionId, requestId});
  }
  function closePanel() {
    cancelAssist();
    current?.control.setAttribute("aria-pressed","false");
    current = null;
    panel.hidden = true;
    panel.replaceChildren();
    predict.title="生成并确认下一条消息";
  }
  function openPanel(control, cls, title) {
    close();
    closePanel();
    current = {control, sessionId:getState().sessionId};
    control.setAttribute("aria-pressed","true");
    panel.className = "ca-panel " + cls;
    panel.setAttribute("aria-label", title);
    panel.hidden = false;
    if (title) {
      const head = make("div","task-plan-panel-head");
      head.append(make("strong","",title), symbol("close","关闭",closePanel));
      panel.append(head);
    }
  }
  function confirm(title, details, fn) {
    const saved = snapshot();
    const accept = button("确认发送", () => {
      if (!same(saved) || attached(session())) {
        dialog.close();
        return notice("会话、模型、附件或草稿已改变，未发送",true);
      }
      accept.disabled = true;
      dialog.close();
      fn(saved);
    }, "small primary");
    showDialog("composer-confirm",title,make("pre","act-output",details),
      controls(button("取消",()=>dialog.close()),accept));
  }
  function request(operation, text, control, done) {
    if (pending || batch) return notice("请先完成或取消当前操作",true);
    if (!text.trim()) return notice("请先输入内容",true);
    if (text.length > CLUSTER_INPUT_LIMIT) {
      if (control!==tasks) closePanel();
      return notice("输入内容超过 20000 字，请分段处理",true);
    }
    const saved = snapshot();
    const {sessionId} = getState();
    const requestId = newId();
    const timer = setTimeout(() => {
      if (pending?.requestId !== requestId) return;
      closePanel();
      notice("生成超时，已取消",true);
    },65000);
    pending = {requestId,sessionId,saved,control,done,timer};
    control.setAttribute("aria-busy","true");
    panel.append(controls(make("span","muted","正在使用 " + selection().model + " 生成…"),
      button("取消生成",closePanel)));
    send("composer-assist",{operation,requestId,sessionId,text,...selection()});
  }
  function generate(operation, control) {
    if (current?.control === control) return current.accept ? current.accept(true) : closePanel();
    const predicting = operation === "predict";
    const messages = session().messages.filter(m=>m.role==="user" || m.role==="assistant");
    const text = predicting ? messages.slice(-4).map(m=>m.role+" "+m.text).join("\n").slice(-6000) : input.value;
    if (predicting && (input.value || attached(session()))) return notice("请先处理当前草稿和附件",true);
    if (!text.trim()) return notice(predicting ? "当前会话没有可用于预测的消息" : "输入框为空，没有可优化的提示词",true);
    openPanel(control,"ca-assist",predicting ? "下一条消息" : "优化提示词");
    request(operation,text,control,(value,saved)=>{
      panel.lastChild.remove();
      const editor = make("textarea","ca-result");
      editor.value = value;
      editor.setAttribute("aria-label",predicting ? "预测消息" : "优化后的提示词");
      function accept(submit) {
        if (!same(saved) || !editor.value.trim() || (predicting && attached(session()))) {
          return notice("草稿或会话已变化，未覆盖",true);
        }
        if (submit && getState().busy) return notice("当前任务仍在执行",true);
        closePanel();
        fill(editor.value);
        input.focus();
        if (submit) form.requestSubmit();
      }
      const actions = controls(button("取消",closePanel),button(predicting?"接受预测 · Tab":"使用草稿",()=>accept(false)));
      if (predicting) {
        actions.append(button("确认发送预测",()=>accept(true),"small primary"));
        current.accept = accept;
        predict.title="发送当前预测";
      }
      panel.append(editor,actions);
    });
  }
  function showConfirmation(parts, labels, execute) {
    confirm("确认发送 " + parts.length + " 条任务",parts.map((text,i)=>labels[i]+"\n"+text).join("\n\n"),execute);
  }
  function openCluster() {
    if (current?.control === cluster) return closePanel();
    openPanel(cluster,"cluster-mode-bar","集群模式");
    panel.firstChild.remove();
    const picked = new Set();
    let fresh = 0;
    const count = make("span","cluster-count");
    const list = make("div","cluster-list");
    const add = symbol("plus","添加一个待创建的新对话",()=>{fresh++; render();});
    const submit = button("发送",()=>{
      const targets = rows().filter(s=>picked.has(s.id));
      const ids = [...targets.map(s=>s.id), ...Array(fresh).fill(null)];
      if (ids.length !== fresh + picked.size) return notice("目标对话已变化，请重新选择",true);
      if (!input.value.trim() || input.value.length>CLUSTER_INPUT_LIMIT) return notice("请在输入框填写不超过 20000 字的任务",true);
      const parts = splitClusterTasks(input.value,ids.length);
      if (!parts) return notice("原文不足以均分，请减少目标或补充内容",true);
      const labels = ids.map((id,i)=>targets[i]?.title || "新对话 #"+(i-targets.length+1));
      showConfirmation(parts,labels,saved=>runBatch(saved,parts,ids,selection(),true));
    },"cluster-send");
    function rows() {
      return getState().sessions.filter(s=>s.projectId===session().projectId);
    }
    function render() {
      const total = fresh + picked.size;
      count.textContent = total + " 份";
      submit.disabled = !total;
      add.disabled = total >= CLUSTER_MAX_TARGETS;
      list.replaceChildren();
      for (const s of rows()) {
        const row = make("label","cluster-target");
        const check = make("input");
        check.type="checkbox";
        check.checked=picked.has(s.id);
        check.disabled = s.busy || !!attached(s) || (!check.checked && total>=CLUSTER_MAX_TARGETS);
        check.onchange=()=>{
          if (check.checked) picked.add(s.id);
          else picked.delete(s.id);
          render();
        };
        row.title = s.title + (s.busy ? " · 运行中" : s.id===getState().sessionId ? " · 当前对话" : "");
        row.append(check,make("span","",s.title));
        list.append(row);
      }
      for (let i=1;i<=fresh;i++) {
        const row=make("div","cluster-target cluster-new-slot");
        row.append(make("span","","＋ 新对话 #"+i),symbol("close","移除新对话 #"+i,()=>{fresh--;render();}));
        list.append(row);
      }
      if (fresh) list.scrollLeft=list.scrollWidth;
    }
    panel.append(count,submit,list,add,symbol("close","关闭集群模式",closePanel));
    render();
    let signature;
    current.refresh=()=>{
      const key=JSON.stringify(rows().map(s=>[s.id,s.title,s.busy,!!attached(s)]));
      if (signature!==key) render();
      signature=key;
    };
  }
  const plansKey = "hegimi.composer.plans.v1";
  const savedPlans = () => JSON.parse(localStorage.getItem(plansKey) || "[]");
  function planner() {
    if (current?.control===tasks) return closePanel();
    openPanel(tasks,"task-plan-panel","任务计划");
    const state = getState();
    const sid = state.sessionId;
    const source = selection();
    const draft = snapshots.get(sid) || {items:[""],newChat:true,targetId:sid,trigger:"manual",model:"",effort:""};
    snapshots.set(sid,draft);
    const status = make("small","ca-status");
    status.setAttribute("role","status");
    const library = make("select");
    library.setAttribute("aria-label","已保存计划");
    library.append(new Option("新计划",""));
    const plans = savedPlans().filter(p=>p.providerId===source.providerId);
    for (const p of plans) library.append(new Option(p.name,p.id));
    library.value=draft.id || "";
    library.onchange=()=>{
      const p=plans.find(x=>x.id===library.value);
      if (p) snapshots.set(sid,{...p,items:[...p.items]});
      else snapshots.delete(sid);
      closePanel();
      planner();
    };
    const name=make("input");
    name.placeholder="计划名称（可选）";
    name.maxLength=80;
    name.value=draft.name || "";
    name.oninput=()=>draft.name=name.value;
    const remove=button("删除计划",()=>{
      const id=draft.id;
      showDialog("remove-plan","删除当前计划？",controls(button("取消",()=>dialog.close()),button("删除",()=>{
        localStorage.setItem(plansKey,JSON.stringify(savedPlans().filter(p=>p.id!==id)));
        snapshots.delete(sid);
        dialog.close();
        closePanel();
        planner();
      },"small danger")));
    });
    remove.hidden=!draft.id;
    const list=make("div","task-plan-panel-list");
    const count=make("small");
    panel.firstChild.lastChild.before(count);
    function renderItems() {
      count.textContent=draft.items.length+" 条 · 可一次编排多条提示词";
      list.replaceChildren();
      draft.items.forEach((text,i)=>{
        const row=make("div","task-plan-draft-item");
        const field=make("textarea");
        field.placeholder="输入要发送的提示词";
        field.setAttribute("aria-label","第 "+(i+1)+" 条提示词");
        field.value=text;
        field.maxLength=4000;
        field.oninput=()=>draft.items[i]=field.value;
        row.append(make("span","",String(i+1)),field,symbol("close","删除第 "+(i+1)+" 条",()=>{
          draft.items.splice(i,1);
          if (!draft.items.length) draft.items.push("");
          renderItems();
        }));
        list.append(row);
      });
    }
    function append(text) {
      if (text.length>4000) return status.textContent="单条提示词最多 4000 字";
      if (text && draft.items.length===1 && !draft.items[0].trim()) draft.items[0]=text;
      else if (draft.items.length<16) draft.items.push(text);
      else return status.textContent="最多 16 条提示词";
      renderItems();
      list.lastChild.querySelector("textarea").focus();
    }
    const options=make("div","task-plan-panel-options");
    function option(label,key,items) {
      const wrap=make("label");
      const field=make("select");
      for (const [value,title] of items) field.append(new Option(title,value));
      field.value=draft[key];
      field.onchange=()=>draft[key]=field.value;
      wrap.append(make("span","",label),field);
      options.append(wrap);
      return field;
    }
    option("触发条件","trigger",[["manual","手动执行"],["quota-reset","额度重置后提醒确认"]]);
    const target=option("发送到","targetId",state.sessions.map(s=>[s.id,s.title]));
    const newChat=make("input");
    newChat.type="checkbox";
    newChat.checked=target.disabled=draft.newChat;
    const wrap=make("label");
    wrap.append(newChat,make("span","","每条新开对话发送"));
    options.append(wrap);
    const models=state.models.providers.find(p=>p.id===source.providerId)?.items.filter(m=>m.enabled) || [];
    const choices=models.map(m=>[m.id,m.name||m.id]);
    const model=option("默认模型","model",[["","跟随当前模型"],...choices]);
    const effort=option("默认档位","effort",[]);
    const targetModel=option("目标对话模型","targetModel",[["","继承默认模型"],...choices]);
    const targetEffort=option("目标对话档位","targetEffort",[]);
    const restore=make("input");
    restore.type="checkbox";
    restore.checked=draft.restore!==false;
    restore.onchange=()=>draft.restore=restore.checked;
    const restoreLabel=make("label");
    restoreLabel.append(restore,make("span","","完成后返回原对话"));
    options.append(restoreLabel);
    function levels(field,key,id) {
      const values=models.find(m=>m.id===id)?.reasoningEfforts || (id===source.model ? state.config.reasoningEfforts : []) || [];
      field.replaceChildren(new Option(key==="effort"?"跟随模型":"继承默认档位",""),...values.map(x=>new Option(x,x)));
      if (values.includes(draft[key])) field.value=draft[key];
      else draft[key]="";
    }
    function updateOptions() {
      draft.newChat=target.disabled=newChat.checked;
      targetModel.parentNode.hidden=targetEffort.parentNode.hidden=draft.newChat;
      restoreLabel.hidden=draft.newChat;
      levels(effort,"effort",model.value||source.model);
      levels(targetEffort,"targetEffort",targetModel.value||model.value||source.model);
    }
    for (const control of [model,targetModel,newChat]) control.addEventListener("change",updateOptions);
    updateOptions();
    function save(run) {
      const parts=draft.items.map(x=>x.trim()).filter(Boolean);
      if (!parts.length || parts.some(x=>x.length>4000)) return status.textContent="请填写每条不超过 4000 字的提示词";
      if (!draft.newChat && !target.value) return status.textContent="请重新选择目标对话";
      const all=savedPlans().filter(x=>x.id!==draft.id);
      if (all.length>=24) return status.textContent="已保存 24 个计划，请先删除不用的计划";
      const chosen={...selection()};
      const override=!draft.newChat && targetModel.value;
      if ((draft.model && !model.value) || (!draft.newChat && draft.targetModel && !override) || chosen.providerId!==source.providerId)
        return status.textContent="模型已变化，请重新选择";
      chosen.model=override || model.value || source.model;
      chosen.effort=(!draft.newChat && targetEffort.value) || (!override && effort.value) ||
        (chosen.model===source.model ? source.effort : "");
      const plan={...draft,id:draft.id || newId(),sessionId:sid,items:parts,
        name:name.value.trim() || parts[0].slice(0,40),providerId:chosen.providerId};
      localStorage.setItem(plansKey,JSON.stringify([plan,...all]));
      if (!run) {
        snapshots.set(sid,plan);
        closePanel();
        return notice("已保存计划「"+plan.name+"」");
      }
      draft.id=plan.id;
      if (!Array.from(library.options).some(opt=>opt.value===plan.id))
        library.append(new Option(plan.name,plan.id));
      library.value=plan.id;
      remove.hidden=false;
      const ids=parts.map(()=>draft.newChat ? null : target.value);
      const labels=ids.map((id,i)=>[id ? session(id)?.title : "新对话 #"+(i+1),chosen.model,chosen.effort].filter(Boolean).join(" · "));
      showConfirmation(parts,labels,saved=>runBatch(saved,parts,ids,chosen,false,draft.newChat || restore.checked));
    }
    const generate=button("生成计划",()=>{
      const text=input.value.trim() || draft.items.join("\n").trim();
      if (!text) return status.textContent="请先填写任务内容";
      if (pending) return;
      const before=JSON.stringify(draft.items);
      request("plan",text,tasks,result=>{
        panel.lastChild.remove();
        if (before!==JSON.stringify(draft.items)) return notice("计划内容已改变，未覆盖",true);
        const editor=make("textarea","ca-result");
        editor.value=result;
        const use=button("收录为提示词",()=>{
          if (!editor.value.trim()) return;
          if (editor.value.trim().length>4000 || draft.items.length>=16)
            return notice("最多 16 条提示词，每条最多 4000 字",true);
          append(editor.value.trim());
          dialog.close();
        });
        const actions=controls(button("取消",()=>dialog.close()),use);
        if (enabled("official-goals")) actions.append(button("添加到计划",()=>{
          const steps=editor.value.split(/\n/).map(x=>x.trim().replace(/^(?:[-*]|\d+[.)、])\s*/,"")).filter(Boolean);
          if (!steps.length || getState().sessionId!==sid) return;
          dialog.close();
          closePanel();
          workspace().plan(steps.map(text=>({text,status:"pending"})));
        },"small primary"));
        showDialog("composer-plan","核对生成的计划",editor,actions);
      });
    });
    generate.hidden=!enabled("official-composer") || !state.config.connected;
    panel.append(controls(library,name,remove),list,options,controls(
      button("＋ 收录输入框内容",()=>input.value.trim() ? append(input.value.trim()) : status.textContent="输入框为空"),
      button("＋ 添加一条",()=>append("")),generate,button("保存计划",()=>save(false)),
      button("保存并执行",()=>save(true),"small primary")),status);
    renderItems();
  }

  async function runBatch(saved,parts,ids,chosen,isCluster,restore=true) {
    if (batch || !same(saved)) return;
    const origin=getState().sessionId;
    const controller=new AbortController();
    const {signal}=controller;
    let sent=0;
    let lastTarget;
    function check() {
      if (signal.aborted) throw new Error("已取消后续发送");
      if (!same(saved) || !getState().config.connected || attached(session()) ||
          !enabled("official-chat-layout") || !enabled("official-composer") ||
          (isCluster && !enabled("official-codex-agents"))) throw new Error("会话、附件、插件、模型或草稿已改变");
    }
    function available(id) {
      const target=session(id);
      if (!target || attached(target) || (isCluster && target.projectId!==session(origin).projectId))
        throw new Error("目标对话已变化或存在附件");
      if (id!==origin && getDraft(id)) throw new Error("目标对话有未发送草稿");
      return target;
    }
    closePanel();
    batch=controller;
    const progress=make("span","ca-progress");
    const cancel=button("取消后续发送",()=>controller.abort());
    const strip=controls(progress,cancel);
    strip.classList.add("ca-running");
    form.append(strip);
    refresh();
    try {
      check();
      for (const id of new Set(ids)) {
        if (id && available(id).busy) throw new Error("目标对话仍在运行");
      }
      for (let i=0;i<parts.length;i++) {
        check();
        const id=ids[i];
        if (id && i && ids[i-1]===id) {
          progress.textContent="等待上一条任务完成 · "+sent+"/"+parts.length;
          while (available(id).busy) {
            await new Promise(resolve=>setTimeout(resolve,200));
            check();
          }
        }
        if (id && available(id).busy) throw new Error("目标对话仍在运行");
        progress.textContent="正在提交 "+(i+1)+"/"+parts.length;
        lastTarget=await submitTask({sessionId:origin,targetId:id,newChat:!id,text:parts[i],...chosen,signal});
        sent++;
      }
      notice("已提交 "+sent+" 条任务");
      if (!restore && same(saved) && lastTarget!==origin) send("select-session",{id:lastTarget});
    } catch (error) {
      notice("已确认 "+sent+"/"+parts.length+" 条。"+error.message,true);
    } finally {
      batch=null;
      strip.remove();
      refresh();
    }
  }
  let quotaWindow;
  function quotaChanged(state) {
    const provider=state.config.providerId;
    const windows=(provider==="official-codex-cli" ? state.codexCli : state.chatgpt)?.windows;
    if (!windows || !(state.config.chatgpt || provider==="official-codex-cli")) return;
    const previous=quotaWindow;
    quotaWindow={provider,windows};
    if (previous?.provider!==provider) return;
    const remaining=w=>w.remaining ?? (100-w.used);
    const reset=windows.some((w,i)=>{
      const old=previous.windows[i];
      if (!old || old.label!==w.label) return false;
      return (remaining(old)<=10 && remaining(w)-remaining(old)>=25) ||
        (Number(w.resetsAt)>Number(old.resetsAt) && old.resetsAt>0);
    });
    if (!reset) return;
    const ready=savedPlans().filter(p=>p.providerId===provider && p.trigger==="quota-reset");
    if (ready.length) notice("额度已重置，请打开任务计划确认执行「"+ready.map(p=>p.name).join("、")+"」");
  }
  bar.onmousedown = event => event.preventDefault();
  goal.onclick = () => workspace().goal(input.value.trim());
  plan.onclick = () => {
    if (getState().actions.mode !== "plan") return openAction("plan");
    send("action-plugin",{plugin:"official-tool-access",operation:"change",sessionId:getState().sessionId,mode:"execute"});
  };
  tasks.onclick=planner;
  cluster.onclick=openCluster;
  polish.onclick=()=>generate("optimize",polish);
  predict.onclick=()=>generate("predict",predict);
  resume.onclick=()=>{
    if (getState().busy || attached(session()) || batch) return notice("请等待当前任务结束并处理附件",true);
    const draft=input.value;
    closePanel();
    fill("继续");
    if (!document.getElementById("send").disabled) form.requestSubmit();
    if (draft && input.value==="继续") fill(draft);
  };
  input.addEventListener("input",()=>{
    revision++;
    if (pending || current?.control===predict || current?.control===polish) {
      closePanel();
      notice("草稿已更改，保留当前输入");
    }
    refresh();
  });
  panel.addEventListener("keydown",event=>{
    if (event.key==="Enter" && event.target.tagName==="INPUT") event.preventDefault();
  });
  form.addEventListener("keydown",event=>{
    if (event.isComposing) return;
    if (event.key==="Escape" && current) {
      event.preventDefault();
      closePanel();
      input.focus();
    } else if (event.target===input && event.key==="Tab" && !event.shiftKey && current?.accept) {
      event.preventDefault();
      current.accept();
    }
  },true);
  anchor.addEventListener("click",closePanel);
  function refresh() {
    const state=getState();
    if (!state) return;
    bar.hidden=!enabled("official-chat-layout");
    goal.hidden=!enabled("official-goals");
    plan.hidden=!enabled("official-tool-access");
    plan.setAttribute("aria-pressed",String(state.actions.mode==="plan"));
    voice.refresh(enabled("official-composer"));
    tasks.hidden=predict.hidden=polish.hidden=!enabled("official-composer");
    cluster.hidden=tasks.hidden || !enabled("official-codex-agents");
    const blocked=!!batch || !!state.busy || !!attached(session());
    plan.disabled=state.busy || !!batch;
    cluster.disabled=blocked || !state.config.connected || !!session()?.subagent;
    resume.disabled=blocked;
    tasks.disabled=!!batch;
    predict.disabled=blocked || !state.config.connected || !!input.value;
    polish.disabled=!!batch || !state.config.connected;
    predict.title=current?.accept ? "发送当前预测" : "生成并确认下一条消息";
    if (current && (bar.hidden || current.control.hidden || current.control.disabled ||
        state.sessionId!==current.sessionId || (pending && !same(pending.saved)))) closePanel();
    current?.refresh?.();
    if (!tasks.hidden && !bar.hidden) quotaChanged(state);
  }
  refresh.voice = voice.receive;
  refresh.receive = event => {
    if (!pending || event.requestId!==pending.requestId || event.sessionId!==pending.sessionId) return;
    const request=pending;
    pending=null;
    clearTimeout(request.timer);
    request.control.removeAttribute("aria-busy");
    if (!same(request.saved) || event.error || !event.text?.trim()) {
      closePanel();
      return notice(event.error || (!same(request.saved) ? "会话或草稿已更改，未覆盖" : "模型没有返回正文"),true);
    }
    request.done(event.text,request.saved);
  };
  return refresh;
}

// Ported from CodexMax runtime/cluster-mode.js. Keep the reference partition order.
const CLUSTER_MAX_TARGETS = 64;
const CLUSTER_INPUT_LIMIT = 20000;
const clusterSplitSentences = text => {
  const units = [];
  const breaks = "。！？!?；;";
  const closers = "”’\"'」』）)]】》>";
  let start = 0;
  let index = 0;
  const push = end => {
    const unit = text.slice(start, end);
    if (unit.trim()) units.push(unit);
    start = end;
  };
  while (index < text.length) {
    const character = text[index];
    if (breaks.includes(character)) {
      while (index + 1 < text.length && breaks.includes(text[index + 1])) index += 1;
      while (index + 1 < text.length && closers.includes(text[index + 1])) index += 1;
      while (index + 1 < text.length && /\s/u.test(text[index + 1])) index += 1;
      push(index + 1);
    } else if (character === "\n") {
      while (index + 1 < text.length && text[index + 1] === "\n") index += 1;
      push(index + 1);
    } else if (character === "." && (index + 1 >= text.length || /\s/u.test(text[index + 1]))) {
      const previousIsDigit = /\d/u.test(text[index - 1] || "");
      const nextIsDigit = /\d/u.test(text[index + 1] || "");
      if (!(previousIsDigit && nextIsDigit)) {
        while (index + 1 < text.length && /\s/u.test(text[index + 1])) index += 1;
        push(index + 1);
      }
    }
    index += 1;
  }
  if (start < text.length) push(text.length);
  return units;
};
const clusterSplitClauses = units => {
  const breaks = "，,、：:";
  const out = [];
  for (const unit of units) {
    let start = 0;
    for (let index = 0; index < unit.length; index += 1) {
      if (!breaks.includes(unit[index])) continue;
      while (index + 1 < unit.length && breaks.includes(unit[index + 1])) index += 1;
      while (index + 1 < unit.length && /\s/u.test(unit[index + 1])) index += 1;
      const part = unit.slice(start, index + 1);
      if (part.trim()) out.push(part);
      start = index + 1;
    }
    if (start < unit.length) {
      const tail = unit.slice(start);
      if (tail.trim()) out.push(tail);
    }
  }
  return out;
};
const clusterGraphemesOf = text => {
  if (typeof Intl.Segmenter === "function") {
    return Array.from(new Intl.Segmenter(undefined, { granularity: "grapheme" }).segment(text), item => item.segment);
  }
  return Array.from(text);
};
const clusterPartitionUnits = (units, count) => {
  const length = units.length;
  if (length < count) return null;
  const weights = units.map(unit => Array.from(String(unit).replace(/\s/gu, "")).length || 1);
  const prefix = [0];
  for (const weight of weights) prefix.push(prefix.at(-1) + weight);
  const ranges = [];
  if (length <= 220) {
    let previous = new Float64Array(length + 1).fill(Infinity);
    previous[0] = 0;
    const cuts = Array.from({ length: count + 1 }, () => new Int32Array(length + 1));
    for (let group = 1; group <= count; group += 1) {
      const current = new Float64Array(length + 1).fill(Infinity);
      for (let end = group; end <= length - (count - group); end += 1) {
        let best = Infinity;
        let bestStart = -1;
        for (let start = group - 1; start < end; start += 1) {
          if (!Number.isFinite(previous[start])) continue;
          const candidate = Math.max(previous[start], prefix[end] - prefix[start]);
          if (candidate < best) {
            best = candidate;
            bestStart = start;
          }
        }
        if (bestStart >= 0) {
          current[end] = best;
          cuts[group][end] = bestStart;
        }
      }
      previous = current;
    }
    if (!Number.isFinite(previous[length])) return null;
    let end = length;
    for (let group = count; group >= 1; group -= 1) {
      const start = cuts[group][end];
      ranges.unshift([start, end]);
      end = start;
    }
  } else {
    let start = 0;
    for (let group = 0; group < count; group += 1) {
      const remaining = count - group;
      if (remaining === 1) {
        ranges.push([start, length]);
        break;
      }
      const target = prefix[start] + (prefix[length] - prefix[start]) / remaining;
      let bestEnd = start + 1;
      let bestDifference = Infinity;
      for (let end = start + 1; end <= length - (remaining - 1); end += 1) {
        const difference = Math.abs(prefix[end] - target);
        if (difference < bestDifference) {
          bestDifference = difference;
          bestEnd = end;
        }
      }
      ranges.push([start, bestEnd]);
      start = bestEnd;
    }
  }
  return ranges.map(([start, end]) => units.slice(start, end).join("").trim());
};
const clusterSplitGraphemes = (text, count) => {
  const graphemes = clusterGraphemesOf(text);
  const weights = graphemes.map(grapheme => /\s/u.test(grapheme)
    ? 0 : Array.from(grapheme.replace(/\s/gu, "")).length || 1);
  const prefix = [0];
  for (const weight of weights) prefix.push(prefix.at(-1) + weight);
  const total = prefix.at(-1);
  if (total < count) return null;
  const chunks = [];
  let start = 0;
  for (let group = 0; group < count; group += 1) {
    if (group === count - 1) {
      chunks.push(graphemes.slice(start).join("").trim());
      break;
    }
    const remaining = count - group;
    const target = (group + 1) * total / count;
    let bestEnd = -1;
    let bestDifference = Infinity;
    for (let end = start + 1; end <= graphemes.length - (remaining - 1); end += 1) {
      if (prefix[end] - prefix[start] < 1) continue;
      if (total - prefix[end] < remaining - 1) continue;
      const difference = Math.abs(prefix[end] - target);
      if (difference < bestDifference) {
        bestDifference = difference;
        bestEnd = end;
      }
    }
    if (bestEnd < 0) return null;
    chunks.push(graphemes.slice(start, bestEnd).join("").trim());
    start = bestEnd;
  }
  return chunks.every(Boolean) ? chunks : null;
};
const splitClusterTasks = (input, count) => {
  const total = Number.isInteger(count) ? count : 0;
  if (total < 1 || total > CLUSTER_MAX_TARGETS) return null;
  const text = String(input ?? "").replace(/\u200b/g, "").replace(/\r\n?/g, "\n").trim();
  if (!text || text.length > CLUSTER_INPUT_LIMIT) return null;
  let units = clusterSplitSentences(text);
  if (units.length < total) units = clusterSplitClauses(units);
  let chunks = units.length >= total ? clusterPartitionUnits(units, total) : null;
  if (!chunks || chunks.some(chunk => !chunk?.trim())) chunks = clusterSplitGraphemes(text, total);
  if (!chunks || chunks.some(chunk => !chunk?.trim())) return null;
  return chunks.map((chunk, index) => `[集群任务 ${index + 1}/${total}]\n${chunk.trim()}`);
};

export function installQuestions({make,button,send}) {
  const box = make("dialog","pref-dialog ask-user");
  box.setAttribute("aria-label","需要你的回答");
  document.body.append(box);
  let current;
  const drafts = new Map();
  return state => {
    const request = state.question;
    if (request?.requestId === current) return;
    if (box.open) box.close();
    current = request?.requestId;
    if (!request) return;
    const values = drafts.get(current) || new Map();
    drafts.set(current,values);
    const fields = [];
    const session = state.sessions.find(x=>x.id===request.sessionId);
    box.replaceChildren(make("h2","",request.sessionId===state.sessionId ? "需要你的回答" : "子代理 · "+(session?.title || "等待回答")));
    const respond = cancelled => {
      if (request.requestId !== current) return;
      const answers = Object.create(null);
      for (const [id,field] of fields) {
        const note = field.input.value.trim();
        if (!cancelled && !field.selected && !field.skip && (!field.custom || !note)) {
          if (!field.custom) return field.firstChoice.focus();
          field.input.placeholder = "请选择一项或填写自己的回答";
          return field.input.focus();
        }
        const answer = field.skip ? [] : [field.selected || request.otherLabel || "None of the above"];
        if (note && !field.skip) answer.push("user_note: " + note);
        answers[id]={answers:answer};
      }
      drafts.delete(current);
      send("answer-question",{sessionId:request.sessionId,requestId:current,cancelled,answers});
    };
    box.oncancel = e => { e.preventDefault(); respond(true); };
    for (const {id,header,question,options,isOther} of request.questions) {
      const field = make("section","ask-field");
      const input = make("textarea");
      input.rows=2;
      const saved = values.get(id) || {};
      input.value=saved.note || "";
      input.setAttribute("aria-label",question);
      const entry = {input,selected:saved.selected,skip:saved.skip,custom:isOther !== false || !options.length};
      fields.push([id,entry]);
      field.append(make("strong","",header),make("p","",question));
      const sync = () => {
        input.placeholder=entry.selected ? "为选择补充说明（可选）" : "也可以直接输入自己的回答";
        input.disabled=!!entry.skip;
        input.hidden=!entry.custom && !entry.selected;
        values.set(id,{note:input.value,selected:entry.selected,skip:entry.skip});
        for (const b of field.querySelectorAll(".ask-choice")) {
          b.setAttribute("aria-pressed",String(!entry.skip && b.dataset.choice===entry.selected));
        }
        skip.setAttribute("aria-pressed",String(!!entry.skip));
        skip.textContent=entry.skip ? "已跳过，点击恢复" : "跳过这题";
      };
      input.oninput=sync;
      for (const {label,description} of options) {
        const option=button("",()=>{
          entry.selected=entry.selected===label && !entry.skip ? null : label;
          entry.skip=false;
          sync();
        },"ask-choice");
        option.dataset.choice=label;
        entry.firstChoice ||= option;
        option.append(make("strong","",label),make("small","",description));
        field.append(option);
      }
      const skip=button("",()=>{ entry.skip=!entry.skip; sync(); },"small");
      field.append(input,skip);
      box.append(field);
      sync();
    }
    const footer=make("footer","controls");
    footer.append(button("取消",()=>respond(true)),button("提交回答",()=>respond(false),"small primary"));
    box.append(footer);
    if (request.async) box.show();
    else window.showAppWindow(box);
  };
}
