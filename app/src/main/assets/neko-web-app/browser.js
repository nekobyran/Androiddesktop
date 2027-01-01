"use strict";

let browserTabsFingerprint = "";
let browserShownInstance = "";
let browserDrag = null;

function browserRequest(method, params = {}) {
  return request(method, params).catch(error => { showNotice(error.message || String(error), true); });
}

window.renderBrowserState = function(next) {
  if (next.mode !== "browser") return;
  renderBrowserForm(next);
  document.body.classList.toggle("at-home", !!next.isHome);
  const address = $("browser-address");
  if (document.activeElement !== address || browserShownInstance !== next.instanceId) address.value = next.url || "";
  address.title = next.searchHint || "搜索或输入网址";
  $("browser-forward").disabled = !next.canGoForward;
  $("send").disabled = !bridge || !next.canSend || busy.has("web.sendToAgent");
  $("browser-start").hidden = !next.isHome;
  $("browser-engine-title").textContent = next.searchEngineTitle || "浏览器";
  window.browserChrome?.sync(next);
  $("browser-home-input").placeholder = next.searchHint || "搜索或输入网址";
  if (browserShownInstance !== next.instanceId) {
    browserShownInstance = next.instanceId;
    const homeInput = $("browser-home-input");
    homeInput.value = next.homeDraft || "";
    if (Number.isInteger(next.homeSelectionStart) && Number.isInteger(next.homeSelectionEnd))
      homeInput.setSelectionRange(next.homeSelectionStart, next.homeSelectionEnd);
  }
  const engines = JSON.stringify(next.searchEngines || []);
  if ($("browser-engine").dataset.engines !== engines) {
    $("browser-engine").replaceChildren();
    for (const engine of next.searchEngines || []) {
      const option = document.createElement("option");
      option.value = String(engine.id); option.textContent = engine.title;
      $("browser-engine").append(option);
    }
    $("browser-engine").dataset.engines = engines;
  }
  $("browser-engine").value = String(next.searchEngineId);
  const fingerprint = JSON.stringify(next.tabs || []);
  if (!browserDrag && fingerprint !== browserTabsFingerprint) {
    browserTabsFingerprint = fingerprint;
    $("browser-tabs").replaceChildren();
    for (const tab of next.tabs || []) {
      const item = document.createElement("div");
      item.className = "tab"; item.setAttribute("role", "tab");
      item.dataset.tabId = String(tab.id);
      item.setAttribute("aria-selected", String(!!tab.active)); item.tabIndex = 0;
      const title = document.createElement("span"); title.className = "tab-title"; title.textContent = tab.title || "新标签页";
      const close = document.createElement("button"); close.className = "tab-close"; close.type = "button";
      close.setAttribute("aria-label", `关闭 ${tab.title || "新标签页"}`);
      close.addEventListener("pointerdown", event => event.stopPropagation());
      close.addEventListener("click", event => { event.stopPropagation(); browserRequest("browser.tab.close", { id: tab.id }); });
      item.addEventListener("keydown", event => { if (event.target === item && (event.key === "Enter" || event.key === " ")) { event.preventDefault(); browserRequest("browser.tab.select", { id: tab.id }); } });
      item.addEventListener("pointerdown", event => startTabDrag(event, item, tab.id));
      item.title = [tab.title, tab.host].filter(Boolean).join(" · ");
      item.append(tabSymbol(tab), title, close);
      item.addEventListener("auxclick", event => {
        if (event.button === 1) {
          event.preventDefault();
          browserRequest("browser.tab.close", { id: tab.id });
        }
      });
      item.addEventListener("contextmenu", event => {
        event.preventDefault();
        window.browserChrome.tabMenu(event, tab);
      });
      $("browser-tabs").append(item);
    }
    const current = $("browser-tabs").querySelector('[aria-selected="true"]');
    if (current && !next.phone) {
      current.scrollIntoView({ block: "nearest", inline: "nearest" });
    }
  }
};

