import { menuAt, symbol } from "./official-thread-actions.js";
import { copyText } from "./agent-clipboard.js";

// The user's Easy Dream Skin short-context estimate (local-runtime-bridge.mjs, 2026-12-12).
const standardRates = new Map([
  // OpenCode list price before temporary discounts, https://opencode.ai/console/models
  ["opencode-go/deepseek-v4.1-flash", [0.30, 0.006, 1.20]],
  ["gpt-6.3-astra", [8, 0.4, 40]], ["gpt-6.2-astra", [8, 0.4, 40]],
  ["gpt-6.2-sol", [2, 0.1, 10]], ["gpt-6.1-sol", [2, 0.1, 10]],
  ["gpt-6.1-terra", [1, 0.05, 5]], ["gpt-6-luna", [0.1, 0.01, 0.5]],
  ["gpt-6-astra", [10, 1, 50]], ["gpt-6-sol", [2, 0.2, 10]],
  ["gpt-5.6-sol", [5, 0.5, 30]], ["gpt-5.6-terra", [2, 0.2, 12]],
  ["gpt-5.6-luna", [0.2, 0.02, 1.2]], ["gpt-5.5", [5, 0.5, 30]],
  ["gpt-5.4", [2.5, 0.25, 15]], ["gpt-5.4-mini", [0.75, 0.075, 4.5]],
]);

export function requestCostParts(model, usage) {
  const name = typeof model === "string" && model.startsWith("codex/") ? model.slice(6) : model;
  const rate = standardRates.get(name);
  if (!rate) return null;
  const [input, hit, output] = rate;
  const cached = usage.cached_input_tokens ?? 0;
  const written = usage.cache_write_input_tokens ?? 0;
  const normal = usage.input_tokens - cached - written;
  if (![normal, cached, written, usage.output_tokens].every(n => Number.isSafeInteger(n) && n >= 0)) return null;
  const inputUsd = normal * input / 1e6;
  const cachedUsd = cached * hit / 1e6;
  const writeUsd = written * input * 1.25 / 1e6;
  const outputUsd = usage.output_tokens * output / 1e6;
  return { inputUsd, cachedUsd, writeUsd, outputUsd, usd: inputUsd + cachedUsd + writeUsd + outputUsd };
}



function changesFor(messages,index) {
  const entries=[];
  for(let i=index-1;i>=0;i--) {
    const message=messages[i];
    if (message.role==="user" || message.role==="assistant") break;
    if(message.role!=="tool_result" || !["apply_patch","ide_write_file"].includes(message.toolName)) continue;
    let reply;
    try {reply=JSON.parse(message.text);} catch {continue;}
    if(!Array.isArray(reply.changed))continue;
    entries.unshift(...reply.changed.filter(item=>item && (item.to || item.from)));
  }
  return entries;
}
function changesCard(ui,id,entries) {
  const {make,button,icon,send,confirmAction}=ui;
  const card=make("section","file-changes");
  const head=make("div","file-changes-head");
  const title=make("div","change-summary");
  const files=new Map();
  const add=(a,b)=>Number.isInteger(a)&&Number.isInteger(b)?a+b:null;
  for(const item of entries) {
    const path=item.to||item.from;
    const file=files.get(path)||{added:0,removed:0,items:[]};
    file.items.push(item);
    file.added=add(file.added,item.added);
    file.removed=add(file.removed,item.removed);
    files.set(path,file);
  }
  function counts(items) {
    const row=make("span","change-count");
    const plus=items.reduce((n,v)=>add(n,v.added),0);
    const minus=items.reduce((n,v)=>add(n,v.removed),0);
    if(plus!=null && minus!=null) row.append(make("span","","+"+plus),make("span","","−"+minus));
    return row;
  }
  const review=(items,undo=false)=>send("thread-action",{id,operation:"review",undo,
    editIds:[...new Set(items.map(e=>e.edit_id).filter(Boolean))]});
  title.append(make("strong","","已编辑 "+files.size+" 个文件"),counts(entries));
  head.append(symbol("patch",icon),title);
  const valid=entries.every(e=>e.edit_id);
  const undo=button("撤销",()=>confirmAction("撤销更改","将按相反顺序恢复这组改动。已被再次编辑的文件会拒绝恢复。",()=>review(entries,true)),"change-undo");
  undo.disabled=!valid;
  const view=button("查看变更",()=>review(entries),"change-view");
  view.disabled=!valid;
  head.append(undo,view);
  card.append(head);
  for(const [path,file] of files) {
    const row=button("",()=>review(file.items),"change-file");
    row.disabled=!file.items.every(i=>i.edit_id);
    row.title=path;
    row.append(make("span","",path),counts(file.items));
    card.append(row);
  }
  return card;
}
export function decorateReply(ui,node,session,index) {
  if(index<0)return;
  const {make,button,icon,send,notice}=ui;
  const message=session.messages[index];
  const id=String(session.id);
  const footer=node.querySelector(".reply-actions")||make("div","reply-actions");
  const extra=[...footer.children].filter(item=>item.getAttribute("aria-label")!=="复制整条回复");
  footer.replaceChildren();
  function action(label,image,fn) {
    const b=button("",fn,"reply-icon");
    b.title=label;
    b.setAttribute("aria-label",label);
    b.append(symbol(image,icon));
    footer.append(b);
    return b;
  }
  action("复制整条回复","copy",()=>copyText(node,message.text,notice,"回复已复制"));
  const voteKey="hegimi.rating."+id+"."+index;
  const feedback=action("评价回复","thumb",e=>{
    const r=e.currentTarget.getBoundingClientRect();
    const pick=value=>{
      if(value)localStorage.setItem(voteKey,value);else localStorage.removeItem(voteKey);
      rating();
      notice(value?"评价已保存在本机":"已撤销评价",false);
    };
    const rows=[["有帮助","thumb",()=>pick("good")],["没有帮助","thumb",()=>pick("bad")]];
    if(localStorage.getItem(voteKey))rows.push(["撤销评价","back",()=>pick("")]);
    menuAt(ui,r.left,r.bottom,rows);
  });
  function rating(){
    const vote=localStorage.getItem(voteKey);
    feedback.classList.toggle("voted",!!vote);
    feedback.classList.toggle("negative",vote==="bad");
    feedback.title=vote==="bad"?"没有帮助":vote?"有帮助":"评价回复";
  }
  rating();
  const speak=action("朗读回复","speaker",()=>send("thread-action",{operation:"speak",id,index}));
  speak.dataset.speech=id+"."+index;
  const more=action("更多操作","more",e=>{
    const r=e.currentTarget.getBoundingClientRect();
    const rows=[["分支到新聊天","fork",()=>send("thread-action",{id,index,operation:"fork"}),"",session.busy]];
    for(const control of extra) if(control.tagName==="BUTTON")
      rows.push([control.textContent,"plan",()=>control.click()]);
    menuAt(ui,r.left,r.bottom,rows);
  });
  if(message.createdAt>0) {
    const time=make("time","",new Date(message.createdAt).toLocaleTimeString([], {hour:"2-digit",minute:"2-digit",hour12:false}));
    footer.append(time);
    more.title+=" · "+time.textContent;
  }
  if(message.attribution)footer.title=message.attribution;
  const changes=changesFor(session.messages,index);
  if(changes.length)node.append(changesCard(ui,id,changes));
  node.append(footer);
}
export function showReview(event,{make,showDialog,notice}) {
  if(event.undo) return notice(event.message,!event.ok);
  const body=make("div","changes-review");
  for(const result of event.results) {
    body.append(make("h3","",result.path||"文件变更"));
    const pre=make("pre");
    for(const line of (result.diff||result.error||"").split("\n")) {
      pre.append(make("div",line.startsWith("+")?"added":line.startsWith("-")?"removed":"",line||" "));
    }
    body.append(pre);
  }
  showDialog("changes","查看变更",body);
}

