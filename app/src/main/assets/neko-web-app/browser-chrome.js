"use strict";

// Browser overlays share one native WebView above the current page.
window.browserChrome = (() => {
  const chrome = $("browser-chrome");
  const address = $("browser-address");
  const results = $("address-results");
  const tabPopup = $("tab-menu");
  const menu = $("browser-menu");
  const root = document.documentElement;
  let tabTarget;
  let activeIndex = -1;
  let generation = 0;
  let debounce;
  let lastInstance;
  let libraryRevision = 0;

  function fitAddressHint() {
    const width = address.clientWidth;
    address.placeholder = width < 94 ? "网址" : width < 136 ? "搜索或网址" :
      width < 288 ? "搜索或输入网址" : state.searchHint || "搜索或输入网址";
  }

  function position() {
    const toolbar = document.querySelector(".browser-toolbar").getBoundingClientRect();
    root.style.setProperty("--toolbar-edge", toolbar.bottom + "px");
    root.style.setProperty("--chrome-edge", chrome.offsetHeight + "px");
    if (!results.hidden) {
      const box = $("browser-address-form").getBoundingClientRect();
      results.style.left = (state.phone ? 6 : box.left) + "px";
      results.style.width = (state.phone ? innerWidth - 12 : Math.min(innerWidth - box.left - 6, Math.max(box.width, 340))) + "px";
    }
    if (!tabPopup.hidden) {
      const x = Math.min(Number(tabPopup.dataset.x), innerWidth - tabPopup.offsetWidth - 6);
      const y = Math.min(Number(tabPopup.dataset.y), innerHeight - tabPopup.offsetHeight - 6);
      tabPopup.style.left = Math.max(6, x) + "px";
      tabPopup.style.top = Math.max(6, y) + "px";
    }
  }

  function dismiss() {
    clearTimeout(debounce);
    generation++;
    const wasOpen = !results.hidden || !tabPopup.hidden;
    results.hidden = tabPopup.hidden = true;
    address.setAttribute("aria-expanded", "false");
    address.removeAttribute("aria-activedescendant");
    activeIndex = -1;
    if (wasOpen && !drawerKind && menu.hidden) setNativeDrawer(false);
  }

  function closeAll() {
    if (drawerKind) closeDrawer();
    if (!menu.hidden) setBrowserMenu(false);
    dismiss();
  }

  function panelChanged(kind) {
    document.body.dataset.panel = kind;
    if (!kind) return;
    if (!$("notice").classList.contains("error")) showNotice("");
    dismiss();
    if (!menu.hidden) {
      menu.hidden = true;
      $("browser-menu-button").setAttribute("aria-expanded", "false");
    }
    position();
  }

  function tabMenu(event, tab) {
    if (state.phone) return;
    closeAll();
    tabTarget = tab.id;
    tabPopup.querySelector('[data-tab-action=reload]').disabled = !!tab.home;
    tabPopup.querySelector('[data-tab-action=detach]').disabled = state.tabs.length < 2;
    tabPopup.dataset.x = event.clientX;
    tabPopup.dataset.y = event.clientY;
    tabPopup.hidden = false;
    setNativeDrawer(true);
    position();
    tabPopup.querySelector("button").focus();
  }

  for (const button of tabPopup.querySelectorAll("button")) {
    button.addEventListener("click", () => {
      dismiss();
      browserRequest("browser.tab." + button.dataset.tabAction, { id: tabTarget });
    });
  }
  $("browser-tabs").addEventListener("wheel", event => {
    const strip = event.currentTarget;
    if (!event.deltaY || strip.scrollWidth <= strip.clientWidth) return;
    strip.scrollLeft += event.deltaY * (event.deltaMode === 1 ? 22 : 1);
    event.preventDefault();
  }, { passive: false });

  function libraryNav(body, kind) {
    const nav = element("nav", "library-nav");
    nav.setAttribute("aria-label", "浏览数据");
    for (const [key, name] of [["bookmarks","收藏夹"], ["history","历史记录"], ["downloads","下载"]]) {
      if (!(key === "downloads" ? state.features?.downloads : state.features?.library)) continue
      const button = browserButton(name, () => key === "downloads" ? showBrowserDownloads() : showBrowserLibrary(key));
      button.setAttribute("aria-pressed", String(key === kind));
      button.dataset.browserCommand = "browser." + key;
      nav.append(button);
    }
    body.append(nav);
  }

  function bookmarks(entries) {
    const bar = $("saved-links");
    bar.replaceChildren();
    const quick = document.querySelector(".quick-links");
    quick.querySelectorAll(".saved-shortcut").forEach(button => button.remove());
    const defaults = new Set(Array.from(quick.children, button => new URL(button.dataset.url).href));
    for (const link of entries.slice(0, 20)) {
      const button = browserButton("", () => browserRequest("browser.library.open", { url: link.url }));
      button.append(element("span","",link.title || link.url));
      button.title = link.url;
      button.addEventListener("auxclick", event => {
        if (event.button === 1) browserRequest("browser.library.open", { url: link.url, newTab: true });
      });
      bar.append(button);
      if (quick.childElementCount < 6 && !defaults.has(link.url)) {
        const tile = browserButton("", () => button.click());
        tile.title = link.url;
        tile.className = "saved-shortcut";
        tile.append(element("span", "", link.title || link.url));
        quick.append(tile);
      }
    }
  }

  async function loadBookmarks() {
    const revision = ++libraryRevision;
    if (!state.features?.library) return bookmarks([])
    const saved = await browserRequest("browser.library.search", {kind:"bookmarks",query:"",offset:0,limit:20});
    if (revision === libraryRevision && saved) bookmarks(saved.entries);
  }

  let libraryEnabled = false
  function sync(next) {
    if (libraryEnabled !== next.features?.library) {
      libraryEnabled = next.features?.library
      if (lastInstance === next.instanceId) loadBookmarks()
      if (!libraryEnabled) closeAll()
    }
    if (lastInstance !== next.instanceId) {
      closeAll();
      lastInstance = next.instanceId;
      if (next.isHome || !libraryRevision) loadBookmarks();
    }
    $("bookmarks-bar").hidden = next.phone || !next.bookmarksBar;
    $("toggle-bar").textContent = next.bookmarksBar ? "隐藏书签栏" : "显示书签栏";
    $("save-page").hidden = next.isHome || !libraryEnabled;
    fitAddressHint();
    for (const button of menu.querySelectorAll("[data-browser-command]")) {
      const command = button.dataset.browserCommand;
      if (["browser.bookmark","browser.share","browser.find.open"].includes(command)) button.disabled = next.isHome;
      if (command === "browser.forward") button.disabled = !next.canGoForward;
    }
    const loading = !next.isHome && next.progress > 0 && next.progress < 100;
    $("reload").classList.toggle("loading", loading);
    $("reload").title = loading ? "停止加载" : "刷新 (Ctrl+R)";
    $("reload").setAttribute("aria-label", loading ? "停止加载" : "刷新");
  }

  $("reload").addEventListener("click", event => {
    if (!$("reload").classList.contains("loading")) return;
    event.stopImmediatePropagation();
    browserRequest("browser.stop");
  }, true);

  window.addEventListener("browser-bookmarks-changed", () => {
    loadBookmarks();
    showNotice("已添加到收藏夹");
  });

  function highlight(index) {
    const options = Array.from(results.children);
    if (!options.length) return;
    activeIndex = (index + options.length) % options.length;
    options.forEach((row, i) => row.setAttribute("aria-selected", String(activeIndex === i)));
    const current = options[activeIndex];
    address.setAttribute("aria-activedescendant", current.id);
    current.scrollIntoView({ block:"nearest" });
  }

  async function suggest(query, revision) {
    if (!libraryEnabled) return
    const pages = await Promise.all(["bookmarks","history"].map(kind =>
      browserRequest("browser.library.search", { kind, query, offset:0, limit:6 })));
    if (revision !== generation || document.activeElement !== address) return;
    const used = new Set();
    results.replaceChildren();
    activeIndex = -1;
    address.removeAttribute("aria-activedescendant");
    for (const [i, page] of pages.entries()) {
      for (const entry of page?.entries || []) {
        if (used.has(entry.url) || used.size >= 7) continue;
        used.add(entry.url);
        const option = browserButton("", () => {
          dismiss();
          address.blur();
          browserRequest("browser.library.open", { url:entry.url });
        });
        option.className = i ? "history-match" : "bookmark-match";
        option.setAttribute("role","option");
        option.id = "address-match-" + used.size;
        option.tabIndex = -1;
        option.append(element("strong","",entry.title || entry.url), element("small","",entry.url));
        results.append(option);
      }
    }
    if (!used.size) return dismiss();
    if (results.hidden) setNativeDrawer(true);
    results.hidden = false;
    address.setAttribute("aria-expanded","true");
    position();
  }

  address.addEventListener("focus", () => { closeAll(); address.select(); });
  address.addEventListener("change", () => {
    if (!address.value.trim()) address.value = state.url || "";
  });
  address.addEventListener("input", () => {
    dismiss();
    const query = address.value.trim();
    if (query) debounce = setTimeout(suggest, 145, query, generation);
  });
  address.addEventListener("keydown", event => {
    if (event.isComposing) return;
    if (event.key === "Escape") {
      event.preventDefault();
      address.value = state.url || "";
      address.blur();
    } else if (!results.hidden && ["ArrowDown","ArrowUp"].includes(event.key)) {
      event.preventDefault();
      highlight(event.key === "ArrowDown" ? activeIndex + 1 : activeIndex < 0 ? -1 : activeIndex - 1);
    } else if (!results.hidden && event.key === "Enter" && activeIndex >= 0) {
      event.preventDefault();
      results.children[activeIndex].click();
    }
  });
  results.addEventListener("mousedown", event => event.preventDefault());
  address.addEventListener("blur", () => {
    if (!results.contains(document.activeElement)) requestAnimationFrame(() => {
      if (!results.contains(document.activeElement) && document.activeElement !== address && !results.hidden) dismiss();
    });
  });
  $("browser-address-form").addEventListener("submit", dismiss, true);

  document.addEventListener("pointerdown", event => {
    if (event.target.closest(".popup, #drawer, #browser-menu-button, #mobile-tabs, #tab-search, #plugins, #agent-result")) return;
    if (event.target === address && !results.hidden) return;
    closeAll();
  }, true);
  document.addEventListener("keydown", event => {
    if (event.key === "Escape") return closeAll();
    const panel = !menu.hidden ? menu : !tabPopup.hidden ? tabPopup : null;
    if (!panel || !["ArrowUp","ArrowDown","Home","End"].includes(event.key)) return;
    event.preventDefault();
    const buttons = Array.from(panel.querySelectorAll("button:enabled")).filter(button => button.offsetWidth);
    const current = buttons.indexOf(document.activeElement);
    const index = event.key === "Home" ? 0 : event.key === "End" ? buttons.length-1 :
      event.key === "ArrowDown" ? current+1 : current < 0 ? -1 : current-1;
    buttons[(index + buttons.length) % buttons.length]?.focus();
  });
  window.addEventListener("browser-back", dismiss);
  window.addEventListener("browser-find", event => { if (event.detail.open) closeAll(); });
  window.addEventListener("resize", position);
  new ResizeObserver(position).observe(chrome);
  new ResizeObserver(fitAddressHint).observe(address);
  for (const id of ["back","browser-forward","browser-home","browser-new-tab","send","plugins","agent-result","mobile-tabs"]) {
    const control = $(id);
    const name = control.getAttribute("aria-label") || control.textContent;
    control.title = name;
    if (name) control.setAttribute("aria-label",name);
  }
  return { sync, position, dismiss, tabMenu, libraryNav, bookmarks, loadBookmarks, panelChanged };
})();
