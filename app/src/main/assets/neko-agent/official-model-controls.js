const labels = {
  none: "关闭", minimal: "极低", low: "低", medium: "中", high: "高", xhigh: "极高", max: "最高", ultra: "超高",
};
const label = value => labels[value] || value;
const format = value => value ? Number(value).toLocaleString("zh-CN") : "未提供";
const options = c => [
  ["", c.defaultReasoningEffort ? "默认 · " + label(c.defaultReasoningEffort) : "服务默认"],
  ...(c.reasoningEfforts || []).map(e => [e, label(e)]),
];
const bind = (select, c) => {
  select.replaceChildren(...options(c).map(([value, title]) => new Option(title, value)));
  select.value = c.reasoningEffort || "";
  select.disabled = !c.reasoningEfforts?.length;
};

// Adapted from the local CodexMax control-center effort capsule.
export function installEffort({ make, send, getState, openSettings }) {
  const effortCapsule = make("div", "effort-capsule");
  effortCapsule.id = "effort-trigger";
  effortCapsule.tabIndex = 0;
  effortCapsule.hidden = true;
  effortCapsule.setAttribute("role", "slider");
  effortCapsule.setAttribute("aria-label", "思考档位");
  effortCapsule.setAttribute("aria-valuemin", "1");
  document.getElementById("context-ring").before(effortCapsule);
  const effortThumb = make("div", "effort-thumb");
  const motion = '<animateTransform attributeName="gradientTransform" type="rotate" from="0 .5 .5" to="360 .5 .5" dur="4s" repeatCount="indefinite"/>';
    effortThumb.innerHTML = `<svg class="effort-thumb-ring" aria-hidden="true">
      <defs><linearGradient id="hegimi-effort-rainbow" x1="0" y1="0" x2="1" y2="0">
        ${motion}
        <stop offset="0" stop-color="#18b58b"/><stop offset=".2" stop-color="#39c8ef"/>
        <stop offset=".4" stop-color="#8067ff"/><stop offset=".6" stop-color="#f05baf"/>
        <stop offset=".8" stop-color="#ffab45"/><stop offset="1" stop-color="#83d445"/>
      </linearGradient></defs>
      <rect x="1" y="1" width="58" height="18" rx="9" ry="9" fill="none"
        stroke="url(#hegimi-effort-rainbow)" stroke-width="2" vector-effect="non-scaling-stroke"/>
    </svg>`;
    effortCapsule.appendChild(effortThumb);

  const svg = effortThumb.querySelector("svg");
  const reduced = matchMedia("(prefers-reduced-motion: reduce)");
  function syncMotion() {
    const root = document.documentElement;
    if (reduced.matches || root.hasAttribute("data-reduced-motion") || root.dataset.prefMotion === "reduce") svg.pauseAnimations();
    else svg.unpauseAnimations();
  }
  reduced.addEventListener("change", syncMotion);
  new MutationObserver(syncMotion).observe(document.documentElement, {attributeFilter:["data-pref-motion","data-reduced-motion"]});
  syncMotion();
  const rect = svg.querySelector("rect");
  let levels = [], labels = [], index = -1, drag = null, signature;
  const clamp = i => Math.max(0, Math.min(levels.length - 1, i));
  function paint(i) {
    index = i;
    const width = effortCapsule.getBoundingClientRect().width;
    const segment = (width - 2) / levels.length;
    if (segment <= 0 || !levels.length) return;
    effortCapsule.style.fontSize = Math.min(11, (width / levels.length - 3) / (levels.includes("persistent") ? 5.1 : 3.9)) + "px";
    labels.forEach((node, n) => node.toggleAttribute("data-active", n === i));
    effortThumb.hidden = i < 0;
    effortThumb.style.width = segment + "px";
    effortThumb.style.transform = "translateX(" + Math.max(0,i) * segment + "px)";
    svg.setAttribute("viewBox", "0 0 " + segment + " 20");
    rect.setAttribute("width", Math.max(0, segment - 2));
    const current = levels[i] || "服务默认";
    effortCapsule.setAttribute("aria-valuemin", i < 0 ? "0" : "1");
    effortCapsule.setAttribute("aria-valuenow", i + 1);
    effortCapsule.setAttribute("aria-valuetext", current);
    effortCapsule.title = "思考档位 " + current + " · 滚轮、点击或拖动切换";
  }
  new ResizeObserver(() => paint(index)).observe(effortCapsule);
  function save(i) {
    const c = getState().config;
    paint(i);
    if (levels[i] !== c.reasoningEffort)
      send("model-provider", { operation: "effort", provider: c.providerId, model: c.model, reasoningEffort: levels[i] });
  }
  function at(e) {
    const r = effortCapsule.getBoundingClientRect();
    return clamp(Math.floor((e.clientX - r.left - 1) / ((r.width - 2) / levels.length)));
  }
  effortCapsule.onpointerdown = e => {
    if (e.button !== 0 || !e.isPrimary) return;
    e.preventDefault();
    effortCapsule.focus({preventScroll:true});
    drag = { id:e.pointerId, start:index };
    effortCapsule.dataset.dragging = "true";
    effortCapsule.setPointerCapture(e.pointerId);
  };
  effortCapsule.onpointermove = e => { if (drag?.id === e.pointerId) paint(at(e)); };
  effortCapsule.onpointerup = e => {
    if (drag?.id !== e.pointerId) return;
    drag = null;
    delete effortCapsule.dataset.dragging;
    save(at(e));
  };
  effortCapsule.onlostpointercapture = () => {
    if (drag) paint(drag.start);
    drag = null;
    delete effortCapsule.dataset.dragging;
  };
  effortCapsule.onkeydown = e => {
    const move = {Home:0, End:levels.length-1, ArrowLeft:index-1, ArrowRight:index+1};
    if (!Object.prototype.hasOwnProperty.call(move, e.key)) return;
    e.preventDefault();
    save(clamp(move[e.key]));
  };
  effortCapsule.addEventListener("wheel", e => {
    if (!e.deltaY) return;
    e.preventDefault();
    e.stopPropagation();
    save(clamp(index + Math.sign(e.deltaY)));
  }, {passive:false});
  return {
    show() { if (effortCapsule.hidden) openSettings("context"); else effortCapsule.focus(); },
    update(state) {
      const c = state.config;
      const key = JSON.stringify([state.sessionId,c.providerId,c.model,c.reasoningEfforts,c.connected]);
      if (signature !== key) {
        signature = key;
        drag = null;
        delete effortCapsule.dataset.dragging;
        levels = c.reasoningEfforts || [];
        effortCapsule.hidden = !c.connected || !levels.length;
        effortCapsule.style.width = Math.max(240, Math.min(440, levels.length * 62)) + "px";
        effortCapsule.setAttribute("aria-valuemax", levels.length);
        labels = levels.map(x => make("span","effort-label",x));
        effortCapsule.replaceChildren(effortThumb, ...labels);
      }
      if (!drag) paint(levels.indexOf(c.reasoningEffort || c.defaultReasoningEffort));
    },
  };
}

