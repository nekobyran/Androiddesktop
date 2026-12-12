/**
 * Built-in session record tools.
 *
 * The copy and fork behavior follows OpenCode's session.copy and session.fork
 * commands. https://opencode.ai/docs/cli/keybinds
 *
 * Module contract
 * - default export { id, open(host) }
 * - host: { make, button, controls, field, inputField, showDialog, notice,
 *   close, getInput, focus, getSession, fork }
 * - host.fork(sessionId, endExclusive, title) copies existing host records.
 *   The host validates the active session, permission and busy state.
 */

const ID = "official-session-tools";
const PREVIEW_LIMIT = 24000;
const IMAGE_DATA = /data:image\/[a-z0-9.+-]+;base64,[a-z0-9+/=]+/gi;
const EXPORT_ROLES = new Set(["user", "assistant"]);
const TOOL_ROLES = new Set(["tool", "tool_result"]);
const ROLE_LABELS = Object.freeze({
  user: "用户",
  assistant: "助手",
  tool: "工具调用",
  tool_result: "工具结果",
  error: "错误",
  image_views: "图片",
});

function textOf(value) {
  return String(value ?? "");
}

function safeText(value) {
  return textOf(value).replace(IMAGE_DATA, "[图片数据已省略]");
}

function compact(value, limit = 72) {
  const text = safeText(value).replace(/\s+/g, " ").trim();
  if (!text) return "";
  return text.length > limit ? `${text.slice(0, limit - 1)}…` : text;
}

function roleLabel(message) {
  const role = textOf(message?.role);
  const name = textOf(message?.toolName).trim();
  if (role === "tool") return name ? `工具调用 · ${name}` : "工具调用";
  if (role === "tool_result") return name ? `工具结果 · ${name}` : "工具结果";
  if (role === "image_views") return "图片";
  return ROLE_LABELS[role] || role || "记录";
}

function attachmentCount(message) {
  return Array.isArray(message?.attachments) ? message.attachments.length : 0;
}

function messageSummary(message) {
  if (!message) return "空记录";
  if (message.role === "image_views") {
    const count = attachmentCount(message);
    return count ? `${count} 张图片` : "图片";
  }
  if (message.role === "tool" && message.toolArgs) return `${roleLabel(message)}，入参不导出`;
  const text = compact(message.text);
  const count = attachmentCount(message);
  return [text || roleLabel(message), count ? `${count} 张图片` : ""].filter(Boolean).join(" · ");
}