function tokens(n) {
  if(!Number.isFinite(n))return "—";
  return (n>=1e6?(n/1e6).toFixed(1)+"M":n>=1000?(n/1000).toFixed(1)+"k":n)+" tok";
}
export function turnMeter({$,make,getState}) {
  const meter=make("div","turn-meter");
  meter.id="turn-meter";
  $("composer").after(meter);
  let snapshot;
  const sizes=new WeakMap();
  function paint() {
    if(!snapshot)return;
    const {session,stats,agents,bytes,status,model,effort}=snapshot;
    const width=meter.clientWidth;
    const turn=stats||{};
    const speed=Number.isFinite(turn.tps)?"均 "+turn.tps.toFixed(1)+" TPS":"TPS 待采样";
    const first=turn.firstMs>0?"首字 "+(turn.firstMs/1000).toFixed(1)+"s":"";
    const amount=tokens(turn.tokens);
    const size=(bytes/1e6).toFixed(1)+" MB";
    const parts=turn.usage && requestCostParts(turn.model||model,turn.usage);
    const cost=parts?"$"+parts.usd.toFixed(parts.usd<.01?4:2):"—";
    const full=[speed,first,model,effort&&"档位 "+effort,"子代理运行中 "+agents,
      "对话 "+size,"本轮 "+amount,"API ≈"+cost].filter(Boolean).join("  ·  ");
    const compact=[speed,model,effort,"子代理 "+agents,size,amount,cost];
    const label=width>=(model?610:430)?full:compact.slice(0,width>=420?7:width>=300?5:4).filter(Boolean).join(" · ");
    const silent=session.busy && turn.last?Math.floor((Date.now()-turn.last)/60000):0;
    const state=status+(silent>0?"（"+silent+" 分钟未见新进展）":"");
    const prefix=!session.busy && stats?"上轮 ":"";
    meter.textContent=state+" · "+prefix+label;
    meter.title=state+" · "+prefix+full+"\n按本机皮肤短上下文单价估算，不是实际账单";
  }
  new ResizeObserver(paint).observe(meter);
  setInterval(()=>{if(snapshot?.session.busy)paint();},15000);
  return (session)=>{
    const state=getState();
    if(!session){snapshot=null;meter.textContent="";return;}
    const last=session.messages.at(-1);
    const status=!session.busy?(last?.role==="error"?"运行异常":"空闲"):
      state.actions?.policy?.approvals?.length?"等待审批":state.question?"等待回答":
      session.partial?"生成回复":last?.role==="tool"?
      (/shell|exec_command|terminal_run|write_stdin/.test(last.toolName)?"执行命令":last.toolName==="wait_agent"?"等待子任务":"调用工具"):last?.role==="tool_result"?"等待模型回复":"思考";
    if(!sizes.has(session.messages))sizes.set(session.messages,new TextEncoder().encode(JSON.stringify(session.messages)).length);
    snapshot={session,stats:session.turnStats,agents:state.sessions.filter(s=>s.parentSessionId===session.id&&s.busy).length,
      bytes:session.sessionBytes??sizes.get(session.messages),status,
      model:session.subagent?(session.agentModel||"模型未知"):state.config.model,
      effort:session.subagent?session.agentEffort:state.config.reasoningEffort};
    paint();
  };
}