export function optionsPage(ui, toggle, usageText) {
  const { make, button, inputField, group, row, body, dispatch, getState, selectPage, select, notice } = ui;
  const number = (name, min, max, hint = "自动") => {
    const input = inputField("", "number");
    input.min = String(min);
    input.max = String(max);
    input.placeholder = hint;
    input.setAttribute("aria-label", name);
    return input;
  };
  const effort = select("思考档位", []);
  const context = number("上下文长度", 0, 2147483647);
  const automaticLimit = c => c.contextLimit > 0 ? Math.min(524288,c.contextLimit) : 524288;
  const reserve = number("预留 Token", 0, 2147483647);
  const turns = number("历史轮数", 0, 100);
  const rounds = number("工具轮数", 0, 2147483647);
  const image = toggle(ui, "允许图片输入", false, () => {});
  const stream = toggle(ui, "流式回复", true, () => {});
  const streaming = row("流式回复", "边生成边显示。", stream);
  const title = make("strong");
  const usage = make("p", "pref-muted");
  const model = make("section", "pref-model");
  const meter = make("progress", "pref-meter");
  meter.setAttribute("aria-label", "上下文用量");
  model.append(title, usage, meter);
  const hint = make("p", "pref-muted");
  const presets = make("div", "pref-presets");
  for (const [amount, text] of [[0,"自动"],[32768,"32K"],[65536,"64K"],[131072,"128K"],[262144,"256K"],[524288,"512K"]]) {
    const choice = button(text, () => { context.value = amount || ""; showLimit(); }, "small");
    choice.dataset.limit = String(amount);
    presets.append(choice);
  }
  const showLimit = () => {
    const c = getState().config;
    const limit = Number(context.value) || automaticLimit(c);
    context.placeholder = String(automaticLimit(c));
    const allowance = Number(reserve.value);
    hint.textContent = "模型标称 " + format(c.contextLimit) + " · " + (limit
      ? "扣除预留后约 " + format(Math.max(0, limit - allowance)) + " Token" : "可手动填写本地上限");
    for (const b of presets.children) {
      const size = Number(b.dataset.limit);
      b.disabled = c.contextLimit > 0 && size > c.contextLimit;
      b.setAttribute("aria-pressed", String(size === Number(context.value)));
    }
  };
  reserve.oninput = context.oninput = showLimit;
  const save = button("保存偏好", () => {
    const c = getState().config;
    const limit = Number(context.value);
    for (const input of [context, reserve, turns, rounds]) {
      if (!input.checkValidity() || !Number.isSafeInteger(Number(input.value))) {
        input.focus();
        return notice(input.getAttribute("aria-label") + "需要填写范围内的整数。", true);
      }
    }
    if (limit && (limit < 1024 || (c.contextLimit && limit > c.contextLimit))) {
      return notice("上下文长度需至少 1,024，且不超过模型标称长度。", true);
    }
    if (Number(reserve.value) >= (limit || automaticLimit(c)))
      return notice("预留量必须小于上下文长度。", true);
    dispatch("options", { provider: c.providerId, model: c.model, contextTokens: limit,
      reserveTokens: Number(reserve.value), historyTurns: Number(turns.value), maxRounds: Number(rounds.value),
      reasoningEffort: effort.value, imageInput: image.querySelector("input").checked,
      streamReplies: stream.querySelector("input").checked });
  }, "small primary");
  const reset = button("恢复默认", () => {
    effort.value = context.value = turns.value = reserve.value = "";
    rounds.value = "0";
    stream.querySelector("input").checked = true;
    image.querySelector("input").checked = !image.querySelector("input").disabled;
    showLimit();
  }, "small");
  const pane = make("div", "pref-body");
  const effortRow = row("思考档位", "仅列出当前模型声明的档位。留空时由服务决定。", effort);
  pane.append(model, group("推理与输入", effortRow,
    row("允许图片输入", "每轮最多 4 张，模型也必须支持。", image), streaming),
    group("上下文", row("上下文长度", "留空默认 524,288 Token，模型上限更小时按模型上限。", context),
      presets, hint, row("预留 Token", "为指令、工具和回复预留空间，留空不额外扣减。", reserve),
      row("历史轮数", "最多保留 100 轮。留空按上下文长度裁剪。", turns)),
    group("执行", row("工具轮数", "默认 0 或留空时自动运行，直到任务完成或手动停止。填写正整数到达上限后停止，保留工具结果，不再追加总结请求。", rounds)),
    row("按连接和模型保存", "", reset, save));
  const empty = row("请先选择模型", "连接供应商并启用模型后可设置。", button("模型管理", () => selectPage("models")));
  body.append(empty, pane);
  let last;
  return state => {
    const c = state.config;
    empty.hidden = !!c.connected;
    pane.hidden = !c.connected;
    if (!c.connected) { last = ""; return; }
    const u = {...state.contextUsage};
    const requested = c.contextOverride || automaticLimit(c);
    u.limit = Math.min(requested,c.contextLimit > 0 ? c.contextLimit : Infinity,
      u.limit > 0 && !c.contextOverride ? u.limit : Infinity);
    usage.textContent = usageText(u);
    meter.hidden = !(Number.isFinite(u?.used) && u.limit > 0);
    if (!meter.hidden) { meter.max = u.limit; meter.value = u.used; }
    const key = JSON.stringify(c);
    if (key === last) return;
    last = key;
    title.textContent = c.providerName + " · " + c.model;
    context.value = c.contextOverride || "";
    reserve.value = c.reserveTokens || "";
    turns.value = c.historyTurns || "";
    rounds.value = c.maxRounds ?? 0;
    bind(effort, c);
    effortRow.hidden = !c.reasoningEfforts?.length;
    streaming.hidden = c.chatgpt;
    stream.querySelector("input").checked = c.streamReplies !== false;
    const item = state.models.providers.find(p => p.id === c.providerId)?.items.find(m => m.id === c.model);
    image.querySelector("input").checked = !!c.imageInput;
    image.querySelector("input").disabled = item?.imageInput === false;
    showLimit();
  };
}

