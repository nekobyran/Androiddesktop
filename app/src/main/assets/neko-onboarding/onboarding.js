"use strict";

const $ = id => document.getElementById(id);
const stages = [$("intro"), $("permissions"), $("mode")];
const headings = [$("intro-title"), $("permissions-title"), $("mode-title")];
const progress = Array.from(document.querySelectorAll(".progress i"));
const mediaMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
const themeKeys = {
  surface: "--surface", surfaceContainer: "--surface-container", surfaceContainerHigh: "--surface-high",
  onSurface: "--on-surface", onSurfaceVariant: "--on-surface-variant", primary: "--primary",
  onPrimary: "--on-primary", primaryContainer: "--primary-container", onPrimaryContainer: "--on-primary-container",
  outline: "--outline", error: "--error",
};
const permissionInfo = {
  notifications: { title: "通知", detail: "无线配对时显示快捷输入。" },
  files: { title: "共享文件", detail: "访问共享存储中的文件。" },
  core: { title: "窗口能力", detail: "运行外部应用窗口时使用。" },
};
const permissionRows = new Map();
let bridge = null;
let nativePort = null;
let step = 0;
let hostReducedMotion = false;
let modeEdited = false;
let transitioning = false;
let finishing = false;
let entranceStarted = false;
let permissions = {};
let motions = [];

function reducedMotion() { return hostReducedMotion || mediaMotion.matches; }

// DMS uses ζ=1.2 and ω=9 in normalized time; unit-mass stiffness k=ω²=81.
// The same overdamped response is described by AndroidX SpringForce (Apache-2.0):
// https://github.com/androidx/androidx/blob/androidx-main/dynamicanimation/dynamicanimation/src/main/java/androidx/dynamicanimation/animation/SpringForce.java
const DAMPING_RATIO = 1.2;
const STIFFNESS = 81;
const OMEGA = Math.sqrt(STIFFNESS);
const ROOT = Math.sqrt(DAMPING_RATIO * DAMPING_RATIO - 1);
function springStep(t) {
  return 1 - Math.exp(-DAMPING_RATIO * OMEGA * t) *
    (Math.cosh(OMEGA * ROOT * t) + DAMPING_RATIO / ROOT * Math.sinh(OMEGA * ROOT * t));
}
const SETTLE = springStep(1);
const entranceFrames = Array.from({ length: 31 }, (_, i) => {
  const offset = i / 30;
  const value = Math.min(1, Math.max(0, springStep(offset) / SETTLE));
  return { offset, opacity: Math.min(1, value * 1.5), transform: `translateX(${(36 * (1 - value)).toFixed(3)}px)` };
});

function settleMotion() {
  for (const animation of motions) {
    try { animation.finish(); } catch { /* Already idle. */ }
    animation.cancel();
  }
  motions = [];
}

function animateEntrance() {
  settleMotion();
  if (reducedMotion()) return;
  const targets = [stages[step].querySelector(".entrance"), ...stages[step].querySelectorAll(".feature, .permission, .mode-card")].filter(Boolean);
  motions = targets.map((target, index) => target.animate(entranceFrames, {
    duration: 230, delay: index * 65, easing: "linear", fill: "both",
  }));
  motions.forEach(animation => { animation.onfinish = () => animation.cancel(); });
}

function animateExit(stage) {
  settleMotion();
  if (reducedMotion()) return Promise.resolve();
  return new Promise(resolve => {
    const animation = stage.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 130, easing: "ease-in", fill: "both" });
    motions = [animation];
    animation.onfinish = () => { animation.cancel(); motions = []; resolve(); };
    animation.oncancel = () => { motions = []; resolve(); };
  });
}

function notify(message) {
  $("notice").textContent = message;
  $("notice").hidden = !message;
  $("notice").setAttribute("role", message ? "alert" : "status");
}

function updateControls() {
  $("step-label").textContent = `${String(step + 1).padStart(2, "0")} / 03`;
  progress.forEach((segment, index) => segment.classList.toggle("active", index <= step));
  $("back").hidden = step === 0;
  $("back").disabled = transitioning || finishing;
  $("next").disabled = !bridge || transitioning || finishing;
  $("next").textContent = step === 2 ? "开始使用" : "继续";
}

async function navigate(target) {
  if (transitioning || finishing || target < 0 || target >= stages.length || target === step) return;
  transitioning = true;
  updateControls();
  await animateExit(stages[step]);
  stages[step].hidden = true;
  step = target;
  stages[step].hidden = false;
  $("viewport").scrollTop = 0;
  notify("");
  transitioning = false;
  updateControls();
  animateEntrance();
  headings[step].focus({ preventScroll: true });
  if (step === 1) refreshPermissions();
}

