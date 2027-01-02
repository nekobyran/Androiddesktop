import { installAdd, installQuestions } from "./official-add.js";
import { installSummary } from "./official-agents.js";
import { installQuota } from "./official-model-controls.js";
import { symbol } from "./official-thread-actions.js";
import { decorateReply, showReview, turnMeter } from "./official-reply-tools.js";
import { installProjects } from "./official-projects.js";
import { skillsPage } from "./official-skills.js";
import { createApproval, toolLibrary } from "./official-permissions.js";
import { installEffort, installContextBubble } from "./official-model-controls.js";
import { installPreferences } from "./official-preferences.js";
import { installAgentProfiles } from "./agent-profiles.js";
import { installAgentSettings } from "./agent-settings.js";
import { installModelPicker, officialModelProvider } from "./official-model-provider.js";
import { cancelPageFade, changePage, revealPage } from "./agent-motion.js";
import "./agent-workspace.js";
import { chatLayout } from "./official-chat-layout.js";
import commands, { commandChoices, commandMenu } from "./official-commands.js";
import sessionTools from "./official-session-tools.js";
import { renderReply, streamReply } from "./official-replies.js";
import { runningSummary } from "./official-actions.js";

const $ = (id) => document.getElementById(id);
const narrow = window.matchMedia("(max-width: 720px)");
const floatingDetails = window.matchMedia("(max-width: 899px)");
const themeKeys = {
  rail: "--rail", sidebar: "--sidebar", surface: "--surface", panel: "--panel",
  composer: "--composer", text: "--text", muted: "--muted", accent: "--accent",
  accentText: "--accent-text", bubble: "--bubble", border: "--border",
};
const OFFICIAL_LINUX_PANEL_ID = "official-linux-panel";
const OFFICIAL_ACTIVITY_PANEL_ID = "official-activity-panel";
const OFFICIAL_CHATGPT_PANEL_ID = "official-openai";
const OFFICIAL_EXTENSIONS_PANEL_ID = "official-extensions-panel";
const OFFICIAL_PANEL_KINDS = new Map([
  [OFFICIAL_LINUX_PANEL_ID, "linux"],
  [OFFICIAL_ACTIVITY_PANEL_ID, "activity"],
  [OFFICIAL_CHATGPT_PANEL_ID, "chatgpt"],
  [OFFICIAL_EXTENSIONS_PANEL_ID, "extensions"],
]);
const OFFICIAL_PANEL_SLOTS = {
  [OFFICIAL_LINUX_PANEL_ID]: "official-linux-slot",
  [OFFICIAL_ACTIVITY_PANEL_ID]: "official-activity-slot",
  [OFFICIAL_CHATGPT_PANEL_ID]: "official-chatgpt-slot",
  [OFFICIAL_EXTENSIONS_PANEL_ID]: "official-extensions-slot",
};
const officialPanelKind = (plugin) => plugin?.official === true ? (OFFICIAL_PANEL_KINDS.get(plugin.id) || "") : "";
const isOfficialPanel = (plugin) => officialPanelKind(plugin) !== "";
const frames = new Map();
// The active frame remains in service while a replacement initializes.
const stagedFrames = new Map();
const livePlugins = new Map();
const failedPlugins = new Map();
const activationReceipts = new Map();
let pluginSyncSequence = 0;
const messageKeys = [];
const imageViews = new Map();
const pendingImageViews = new Set();
const drafts = new Map();
const pendingSends = new Map();
let sendSequence = 0;
let native;
let state;
let sidebarOpen = !narrow.matches;
let detailsOpen = false;
let activePlugin = "";
let pluginExpanded = false;
let renderedSession = "";
let dialogKind = "";
let pageUpdate = null;
let lastFocus;
let noticeTimer;

function make(tag, className = "", text = "") {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (text) element.textContent = text;
  return element;
}

function icon(name) {
  const ns = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(ns, "svg");
  const use = document.createElementNS(ns, "use");
  svg.setAttribute("aria-hidden", "true");
  svg.setAttribute("viewBox", "0 0 24 24");
  use.setAttribute("href", `#i-${name}`);
  svg.append(use);
  return svg;
}

function button(text, callback, style = "small") {
  const element = make("button", style, text);
  element.type = "button";
  element.addEventListener("click", callback);
  return element;
}

function controls(...items) {
  const row = make("div", "controls");
  row.append(...items);
  return row;
}

function field(label, input) {
  const element = make("label", "field");
  element.append(make("span", "", label), input);
  return element;
}

function inputField(value = "", type = "text") {
  const element = make("input");
  element.type = type;
  element.value = value;
  return element;
}

function activeSession() {
  return state?.sessions.find((session) => String(session.id) === String(state.sessionId));
}

function send(action, values = {}) {
  if (!native) {
    notice("hegimi 正在连接桌面服务。", true);
    return;
  }
  native.postMessage(JSON.stringify({ action, ...values }));
}

window.addEventListener("message", (event) => {
  if (native || event.source !== null || event.data !== "neko-agent" || event.ports.length !== 1) return;
  native = event.ports[0];
  native.onmessage = ({ data }) => {
    const event = JSON.parse(data);
    switch (event.event) {
      case "backdrop-preview":
        document.getElementById("window-preview")?.remove();
        if (event.image) {
          const preview=make("img");
          preview.id="window-preview";
          preview.hidden=true;
          preview.src=event.image;
          document.body.append(preview);
        }
        break;
      case "project-saved":
      case "project-folders":
        projectList.receive(event);
        break;
      case "state":
        update(event);
        revealWorkspace();
        break;
      case "assistant-progress": {
        const current = activeSession();
        if (current?.busy && current.id === event.sessionId) {
          current.partial = (current.partial || "").slice(0, event.start) + event.delta;
          renderTurn(current);
          if(pagePluginEnabled({id:"official-composer"})) updateMeter(current);
        } else agentWorkspace.agentDelta(event);
        break;
      }
      case "profile-error":
        window.dispatchEvent(new Event("profile-save-failed"));
        break;
      case "display-profile":
        applyDisplayProfile(event);
        refreshLayoutPlugin();
        revealWorkspace();
        break;
      case "thread-review":
        if(event.sessionId===state?.sessionId)showReview(event,{make,showDialog,notice});
        break;
      case "thread-speech":
        for(const node of document.querySelectorAll("[data-speech]")) {
          const playing=node.dataset.speech===event.key;
          node.setAttribute("aria-pressed",String(playing));
          node.title=playing?"停止朗读":"朗读回复";
          node.setAttribute("aria-label",node.title);
          node.replaceChildren(symbol(playing?"stop":"speaker",icon));
        }
        break;
      case "session-copy-failed":
        if (dialogKind === sessionTools.id) pageUpdate?.("copy-failed");
        notice(event.message, true);
        break;
      case "session-copied":
        if (dialogKind === sessionTools.id && String(state?.sessionId) === String(event.sessionId)) $("dialog").close();
        notice("已创建独立会话", false);
        break;
      case "send-accepted":
      case "send-rejected": {
        const id = String(event.sessionId);
        const draft = pendingSends.get(id);
        if (draft?.requestId !== String(event.requestId)) break;
        pendingSends.delete(id);
        const accepted = event.event === "send-accepted";
        if (id === String(state?.sessionId)) {
          if (accepted && $("input").value === draft.text) $("input").value = "";
          updateComposer();
        } else if (accepted && drafts.get(id) === draft.text) drafts.delete(id);
        break;
      }
      case "draft": {
        const id = String(event.sessionId);
        const current = id === String(state?.sessionId) ? $("input").value : (drafts.get(id) || "");
        const text = [event.text.trimEnd(), current].filter(Boolean).join("\n\n");
        drafts.set(id, text);
        if (id === String(state?.sessionId)) {
          $("input").value = text;
          $("input").dispatchEvent(new Event("input", { bubbles: true }));
          $("input").focus();
        }
        break;
      }
      case "notice":
        notice(event.message, event.error);
        break;
      case "open-plugins":
        showPlugins();
        break;
      case "plugin-call":
        callPlugin(event);
        break;
      case "plugin-stage":
        stagePlugin(event.requestId, event.plugin);
        break;
      case "plugin-activate":
        activatePlugin(event.requestId, event.pluginId);
        break;
      case "plugin-sync-activate":
        activateSynchronizedPlugin(event.requestId, event.pluginId);
        break;
      case "plugin-finalize":
        finalizeActivation(event.requestId);
        break;
      case "plugin-cancel": {
        const restored = restoreActivation(event.requestId, event.pluginId);
        const staged = stagedFrames.get(event.pluginId);
        const syncTimedOut = staged?.requestId === event.requestId && staged.mode === "sync";
        if (staged?.requestId === event.requestId) {
          if (syncTimedOut) failedPlugins.set(event.pluginId, staged.fingerprint);
          destroyStaged(event.pluginId, staged);
        }
        if (!syncTimedOut && !restored && state) syncPlugins(state.plugins);
        break;
      }
      case "plugin-search-result": {
        const instance = frames.get(event.pluginId);
        if (instance?.pending.has(event.callId)) instance.port.postMessage({ ...event, type: "search-result" });
        break;
      }
      case "workspace-page-open":
        if(event.sessionId===state.sessionId)agentWorkspace.open("browser");
        break;
      case "workspace-file":
      case "workspace-browser-closed":
      case "workspace-share":
      case "goal-saved":
        agentWorkspace.event(event);
        break;
      case "task-submitted": {
        const task = scheduledTasks.get(event.requestId);
        if (task) {
          scheduledTasks.delete(event.requestId);
          if (event.error) task.reject(new Error(event.error));
          else task.resolve(event.targetId);
        }
        break;
      }
      case "composer-voice": refreshShortcuts.voice(event); break;
      case "composer-result": refreshShortcuts.receive(event); break;
      case "workspace-browser-frame": {
        if (event.sessionId !== state?.sessionId) break;
        const slot = document.querySelector(".aw-browser-surface");
        if (!slot) break;
        if (event.error) slot.textContent = event.error;
        else {
          const page = make("img");
          page.alt = event.title || "手机浏览器画面";
          page.src = event.image;
          slot.replaceChildren(page);
        }
        break;
      }
      case "sidebar-action": {
        let result;
        try {
          if (!layoutPlugin || event.sessionId !== state.sessionId) throw new Error("当前工作台或会话已切换");
          const { action, side = "right" } = event.args;
          const basic = ["open", "collapse", "list"];
          if (!["left", "right"].includes(side) || !(side === "left" ? basic :
              [...basic, "create", "select", "close"]).includes(action)) throw new Error("不支持此侧栏操作");
          const reveal = () => {
            detailsOpen = true;
            if (drawerMode()) sidebarOpen = false;
            selectPanel("");
          };
          if (side === "left" && action !== "list") {
            sidebarOpen = action === "open";
            applyLayout();
          } else if (side === "right" && action === "collapse" && detailsOpen) toggleDetails();
          else if (side === "right" && action === "open") {
            reveal();
            layoutPlugin.reopen();
          }
          const tabs = layoutPlugin.manage(event.args, reveal);
          result = {left_open:sidebarOpen, right_open:detailsOpen, tabs};
        } catch (error) {
          result = {error:error.message};
        }
        send("sidebar-result", {sessionId:event.sessionId, requestId:event.requestId, result});
        break;
      }
      case "file-panel-closed":
        layoutPlugin?.fileClosed(event);
        break;
      case "workspace-preview":
        agentWorkspace.preview(event);
        break;
      case "image-view":
        receiveImageView(event);
        break;
    }
  };
  send("ready");
});