export function installContextBubble(make) {
  const ring=document.getElementById("context-ring");
  const bubble=make("div","usage-popover");
  bubble.id="context-bubble";
  bubble.setAttribute("role","tooltip");
  ring.setAttribute("aria-describedby",bubble.id);
  ring.append(bubble);
  let pinned=false;
  const hide=()=>{
    pinned=false;
    ring.classList.remove("usage-pinned");
    ring.setAttribute("aria-expanded","false");
  };
  ring.addEventListener("click",()=>{
    if (pinned) return hide();
    pinned=true;
    ring.classList.add("usage-pinned");
    ring.setAttribute("aria-expanded","true");
  });
  document.addEventListener("click",e=>{ if(!ring.contains(e.target)) hide(); });
  document.addEventListener("keydown",e=>{ if(e.key==="Escape"){hide();ring.blur();} });
  const compact=n=>n>=1000 ? Number((n/1000).toFixed(1))+"k" : String(n);
  return usage=>{
    const {used,limit,source}=usage||{};
    const known=Number.isFinite(used);
    const ratio=known && limit>0 ? Math.round(100*used/limit)+"% 已用" : "用量尚未报告";
    const amount=known ? "已用 "+(source==="estimated"?"约 ":"")+compact(used)+" 标记" : "";
    const total=limit>0 ? "共 "+compact(limit)+" 标记" : "总容量未知";
    const copy=["背景信息窗口",ratio,[amount,total].filter(Boolean).join("，")].join("\n");
    if(bubble.textContent!==copy)bubble.textContent=copy;
    const fill=document.getElementById("context-ring-use");
    fill.toggleAttribute("hidden",!known || !limit);
    if(known && limit>0)fill.setAttribute("stroke-dasharray",Math.min(100,100*used/limit)+" 100");
    ring.setAttribute("aria-label",copy);
  };
}