function tabSymbol(tab) {
  const icon = element("span", "site-icon");
  icon.classList.toggle("home-icon", !!tab.home);
  icon.setAttribute("aria-hidden", "true");
  if (tab.icon) {
    const image = document.createElement("img");
    image.src = tab.icon;
    image.alt = "";
    icon.append(image);
  }
  return icon;
}

function renderBrowserForm(next) {
  const phone = !!next.phone;
  const tabs = next.tabs || [];
  if (document.body.classList.contains("phone") !== phone) {
    if (browserDrag) cancelTabDrag();
    window.browserChrome?.dismiss();
    if (drawerKind === "mobile-tabs") closeDrawer();
    setBrowserMenu(false);
    document.body.classList.toggle("phone", phone);
    placeBrowserActions();
    requestAnimationFrame(reportSize);
  }
  const switcher = $("mobile-tabs");
  switcher.hidden = !phone;
  switcher.querySelector("span").textContent = String(tabs.length);
  switcher.setAttribute("aria-label", "标签页，共 " + tabs.length + " 个");
  if (drawerKind === "mobile-tabs" && browserTabsFingerprint !== JSON.stringify(tabs)) {
    renderMobileTabs(tabs);
  }
}

const compactToolbar = matchMedia("(max-width: 820px)");
function placeBrowserActions() {
  const actions = document.querySelector(".browser-actions");
  if (compactToolbar.matches || document.body.classList.contains("phone")) {
    $("browser-menu").append(actions);
  } else {
    $("browser-menu-button").before(actions);
  }
}
compactToolbar.addEventListener("change", placeBrowserActions);
placeBrowserActions();

function renderMobileTabs(tabs) {
  const list = $("tab-results");
  if (!list) return;
  const term = $("tab-filter").value.trim().toLocaleLowerCase();
  const matches = tabs.filter(tab => [tab.title || "新标签页", tab.host || ""]
    .some(value => value.toLocaleLowerCase().includes(term)));
  list.replaceChildren();
  $("drawer-title").textContent = "标签页 · " + tabs.length;
  if (!matches.length) list.append(element("p", "empty", "没有匹配的标签页"));
  for (const tab of matches) {
    const row = element("div", "phone-tab");
    const label = tab.title || "新标签页";
    const select = browserButton("", () => {
      closeDrawer();
      browserRequest("browser.tab.select", { id: tab.id });
    });
    select.append(element("strong", "", label), element("small", "", tab.host || (tab.home ? "主页" : "本地页面")));
    select.setAttribute("aria-pressed", String(tab.active));
    const close = browserButton("", () => browserRequest("browser.tab.close", { id: tab.id }));
    close.classList.add("tab-close");
    close.setAttribute("aria-label", "关闭 " + label);
    row.classList.toggle("current", !!tab.active);
    row.append(tabSymbol(tab), select, close);
    list.append(row);
  }
}

function showTabSearch() {
  if (drawerKind === "mobile-tabs") { closeDrawer(); return; }
  setBrowserMenu(false);
  const body = showDrawer("mobile-tabs", "标签页");
  const controls = element("div", "tab-controls");
  const filter = element("input", "browser-library-search");
  filter.id = "tab-filter";
  filter.type = "search";
  filter.placeholder = "搜索标题或网站";
  filter.setAttribute("aria-label", filter.placeholder);
  filter.addEventListener("input", () => renderMobileTabs(state.tabs));
  filter.addEventListener("keydown", event => {
    if (!event.isComposing && event.key === "Enter") $("tab-results").querySelector("button")?.click();
  });
  const create = browserButton("新建标签页", () => {
    closeDrawer();
    browserRequest("browser.tab.new");
  });
  create.className = "filled";
  const list = element("div", "phone-tab-list");
  list.id = "tab-results";
  controls.append(filter, create);
  body.append(controls, list);
  renderMobileTabs(state.tabs);
  if (!state.phone) filter.focus();
}
$("mobile-tabs").addEventListener("click", showTabSearch);
$("tab-search").addEventListener("click", showTabSearch);
window.addEventListener("browser-search-tabs", showTabSearch);
$("send").addEventListener("click", () => setBrowserMenu(false), true);

