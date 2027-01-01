import {
  MOBILE_BREAKPOINT, SIDEBAR_WIDTH, SIDEBAR_WIDTH_ICON,
  SIDEBAR_WIDTH_MOBILE, SIDEBAR_KEYBOARD_SHORTCUT,
} from "./official-layout-metrics.js";

// Bundled UI contribution only. No native port, provider state or message bodies.
export const chatLayout = {
  id: "official-chat-layout",
  install(ui) {
    const { $, toggleSidebar, sidebarVisible, setSidebar } = ui;
    const inspector = installInspector(ui);
    const root = $("workbench");
    const sidebar = $("sidebar");
    const rail = root.querySelector(".rail");
    const compact = matchMedia(`(max-width: ${MOBILE_BREAKPOINT - 1}px)`);
    const title = $("title");
    function phoneTitle(phone) {
      if (phone) {
        title.setAttribute("role", "button");
        title.setAttribute("aria-controls", "sidebar");
        title.tabIndex = 0;
        title.title = "打开会话侧栏";
        title.onclick = toggleSidebar;
        title.onkeydown = event => {
          if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            toggleSidebar();
          }
        };
      } else {
        for (const name of ["role", "aria-controls", "tabindex", "title"]) title.removeAttribute(name);
        title.onclick = title.onkeydown = null;
      }
    }
    // Some Android WebViews keep a wider layout viewport after the host shrinks.
    // Constrain both axes to the visible window, including the software keyboard.
    const viewport = window.visualViewport;
    function fitWindow() {
      const width = Math.min(innerWidth, viewport?.width || innerWidth);
      const height = Math.min(innerHeight, viewport?.height || innerHeight);
      root.style.width = Math.floor(width) + "px";
      root.style.height = Math.floor(height) + "px";
    }
    window.addEventListener("resize", fitWindow);
    viewport?.addEventListener("resize", fitWindow);

    let mode;
    let drawer;
    let desktopVisible = true;
    function refresh() {
      fitWindow();
      inspector.refresh();
      const next = document.documentElement.dataset.displayMode;
      if (!next) return;
      const phone = next === "Android";
      const floating = phone || compact.matches;
      if (mode === next && drawer === floating) return;
      if (drawer === false) desktopVisible = sidebarVisible();
      mode = next;
      drawer = floating;
      root.dataset.chatLayout = phone ? "phone" : "desktop";
      root.toggleAttribute("data-chat-drawer", drawer);
      root.style.setProperty("--sidebar-width", drawer ? SIDEBAR_WIDTH_MOBILE : SIDEBAR_WIDTH);
      root.style.setProperty("--rail-width", SIDEBAR_WIDTH_ICON);
      phoneTitle(phone);
      if (phone) sidebar.append(rail);
      else root.insertBefore(rail, sidebar);
      setSidebar(!drawer && desktopVisible);
    }

    function keydown(event) {
      if (event.isComposing || event.defaultPrevented || $("dialog").open) return;
      const key = event.key.toLowerCase();
      if (key === "escape" && drawer && sidebarVisible()) {
        event.preventDefault();
        setSidebar(false);
        $(mode === "Android" ? "title" : "history-button").focus();
        return;
      }
      if (!event.ctrlKey && !event.metaKey || event.altKey || event.shiftKey) return;
      if (key === SIDEBAR_KEYBOARD_SHORTCUT) {
        event.preventDefault();
        toggleSidebar();
      } else if (key === "j") {
        event.preventDefault();
        setSidebar(true);
        if ($("search-box").hidden) $("search-button").click();
        $("search").select();
      }
    }
    document.addEventListener("keydown", keydown);
    compact.addEventListener("change", refresh);
    return {
      refresh,
    dock:inspector.dock, fileClosed:inspector.fileClosed, reopen:inspector.reopen, manage:inspector.manage,
      get drawer() { return drawer; },
      get singlePage() { return mode === "Android"; },
      dispose() {
        inspector.dispose();
        window.removeEventListener("resize", fitWindow);
        viewport?.removeEventListener("resize", fitWindow);
        root.style.removeProperty("width");
        root.style.removeProperty("height");
        document.removeEventListener("keydown", keydown);
        compact.removeEventListener("change", refresh);
        phoneTitle(false);
        root.insertBefore(rail, sidebar);
        delete root.dataset.chatLayout;
        root.removeAttribute("data-chat-drawer");
        root.style.removeProperty("--sidebar-width");
        root.style.removeProperty("--rail-width");
      },
    };
  },
};