export function installQuota({$,make,button,send,getState}) {
  const control = button("",()=>send("quota-refresh",{}),"sidebar-quota");
  const ring = make("span","quota-ring");
  ring.setAttribute("aria-hidden","true");
  const text = make("span","quota-label");
  control.append(ring,text);
  $("sidebar").querySelector(".session-directory").after(control);

  function windowLabel({minutes,name}) {
    if (!(minutes > 0)) return name || "";
    if (minutes % 1440 === 0) return minutes / 1440 + "天";
    if (minutes % 60 === 0) return minutes / 60 + "小时";
    return minutes + "分钟";
  }

  return function refreshQuota() {
    const {config,chatgpt,codexCli,quota} = getState();
    control.hidden = quota === null;
    if (control.hidden) return;
    let summary = "额度未知";
    let detail = "";
    let remaining;
    if (config.chatgpt || config.providerId==="official-codex-cli") {
      const windows = [];
      const account=config.providerId==="official-codex-cli"?codexCli:chatgpt;
      const credits=account?.credits;
      const balance=credits?.balance;
      const updated=account?.quotaUpdatedAt;
      detail=[config.providerId==="official-codex-cli"?"Codex 账号服务":"ChatGPT 账号服务或模型响应",
        account?.quotaMessage,account?.quotaLoading?"正在刷新额度":"",
        updated?new Date(updated*1000).toLocaleString():""].filter(Boolean).join(" · ");
      if(credits?.unlimited || credits?.kind==="unlimited")summary="额度不限";
      else if(balance!=null && balance!=="")summary="可用余额 "+balance;
      else if(account?.quotaLoading)summary="正在刷新额度…";
      else if(account?.quotaMessage)summary=account.quotaMessage;
      for (const item of account?.windows || []) {
        const value = Number.isFinite(item.remaining) ? item.remaining :
          Number.isFinite(item.used) ? 100 - item.used : null;
        if (value === null || value < 0 || value > 100) continue;
        remaining = Math.min(remaining ?? 100,value);
        windows.push([windowLabel(item),Number(value.toFixed(1))+"%"].filter(Boolean).join(" "));
      }
      if (windows.length) summary = "剩余 " + windows.join(" · ");
      if(!windows.length && config.providerId==="official-codex-cli" && account?.message)detail=account.message;
      if(windows.length)detail=[...windows,detail].filter(Boolean).join(" · ");
    } else if (config.connected && quota) {
      summary = quota.label || summary;
      detail = quota.detail || "";
      const match = quota.status === "ok" && summary.match(/剩余\s*(\d+(?:\.\d+)?)%/);
      if (match && Number(match[1]) <= 100) remaining = Number(match[1]);
    }
    if (remaining === undefined) ring.style.removeProperty("--quota-left");
    else ring.style.setProperty("--quota-left",remaining+"%");
    if (text.textContent !== summary) text.textContent = summary;
    control.title = [config.providerName,config.model,summary,detail,"点击刷新额度"].filter(Boolean).join(" · ");
    control.setAttribute("aria-label",control.title);
  };
}