function startTabDrag(event, item, id) {
  if (event.button !== 0 || browserDrag) return;
  const rect = item.getBoundingClientRect();
  browserDrag = { id, item, pointerId: event.pointerId, x: event.clientX, y: event.clientY, rect,
    started: event.timeStamp, mouse: event.pointerType === "mouse", dragging: false, frame: 0, outside: false,
    scrollStart: item.parentElement.scrollLeft, scrolling: false,
    slots: Array.from($("browser-tabs").children, node => ({ node, rect: node.getBoundingClientRect() })) };
  item.setPointerCapture(event.pointerId);
  item.addEventListener("pointermove", moveTabDrag);
  item.addEventListener("pointerup", endTabDrag);
  item.addEventListener("pointercancel", cancelTabDrag);
  item.addEventListener("lostpointercapture", cancelTabDrag);
}

function dragParams(event, drag) {
  return { id: drag.id, x: event.clientX, y: event.clientY, dx: event.clientX - drag.x, dy: event.clientY - drag.y,
    left: drag.rect.left, top: drag.rect.top, width: drag.rect.width, height: drag.rect.height,
    viewportWidth: Number(window.visualViewport?.width || window.innerWidth) };
}

function moveTabDrag(event) {
  const drag = browserDrag;
  if (!drag || event.pointerId !== drag.pointerId) return;
  const dx = event.clientX - drag.x, dy = event.clientY - drag.y;
  if (!drag.dragging && !drag.scrolling) {
    if (Math.hypot(dx, dy) <= 7) return;
    const strip = drag.item.parentElement;
    drag.scrolling = !drag.mouse && event.timeStamp - drag.started < 350 &&
      Math.abs(dx) > Math.abs(dy) && strip.scrollWidth > strip.clientWidth + 1;
    drag.dragging = !drag.scrolling;
  }
  if (drag.scrolling) {
    drag.item.parentElement.scrollLeft = drag.scrollStart - dx;
    return;
  }
  event.preventDefault();
  drag.item.classList.add("dragging");
  const horizontal = Math.abs(dx) > Math.abs(dy);
  const overSource = event.clientX >= 0 && event.clientX < window.innerWidth;
  drag.outside = drag.outside ? !overSource || Math.abs(dy) > 30 : Math.abs(dy) > Math.max(52, Math.abs(dx) * .65);
  const followX = horizontal && !drag.outside ? dx : 0;
  const from = drag.slots.findIndex(slot => slot.node === drag.item);
  const step = drag.rect.width + (parseFloat(getComputedStyle($("browser-tabs")).columnGap) || 0);
  drag.toIndex = Math.min(drag.slots.length - 1, Math.max(0, from + Math.round(followX / step)));
  drag.slots.forEach(({ node }, index) => {
    if (node === drag.item) return;
    const shift = index > from && index <= drag.toIndex ? -step :
      index < from && index >= drag.toIndex ? step : 0;
    node.style.transform = shift ? "translateX(" + shift + "px)" : "";
  });
  drag.item.style.opacity = drag.outside ? "0" : "";
  drag.item.style.transform = "translateX(" + followX + "px)";
  drag.latest = dragParams(event, drag);
  if (!drag.frame) drag.frame = requestAnimationFrame(() => {
    drag.frame = 0;
    if (browserDrag === drag) browserRequest("browser.tab.drag", drag.latest);
  });
}

function clearTabDrag(settleImmediately = false) {
  const drag = browserDrag;
  if (!drag) return null;
  drag.item.removeEventListener("pointermove", moveTabDrag);
  drag.item.removeEventListener("pointerup", endTabDrag);
  drag.item.removeEventListener("pointercancel", cancelTabDrag);
  drag.item.removeEventListener("lostpointercapture", cancelTabDrag);
  cancelAnimationFrame(drag.frame);
  for (const { node } of drag.slots) node.style.transform = "";
  drag.item.style.opacity = "";
  drag.item.classList.remove("dragging"); drag.item.style.transform = "";
  browserDrag = null;
  return drag;
}