function revealWorkspace() {
  const root = document.documentElement;
  if (!root.hasAttribute("data-opening") || !root.dataset.displayMode || !state || state.backdrop?.loading) return;
  const video = document.querySelector("video.hegimi-video-wallpaper");
  if (video && !video.error && !video.dataset.failed && video.readyState < HTMLMediaElement.HAVE_CURRENT_DATA) {
    video.addEventListener("loadeddata", revealWorkspace, { once: true });
    video.addEventListener("error", revealWorkspace, { once: true });
    video.addEventListener("playbackfailed", revealWorkspace, { once: true });
    return;
  }
  root.removeAttribute("data-opening");
}

function applyDisplayProfile(profile) {
  const modeChanged = document.documentElement.dataset.displayMode !== profile.displayMode;
  document.documentElement.dataset.displayMode = profile.displayMode;
  if (modeChanged && state?.chatgpt) publishOfficialState(OFFICIAL_CHATGPT_PANEL_ID, state.chatgpt);
  document.documentElement.toggleAttribute("data-reduced-motion", profile.reducedMotion === true);
  const density = Number(profile.density);
  const width = Number(profile.widthPx);
  if (!(density > 0 && width > 0)) return;
  const viewport = document.querySelector('meta[name="viewport"]');
  const scale = density / (window.devicePixelRatio || 1);
  const content = `width=${Math.round(width / density)},initial-scale=${scale},minimum-scale=${scale},maximum-scale=${scale},user-scalable=no`;
  if (viewport.content !== content) viewport.content = content;
}

function notice(message, error) {
  const output = $("notice");
  const surface = $("dialog").open ? $("dialog") : document.body;
  if (output.parentNode !== surface) surface.append(output);
  output.textContent = message;
  output.classList.toggle("error", !!error);
  output.hidden = false;
  clearTimeout(noticeTimer);
  noticeTimer = setTimeout(() => { output.hidden = true; }, 4800);
}

function applyLayout() {
  $("sidebar").hidden = !sidebarOpen;
  $("sidebar-scrim").hidden = !sidebarOpen || !drawerMode();
  $("history-button").setAttribute("aria-pressed", String(sidebarOpen));
  $("history-button").setAttribute("aria-expanded", String(sidebarOpen));
  document.querySelector(".aw-chat-toggle")?.setAttribute("aria-expanded", String(sidebarOpen));
  const inspector = $("inspector");
  if (!detailsOpen) cancelPageFade(inspector);
  inspector.hidden = !detailsOpen;
  $("workbench").classList.toggle("details-open", detailsOpen);
  const inWorkspace = !!activePlugin && detailsOpen && pluginExpanded;
  $("workspace-scrim").hidden = !detailsOpen || !floatingDetails.matches || inWorkspace;
  $("workbench").classList.toggle("plugin-expanded", inWorkspace);
  $("inspector").classList.toggle("plugin-expanded", inWorkspace);
  $("plugin-expand").setAttribute("aria-pressed", String(inWorkspace));
  $("plugin-expand").setAttribute("aria-label", inWorkspace ? "将插件收回侧面" : "在工作区打开插件");
  $("plugin-expand").title = $("plugin-expand").getAttribute("aria-label");
  $("details-toggle").setAttribute("aria-expanded", String(detailsOpen));
}

function toggleSidebar() {
  sidebarOpen = !sidebarOpen;
  applyLayout();
}

function toggleDetails() {
  detailsOpen = !detailsOpen;
  if (!detailsOpen) agentWorkspace.close();
  if (detailsOpen) { selectPanel(""); layoutPlugin?.reopen(); }
  else applyLayout();
}

function showDialog(kind, title, ...content) {
  pageUpdate = null;
  dialogKind = kind;
  const dialog = $("dialog");
  dialog.classList.remove("viewed-image-dialog");
  dialog.classList.toggle("skill-dialog", kind === "skills");
  $("dialog-title").textContent = title;
  $("dialog-content").replaceChildren(...content);
  if (dialog.open) return;
  lastFocus = document.activeElement;
  window.showAppWindow(dialog);
}

function fill(text) {
  const input = $("input");
  input.value = text;
  input.setSelectionRange(text.length, text.length);
  input.scrollTop = 0;
  updateComposer();
}

function messageNode(message) {
  const { role, text } = message;
  if (role === "image_views") return imageViewsNode(message, renderedSession);
  if (role === "assistant" && message.presentation?.length) {
    return renderReply(message, { make, button, icon, notice,
      visit: agentWorkspace.enabled("browser") ? agentWorkspace.visit : null,
      plan: agentWorkspace.enabled("goals") ? agentWorkspace.plan : null,
    });
  }
  const article = make("article", `message message-${role}`, role==="assistant"?"":text);
  if(role==="assistant")article.append(make("span","reply-plain",text));
  if (role === "user" && message.attachments?.length) article.append(imageViewsNode(message, renderedSession, "附带"));
  return article;
}

function toolActivityNode(item, sessionId) {
  const hasResult = item.messages.some((message) => message.role === "tool_result");
  const receipt = agentWorkspace.receipt(item, state.busy);
  const label = receipt?.label || `${hasResult ? "工具结果" : "运行工具"} · ${item.toolName || "命令"}`;
  const detail = make("details", "message message-tool");
  detail.dataset.activityId = `${sessionId}:${item.start}`;
  const summary = make("summary");
  const expand = icon("chevron");
  expand.classList.add("expand");
  if (receipt?.issue) detail.classList.add("act-warning");
  if (preferences.expand(!!receipt?.issue)) detail.open = true;
  summary.append(icon(receipt?.issue ? "detail" : hasResult ? "check" : "term"), make("span", "", label), expand);
  const body = make("div", "tool-activity");
  for (const message of item.messages) {
    const result = message.role === "tool_result";
    const title = result ? "原始输出" : message.toolArgs ? "请求" : "进度";
    const section = make("section", `tool-part ${result ? "tool-part-result" : "tool-part-call"}`);
    section.append(make("div", "tool-part-title", `${title} · ${message.toolName || "命令"}`));
    if (message.toolArgs) section.append(make("pre", "tool-args", message.toolArgs));
    if (message.text && (!message.toolArgs || !message.text.includes(message.toolArgs))) {
      section.append(make("pre", "tool-output", message.text));
    }
    body.append(section);
  }
  detail.append(summary, body);
  return detail;
}