function installInspector({ $, make, icon, button, getState, workspace, openAction, revealInspector, showSessionMenu, send, fill }) {
  const panel = $("inspector");
  const runtime = $("runtime-details");
  const title = $("inspector-title");
  const strip = make("div", "ins-tabs");
  const home = make("div", "ins-home");
  const body = make("div", "ins-body");
  const field = make("form", "ins-search");
  const input = make("input");
  input.type = "search";
  input.placeholder = "搜索文件或输入 URL";
  input.setAttribute("aria-label", input.placeholder);
  field.append(icon("search"), input);
  const actions = make("div", "ins-actions");
  const heading = make("div", "ins-heading", "打开");
  const results = make("div", "ins-results");
  const caption = make("div", "ins-heading");
  body.append(field, heading, actions, caption, results);
  home.append(body);
  title.after(strip);
  runtime.before(home);

  function control(name, label, run) {
    const node = button("", run, "icon-button");
    node.title = label;
    node.setAttribute("aria-label", label);
    node.append(icon(name));
    return node;
  }
  heading.append(control("more", "会话菜单", showSessionMenu));
  panel.append(workspace.panel);
  const viewer = make("div", "ins-viewer");
  panel.append(viewer);
  let serial = 0;
  let refreshFrame;
  let sessionId;
  function terminal() {
    const history = make("div", "ins-log");
    for (const item of getState().workspace.artifacts.filter(item=>item.kind==="command")) {
      history.append(make("strong","",item.title),make("pre","",item.output || item.status));
    }
    if (!history.childElementCount) history.textContent = "本会话暂无终端记录";
    const command = make("input");
    command.placeholder = "输入命令，添加到聊天后确认执行";
    command.value = active.command || "";
    command.oninput = () => active.command = command.value;
    const compose = () => {
      if (!command.value.trim()) return;
      const draft = $("input");
      if (draft.value.trim()) { command.setCustomValidity("输入框已有草稿，请先处理草稿"); command.reportValidity(); return; }
      fill("/tool terminal_run " + JSON.stringify({command:command.value}));
      $("inspector-close").click();
      draft.focus();
    };
    const row = make("div","ins-command");
    row.append(command,button("添加到聊天",compose));
    viewer.append(history,row);
    history.scrollTop = history.scrollHeight;
  }
  let lastBounds = "";
  function layoutSurface() {
    cancelAnimationFrame(refreshFrame);
    refreshFrame = requestAnimationFrame(() => {
      if (!sessionId) return;
      const kind = active?.kind;
      const native = kind === "background" || (kind === "files" && !active.file);
      const shown = native && !viewer.hidden && !panel.hidden && !$("workbench").hidden &&
        !$("runtime-details").hidden && !document.hidden &&
        !document.querySelector("dialog[open], #model-picker:not([hidden]), #sidebar-scrim:not([hidden])");
      const bounds = shown && viewer.getBoundingClientRect();
      const rect = bounds?.width && bounds.height ? {
        x:bounds.x/innerWidth,y:bounds.y/innerHeight,w:bounds.width/innerWidth,h:bounds.height/innerHeight
      } : null;
      const message = {sessionId,displayId:kind==="background" ? active.display : -1,rect};
      const key = JSON.stringify(message);
      if (lastBounds !== key) {
        lastBounds = key;
        send("inspector-layout",message);
      }
    });
  }
  const sizeWatch = new ResizeObserver(layoutSurface);
  sizeWatch.observe(viewer);
  const visibility = new MutationObserver(layoutSurface);
  visibility.observe(document.body,{subtree:true,attributes:true,attributeFilter:["open"]});
  for (const node of [panel,$("runtime-details"),$("workbench"),$("sidebar-scrim"),$("model-picker"),...document.querySelectorAll("dialog")]) {
    if (node) visibility.observe(node,{attributes:true,attributeFilter:["hidden","open"]});
  }
  document.addEventListener("visibilitychange",layoutSurface);
  window.addEventListener("resize",layoutSurface);

  for (const [label, glyph, run] of [
    ["侧边聊天", "compose", () => openAction("agents")],
    ["终端", "term", () => dock("terminal")],
    ["页面", "browser", () => openAction("browser")],
    ["文件", "folder", () => workspace.enabled("files") ? dock("files") : openAction("files")],
  ]) {
    const item = button(label, run, "ins-action");
    item.prepend(icon(glyph));
    actions.append(item);
  }

  const tabs = [];
  let active;
  let restoringFile = false;
  function select(tab, mounted = false) {
    cancelAnimationFrame(refreshFrame);
    if (!mounted) workspace.close();
    active = tab;
    if(tab)requestAnimationFrame(()=>tab.node.scrollIntoView({block:"nearest",inline:"nearest"}));
    viewer.replaceChildren();
    const native = tab?.kind==="background" || (tab?.kind==="files" && !tab.file);
    viewer.hidden = !native && tab?.kind!=="terminal";
    home.hidden = !!tab?.kind;
    panel.classList.toggle("ins-start", !!tab);
    for (const entry of tabs) entry.node.classList.toggle("selected", entry === tab);
    runtimeButton.setAttribute("aria-pressed", String(!tab));
    layoutSurface();
    if (native) workspace.close();
    else if (tab?.kind === "terminal") terminal();
    else if (tab?.kind && !mounted) {
      restoringFile = true;
      try { workspace.open(tab.kind); } finally { restoringFile = false; }
      if (tab.file) {
        const file = getState().workspace.artifacts.find(x=>x.id===tab.file);
        if (file) workspace.choose(file, "files");
      }
    } else if (tab && !tab.kind) {
      input.value = tab.query;
      refresh();
    }
    (tab?.node || runtimeButton).scrollIntoView({ block: "nearest", inline: "nearest" });
  }
  const runtimeButton = button("", () => select(null), "ins-runtime");
  const runtimeName = make("span");
  runtimeButton.append(icon("hegimi"), runtimeName);
  const add = control("plus", "新建标签页", () => newTab());
  strip.append(runtimeButton);
  add.classList.add("ins-add");
  strip.after(add);
  const names = {browser:"浏览器",agents:"子智能体",files:"文件",terminal:"终端",objects:"会话活动",goals:"目标与计划",windows:"窗口",notes:"批注",journal:"执行记录",references:"会话资料"};
  function dock(kind, file) {
    if (restoringFile) return;
    const key = kind + (file?.id || "");
    const existing = tabs.find(t=>t.key===key);
    if (existing) {
      if (existing !== active || kind==="terminal") select(existing, kind!=="terminal");
      return;
    }
    newTab({kind,key,file:file?.id,title:file?.title || names[kind] || kind},kind!=="terminal");
  }
  function newTab(options = {}, mounted = false) {
    const tab = { id:String(++serial), query: "", ...options, node: make("div", "ins-tab") };
    tab.label = make("span", "", tab.title || "新标签页");
    const pick = button("", () => select(tab), "ins-pick");
    pick.append(icon(({browser:"browser",files:"folder",terminal:"term",background:"side",agents:"compose"})[tab.kind] || "plus"), tab.label);
    tab.close = () => {
      const index = tabs.indexOf(tab);
      if (tab.kind==="background") dismissed.add(tab.key);
      tabs.splice(index, 1);
      tab.node.remove();
      if (!tabs.length) newTab();
      else if (active === tab) select(tabs[index] || tabs.at(-1));
    };
    tab.node.append(pick, control("close", "关闭标签页", tab.close));
    tabs.push(tab);
    strip.append(tab.node);
    if (tab.kind==="background") { revealInspector(); mounted=false; }
    select(tab,mounted);
    if (!panel.hidden && !tab.kind && matchMedia("(pointer:fine)").matches) input.focus();
  }
  function openItem(item) {
    if (item.kind === "browser") {
      if (workspace.enabled("browser")) workspace.visit(item.subtitle);
      else openAction("browser");
      return;
    }
    if (!workspace.enabled("files")) return openAction("files");
    workspace.open("files",item);
    workspace.choose(item,"files");
  }
  const dismissed = new Set();
  function syncTabs(state) {
    if (!state) return;
    if (sessionId !== state.sessionId) {
      const initial = sessionId == null;
      sessionId = state.sessionId;
      dismissed.clear();
      if (!initial) {
        for (const tab of tabs.splice(0)) tab.node.remove();
        newTab();
      }
    }
    const available = new Map();
    if (state.actions?.hiddenBrowser != null) {
      const title = state.actions.hiddenBrowser;
      available.set(0, title && title !== "新标签页" ? "后台 · " + title : "后台浏览器");
    }
    for (const w of state.actions?.backgroundWindows || []) available.set(w.display_id,w.package);
    for (const key of dismissed) if (!available.has(key)) dismissed.delete(key);
    for (const tab of [...tabs]) {
      if (tab.kind!=="background" || available.has(tab.key)) continue;
      tabs.splice(tabs.indexOf(tab),1);
      tab.node.remove();
      if (tab===active) tabs.length ? select(tabs[0]) : newTab();
    }
    for (const [key,title] of available) {
      const tab = tabs.find(t=>t.key===key);
      if (tab) tab.label.textContent=title;
      else if (!dismissed.has(key)) newTab({kind:"background",display:key,key,title});
    }
  }
  let enabledPlugins;
  let lastItems;
  let lastQuery;
  function refresh() {
    const state = getState();
    syncTabs(state);
    const enabled = state?.plugins?.filter(p=>p.official && p.enabled).map(p=>p.id).join(",");
    if (enabled !== enabledPlugins) {
      enabledPlugins = enabled;
      lastBounds = "";
      layoutSurface();
    }
    const session = state?.sessions.find(x => String(x.id) === String(state.sessionId));
    runtimeName.textContent = session?.title || "Androiddesktop";
    runtimeButton.title = "运行详情与插件 · " + runtimeName.textContent;
    if (!active || active.kind) return;
    const query = input.value.trim().toLowerCase();
    const artifacts = state?.workspace?.artifacts;
    if (lastItems === artifacts && lastQuery === query) return;
    lastItems = artifacts;
    lastQuery = query;
    caption.textContent = query ? "搜索结果" : "推荐";
    results.replaceChildren();
    const items = (artifacts || []).filter(item =>
      (item.kind === "file" || (item.kind === "browser" && /^https?:\/\//i.test(item.subtitle))) &&
      [item.title, item.subtitle].join(" ").toLowerCase().includes(query)).reverse();
    for (const item of query ? items : items.slice(0, 4)) {
      const page = item.kind === "browser";
      const row = button("", () => openItem(item), "ins-result");
      const copy = make("span");
      copy.append(make("span", "", item.title || item.subtitle), make("small", "", page ? item.subtitle : "文件"));
      row.append(icon(page ? "browser" : "document"), copy);
      results.append(row);
    }
    if (!items.length) results.textContent = query ? "未找到会话文件，可输入网址后回车打开" : "暂无最近打开的网页或文件";
  }
  input.oninput = () => {
    active.query = input.value;
    active.label.textContent = input.value.trim() || "新标签页";
    refresh();
  };
  field.onsubmit = event => {
    event.preventDefault();
    const value = input.value.trim();
    if (!value) return;
    if (/^https?:\/\//i.test(value) || /^(localhost|[\w.-]+\.\w+)(:\d+)?([/?#]|$)/i.test(value) && !results.firstElementChild) {
      const url = /^https?:\/\//i.test(value) ? value : "https://" + value;
      let address;
      try {
        address = new URL(url);
      } catch {
        results.textContent = "网址格式无效";
        return;
      }
      openItem({ kind: "browser", subtitle: address.href });
    } else results.firstElementChild?.click();
  };
  input.onkeydown = event => {
    if (event.key==="Enter" && !event.isComposing) { event.preventDefault(); field.requestSubmit(); }
  };
  newTab();
  function requireTabPlugin(kind) {
    const plugin = {terminal:"official-terminal", agents:"official-codex-agents",background:"official-background-windows"}[kind];
    if (plugin && !getState().plugins.some(p=>p.official && p.enabled && p.id===plugin))
      throw new Error("此标签对应的插件已停用");
    if (kind && !workspace.enabled(kind)) throw new Error("此标签对应的插件已停用");
  }
  function manage({action, kind = "blank", tab_id, title, reuse}, reveal) {
    const tab = tabs.find(item => item.id === tab_id);
    if (action === "select" || action === "close") {
      if (!tab) throw new Error("当前会话中没有该标签页");
      if (action === "close") {
        if (tab.command?.trim() || tab.query?.trim()) throw new Error("标签页有未提交内容，请手动关闭");
        tab.close();
      } else {
        requireTabPlugin(tab.kind);
        reveal();
        select(tab);
      }
    } else if (action === "create") {
      if (kind !== "blank" && !Object.hasOwn(names, kind)) throw new Error("未知标签类型");
      requireTabPlugin(kind);
      reveal();
      const existing = reuse && tabs.find(item=>item.kind===kind);
      if (existing) select(existing);
      else newTab({kind:kind === "blank" ? "" : kind, title:title?.trim() || names[kind] || "新标签页"});
    }
    return tabs.map(item => ({tab_id:item.id, kind:item.kind || "blank",
      title:item.label.textContent, selected:item === active}));
  }
  return { refresh, dock,
    manage,
    fileClosed(event) { if (event.sessionId===sessionId && active?.kind==="files") active.close(); },
    reopen() { if (active?.kind) select(active); },
    dispose() {
    cancelAnimationFrame(refreshFrame);
    workspace.close();
    document.querySelector(".workspace").append(workspace.panel);
    visibility.disconnect();
    sizeWatch.disconnect();
    window.removeEventListener("resize",layoutSurface);
    document.removeEventListener("visibilitychange",layoutSurface);
    if (sessionId) send("inspector-layout",{sessionId,rect:null});
    viewer.remove();
    add.remove();
    strip.remove();
    home.remove();
    panel.classList.remove("ins-start");
  } };
}
