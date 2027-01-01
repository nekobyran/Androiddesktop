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
  document.getElementById("model-picker-trigger").before(effortCapsule);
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
  const reserve = number("预留 Token", 0, 2147483647);
  const turns = number("历史轮数", 0, 100);
  const rounds = number("工具轮数", 1, 32, "12");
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
  for (const [amount, text] of [[0,"自动"],[32768,"32K"],[65536,"64K"],[131072,"128K"],[262144,"256K"]]) {
    const choice = button(text, () => { context.value = amount || ""; showLimit(); }, "small");
    choice.dataset.limit = String(amount);
    presets.append(choice);
  }
  const showLimit = () => {
    const c = getState().config;
    const limit = Number(context.value) || c.contextLimit;
    const allowance = Number(reserve.value) || Math.ceil(limit / 4);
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
    if ((limit || c.contextLimit) && Number(reserve.value) >= (limit || c.contextLimit))
      return notice("预留量必须小于上下文长度。", true);
    dispatch("options", { provider: c.providerId, model: c.model, contextTokens: limit,
      reserveTokens: Number(reserve.value), historyTurns: Number(turns.value), maxRounds: Number(rounds.value || 12),
      reasoningEffort: effort.value, imageInput: image.querySelector("input").checked,
      streamReplies: stream.querySelector("input").checked });
  }, "small primary");
  const reset = button("恢复默认", () => {
    effort.value = context.value = turns.value = reserve.value = "";
    rounds.value = "12";
    stream.querySelector("input").checked = true;
    image.querySelector("input").checked = !image.querySelector("input").disabled;
    showLimit();
  }, "small");
  const pane = make("div", "pref-body");
  const effortRow = row("思考档位", "默认不发送指定档位。兼容服务未声明时，请按实际支持选择。", effort);
  pane.append(model, group("推理与输入", effortRow,
    row("允许图片输入", "每轮最多 4 张，模型也必须支持。", image), streaming),
    group("上下文", row("上下文长度", "控制本地历史预算，留空跟随模型。", context),
      presets, hint, row("预留 Token", "用于指令、工具和回复，留空预留四分之一。", reserve),
      row("历史轮数", "最多保留 100 轮。留空按上下文长度裁剪。", turns)),
    group("执行", row("工具轮数", "每次请求最多 1 到 32 轮。", rounds)),
    row("按连接和模型保存", "", reset, save));
  const empty = row("请先选择模型", "连接供应商并启用模型后可设置。", button("模型管理", () => selectPage("models")));
  body.append(empty, pane);
  let last;
  return state => {
    const c = state.config;
    empty.hidden = !!c.connected;
    pane.hidden = !c.connected;
    if (!c.connected) { last = ""; return; }
    const u = state.contextUsage;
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
    rounds.value = c.maxRounds || 12;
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