function toolActivityItems(messages) {
  const items = [];
  const pending = [];
  messages.forEach((message, start) => {
    if (message.role === "tool") {
      const beginsCall = !!message.toolArgs || /^调用\s/.test(message.text || "");
      const last = pending.find(item=>message.callId ? item.callId === message.callId : item.toolName === message.toolName);
      if (beginsCall || !last) {
        const activity = { kind: "tool", start, messages: [message], toolName: message.toolName, callId: message.callId };
        items.push(activity);
        pending.push(activity);
      } else {
        last.messages.push(message);
      }
      return;
    }
    if (message.role === "tool_result") {
      const index = pending.findIndex(item=>message.callId ? item.callId === message.callId : item.toolName === message.toolName);
      if (index >= 0) {
        pending.splice(index,1)[0].messages.push(message);
      } else {
        items.push({ kind: "tool", start, messages: [message], toolName: message.toolName });
      }
      return;
    }
    if (message.role === "user" || message.role === "error") pending.length = 0;
    items.push({ kind: "message", start, messages: [message] });
  });
  return items;
}

function paintImageView(tile, item) {
  tile.replaceChildren();
  if (item?.image) {
    const image = make("img");
    image.alt = tile.dataset.title || "已查看的图片";
    image.src = item.image;
    const open = button("", (event) => {
      event.stopPropagation();
      if (!tile.isConnected) return;
      const full = make("img", "viewed-image-full");
      full.alt = image.alt;
      full.src = item.image;
      showDialog("viewed-image", image.alt, full);
      $("dialog").classList.add("viewed-image-dialog");
    }, "viewed-image-open");
    open.setAttribute("aria-label", `放大查看${image.alt}`);
    open.append(image);
    tile.append(open);
  } else tile.append(make("span", "", item?.error || "正在加载图片…"));
}

function imageViewsNode(message, sessionId, verb = "查看了") {
  const attachments = message.attachments || [];
  const detail = make("details", "message message-viewed-images");
  const summary = make("summary");
  const expand = icon("chevron");
  expand.classList.add("expand");
  summary.append(icon("image"), make("span", "", `${verb} ${attachments.length} 张图片`), expand);
  const list = make("div", "viewed-image-list");
  for (const attachment of attachments) {
    const tile = make("div", "viewed-image-tile");
    tile.dataset.attachmentId = String(attachment.id);
    tile.dataset.sessionId = sessionId;
    tile.dataset.title = attachment.title || "图片";
    list.append(tile);
  }
  detail.append(summary, list);
  detail.addEventListener("toggle", () => {
    if (!detail.open) return;
    for (const tile of list.children) {
      const id = tile.dataset.attachmentId;
      const key = JSON.stringify([sessionId, id]);
      const cached = imageViews.get(key);
      paintImageView(tile, cached);
      if (!cached && !pendingImageViews.has(key)) {
        pendingImageViews.add(key);
        send("load-image-view", { sessionId, attachmentId: id });
      }
    }
  });
  return detail;
}