function endTabDrag(event) {
  const drag = clearTabDrag(true);
  if (!drag) return;
  if (drag.scrolling) return;
  if (!drag.dragging) return void browserRequest("browser.tab.select", { id: drag.id });
  const params = dragParams(event, drag);
  params.toIndex = drag.toIndex;
  browserRequest("browser.tab.drop", params);
}

function cancelTabDrag() { if (clearTabDrag()) browserRequest("browser.tab.cancel"); }

$("browser-new-tab").addEventListener("click", () => browserRequest("browser.tab.new"));
$("browser-forward").addEventListener("click", () => browserRequest("browser.forward"));
$("browser-home").addEventListener("click", () => browserRequest("browser.home"));
$("browser-address-form").addEventListener("submit", event => { event.preventDefault(); browserRequest("browser.navigate", { value: $("browser-address").value }); $("browser-address").blur(); });
$("browser-home-form").addEventListener("submit", event => { event.preventDefault(); browserRequest("browser.navigate", { value: $("browser-home-input").value }); });
function saveHomeDraft() {
  const input = $("browser-home-input");
  browserRequest("browser.homeDraft", { value: input.value, start: input.selectionStart, end: input.selectionEnd });
}
$("browser-home-input").addEventListener("input", saveHomeDraft);
$("browser-home-input").addEventListener("select", saveHomeDraft);
$("browser-engine").addEventListener("change", () => browserRequest("browser.engine", { id: Number($("browser-engine").value) }));
for (const button of document.querySelectorAll("[data-url]")) button.addEventListener("click", () => browserRequest("browser.navigate", { value: button.dataset.url }));
function setBrowserMenu(open) {
  if ($("browser-menu").hidden === !open) return;
  if (open && drawerKind) closeDrawer();
  if (open) window.browserChrome?.dismiss();
  $("browser-menu").hidden = !open;
  $("browser-menu-button").setAttribute("aria-expanded", String(open));
  setNativeDrawer(open);
  window.browserChrome?.position();
}
$("browser-menu-button").addEventListener("click", () => setBrowserMenu($("browser-menu").hidden));
for (const button of document.querySelectorAll("[data-browser-command]")) button.addEventListener("click", () => {
  setBrowserMenu(false);
  const command = button.dataset.browserCommand;
  if (command === "browser.bookmarks") showBrowserLibrary("bookmarks");
  else if (command === "browser.history") showBrowserLibrary("history");
  else if (command === "browser.downloads") showBrowserDownloads();
  else browserRequest(command);
});
for (const id of ["plugins", "agent-result"]) $(id).addEventListener("click", () => setBrowserMenu(false), true);
document.addEventListener("keydown", event => { if (event.key === "Escape" && !$("browser-menu").hidden) { event.preventDefault(); setBrowserMenu(false); } });
window.addEventListener("browser-back", () => { if (!$("browser-menu").hidden) setBrowserMenu(false); });
$("browser-find-input").addEventListener("input", () => browserRequest("browser.find", { value: $("browser-find-input").value }));
$("browser-find-next").addEventListener("click", () => browserRequest("browser.find.next", { forward: true }));
$("browser-find-prev").addEventListener("click", () => browserRequest("browser.find.next", { forward: false }));
$("browser-find-close").addEventListener("click", () => browserRequest("browser.find.close"));
window.addEventListener("browser-find", event => { $("browser-find").hidden = !event.detail.open; if (event.detail.open) $("browser-find-input").focus(); });
window.addEventListener("browser-find-count", event => { $("browser-find-count").textContent = event.detail.text || ""; });

let libraryState = null;
let libraryGeneration = 0;
let libraryDebounce;
let downloadsGeneration = 0;
let downloadsTimer;
let browserForeground = true;