function fence(text) {
  const value = safeText(text);
  const runs = value.match(/`{3,}/g) || [];
  const size = Math.max(3, ...runs.map((run) => run.length + 1));
  const marker = "`".repeat(size);
  return `${marker}\n${value}\n${marker}`;
}

function markdownFor(session, start, end, includeTools) {
  const messages = Array.isArray(session?.messages) ? session.messages : [];
  if (!messages.length) return "";
  const first = Math.max(0, Math.min(Number.isInteger(start) ? start : 0, messages.length - 1));
  const last = Math.max(first, Math.min(Number.isInteger(end) ? end : messages.length - 1, messages.length - 1));
  const title = safeText(session?.title).replace(/\s+/g, " ").trim() || "会话记录";
  const lines = [`# ${title}`, "", `> 消息范围 ${first + 1}–${last + 1}，共 ${last - first + 1} 条。`];
  lines.push(includeTools ? "> 包含工具输出，不包含工具入参和图片数据。" : "> 仅包含用户和助手消息。");
  lines.push("");
  let written = 0;
  for (let index = first; index <= last; index++) {
    const message = messages[index];
    if (!message) continue;
    const role = textOf(message.role);
    const isTool = TOOL_ROLES.has(role);
    if (isTool && !includeTools) continue;
    if (!isTool && !EXPORT_ROLES.has(role)) continue;
    const text = safeText(message.text).trim();
    const attachments = attachmentCount(message);
    if (!text && !attachments) continue;
    written++;
    lines.push(`**${roleLabel(message)}**`, "");
    if (role === "tool" && message.toolArgs) {
      lines.push("工具入参已省略。", "");
    } else if (text) {
      lines.push(text, "");
    }
    if (EXPORT_ROLES.has(role) && attachments) {
      lines.push(`（附 ${attachments} 张图片，未包含图片数据）`, "");
    }
  }
  return written ? `${lines.join("\n").trimEnd()}\n` : "";
}

function defaultBranchTitle(session) {
  const title = safeText(session?.title).replace(/\s+/g, " ").trim() || "会话";
  return `${title} · 分支`;
}

export default Object.freeze({
  id: ID,
  open(host) {
    const { make, button, controls, field, inputField, showDialog, notice, getSession } = host;

    let sessionId = "";
    let knownCount = -1;
    let startIndex = 0;
    let endIndex = 0;
    let markdown = "";
    let lastSignature = "";
    let titleTouched = false;
    let forkPending = false;

    const wrap = make("div");
    wrap.style.display = "grid";
    wrap.style.gap = "0";
    wrap.style.minWidth = "0";

    const intro = make("p", "muted", "选择消息范围预览并复制 Markdown，或从截止消息创建独立分支。");
    intro.style.margin = "0 0 4px";

    const status = make("p", "muted");
    status.setAttribute("role", "status");
    status.style.margin = "0 0 2px";
    status.style.fontSize = "12px";

    const start = make("select");
    start.setAttribute("aria-label", "Markdown 起点消息");
    const end = make("select");
    end.setAttribute("aria-label", "Markdown 截止消息和分支截止消息");

    const rangeGrid = make("div");
    rangeGrid.style.display = "grid";
    rangeGrid.style.gridTemplateColumns = "repeat(auto-fit, minmax(150px, 1fr))";
    rangeGrid.style.columnGap = "10px";
    rangeGrid.append(field("起点消息", start), field("截止消息", end));

    const tools = inputField("", "checkbox");
    tools.setAttribute("role", "switch");
    tools.setAttribute("aria-label", "包含工具输出");
    const toolsLabel = make("label", "field-toggle");
    toolsLabel.style.margin = "2px 0 0";
    toolsLabel.append(tools, make("span", "", "包含工具输出"));
    const toolsHelp = make("p", "muted", "默认只导出用户和助手消息。启用后包含工具输出，但工具调用入参和图片数据不会写入 Markdown。");
    toolsHelp.style.margin = "4px 0 0";
    toolsHelp.style.fontSize = "12px";
    toolsHelp.style.lineHeight = "1.45";

    const previewHeading = make("div", "", "Markdown 预览");
    previewHeading.style.marginTop = "10px";
    previewHeading.style.fontWeight = "600";
    const preview = make("pre", "tool-output");
    preview.setAttribute("aria-label", "Markdown 预览");
    preview.style.minHeight = "90px";
    preview.style.maxHeight = "220px";
    preview.style.color = "var(--text)";
    const copy = button("复制 Markdown", copyMarkdown, "small primary");
    copy.title = "复制当前范围的 Markdown 记录";

    const branchSection = make("section");
    branchSection.style.borderTop = "1px solid var(--border)";
    branchSection.style.marginTop = "14px";
    branchSection.style.paddingTop = "12px";
    const branchHeading = make("div", "", "从截止消息创建分支");
    branchHeading.style.fontWeight = "600";
    const branchHelp = make("p", "muted", "分支固定从第一条消息开始，复制到截止消息为止的完整前缀，包含工具记录和图片附件。原会话保留，成功后切换到新会话。Markdown 摘录可以另选起点，不包含工具入参和图片数据。");
    branchHelp.style.margin = "4px 0 0";
    branchHelp.style.fontSize = "12px";
    branchHelp.style.lineHeight = "1.45";
    const title = inputField("", "text");
    title.maxLength = 80;
    title.autocomplete = "off";
    title.placeholder = "留空自动命名";
    const titleField = field("新分支名称", title);
    const fork = button("创建分支", createBranch, "small primary");
    fork.title = "复制第一条到截止消息的完整前缀";

    wrap.append(intro, status, rangeGrid, toolsLabel, toolsHelp, previewHeading, preview, controls(copy), branchSection);
    branchSection.append(branchHeading, branchHelp, titleField, controls(fork));
    showDialog(ID, "会话分支与摘录", wrap);

    host.onUpdate(event => {
      if (event === "copy-failed") {
        forkPending = false;
        fork.textContent = "创建分支";
      }
      refresh(event === "copy-failed");
    });
    refresh(true);

    function rebuildOptions(messages, nextStart, nextEnd) {
      if (document.activeElement === start || document.activeElement === end) return false;
      start.replaceChildren();
      end.replaceChildren();
      if (!messages.length) {
        const emptyStart = make("option", "", "没有消息");
        emptyStart.value = "0";
        emptyStart.disabled = true;
        const emptyEnd = make("option", "", "没有消息");
        emptyEnd.value = "0";
        emptyEnd.disabled = true;
        start.append(emptyStart);
        end.append(emptyEnd);
        start.disabled = true;
        end.disabled = true;
        startIndex = 0;
        endIndex = 0;
        return true;
      }
      start.disabled = false;
      end.disabled = false;
      messages.forEach((message, index) => {
        const label = `${index + 1}. ${messageSummary(message)}`;
        const startOption = make("option", "", label);
        startOption.value = String(index);
        const endOption = make("option", "", label);
        endOption.value = String(index);
        start.append(startOption);
        end.append(endOption);
      });
      const last = messages.length - 1;
      let first = Math.max(0, Math.min(Number.isInteger(nextStart) ? nextStart : 0, last));
      let cutoff = Math.max(0, Math.min(Number.isInteger(nextEnd) ? nextEnd : last, last));
      if (first > cutoff) first = cutoff;
      startIndex = first;
      endIndex = cutoff;
      start.value = String(first);
      end.value = String(cutoff);
      return true;
    }

    function updateStatus(session, messages) {
      if (!session) {
        status.textContent = "当前没有活动会话。";
        return;
      }
      if (!messages.length) {
        status.textContent = "当前会话没有可导出的消息。";
        return;
      }
      const range = `已选消息 ${startIndex + 1}–${endIndex + 1}，共 ${messages.length} 条。`;
      status.textContent = session.busy ? `会话正在运行，分支需先停止。${range}` : range;
    }

    function updatePreview() {
      const session = getSession();
      const messages = Array.isArray(session?.messages) ? session.messages : [];
      if (!messages.length) {
        startIndex = 0;
        endIndex = 0;
        markdown = "";
        preview.textContent = session ? "当前会话没有消息。" : "当前没有活动会话。";
        copy.disabled = true;
        fork.disabled = true;
        fork.title = session ? "当前会话没有消息" : "当前没有活动会话";
        title.disabled = true;
        updateStatus(session, messages);
        return;
      }
      const last = messages.length - 1;
      startIndex = Math.max(0, Math.min(Number.isInteger(startIndex) ? startIndex : 0, last));
      endIndex = Math.max(startIndex, Math.min(Number.isInteger(endIndex) ? endIndex : last, last));
      markdown = markdownFor(session, startIndex, endIndex, tools.checked);
      const display = markdown.length > PREVIEW_LIMIT
        ? `${markdown.slice(0, PREVIEW_LIMIT)}\n\n…预览已截断，复制仍包含完整记录。`
        : markdown;
      preview.textContent = display || "当前范围没有可导出的文字记录。";
      copy.disabled = !markdown;
      fork.disabled = session?.busy === true || forkPending;
      fork.title = forkPending ? "正在创建分支" : session?.busy === true ? "会话正在运行，请停止后再创建分支" : "";
      title.disabled = false;
      updateStatus(session, messages);
    }

    function refresh(force) {
      const session = getSession();
      const messages = Array.isArray(session?.messages) ? session.messages : [];
      const nextId = textOf(session?.id);
      const busy = session?.busy === true;
      const lastMessage = messages[messages.length - 1];
      const signature = JSON.stringify([
        nextId,
        messages.length,
        busy,
        session?.title || "",
        lastMessage?.role || "",
        textOf(lastMessage?.text).length,
        lastMessage?.toolName || "",
        attachmentCount(lastMessage),
      ]);
      if (!force && signature === lastSignature) return;
      lastSignature = signature;

      const switched = nextId !== sessionId;
      const wasAtEnd = knownCount < 0 || endIndex >= knownCount - 1;
      if (switched) {
        sessionId = nextId;
        titleTouched = false;
        title.value = defaultBranchTitle(session);
      }
      const nextStart = switched ? 0 : startIndex;
      const nextEnd = switched || wasAtEnd ? Math.max(0, messages.length - 1) : endIndex;
      knownCount = messages.length;
      if (!rebuildOptions(messages, nextStart, nextEnd)) {
        const last = Math.max(0, messages.length - 1);
        startIndex = messages.length ? Math.max(0, Math.min(nextStart, last)) : 0;
        endIndex = messages.length ? Math.max(startIndex, Math.min(nextEnd, last)) : 0;
      }
      if (!titleTouched) title.value = defaultBranchTitle(session);
      updatePreview();
    }

    function readRange(changed) {
      const session = getSession();
      const messages = Array.isArray(session?.messages) ? session.messages : [];
      if (!messages.length) {
        updatePreview();
        return;
      }
      let first = Number(start.value);
      let cutoff = Number(end.value);
      if (!Number.isInteger(first)) first = 0;
      if (!Number.isInteger(cutoff)) cutoff = messages.length - 1;
      first = Math.max(0, Math.min(first, messages.length - 1));
      cutoff = Math.max(0, Math.min(cutoff, messages.length - 1));
      if (first > cutoff) {
        if (changed === "start") cutoff = first;
        else first = cutoff;
      }
      startIndex = first;
      endIndex = cutoff;
      start.value = String(first);
      end.value = String(cutoff);
      updatePreview();
    }

    function copyMarkdown() {
      const session = getSession();
      if (!session) {
        notice("当前没有活动会话。", true);
        return;
      }
      if (textOf(session?.id) !== sessionId) {
        refresh(true);
        notice("会话已切换，请重新选择范围。", true);
        return;
      }
      const messages = Array.isArray(session?.messages) ? session.messages : [];
      const text = messages.length ? markdownFor(session, startIndex, endIndex, tools.checked) : "";
      if (!text) {
        notice("当前范围没有可复制的记录。", true);
        return;
      }
      const scratch = make("textarea");
      scratch.value = text;
      scratch.setAttribute("readonly", "");
      scratch.setAttribute("aria-hidden", "true");
      scratch.tabIndex = -1;
      scratch.style.position = "fixed";
      scratch.style.top = "0";
      scratch.style.left = "-9999px";
      scratch.style.opacity = "0";
      scratch.style.pointerEvents = "none";
      wrap.append(scratch);
      scratch.select();
      scratch.setSelectionRange(0, text.length);
      let copied = false;
      try {
        copied = document.execCommand("copy");
      } catch (error) {
        copied = false;
      }
      scratch.remove();
      if (copied) {
        notice("已复制 Markdown 记录。");
        return;
      }
      if (navigator.clipboard?.writeText) {
        navigator.clipboard.writeText(text).then(
          () => notice("已复制 Markdown 记录。"),
          () => notice("复制失败，请在预览中手动选择。", true),
        );
        return;
      }
      notice("复制失败，请在预览中手动选择。", true);
    }

    function createBranch() {
      const session = getSession();
      if (!session) {
        notice("当前没有活动会话。", true);
        return;
      }
      if (session.busy) {
        notice("会话正在运行，请停止后再创建分支。", true);
        return;
      }
      const messages = Array.isArray(session.messages) ? session.messages : [];
      if (!messages.length) {
        notice("当前会话没有消息。", true);
        return;
      }
      if (textOf(session.id) !== sessionId) {
        refresh(true);
        notice("会话已切换，请重新选择截止消息。", true);
        return;
      }
      const cutoff = endIndex;
      if (!Number.isInteger(cutoff) || cutoff < 0 || cutoff >= messages.length) {
        notice("请选择有效的截止消息。", true);
        return;
      }
      const name = title.value.trim() || defaultBranchTitle(session);
      forkPending = true;
      fork.disabled = true;
      fork.textContent = "正在创建…";
      host.fork(textOf(session.id), cutoff + 1, name);
    }

    start.addEventListener("change", () => readRange("start"));
    end.addEventListener("change", () => readRange("end"));
    tools.addEventListener("change", updatePreview);
    title.addEventListener("input", () => {
      titleTouched = true;
    });
  },
});
