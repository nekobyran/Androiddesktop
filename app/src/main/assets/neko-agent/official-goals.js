/* Per-session goal and plan contribution. Only the native plugin commits a revision. */
const statuses = { pending: "待办", in_progress: "进行中", completed: "已完成" };
export const goalPlugin = {
  id: "official-goals", key: "goals", title: "目标与计划", short: "计划", icon: "plan",
  count: state => progress(state.goals),
};
function progress(plan) {
  if (!plan?.steps?.length) return "";
  return plan.steps.filter(x => x.status === "completed").length + "/" + plan.steps.length;
}

export function createGoals({ el, icon, button, send, fill, open, notice }) {
  const drafts = new Map();
  const summary = button("", () => open("goals"), "goal-summary");
  summary.hidden = true;
  document.querySelector(".composer-area").prepend(summary);

  function update(state, enabled) {
    const plan = state.goals;
    summary.hidden = !enabled || !plan || (!plan.goal && !plan.steps.length);
    for (const id of drafts.keys()) {
      if (!state.sessions.some(s => s.id === id)) drafts.delete(id);
    }
    if (summary.hidden) return;
    const current = plan.steps.find(s => s.status === "in_progress") || plan.steps.find(s => s.status === "pending");
    const title = current?.text || plan.goal || "计划已完成";
    summary.title = plan.goal || title;
    summary.replaceChildren(icon("goal"), el("span", "goal-current", title),
      el("span", "goal-count", progress(plan)), icon("chevron"));
  }

  function render(container, state) {
    const plan = state.goals;
    const session = state.sessionId;
    const draft = drafts.get(session) || {
      goal: plan.goal, steps: plan.steps.map(x => ({ ...x })), revision: plan.revision,
    };
    const dirty = () => drafts.has(session);
    const conflict = draft.revision !== plan.revision;
    const pane = el("section", "goals-pane");
    const goal = el("textarea", "goal-text");
    goal.setAttribute("aria-label", "会话目标");
    goal.placeholder = "本次对话想完成什么？";
    goal.value = draft.goal;
    goal.maxLength = 2000;
    goal.rows = 3;
    const heading = el("div", "aw-section-heading");
    const owner = el("span", "", "仅你可以修改");
    heading.append(el("strong", "", "会话目标"), owner);
    const steps = el("div", "goal-steps");
    const count = el("span", "goal-count");
    const block = el("div", "aw-section-heading");
    block.append(el("strong", "", "执行计划"), count);
    const meter = el("progress", "goal-progress");
    meter.setAttribute("aria-label", "计划完成进度");
    const save = button("保存", commit, "aw-button aw-accent");
    const reset = button(conflict ? "读取最新计划" : "放弃更改", () => {
      drafts.delete(session);
      pane.remove();
      render(container, state);
    });
    const submit = button("请 Agent 制订计划", () => {
      if (!state.plugins.some(p=>p.id==="official-tool-access" && p.official && p.enabled))
        return notice("请先启用工具权限插件。",true);
      send("action-plugin",{plugin:"official-tool-access",operation:"change",sessionId:session,mode:"plan"});
      const message = ["请根据本会话的目标制订可执行的分步计划。", draft.goal.trim(),
        "如果可以使用计划工具，请同步到计划面板，等待我确认再执行。"].filter(Boolean).join("\n");
      fill(message, { focus: false });
    });
    const footer = el("div", "goal-actions");
    const execute = button("转入执行", () => {
      if (!state.plugins.some(p=>p.id==="official-tool-access" && p.official && p.enabled))
        return notice("请先启用工具权限插件。",true);
      send("action-plugin",{plugin:"official-tool-access",operation:"change",sessionId:session,mode:"execute"});
      fill("请按已保存的目标和计划继续，从第一个未完成步骤开始。每步核对结果并更新计划。", { focus: false });
    });
    footer.append(submit, execute, reset, save);
    function status() {
      const complete = draft.steps.filter(x => x.status === "completed").length;
      count.textContent = draft.steps.length ? "已完成 " + progress(draft) : "还没有步骤";
      meter.hidden = !draft.steps.length;
      meter.max = draft.steps.length || 1;
      meter.value = complete;
      owner.textContent = dirty() ? "未保存的草稿" : "仅你可以修改";
      owner.classList.toggle("goal-draft", dirty());
      save.disabled = !dirty() || conflict;
      reset.hidden = !dirty();
      submit.disabled = dirty() || !draft.goal.trim() || state.busy;
      execute.hidden = !draft.steps.some(x=>x.status!=="completed");
      execute.disabled = dirty() || state.busy;
    }
    function changed() { drafts.set(session, draft); status(); }
    function commit() {
      if (conflict || !dirty()) return;
      if (draft.steps.some(step => !step.text.trim())) return notice("请填写空白步骤或将它移除。", true);
      send("goal-save", { sessionId: session, value: draft });
    }
    function action(name, title, fn) {
      const b = button("", fn, "icon-button");
      b.append(icon(name));
      b.setAttribute("aria-label", title);
      b.title = title;
      return b;
    }
    function redraw(focus) {
      steps.replaceChildren();
      draft.steps.forEach((step, i) => {
        const row = el("div", "goal-step");
        row.dataset.status = step.status;
        const mark = action("check", (step.status === "completed" ? "重新打开" : "完成") + "第 " + (i + 1) + " 步", () => {
          step.status = step.status === "completed" ? "pending" : "completed";
          changed();
          redraw();
        });
        mark.setAttribute("aria-pressed", String(step.status === "completed"));
        mark.classList.add("goal-check");
        const input = el("textarea", "step-text");
        input.value = step.text;
        input.rows = 1;
        input.maxLength = 400;
        input.placeholder = "输入步骤";
        input.setAttribute("aria-label", "第 " + (i + 1) + " 步");
        input.addEventListener("input", () => {
          step.text = input.value;
          changed();
          fit(input);
        });
        input.addEventListener("keydown", e => {
          if (e.key === "Enter" && !e.isComposing && !e.shiftKey) {
            e.preventDefault();
            if (step.text.trim()) insert(i + 1);
          }
        });
        const select = el("select", "step-status");
        select.setAttribute("aria-label", "步骤 " + (i + 1) + " 的状态");
        for (const [value, label] of Object.entries(statuses)) select.add(new Option(label, value));
        select.value = step.status;
        select.addEventListener("change", () => {
          if (select.value === "in_progress") draft.steps.forEach(x => {
            if (x.status === "in_progress") x.status = "pending";
          });
          step.status = select.value;
          changed();
          redraw();
        });
        const up = action("arrow", "上移第 " + (i + 1) + " 步", () => {
          draft.steps.splice(i - 1, 0, draft.steps.splice(i, 1)[0]);
          changed();
          redraw(i - 1);
        });
        up.disabled = i === 0;
        const remove = action("delete", "移除第 " + (i + 1) + " 步", () => {
          draft.steps.splice(i, 1);
          changed();
          redraw();
        });
        row.append(mark, input, select, up, remove);
        steps.append(row);
      });
      status();
      requestAnimationFrame(() => {
        if (!steps.isConnected) return;
        const inputs = steps.querySelectorAll("textarea");
        inputs.forEach(fit);
        if (focus !== undefined) inputs[focus]?.focus();
      });
    }
    function fit(input) {
      input.style.height = "auto";
      input.style.height = input.scrollHeight + "px";
    }
    function insert(i) {
      if (draft.steps.length >= 32) return notice("每份计划最多 32 步。", true);
      draft.steps.splice(i, 0, { text: "", status: "pending" });
      changed();
      redraw(i);
    }
    goal.addEventListener("input", () => { draft.goal = goal.value; changed(); });
    const add = button("添加步骤", () => insert(draft.steps.length), "aw-button goal-add");
    add.prepend(icon("plus"));
    if (conflict) pane.append(el("p", "settings-error", "计划已在其他地方更新。请保留需要的草稿内容，再读取最新计划。"));
    pane.append(heading, goal, block, meter, steps, add, footer);
    container.append(pane);
    redraw();
  }
  function importSteps(state, entries) {
    const plan = state.goals;
    if (!plan || !entries.length) return;
    const previous = drafts.get(state.sessionId) || plan;
    const seen = new Set(previous.steps.map(x => x.text));
    const incoming = entries.filter(step => {
      if (!step.text || seen.has(step.text)) return false;
      seen.add(step.text);
      return true;
    });
    if (previous.steps.length + incoming.length > 32 || incoming.some(step => step.text.length > 400))
      return notice("这份列表过长。每份计划最多 32 步，每步最多 400 个字符。", true);
    if (incoming.length) drafts.set(state.sessionId, {
      goal: previous.goal, revision: previous.revision,
      steps: [...previous.steps.map(x => ({ ...x })), ...incoming],
    });
    open("goals");
    notice(incoming.length ? "已添加到草稿，确认后再保存。" : "这些步骤已在计划中。", false);
  }
  function goal(state, text) {
    if (text && state.goals) {
      const draft = drafts.get(state.sessionId) || state.goals;
      drafts.set(state.sessionId, { goal: text, revision: draft.revision, steps: draft.steps.map(x => ({ ...x })) });
    }
    open("goals");
  }
  return { render, update, importSteps, goal, saved(id) { drafts.delete(id); } };
}