window.browserDrawerChanged = kind => {
  document.body.classList.toggle("choosing-tabs", kind === "mobile-tabs");
  window.browserChrome?.panelChanged(kind);
  for (const id of ["mobile-tabs", "tab-search"]) {
    $(id).setAttribute("aria-expanded", String(kind === "mobile-tabs"));
  }
  if (kind !== "browser-library") { libraryState = null; libraryGeneration++; clearTimeout(libraryDebounce); }
  if (kind !== "browser-downloads") { downloadsGeneration++; clearTimeout(downloadsTimer); }
};

function browserButton(text, handler) {
  const button = element("button", "quiet", text);
  button.type = "button"; button.addEventListener("click", handler); return button;
}

function showBrowserLibrary(kind) {
  if (kind !== "bookmarks" && kind !== "history") return;
  const body = showDrawer("browser-library", kind === "bookmarks" ? "收藏夹" : "历史记录");
  window.browserChrome?.libraryNav(body, kind);
  const search = element("input", "browser-library-search");
  search.type = "search"; search.placeholder = "搜索标题或网址"; search.setAttribute("aria-label", "搜索标题或网址");
  const controls = element("div", "browser-list-controls");
  const clear = browserButton(kind === "bookmarks" ? "清空收藏夹" : "清空历史记录", () => {
    if (controls.querySelector(".confirm-clear")) return;
    const confirm = browserButton("确认清空", async () => {
      try { await request("browser.library.clear", { kind }); if (libraryState?.kind === kind) loadBrowserLibrary(true); }
      catch (error) { showNotice(error.message || String(error), true); }
      confirm.remove(); cancel.remove();
    });
    confirm.classList.add("confirm-clear");
    const cancel = browserButton("取消", () => { confirm.remove(); cancel.remove(); });
    controls.append(confirm, cancel);
  });
  const list = element("div", "browser-list");
  const footer = element("div", "browser-list-controls");
  controls.append(clear); body.append(search, controls, list, footer);
  libraryState = { kind, search, list, footer, entries: [], total: 0 };
  search.addEventListener("input", () => { clearTimeout(libraryDebounce); libraryDebounce = setTimeout(() => loadBrowserLibrary(true), 180); });
  loadBrowserLibrary(true);
}

async function loadBrowserLibrary(reset) {
  const current = libraryState;
  if (!current || drawerKind !== "browser-library") return;
  const generation = ++libraryGeneration;
  if (reset) { current.entries = []; current.list.replaceChildren(element("p", "empty", "正在加载")); }
  try {
    const page = await request("browser.library.search", { kind: current.kind, query: current.search.value.trim(), offset: reset ? 0 : current.entries.length, limit: 50 });
    if (generation !== libraryGeneration || libraryState !== current) return;
    current.total = page.total;
    if (current.kind === "bookmarks" && reset && !current.search.value.trim()) {
      window.browserChrome?.bookmarks(page.entries);
    }
    const known = new Set(current.entries.map(entry => entry.url));
    current.entries.push(...page.entries.filter(entry => !known.has(entry.url)));
    current.list.replaceChildren();
    if (!current.entries.length) current.list.append(element("p", "empty", current.search.value.trim() ? "没有匹配结果" : "暂无记录"));
    current.entries.forEach((entry, index) => renderLibraryEntry(current, entry, index));
    current.footer.replaceChildren(element("span", "empty", `共 ${current.total} 项`));
    if (current.entries.length < current.total) current.footer.append(browserButton("加载更多", () => loadBrowserLibrary(false)));
  } catch (error) {
    if (generation !== libraryGeneration || libraryState !== current) return;
    current.list.replaceChildren(element("p", "error", error.message || String(error)), browserButton("重试", () => loadBrowserLibrary(true)));
  }
}