function applyState(state) {
  if (!state || typeof state !== "object") return;
  if (state.theme && typeof state.theme === "object") {
    for (const [key, name] of Object.entries(themeKeys)) {
      const value = state.theme[key];
      if (typeof value === "string" && /^#[0-9a-f]{6}(?:[0-9a-f]{2})?$/i.test(value)) document.documentElement.style.setProperty(name, value);
    }
    if (typeof state.theme.dark === "boolean") document.documentElement.style.colorScheme = state.theme.dark ? "dark" : "light";
  }
  if (state.safeInsets && typeof state.safeInsets === "object") {
    for (const side of ["top", "right", "bottom", "left"]) {
      const value = Number(state.safeInsets[side]);
      if (Number.isFinite(value)) document.documentElement.style.setProperty(`--safe-${side}`, `${Math.max(0, value)}px`);
    }
  }
  hostReducedMotion = state.reducedMotion === true;
  document.documentElement.classList.toggle("reduce-motion", hostReducedMotion);
  document.documentElement.classList.remove("awaiting-state");
  if (reducedMotion()) settleMotion();
  if (!modeEdited && (state.selectedMode === "android" || state.selectedMode === "desktop")) {
    const selected = document.querySelector(`input[name="mode"][value="${state.selectedMode}"]`);
    if (selected) selected.checked = true;
  }
  if (state.permissions) applyPermissions(state.permissions);
  updateControls();
  if (!entranceStarted && bridge) { entranceStarted = true; animateEntrance(); }
}

function statusLabel(id, item) {
  const value = item.status;
  if (value === "granted") return "已授权";
  if (value === "unsupported") return "当前不支持";
  if (value === "checking") return "正在检查";
  if (id === "core" && item.reason === "probe_failed") return "连接检查失败";
  if (id === "core" && item.reason === "unsupported_channel") return "通道不支持";
  return id === "core" ? "未就绪" : "未授权";
}

function buildPermissionRows() {
  const list = $("permission-list");
  for (const [id, info] of Object.entries(permissionInfo)) {
    const row = document.createElement("article");
    row.className = "permission";
    const copy = document.createElement("div");
    const title = document.createElement("h2");
    const detail = document.createElement("p");
    title.textContent = info.title;
    detail.textContent = info.detail;
    copy.append(title, detail);
    const meta = document.createElement("div");
    meta.className = "permission-meta";
    const status = document.createElement("span");
    status.className = "permission-status";
    const button = document.createElement("button");
    button.className = "permission-button";
    button.type = "button";
    button.textContent = "去授权";
    button.addEventListener("click", () => requestPermission(id));
    meta.append(status, button);
    row.append(copy, meta);
    list.append(row);
    permissionRows.set(id, { row, detail, status, button, busy: false });
  }
  applyPermissions({});
}

function applyPermissions(next) {
  if (!next || typeof next !== "object") return;
  permissions = { ...permissions, ...next };
  for (const [id, view] of permissionRows) {
    const item = permissions[id] || { status: "checking" };
    const status = item.status || "checking";
    view.status.textContent = statusLabel(id, item);
    view.status.classList.toggle("granted", status === "granted");
    view.status.classList.toggle("error", id === "core" && item.reason === "probe_failed");
    view.button.hidden = status === "granted" || status === "unsupported";
    view.button.disabled = !bridge || view.busy || status === "checking";
    const channels = { auto: "自动", shizuku: "Shizuku / Sui", wireless_adb: "无线调试", root: "Root", stellar: "Stellar" };
    const channel = id === "core" && typeof item.channel === "string" ? (channels[item.channel] || item.channel.trim()) : "";
    view.detail.textContent = permissionInfo[id].detail + (channel ? ` 当前通道：${channel}。` : "");
  }
}

async function request(method, params = {}) {
  if (!bridge) throw new Error("引导服务尚未连接");
  return bridge.request(method, params);
}

async function refreshPermissions() {
  $("refresh").disabled = true;
  try { applyPermissions(await request("permissions.get")); }
  catch (error) { notify(error.message || String(error)); }
  finally { $("refresh").disabled = false; }
}

async function requestPermission(id) {
  const view = permissionRows.get(id);
  if (!view || view.busy) return;
  view.busy = true;
  applyPermissions(permissions);
  notify("");
  try {
    await request("permissions.request", { permission: id });
    await refreshPermissions();
  } catch (error) {
    notify(error.message || String(error));
  } finally {
    view.busy = false;
    applyPermissions(permissions);
  }
}

async function advance() {
  if (step < stages.length - 1) { await navigate(step + 1); return; }
  if (finishing) return;
  const selected = document.querySelector('input[name="mode"]:checked');
  if (!selected) { notify("请选择桌面方式"); return; }
  finishing = true;
  updateControls();
  try { await request("onboarding.finish", { mode: selected.value }); }
  catch (error) { notify(error.message || String(error)); finishing = false; updateControls(); }
}

function back() { if (step > 0) navigate(step - 1); }

buildPermissionRows();
document.querySelector('input[name="mode"][value="android"]').checked = true;
document.querySelectorAll('input[name="mode"]').forEach(input => input.addEventListener("change", () => { modeEdited = true; }));
$("next").addEventListener("click", advance);
$("back").addEventListener("click", back);
$("refresh").addEventListener("click", refreshPermissions);
document.addEventListener("keydown", event => {
  if (event.key === "Escape" && step > 0) { event.preventDefault(); event.stopPropagation(); back(); }
});
mediaMotion.addEventListener?.("change", () => { if (reducedMotion()) settleMotion(); });

window.addEventListener("message", event => {
  if (bridge || event.source !== null || event.ports.length !== 1) return;
  let init;
  try { init = typeof event.data === "string" ? JSON.parse(event.data) : event.data; } catch { return; }
  if (init?.type !== "ainavol:init" || typeof init.session !== "string" || !init.session) return;
  if (!globalThis.AinavolWebBridge || AinavolWebBridge.VERSION !== "1.0.0") { notify("引导服务组件不可用"); return; }
  nativePort = event.ports[0];
  bridge = AinavolWebBridge.create({ sessionId: init.session, send: raw => nativePort.postMessage(raw) });
  bridge.on("onboarding.state", applyState);
  bridge.on("onboarding.permissions.changed", applyPermissions);
  bridge.on("onboarding.back", back);
  nativePort.onmessage = ({ data }) => bridge.receive(data);
  nativePort.start?.();
  updateControls();
  request("onboarding.state").then(applyState).catch(error => notify(error.message || String(error)));
});

window.addEventListener("pagehide", () => {
  settleMotion();
  bridge?.close("引导页面已关闭");
  nativePort?.close();
  bridge = null;
  updateControls();
});
