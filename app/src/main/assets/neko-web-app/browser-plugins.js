"use strict"

let currentFeatures = ""
function renderBrowserPlugins(next) {
  const f = next.features || {}
  const key = JSON.stringify([f, next.searchEngineTitle, next.isHome])
  if (key === currentFeatures) return
  currentFeatures = key
  document.body.classList.toggle("media-home", !!f.background)
  $("browser-engine-title").textContent = f.homeTitle || next.searchEngineTitle || "浏览器"
  document.querySelector(".start-brand").hidden = !f.home || !f.brand
  const quick = document.querySelector(".quick-links")
  quick.hidden = !f.home || !f.quick
  quick.querySelectorAll(".plugin-link").forEach(button => button.remove())
  for (const link of f.shortcuts || []) {
    const button = browserButton(link.title, () => browserRequest("browser.navigate", { value:link.url }))
    button.classList.add("plugin-link")
    button.title = link.url
    button.dataset.url = link.url
    quick.append(button)
  }
  const feature = {
    "browser.downloads":"downloads", "browser.bookmarks":"library", "browser.history":"library",
    "browser.bookmark":"library", "browser.bar.toggle":"library", "browser.cookies":"cookies",
    "browser.passwords":"passwords", "browser.find.open":"find", "browser.share":"share",
  }
  for (const button of document.querySelectorAll("[data-browser-command]")) {
    const id = feature[button.dataset.browserCommand]
    if (id) button.hidden = !f[id]
  }
  $("plugins").hidden = !f.agent
  $("send").hidden = !f.agent
  if (!f.find) $("browser-find").hidden = true
  if ((!f.library && drawerKind === "browser-library") || (!f.downloads && drawerKind === "browser-downloads")
      || (!f.agent && drawerKind === "plugins")) closeDrawer()
}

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
  if (!state.features?.library) return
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
  if (!state.features?.downloads) return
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