function receiveImageView(event) {
  const id = String(event.attachmentId);
  const key = JSON.stringify([String(event.sessionId), id]);
  if (!pendingImageViews.delete(key)) return;
  const result = { image: /^data:image\//i.test(event.image || "") ? event.image : "", error: event.error || "图片不可用" };
  imageViews.set(key, result);
  for (const tile of document.querySelectorAll(".viewed-image-tile")) {
    if (tile.dataset.sessionId === String(event.sessionId) && tile.dataset.attachmentId === id) paintImageView(tile, result);
  }
}

function renderMessages(session, created) {
  const transcript = $("transcript");
  const container = $("messages");
  const sourceMessages = session?.messages || [];
  const messages = sourceMessages.flatMap((message, index) => {
    if(message.role==="assistant") message={...message,sourceIndex:index};
    const previous = sourceMessages[index - 1];
    if (message.role !== "assistant" || previous?.role !== "tool_result") return [message];
    const text = message.text || "";
    if (text === previous.text) return [];
    if ((previous.toolName === "window_list" && text === `当前窗口：\n${previous.text}`)
      || (previous.toolName === "app_list" && text === `本机应用：\n${previous.text}`)) return [];
    const lineBreak = text.indexOf("\n");
    if (previous.toolName === "agent_install" && lineBreak > 0) {
      const report = text.slice(0, lineBreak);
      const installSummary = report === "安装完成：所有目标均已通过真实校验。"
        || /^安装未全部成功（exit=-?\d+）：$/.test(report);
      if (installSummary && text.slice(lineBreak + 1) === (previous.text || "").trim()) {
        return [{ ...message, text: report, presentation: null }];
      }
    }
    return [message];
  });
  const nextId = String(session?.id || "");
  const switched = renderedSession !== nextId;
  const animateSwitch = !created && switched && !!renderedSession;
  const atBottom = transcript.scrollHeight - transcript.scrollTop - transcript.clientHeight < 80;
  if (switched) {
    if (dialogKind === "viewed-image") $("dialog").close();
    renderedSession = nextId;
    imageViews.clear();
    pendingImageViews.clear();
    messageKeys.length = 0;
    container.replaceChildren();
  }
  const items = toolActivityItems(messages);
  const flags = [pagePluginEnabled(sessionTools),agentWorkspace.enabled("goals"), agentWorkspace.enabled("browser"), agentWorkspace.enabled("journal")].join();
  const keys = items.map((item) => `${flags}:${item.kind}:${item.kind === "tool" && !item.messages.some(m => m.role === "tool_result") && state.busy}:${JSON.stringify(item.messages)}`);
  const openActivities = new Set(
    [...container.querySelectorAll("details.message-tool[open][data-activity-id]")]
      .map((detail) => detail.dataset.activityId),
  );
  const focusedActivity = document.activeElement?.closest("summary")?.parentElement?.dataset.activityId;
  let shared = 0;
  while (shared < keys.length && keys[shared] === messageKeys[shared]) shared++;
  while (container.children.length > shared) container.lastElementChild.remove();
  messageKeys.length = shared;
  for (let index = shared; index < keys.length; index++) {
    const item = items[index];
    const node = item.kind === "tool" ? toolActivityNode(item, nextId) : messageNode(item.messages[0]);
    const message=item.messages[0];
    if(message.role==="assistant" && pagePluginEnabled(sessionTools))
      decorateReply({make,button,icon,send,notice,confirmAction},node,session,message.sourceIndex);
    if (openActivities.has(node.dataset.activityId)) node.open = true;
    if(!switched && node.classList.contains("message-assistant") && !$("turn-progress").querySelector(".reply-stream"))
      node.classList.add("reply-enter");
    container.append(node);
    if (focusedActivity && focusedActivity === node.dataset.activityId) {
      node.querySelector("summary").focus({ preventScroll: true });
    }
    messageKeys.push(keys[index]);
  }
  $("welcome").hidden = !state || messages.length !== 0;
  if ((switched || (atBottom && preferences.follow())) && shared < keys.length) transcript.scrollTop = transcript.scrollHeight;
  if (animateSwitch) {
    leaving?.cancel();
    leaving=null;
    revealPage($("message-column"));
  }
}

function renderTurn(session) {
  const progress = $("turn-progress");
  const transcript = $("transcript");
  const pinned = transcript.scrollHeight - transcript.scrollTop - transcript.clientHeight < 56;
  const text = session?.partial || "";
  progress.hidden = !session?.busy || (!text && !!$("running-summary").textContent);
  progress.classList.toggle("turn-waiting", !text);
  streamReply(progress,session);
  if (pinned && session?.busy) transcript.scrollTop = transcript.scrollHeight;
}

let leaving;
function switchConversation(id) {
  if (agentSettings.visible) agentSettings.close();
  if (layoutPlugin?.singlePage || document.querySelector(".workspace").clientWidth < 755) agentWorkspace.close();
  const transcript = $("transcript");
  if (id && id === String(state?.sessionId)) {
    cancelPageFade(transcript);
    return;
  }
  leaving?.cancel();
  const root=document.documentElement;
  if (id && root.dataset.prefMotion!=="reduce" && !root.hasAttribute("data-reduced-motion") &&
      !matchMedia("(prefers-reduced-motion:reduce)").matches) {
    leaving=$("message-column").animate([{opacity:1},{opacity:.15,offset:.40},{opacity:1}],{duration:210});
  }
  if (id) send("select-session", { id });
  else send("new-session");
}

const updateMeter=turnMeter({$,make,getState:()=>state});
const projectList = installProjects({showSidebar:toggleSidebar,confirmAction,renderSessions,$,button,icon,make,send,notice,inputField,showDialog,getState:()=>state});

function revealNewSession(id) {
  const row = $("session-list").querySelector(".session-row[aria-current=true]");
  const item = row?.closest(".session-item") || row;
  const root = document.documentElement;
  const finish = () => {
    if (state.sessionId === id && drawerMode() && sidebarOpen) toggleSidebar();
  };
  if (!item?.getClientRects().length || root.dataset.prefMotion==="reduce" ||
      root.hasAttribute("data-reduced-motion") || matchMedia("(prefers-reduced-motion:reduce)").matches) {
    finish();
    return;
  }
  item.scrollIntoView({block:"nearest",inline:"nearest"});
  const pop = item.animate([
    {opacity:0,transform:"translateY(-5px) scale(.94)"},
    {opacity:1,transform:"translateY(0) scale(1.012)",offset:.72},
    {opacity:1,transform:"none"}
  ],{duration:210,easing:"cubic-bezier(.2,0,0,1)"});
  pop.onfinish = finish;
  pop.oncancel = finish;
}

function renderSessions() {
  const search = $("search").value.toLocaleLowerCase().trim();
  const sessionList = $("session-list");
  const entries = (state?.sessions || []).filter((session) => session.title.toLocaleLowerCase().includes(search));
  const currentId = String(state?.sessionId ?? "");
  sessionList.dataset.active = currentId;
  const key = JSON.stringify([currentId, search, state?.projects, !!layoutPlugin, entries.map(({ id, title, subagent, busy, projectId }) => [id, title, subagent, busy, projectId])]);
  if (sessionList.dataset.rendered === key) return;
  sessionList.dataset.rendered = key;
  const rows = entries.map((session) => {
    const id = String(session.id);
    const row = button("", () => {
      switchConversation(id);
      if (drawerMode() && sidebarOpen) toggleSidebar();
    }, "session-row");
    row.append(make("span", "", session.title));
    if (session.subagent) row.classList.add("child-session-row");
    if (currentId === id) row.setAttribute("aria-current", "true");
    if (session.busy) {
      const spinner = make("span", "session-running");
      spinner.setAttribute("aria-label", "正在运行");
      row.append(spinner);
    }
    return row;
  });
  if (layoutPlugin && state?.projects) return projectList.render(entries,rows,search);
  if (search && !rows.length) rows.push(make("div", "session-empty", "没有匹配的会话"));
  sessionList.replaceChildren(...rows);
}

function modelConnected(snapshot) {
  return snapshot.config.connected === true;
}

function updateComposer() {
  const busy = !!state?.busy;
  const session = activeSession();
  const pending = session?.pendingImages || [];
  const imagesAllowed = !!state && modelConnected(state) && state.config.imageInput === true;
  const sessionId = String(state?.sessionId ?? "");
  const steer = busy && !pending.length && !!$("input").value.trim() && !/^\/tool\s/i.test($("input").value.trim());
  $("send").disabled = !state || (busy && !steer) || pendingSends.has(sessionId) || !!session?.pendingImageLoading
    || (!pending.length && !$("input").value.trim()) || (pending.length > 0 && !imagesAllowed);
  $("send").hidden = busy && !steer;
  $("send").setAttribute("aria-label",busy ? "补充当前任务" : "发送");
  $("send").title = $("send").getAttribute("aria-label");
  $("stop").hidden = !busy;

  const attachments = $("composer-attachments");
  const key = JSON.stringify([sessionId, pending]);
  if (attachments.dataset.rendered === key) return;
  attachments.dataset.rendered = key;
  attachments.hidden = !pending.length;
  attachments.replaceChildren(...pending.map(({ id, title }) => {
    const name = title || "图片";
    const remove = button("", () => send("remove-user-image", { sessionId, attachmentId: String(id) }), "icon-button");
    remove.setAttribute("aria-label", `移除 ${name}`);
    remove.append(icon("close"));
    const chip = make("div", "composer-attachment");
    chip.append(icon("image"), make("span", "", name), remove);
    return chip;
  }));
}

const updateContextRing = installContextBubble(make);

function update(next) {
  const prev = state;
  if (String(prev?.sessionId) !== String(next.sessionId)) {
    if (prev?.sessionId) drafts.set(String(prev.sessionId), $("input").value);
    $("input").value = drafts.get(String(next.sessionId)) || "";
  }
  state = next;
  refreshQuota();
  refreshShortcuts();
  preferences.update(next, prev);
  approval(next);
  questions(next);
  effort.update(next,prev);
  refreshLayoutPlugin();
  pageUpdate?.("state");
  const session = activeSession();
  $("title").textContent = session?.title || "新聊天";
  modelPicker.update(next, prev);
  updateContextRing(next.contextUsage);
  const created = !!session && next.createdSessionId === session.id && prev?.sessionId !== session.id;
  if (created) {
    $("search").value = "";
    projectList.reveal(session.projectId || "default");
  }
  renderSessions();
  if (created) revealNewSession(session.id);
  agentWorkspace.update(next);
  refreshAgents(next);
  renderMessages(session, created);
  updateMeter(pagePluginEnabled({id:"official-composer"}) ? session : null);
  const summary = $("running-summary");
  const report = runningSummary(next, session);
  summary.hidden = !report;
  if (summary.textContent !== report) summary.textContent = report;
  renderTurn(session);
  updateComposer();
  agentProfiles.render();
  if (JSON.stringify(next.plugins) !== JSON.stringify(prev?.plugins)) {
    syncPlugins(next.plugins);
    if (pagePlugins.some(({module}) => module.id === dialogKind && !pagePluginEnabled(module))) $("dialog").close();
    if (dialogKind === "quick") showQuickActions();
    if (dialogKind === "session") showSessionMenu();
  }
  publishOfficialStates();
  if (agentSettings.visible) agentSettings.update(next, prev);
  if (dialogKind === "mcp" && JSON.stringify(next.mcp) !== JSON.stringify(prev?.mcp)) showMcp();
  if (dialogKind === "market" && (JSON.stringify(next.marketPlugins) !== JSON.stringify(prev?.marketPlugins) || next.marketStatus !== prev?.marketStatus)) showPluginMarket(false);
}

function rowTitle(title, subtitle, handler) {
  const row = button("", handler, "row-title");
  row.append(make("strong", "", title));
  if (subtitle) row.append(make("small", "", subtitle));
  return row;
}

function showSkills() {
  if (!state) return;
  if (!pagePluginEnabled({id:"official-skills"})) return notice("请在插件管理中启用技能库",true);
  pageUpdate = renderSkills();
}

function renderSkills(body, initialTab) {
  return skillsPage({make,button,icon,send,getState:()=>state,showDialog,showPlugins,initialTab,
    showTools,showPlugin,editMcp,openSettings:id=>agentSettings.open(id),showMcp,showPluginMarket,editSkill,confirmAction,fill,body,backToChat:()=>agentSettings.close()});
}

function editSkill(skill) {
  const back=agentSettings.visible && document.querySelector(".settings-page .skill-center")
    ? ()=>$("dialog").close() : showSkills;
  const title = inputField(skill?.title);
  const description = inputField(skill?.description);
  const instructions = make("textarea");
  instructions.value = skill?.instructions || "";
  showDialog("edit-skill", skill ? "编辑技能" : "创建技能", field("名称", title), field("简介", description), field("使用说明", instructions), controls(
    button("返回技能库", back),
    button("保存技能", () => {
      if (!title.value.trim() || !instructions.value.trim()) {
        notice("填写技能名称和使用说明。", true);
        return;
      }
      send("save-skill", { id: skill?.id || "", title: title.value.trim(), description: description.value.trim(), instructions: instructions.value.trim() });
      back();
    }, "small primary"),
  ));
}

function showConfig() {
  agentSettings.open("general");
}

function confirmAction(title, text, callback) {
  showDialog("confirm", title, make("p", "", text), controls(button("取消", () => $("dialog").close()), button(title, () => {
    callback();
    $("dialog").close();
  }, "small danger")));
}

// Only bundled modules get these hooks. Installed packages remain in sandboxed frames.
const pagePlugins = [
  { module: commands, menu: "quick", title: "自定义命令" },
  { module: sessionTools, menu: "session", title: "会话分支与摘录" },
];

function pagePluginEnabled(module) {
  return state?.plugins.some(p => p.official && p.id === module.id && p.enabled);
}

function pagePluginHost(module) {
  const key = "hegimi.plugin." + module.id;
  return {
    make, button, icon, controls, field, inputField, notice, getSession: activeSession,
    hasDestination: key => {
      if (key === "plan") return agentWorkspace.enabled("goals") && pagePluginEnabled({id:"official-tool-access"});
      return agentWorkspace.enabled(key === "goal" ? "goals" : key);
    },
    navigate(key, args) {
      if (!pagePluginEnabled(module)) return;
      if ($("dialog").open) {
        $("dialog").addEventListener("close", () => pagePluginHost(module).navigate(key, args), { once: true });
        $("dialog").close();
        return;
      }
      if (key === "goal") agentWorkspace.goal(args);
      else openAction(key);
    },
    onUpdate: update => { pageUpdate = update; },
    getInput: () => $("input").value, focus: () => $("input").focus(),
    close: () => $("dialog").close(),
    showDialog: (_, title, ...nodes) => showDialog(module.id, title, ...nodes),
    fill: text => { if (pagePluginEnabled(module)) fill(text); },
    readData: () => JSON.parse(localStorage.getItem(key)),
    writeData(value) {
      if (!pagePluginEnabled(module)) throw new Error("插件已停用");
      localStorage.setItem(key, JSON.stringify(value));
    },
    fork(sessionId, endExclusive, title) {
      if (pagePluginEnabled(module)) send("plugin-session-copy", { pluginId: module.id, sessionId, endExclusive, title });
    },
  };
}

function pluginActions(menu, id) {
  return pagePlugins.filter(p => (id ? id === p.module.id : menu === p.menu) && pagePluginEnabled(p.module))
    .map(({module, title}) => button(title, () => {
      if (pagePluginEnabled(module)) module.open(pagePluginHost(module));
    }));
}

function showSessionMenu() {
  const session = activeSession();
  const rows = [button("新聊天", () => { $("dialog").close(); switchConversation(); })];
  if (session) {
    rows.push(...pluginActions("session"));
    rows.push(button("创建子代理对话", agentProfiles.showSpawn));
    rows.push(button("重命名", () => {
      const title = inputField(session.title);
      showDialog("rename", "重命名会话", field("会话名称", title), controls(button("保存", () => {
        if (!title.value.trim()) return;
        send("rename-session", { id: String(session.id), title: title.value.trim() });
        $("dialog").close();
      }, "small primary")));
    }));
    const reply = session.messages.filter((message) => message.role === "assistant").at(-1);
    if (reply) rows.push(button("复制最近回复", () => {
      const selection = make("textarea");
      selection.value = reply.text;
      $("dialog-content").append(selection);
      selection.select();
      notice(document.execCommand("copy") ? "已复制回复" : "复制失败", false);
      selection.remove();
      $("dialog").close();
    }));
    rows.push(button("删除会话", () => confirmAction("删除会话", `删除「${session.title}」及其记录？`, () => {
      send("delete-session", { id: String(session.id) });
    }), "small danger"));
  }
  showDialog("session", "会话选项", controls(...rows));
}

function showTools() {
  if (!state) return;
  toolLibrary({make,button,controls,showDialog,inputField,getState:()=>state,openSettings:id=>agentSettings.open(id),
    fill,close:()=>$("dialog").close(),showMcp});
}

function showQuickActions() {
  const items = [
    ["配置运行环境", "安装 ASL Linux、OpenCode 和 ASW，并创建 PCL2 桌面应用"],
    ["查看环境状态", "查看环境状态"], ["列出应用", "列出本机应用"],
    ["列出窗口", "列出已打开的窗口"], ["窗口截图", "截取窗口 "],
  ];
  const menu = pagePluginEnabled(commands) ? [commandMenu(pagePluginHost(commands))] : [];
  showDialog("quick", "快捷操作", ...menu, controls(...pluginActions("quick"), ...items.map(([title, text]) => button(title, () => {
    $("dialog").close();
    fill(text);
  }))));
}

const pluginTemplate = {
  id: "text-stats",
  name: "文字统计",
  version: "1.0.0",
  description: "统计文字和行数，提供独立的统计面板。",
  theme: { accent: "#559994", bubble: "#245b58" },
  html: '<label>输入文字 <textarea id="sample" rows="4"></textarea></label><output id="stats"></output>',
  script: `function stats(text) {
  return { characters: Array.from(text).length, lines: text ? text.split(/\\n/).length : 0 };
}
neko.registerTool("count", ({ text }) => stats(text || ""));
const sample = document.getElementById("sample");
sample.addEventListener("input", () => {
  const { characters, lines } = stats(sample.value);
  document.getElementById("stats").textContent = characters + " 个字符 · " + lines + " 行";
});`,
  tools: [{ name: "count", description: "统计字符和行数。", parameters: { type: "object", properties: { text: { type: "string" } }, required: ["text"] } }],
};

function pluginDestination(plugin) {
  if (plugin.id === officialModelProvider.id) {
    return { group: "模型供应商", label: "添加连接", open: () => agentSettings.open("providers", plugin.id) };
  }
  const source = state.models.providers.find(p => p.plugin === plugin.id);
  if (source && !source.enabled) return { group: "模型供应商", address: source.endpoint };
  if (plugin.id === OFFICIAL_CHATGPT_PANEL_ID) return { group: "模型供应商", label: "连接方式", open: () => agentSettings.open("providers", plugin.id) };
  if (source) {
    const manage = source.connected && source.items.length > 0;
    return { group: "模型供应商", address: source.endpoint, label: manage ? "模型" : source.connected ? "编辑" : "连接",
      open: () => agentSettings.open(manage ? "models" : "providers", source.id) };
  }
  const entry = agentWorkspace.moduleFor(plugin.id);
  if (entry) return { group: "工作区", label: "打开", open: () => {
    $("dialog").close();
    agentWorkspace.open(entry.key);
  } };
  return { group: plugin.official ? "内置工具" : "已安装" };
}

function showPlugins() {
  if (!state) return;
  const search = inputField("", "search");
  search.placeholder = "搜索插件名称、供应商或功能";
  search.setAttribute("aria-label", "搜索插件");
  const box = make("label", "provider-search");
  box.append(icon("search"), search);
  const list = make("div", "plugin-results");
  const install = controls(
    button("从文件安装", () => send("pick-plugin"), "small primary"),
    button("从链接安装", showPluginUrl),
    button("创建插件", editPlugin),
    button("插件市场", () => showPluginMarket(true)),
  );
  let previous;
  function render() {
    const query = search.value.trim().toLocaleLowerCase();
    const items = state.plugins.map(plugin => [plugin, pluginDestination(plugin)]);
    const signature = JSON.stringify([query, items.map(([p, d]) => [p.id, p.name, p.version, p.description, p.enabled, d.label, d.address])]);
    if (previous === signature) return;
    previous = signature;
    const before = list.scrollTop;
    const focused = document.activeElement?.closest("[data-plugin-row]")?.dataset.pluginRow;
    list.replaceChildren();
    for (const group of ["工作区", "模型供应商", "已安装", "内置工具"]) {
      const visible = items.filter(([p, d]) => d.group === group &&
        [group, p.name, p.id, p.description, d.address].join(" ").toLocaleLowerCase().includes(query));
      if (!visible.length) continue;
      const section = make("section", "list");
      section.append(make("h4", "", group + " · " + visible.length));
      for (const [plugin, destination] of visible) {
        const row = make("div", "list-item");
        row.dataset.pluginRow = plugin.id;
        const detail = plugin.description || destination.address || plugin.version;
        row.append(rowTitle(plugin.name, detail, () => showPlugin(plugin)));
        if (plugin.enabled && destination.open) row.append(button(destination.label, destination.open, "small plugin-jump"));
        const toggle = button(plugin.enabled ? "停用" : "启用",
          () => send("toggle-plugin", { id: plugin.id, enabled: !plugin.enabled }));
        toggle.title = plugin.name;
        toggle.setAttribute("aria-label", toggle.textContent + plugin.name);
        row.append(toggle);
        section.append(row);
        if (focused === plugin.id) queueMicrotask(() => toggle.focus({ preventScroll: true }));
      }
      list.append(section);
    }
    if (!list.childElementCount) list.append(make("p", "muted", "没有匹配的插件"));
    list.scrollTop = before;
  }
  search.oninput = render;
  showDialog("plugins", "插件管理", box, list, install);
  pageUpdate = render;
  render();
}

function showPlugin(plugin) {
  const entries = plugin.tools.map((tool) => plugin.official ? tool.name : `plugin_${plugin.id.replaceAll("-", "_")}_${tool.name}`);
  const features = [];
  const destination = pluginDestination(plugin);
  if (destination.address) features.push("模型服务 · " + destination.address);
  if (plugin.html) features.push(isOfficialPanel(plugin) ? "运行状态侧栏" : "独立面板");
  if (Object.keys(plugin.theme).length) features.push("工作台主题");
  if (entries.length) features.push(`工具 ${entries.join("、")}`);
  const actions = [button("返回插件列表", showPlugins)];
  if (plugin.enabled && destination.open) actions.push(button(destination.label, destination.open, "small primary"));
  if (plugin.official) actions.push(...pluginActions(null, plugin.id));
  if (plugin.enabled && plugin.html && !isOfficialPanel(plugin)) actions.push(button("打开面板", () => {
    $("dialog").close();
    openPanel(plugin.id);
  }, "small primary"));
  if (plugin.canRollback) actions.push(button("恢复上一版本", () => {
    send("rollback-plugin", { id: plugin.id }); showPlugins();
  }));
  if (!plugin.official) actions.push(button("卸载", () => confirmAction("卸载插件", `卸载「${plugin.name}」？`, () => {
    send("remove-plugin", { id: plugin.id });
  }), "small danger"));
  showDialog("plugin", plugin.name, make("p", "muted", plugin.description), make("p", "", features.join("\n")), controls(...actions));
}

function showMcp() {
  const list = make("div", "list");
  for (const server of state.mcp || []) {
    const row = make("div", "list-item");
    row.append(rowTitle(server.id, `${server.url} · ${server.status}`, () => editMcp(server)));
    row.append(button("检查", () => send("check-mcp", { id: server.id })), button("删除", () => send("remove-mcp", { id: server.id })));
    list.append(row);
  }
  showDialog("mcp", "MCP 服务器", list, controls(button("添加服务器", () => editMcp()), button("返回工具", showTools)));
}
function editMcp(server) {
  const id = inputField(server?.id || "");
  const url = inputField(server?.url || "", "url");
  const token = inputField("", "password");
  token.placeholder = server?.hasToken ? "已保存，留空保留" : "可选，仅 HTTPS";
  id.placeholder = "例如 local_tools"; url.placeholder = "https://example.com/mcp";
  showDialog("edit-mcp", "配置 MCP 服务器", field("服务器 ID", id), field("Streamable HTTP 地址", url), field("Bearer 令牌", token), controls(
    button("返回", showMcp), button("保存并检查", () => {
      if (!id.value.trim() || !url.value.trim()) return;
      send("save-mcp", { id: id.value.trim(), url: url.value.trim(), token: token.value.trim() }); showMcp();
    }, "small primary")));
}
function showPluginMarket(load) {
  const list = make("div", "list");
  for (const plugin of state.marketPlugins || []) {
    const row = make("div", "list-item");
    row.append(rowTitle(plugin.name || plugin.id, [plugin.version, plugin.description, plugin.author].filter(Boolean).join(" · "), () => {}));
    row.append(button("安装", () => send("install-market-plugin", { id: plugin.id, version: plugin.version, url: plugin.url })));
    list.append(row);
  }
  showDialog("market", "插件市场", make("p", "muted", state.marketStatus || "与应用市场使用同一目录"), list,
    controls(button("返回", showPlugins), button("刷新", () => send("load-plugin-market")), button("提交插件审核", () => send("submit-plugin"))));
  if (load) send("load-plugin-market");
}

function showPluginUrl() {
  const url = inputField("", "url");
  url.placeholder = "https://…/plugin.zip";
  showDialog("plugin-url", "从链接安装插件", field("HTTPS 下载地址", url), controls(button("返回", showPlugins), button("安装", () => {
    if (!url.value.trim()) return;
    send("install-plugin-url", { url: url.value.trim() });
    showPlugins();
  }, "small primary")));
}

function editPlugin() {
  const textarea = make("textarea", "code-input");
  textarea.value = JSON.stringify(pluginTemplate, null, 2);
  textarea.rows = 12;
  textarea.spellcheck = false;
  showDialog("edit-plugin", "创建插件", field("插件 JSON", textarea), controls(button("返回", showPlugins), button("安装插件", () => {
    let manifest;
    try { manifest = JSON.parse(textarea.value); } catch (error) {
      notice(`JSON 格式有误 · ${error.message}`, true);
      return;
    }
    if (!manifest || Array.isArray(manifest) || typeof manifest !== "object") {
      notice("插件清单应为一个 JSON 对象。", true);
      return;
    }
    send("install-plugin-text", { package: manifest });
    showPlugins();
  }, "small primary")));
}

function destroyStaged(id, instance) {
  if (stagedFrames.get(id) === instance) stagedFrames.delete(id);
  clearTimeout(instance.timer);
  for (const callId of instance.pending.keys()) send("plugin-result", { callId, result: "插件初始化失败或已取消" });
  instance.port?.close();
  instance.frame.remove();
}

function createFrame(plugin, fingerprint, requestId, mode) {
  const officialKind = officialPanelKind(plugin);
  const frameClass = officialKind === "linux" ? "official-linux-frame"
    : officialKind === "activity" ? "official-activity-frame"
    : officialKind === "chatgpt" ? "official-chatgpt-frame"
    : officialKind === "extensions" ? "official-chatgpt-frame" : "plugin-frame";
  const frame = make("iframe", frameClass);
  frame.setAttribute("sandbox", "allow-scripts");
  frame.setAttribute("referrerpolicy", "no-referrer");
  frame.title = plugin.name;
  frame.hidden = true;
  frame.src = "plugin-frame.html";
  const instance = { frame, fingerprint, plugin, requestId, mode, port: null, ready: false, pending: new Map(), timer: null };
  const fail = (reason) => {
    if (stagedFrames.get(plugin.id) !== instance) return;
    failedPlugins.set(plugin.id, fingerprint);
    destroyStaged(plugin.id, instance);
    if (mode === "transaction") send("plugin-stage-result", { requestId, success: false, error: String(reason) });
    else {
      send("plugin-sync-result", { pluginId: plugin.id, requestId, success: false, error: String(reason) });
      notice(`插件 ${plugin.name} 更新失败：${reason}`, true);
    }
  };
  instance.timer = setTimeout(() => fail("初始化超时"), 20000);
  frame.addEventListener("load", () => {
    if (stagedFrames.get(plugin.id) !== instance) return;
    const channel = new MessageChannel();
    instance.port = channel.port1;
    instance.port.onmessage = ({ data }) => {
      const staged = stagedFrames.get(plugin.id) === instance;
      const active = frames.get(plugin.id) === instance;
      if (!staged && !active) return;
      if (data.type === "ready" && staged) {
        if (data.success !== true) return fail(data.error || "初始化失败");
        clearTimeout(instance.timer);
        instance.ready = true;
        if (mode === "transaction") send("plugin-stage-result", { requestId, success: true });
        else send("plugin-sync-ready", { pluginId: plugin.id, requestId });
      } else if (active && data.type === "result" && instance.pending.delete(data.callId)) {
        send("plugin-result", { callId: data.callId, result: typeof data.result === "string" ? data.result : "插件返回格式错误" });
      } else if (active && data.type === "search" && instance.pending.has(data.callId)) {
        send("plugin-search", { pluginId: plugin.id, callId: data.callId, requestId: data.requestId, query: data.query });
      } else if (active && !activationReceipts.has(instance.requestId) && officialKind && data.type === "official-panel-action") {
        if (officialKind === "linux" && data.action === "linux-setup") send("plugin-linux-setup");
        else if (officialKind === "activity" && data.action === "open-tools") showTools();
        else if (officialKind === "chatgpt" && typeof data.action === "string")
          send("plugin-chatgpt-action", { operation: data.action, params: data.params });
        else if (officialKind === "extensions" && typeof data.action === "string")
          send("plugin-extensions-action", { operation: data.action, params: data.params });
      } else if (active && officialKind && data.type === "official-panel-size" && Number.isFinite(data.height)) {
        instance.frame.style.height = `${Math.max(40, Math.min(officialKind === "chatgpt" || officialKind === "extensions" ? 600 : 220, Math.ceil(data.height)))}px`;
      }
    };
    frame.contentWindow.postMessage({ type: "neko-plugin-init", html: plugin.html, script: plugin.script,
      theme: plugin.theme, declaredTools: plugin.tools.map((tool) => tool.name),
      officialPanel: !!officialKind, officialPanelKind: officialKind }, "*", [channel.port2]);
  }, { once: true });
  stagedFrames.set(plugin.id, instance);
  (officialKind ? $(OFFICIAL_PANEL_SLOTS[plugin.id]) : $("plugin-panel")).append(frame);
}

function promoteStaged(id, instance) {
  if (stagedFrames.get(id) !== instance || !instance.ready) return false;
  const old = frames.get(id);
  const oldPlugin = livePlugins.get(id);
  const oldHidden = old?.frame.hidden;
  const oldActive = activePlugin;
  try {
    if (old) old.frame.hidden = true;
    if (instance.plugin.enabled) {
      frames.set(id, instance);
      livePlugins.set(id, instance.plugin);
    } else {
      frames.delete(id);
      livePlugins.delete(id);
    }
    renderPluginUi();
  } catch (error) {
    if (old) {
      frames.set(id, old);
      old.frame.hidden = oldHidden;
    } else frames.delete(id);
    if (oldPlugin) livePlugins.set(id, oldPlugin);
    else livePlugins.delete(id);
    activePlugin = oldActive;
    instance.frame.hidden = true;
    try { renderPluginUi(); } catch (_) { /* Preserve the previous frame. */ }
    throw error;
  }
  stagedFrames.delete(id);
  clearTimeout(instance.timer);
  activationReceipts.set(instance.requestId, { id, instance, old, oldPlugin, oldHidden, oldActive });
  if (instance.plugin.enabled) {
    for (const request of instance.pending.values()) instance.port.postMessage(request);
  }
  failedPlugins.delete(id);
  return true;
}

function finalizeActivation(requestId) {
  const receipt = activationReceipts.get(requestId);
  if (!receipt) return;
  activationReceipts.delete(requestId);
  if (receipt.old) destroyFrame(receipt.id, receipt.old);
  if (!receipt.instance.plugin.enabled) {
    receipt.instance.port?.close();
    receipt.instance.frame.remove();
  }
  publishOfficialStates();
}

function restoreActivation(requestId, id) {
  const receipt = activationReceipts.get(requestId);
  if (!receipt || receipt.id !== id) return false;
  activationReceipts.delete(requestId);
  const { instance, old, oldPlugin, oldHidden, oldActive } = receipt;
  if (instance.plugin.enabled && frames.get(id) !== instance) return false;
  if (!instance.plugin.enabled && frames.has(id)) return false;
  if (old) {
    frames.set(id, old);
    old.frame.hidden = oldHidden;
  } else frames.delete(id);
  if (oldPlugin) livePlugins.set(id, oldPlugin);
  else livePlugins.delete(id);
  activePlugin = oldActive;
  instance.port?.close();
  instance.frame.remove();
  renderPluginUi();
  return true;
}

function stagePlugin(requestId, plugin) {
  const previous = stagedFrames.get(plugin.id);
  if (previous) cancelStaged(plugin.id, previous, "候选已被替换");
  const fingerprint = JSON.stringify([plugin.version, plugin.name, plugin.description, plugin.html, plugin.script, plugin.theme, plugin.webSearch, plugin.tools, plugin.provider]);
  createFrame(plugin, fingerprint, requestId, "transaction");
}

function activatePlugin(requestId, id) {
  const instance = stagedFrames.get(id);
  let success = false;
  let error = "候选已失效";
  try { success = !!instance && instance.requestId === requestId && promoteStaged(id, instance); }
  catch (failure) { error = `插件激活失败：${failure.message || failure}`; }
  send("plugin-activate-result", { requestId, success, error: success ? "" : error });
}

function cancelStaged(id, instance, error) {
  if (instance.mode === "sync") send("plugin-sync-result", { pluginId: id, requestId: instance.requestId, success: false, error });
  else send("plugin-stage-result", { requestId: instance.requestId, success: false, error });
  destroyStaged(id, instance);
}

function activateSynchronizedPlugin(requestId, id) {
  const instance = stagedFrames.get(id);
  let success = false;
  let error = "候选已失效";
  try { success = !!instance && instance.mode === "sync" && instance.requestId === requestId && promoteStaged(id, instance); }
  catch (failure) {
    error = `插件激活失败：${failure.message || failure}`;
    if (instance && stagedFrames.get(id) === instance) {
      failedPlugins.set(id, instance.fingerprint);
      destroyStaged(id, instance);
    }
    notice(error, true);
  }
  send("plugin-sync-result", { pluginId: id, requestId, success, plugin: success ? instance.plugin : null,
    error: success ? "" : error });
}

function syncPlugins(plugins) {
  const enabled = plugins.filter((plugin) => plugin.enabled && (!plugin.official || isOfficialPanel(plugin)));
  const desired = new Set(enabled.map((plugin) => plugin.id));
  for (const [id, instance] of stagedFrames) if (!desired.has(id) && instance.mode === "sync") cancelStaged(id, instance, "插件已停用或删除");
  for (const [id, instance] of frames) {
    if (!desired.has(id)) {
      destroyFrame(id, instance); livePlugins.delete(id); failedPlugins.delete(id);
      send("plugin-runtime-remove", { pluginId: id });
    }
  }
  for (const plugin of enabled) {
    const fingerprint = JSON.stringify([plugin.version, plugin.name, plugin.description, plugin.html, plugin.script, plugin.theme, plugin.webSearch, plugin.tools, plugin.provider]);
    const old = frames.get(plugin.id);
    const staged = stagedFrames.get(plugin.id);
    if (old?.fingerprint === fingerprint) {
      if (staged && staged.mode === "sync") cancelStaged(plugin.id, staged, "插件已恢复当前版本");
      livePlugins.set(plugin.id, plugin);
      continue;
    }
    if (staged?.mode === "transaction" || staged?.fingerprint === fingerprint || failedPlugins.get(plugin.id) === fingerprint) continue;
    if (staged) cancelStaged(plugin.id, staged, "候选已被替换");
    const requestId = `sync-${++pluginSyncSequence}`;
    send("plugin-sync-start", { pluginId: plugin.id, requestId });
    createFrame(plugin, fingerprint, requestId, "sync");
  }
  for (const id of failedPlugins.keys()) if (!desired.has(id)) failedPlugins.delete(id);
  renderPluginUi();
}

function renderPluginUi() {
  const installedOrder = new Map((state?.plugins || []).map((plugin, index) => [plugin.id, index]));
  const enabled = Array.from(livePlugins.values()).sort((left, right) => {
    const a = left.name.toLowerCase();
    const b = right.name.toLowerCase();
    return a < b ? -1 : a > b ? 1 : (installedOrder.get(left.id) ?? Infinity) - (installedOrder.get(right.id) ?? Infinity);
  });
  const theme = Object.assign({}, ...enabled.map((plugin) => plugin.theme));
  for (const [key, token] of Object.entries(themeKeys)) {
    const value = theme[key];
    if (typeof value === "string" && /^#(?:[0-9a-f]{3}|[0-9a-f]{6}|[0-9a-f]{8})$/i.test(value)) document.documentElement.style.setProperty(token, value);
    else document.documentElement.style.removeProperty(token);
  }
  if (!enabled.some((plugin) => plugin.id === activePlugin && plugin.html)) activePlugin = "";
  const panels = enabled.filter((plugin) => plugin.html && !isOfficialPanel(plugin));
  const shortcut = (plugin) => {
    const row = button("", () => openPanel(plugin.id), "plugin-shortcut");
    row.dataset.plugin = plugin.id;
    row.append(icon("plugin"), make("span", "", plugin.name));
    return row;
  };
  $("plugin-shortcuts").replaceChildren(...panels.map(shortcut));
  $("inspector-plugin-list").replaceChildren(...panels.map(shortcut));
  $("sidebar-plugins").hidden = !panels.length;
  $("inspector-plugins").hidden = !panels.length;
  for (const [id, slot] of Object.entries(OFFICIAL_PANEL_SLOTS)) $(slot).hidden = !frames.has(id);
  if (!frames.has(OFFICIAL_CHATGPT_PANEL_ID) && $("openai-account").open) $("openai-account").close();
  selectPanel(activePlugin, false);
}

function destroyFrame(id, instance) {
  for (const callId of instance.pending.keys()) send("plugin-result", { callId, result: "插件已停用或更新" });
  instance.port?.close();
  instance.frame.remove();
  if (frames.get(id) === instance) frames.delete(id);
}

function selectPanel(id, reveal = true) {
  activePlugin = id;
  const plugin = livePlugins.get(id);
  $("inspector-title").textContent = plugin?.name || "Androiddesktop";
  $("runtime-details").hidden = !!plugin;
  $("plugin-panel").hidden = !plugin;
  $("plugin-expand").hidden = !plugin;
  if (!plugin) pluginExpanded = false;
  for (const [key, instance] of frames) instance.frame.hidden = !isOfficialPanel(instance.plugin) && key !== id;
  for (const row of document.querySelectorAll("[data-plugin]")) row.setAttribute("aria-current", String(row.dataset.plugin === id));
  if (plugin && reveal) {
    agentWorkspace.close();
    detailsOpen = true;
    if (drawerMode()) sidebarOpen = false;
  }
  applyLayout();
}

function openPanel(id) {
  const inspector = $("inspector");
  if (id === activePlugin) {
    cancelPageFade(inspector);
    selectPanel(id);
    return;
  }
  changePage(inspector, () => {
    selectPanel(id);
    return inspector;
  });
}

function publishOfficialState(pluginId, panelState) {
  const instance = frames.get(pluginId);
  if (!instance?.ready || !isOfficialPanel(instance.plugin) || !instance.port || !panelState) return;
  const styles = getComputedStyle(document.documentElement);
  const theme = {};
  for (const key of ["surface", "panel", "text", "muted", "border", "accent", "accent-text", "error"]) theme[key] = styles.getPropertyValue(`--${key}`).trim();
  instance.port.postMessage({ type: "official-panel-state", state: panelState, theme,
    displayMode: document.documentElement.dataset.displayMode });
}

function publishOfficialStates() {
  if (state?.linux) publishOfficialState(OFFICIAL_LINUX_PANEL_ID, state.linux);
  if (!state) return;
  publishOfficialState(OFFICIAL_CHATGPT_PANEL_ID, state.chatgpt);
  publishOfficialState(OFFICIAL_EXTENSIONS_PANEL_ID, state.extensions);
  const messages = activeSession()?.messages || [];
  publishOfficialState(OFFICIAL_ACTIVITY_PANEL_ID, {
    count: messages.filter((item) => item.role === "tool_result").length,
  });
}

function callPlugin(event) {
  const staging = stagedFrames.get(event.pluginId);
  const instance = frames.get(event.pluginId) || (staging?.mode === "sync" ? staging : null);
  if (!instance) {
    send("plugin-result", { callId: event.callId, result: "插件未启用" });
    return;
  }
  const request = { ...event, type: "tool" };
  instance.pending.set(request.callId, request);
  setTimeout(() => instance.pending.delete(request.callId), 61000);
  if (instance.ready) instance.port.postMessage(request);
}

const panels = {
  config:showConfig, context:()=>agentSettings.open("context"),
  skills:()=>agentSettings.open("skills","skills"),
  plugins:()=>agentSettings.open("skills","plugins"),
  tools:()=>agentSettings.open("skills","tools"),
};
document.addEventListener("click", (event) => {
  const target = event.target.closest("button");
  if (!target) return;
  if (target.dataset.open) panels[target.dataset.open]();
  if (target.dataset.fill) fill(target.dataset.fill);
  if (target.dataset.action === "new-session") {
    switchConversation();
  } else if (target.dataset.action) send(target.dataset.action);
});

$("home").addEventListener("click", () => { openPanel(""); $("input").focus(); });
$("history-button").addEventListener("click", toggleSidebar);
$("sidebar-scrim").addEventListener("click", toggleSidebar);
$("workspace-scrim").addEventListener("click", toggleDetails);
$("details-toggle").addEventListener("click", toggleDetails);
$("plugin-expand").addEventListener("click", () => {
  pluginExpanded = !pluginExpanded;
  applyLayout();
});
$("inspector-close").addEventListener("click", () => {
  if (activePlugin) openPanel("");
  else toggleDetails();
});
const scheduledTasks = new Map();
function submitTask({signal,...task}) {
  return new Promise((resolve,reject)=>{
    const requestId = String(++sendSequence);
    const cancel = () => {
      if (scheduledTasks.delete(requestId)) reject(new Error("已停止后续分派"));
    };
    if (signal.aborted) return reject(new Error("已取消"));
    signal.addEventListener("abort",cancel,{once:true});
    scheduledTasks.set(requestId,{resolve,reject});
    send("submit-task",{...task,requestId});
  });
}
const refreshShortcuts = installAdd({submitTask,getDraft:id=>drafts.get(id),make,icon,button,send,showDialog,getState:()=>state,openAction,pluginDestination,showPlugin,fill,notice,spawn:()=>agentProfiles.showSpawn(),workspace:()=>agentWorkspace,
  showCommands:showQuickActions,pickFiles:()=>projectList.pick(paths=>{
    if(drawerMode() && sidebarOpen)toggleSidebar();
    fill([$("input").value,...paths].filter(Boolean).join("\n"));
    $("input").focus();
  })});
document.addEventListener("keydown", event => {
  if (preferences.enabled() || event.isComposing || !state || $("dialog").open || !pagePluginEnabled(commands)) return;
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "k") {
    event.preventDefault();
    showQuickActions();
    document.querySelector(".command-destinations input")?.focus();
  }
});
$("dialog-close").addEventListener("click", () => $("dialog").close());
$("dialog").addEventListener("close", () => {
  // A close event is queued and can arrive after another plugin has opened this dialog.
  if ($("dialog").open) return;
  dialogKind = "";
  if ($("notice").parentNode === $("dialog")) document.body.append($("notice"));
  pageUpdate = null;
  $("dialog").classList.remove("viewed-image-dialog", "skill-dialog");
  lastFocus?.focus();
});
$("search-button").addEventListener("click", () => {
  $("search-box").hidden = !$("search-box").hidden;
  if (!$("search-box").hidden) $("search").focus();
  else { $("search").value = ""; renderSessions(); }
});
$("search").addEventListener("input", renderSessions);
$("input").addEventListener("input", updateComposer);
$("input").addEventListener("keydown", (event) => {
  if (event.key === "Enter" && preferences.enter(event) && !event.isComposing && event.keyCode !== 229) {
    event.preventDefault();
    $("composer").requestSubmit();
  }
});
$("composer").addEventListener("submit", (event) => {
  event.preventDefault();
  if (!state || $("send").disabled) return;
  const text = $("input").value;
  const sessionId = String(state.sessionId);
  let prompt = text.trim();
  for (const {module} of pagePlugins) {
    if (!module.transform || !pagePluginEnabled(module)) continue;
    prompt = module.transform(pagePluginHost(module), prompt);
    if (prompt == null) return;
  }
  const requestId = String(++sendSequence);
  pendingSends.set(sessionId, { requestId, text });
  send("send", { text: prompt, sessionId, requestId, mode: state.actions?.mode, provider: state.config.providerId, model: state.config.model });
  updateComposer();
});
const refreshQuota = installQuota({$,make,button,send,getState:()=>state});
const agentProfiles = installAgentProfiles({ openSettings:id=>agentSettings.open(id), $, make, button, controls, send, showDialog, getState: () => state, activeSession });
const agentSettings = installAgentSettings({ make, icon, button, field, inputField, showDialog, notice, send, getState: () => state, actions: {
  confirmAction,profilePage:agentProfiles.settingsPage, archivePage:projectList.archivePage,
  openChatgptAccount: () => {
    const instance = frames.get(OFFICIAL_CHATGPT_PANEL_ID);
    if (!instance?.ready) { notice("OpenAI 供应商未启用或尚未就绪", true); return; }
    window.showAppWindow($("openai-account"));
    instance.frame.focus();
    return true;
  },
  windows: () => { agentSettings.close(); agentWorkspace.open("windows"); },
  tools: showTools,
  profiles: agentProfiles.showSettings,
  skills: showSkills,
  renderSkills,
  plugins: showPlugins,
  mcp: showMcp,
} });
const questions = installQuestions({make,button,send});
const approval = createApproval({ make,button,send });
const effort = installEffort({ make,button,send,getState:()=>state,openSettings:id=>agentSettings.open(id) });
const preferences = installPreferences({ make, button, send, notice, getState:()=>state, input:$("input"),
  choices: () => pagePluginEnabled(commands) ? commandChoices(pagePluginHost(commands)) : [],
  open: openAction,
});
function openAction(key) {
    if (!state) return;
    switch (key) {
      case "palette": showQuickActions(); document.querySelector(".command-destinations input")?.focus(); return;
      case "models": $("model-picker-trigger").click(); return;
      case "connect": agentSettings.open("providers"); return;
      case "effort": effort.show(); return;
      case "settings": agentSettings.open("general"); return;
      case "context":
      case "permissions":
      case "history": agentSettings.open(key); return;
      case "tools": showTools(); return;
      case "mcp": showMcp(); return;
      case "skills": showSkills(); return;
      case "plugins": showPlugins(); return;
      case "new": document.querySelector("[data-action=new-session]")?.click(); return;
      case "plan":
        if (state.busy) return notice("请先停止当前任务。",true);
        if (!pagePluginEnabled({id:"official-tool-access"}) || !agentWorkspace.enabled("goals"))
          return notice("请先启用工具权限和目标与计划。",true);
        send("action-plugin",{plugin:"official-tool-access",operation:"change",sessionId:state.sessionId,mode:"plan"});
        agentWorkspace.open("goals"); return;
      default:
        if (!agentWorkspace.enabled(key)) return notice("该工作区插件已停用。",true);
        agentWorkspace.open(key);
    }
}
const modelPicker = installModelPicker({ make, icon, button, inputField, getState: () => state, send,
  anchor: $("model-picker-trigger"), openSettings: id => agentSettings.open(id) });
const agentWorkspace = window.NekoWorkspace.create({
  confirmAction,
  send, icon, notice, connect: () => agentSettings.open("providers"),
  switchConversation,
  imageViewsNode,
  spawn: agentProfiles.showSpawn,
  sidebarToggle: toggleSidebar,
  isSidebarOpen: () => sidebarOpen,
  fill: (annotation, { focus = true } = {}) => {
    const input = $("input");
    input.value = [input.value.trimEnd(), annotation].filter(Boolean).join("\n\n");
    if (layoutPlugin?.singlePage || document.querySelector(".workspace").clientWidth < 755) agentWorkspace.close();
    if (focus) input.focus();
    updateComposer();
  },
  onOpenChange: (open, section, file) => {
    if (open) {
      $("input").blur();
      detailsOpen = !!layoutPlugin;
      if (layoutPlugin) { selectPanel(""); layoutPlugin.dock(section,file); }
      if (drawerMode()) sidebarOpen = false;
      applyLayout();
    }
  },
});
const refreshAgents=installSummary({$,make,button,icon,getState:()=>state,send,workspace:agentWorkspace,spawn:agentProfiles.showSpawn});
let layoutPlugin;
function drawerMode() {
  return layoutPlugin?.drawer ?? narrow.matches;
}
function refreshLayoutPlugin() {
  const enabled = pagePluginEnabled(chatLayout);
  if (enabled && !layoutPlugin) {
    layoutPlugin = chatLayout.install({ revealInspector() { detailsOpen=true; if (drawerMode()) sidebarOpen=false; selectPanel(""); applyLayout(); }, $, make, icon, button, toggleSidebar, getState:()=>state,
      workspace:agentWorkspace,openAction,fill,showSessionMenu,switchConversation,send,
      sidebarVisible: () => sidebarOpen,
      setSidebar(open) { sidebarOpen = open; applyLayout(); },
    });
  } else if (!enabled && layoutPlugin) {
    layoutPlugin.dispose();
    layoutPlugin = null;
    sidebarOpen = !narrow.matches;
    applyLayout();
  }
  layoutPlugin?.refresh();
}
narrow.addEventListener("change", () => {
  if (layoutPlugin) return;
  sidebarOpen = !narrow.matches;
  applyLayout();
});
floatingDetails.addEventListener("change", (event) => {
  if (event.matches && !activePlugin) detailsOpen = false;
  applyLayout();
});
applyLayout();