function renderLibraryEntry(current, entry, index) {
  const actions = element("div", "browser-row-actions");
  const open = async newTab => {
    try { await request("browser.library.open", { url: entry.url, newTab }); closeDrawer(); }
    catch (error) { showNotice(error.message || String(error), true); }
  };
  const row = browserItems.library(current, entry, index, open, actions);
  actions.append(browserButton("打开", () => open(false)), browserButton("新标签页", () => open(true)));
  if (current.kind === "bookmarks") actions.append(browserButton("编辑", () => editLibraryEntry(current, entry, row)));
  actions.append(browserButton("删除", async () => {
    try { await request("browser.library.remove", { kind: current.kind, url: entry.url }); if (current.kind === "bookmarks") window.browserChrome.loadBookmarks();
      if (libraryState === current) loadBrowserLibrary(true); }
    catch (error) { showNotice(error.message || String(error), true); }
  }));
  current.list.append(row);
}

function editLibraryEntry(current, entry, row) {
  const title = element("input", "browser-library-search"); title.value = entry.title; title.setAttribute("aria-label", "收藏名称");
  const url = element("input", "browser-library-search"); url.value = entry.url; url.setAttribute("aria-label", "收藏网址");
  const actions = element("div", "browser-row-actions");
  actions.append(browserButton("保存", async () => {
    try { await request("browser.library.edit", { oldUrl: entry.url, title: title.value.trim(), url: url.value.trim() }); if (current.kind === "bookmarks") window.browserChrome.loadBookmarks();
      if (libraryState === current) loadBrowserLibrary(true); }
    catch (error) { showNotice(error.message || String(error), true); }
  }), browserButton("取消", () => loadBrowserLibrary(true)));
  row.replaceChildren(title, url, actions);
  title.focus();
}

function showBrowserDownloads() {
  const body = showDrawer("browser-downloads", "下载");
  window.browserChrome?.libraryNav(body, "downloads");
  const controls = element("div", "browser-list-controls");
  const list = element("div", "browser-list");
  controls.append(browserButton("刷新", () => loadBrowserDownloads(list)));
  body.append(controls, list);
  loadBrowserDownloads(list);
}

async function loadBrowserDownloads(list) {
  if (drawerKind !== "browser-downloads") return;
  clearTimeout(downloadsTimer);
  const generation = ++downloadsGeneration;
  try {
    const records = await request("browser.downloads.list");
    if (generation !== downloadsGeneration || drawerKind !== "browser-downloads") return;
    list.replaceChildren();
    if (!records.length) list.append(element("p", "empty", "暂无下载"));
    for (const item of records) {
      const labels = { 1: "等待", 2: "下载中", 4: "已暂停", 8: "已完成", 16: "失败" };
      const progress = item.totalBytes > 0 ? `${item.bytesDownloaded} / ${item.totalBytes} 字节` : `${item.bytesDownloaded} 字节`;
      const description = `${labels[item.status] || "未知状态"} · ${progress}${item.reason ? ` · 原因 ${item.reason}` : ""}`;
      const method = item.status === 8 ? "browser.downloads.open" : "browser.downloads.cancel";
      const action = browserButton(item.status === 8 ? "打开" : "取消下载", async () => {
        try { await request(method, { id: item.id }); if (drawerKind === "browser-downloads") loadBrowserDownloads(list); }
        catch (error) { showNotice(error.message || String(error), true); }
      });
      list.append(browserItems.download(item, description, action));
    }
    if (browserForeground && records.some(item => item.active)) downloadsTimer = setTimeout(() => loadBrowserDownloads(list), 1000);
  } catch (error) {
    if (generation !== downloadsGeneration || drawerKind !== "browser-downloads") return;
    list.replaceChildren(element("p", "error", error.message || String(error)), browserButton("重试", () => loadBrowserDownloads(list)));
  }
}

window.addEventListener("browser-open-library", event => showBrowserLibrary(event.detail.kind));
window.addEventListener("browser-open-downloads", showBrowserDownloads);
window.addEventListener("browser-foreground", event => {
  browserForeground = !!event.detail.foreground;
  if (!browserForeground) clearTimeout(downloadsTimer);
  else if (drawerKind === "browser-downloads") loadBrowserDownloads($("drawer-body").querySelector(".browser-list"));
});
