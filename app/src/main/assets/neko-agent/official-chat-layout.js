import {
  MOBILE_BREAKPOINT, SIDEBAR_WIDTH, SIDEBAR_WIDTH_ICON,
  SIDEBAR_WIDTH_MOBILE, SIDEBAR_KEYBOARD_SHORTCUT,
} from "./official-layout-metrics.js";

// Bundled UI contribution only. No native port, provider state or message bodies.
export const chatLayout = {
  id: "official-chat-layout",
  install({ $, make, icon, button, toggleSidebar, sidebarVisible, setSidebar }) {
    const root = $("workbench");
    const sidebar = $("sidebar");
    const rail = root.querySelector(".rail");
    const list = $("session-list");
    const compact = matchMedia(`(max-width: ${MOBILE_BREAKPOINT - 1}px)`);
    const header = document.querySelector(".workspace-header");
    const start = button("", () => $("sidebar").querySelector('[data-action="new-session"]').click(), "icon-button layout-start");
    start.append(icon("compose"));
    start.title = "新聊天";
    start.setAttribute("aria-label", start.title);
    header.querySelector("#session-menu").before(start);

    const group = make("div", "layout-filters");
    group.setAttribute("role", "group");
    group.setAttribute("aria-label", "筛选会话");
    const empty = make("div", "session-empty layout-empty");
    const types = [
      ["全部", () => true],
      ["运行中", row => row.querySelector(".session-running")],
      ["子代理", row => row.classList.contains("child-session-row")],
    ];
    let selected = 0;
    const filters = types.map(([label], index) => {
      const control = button(label, () => {
        selected = index;
        filterRows();
      }, "layout-filter");
      group.append(control);
      return control;
    });
    list.before(group);
    list.after(empty);
    function filterRows() {
      filters.forEach((control, index) => control.setAttribute("aria-pressed", String(index === selected)));
      const rows = [...list.querySelectorAll(".session-row")];
      const [label, accept] = types[selected];
      for (const row of rows) row.hidden = !accept(row);
      empty.hidden = !rows.length || rows.some(row => !row.hidden);
      empty.textContent = "没有符合条件的" + label + "会话";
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
        $("sidebar-toggle").focus();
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
    filterRows();
    return {
      refresh, filterRows,
      get drawer() { return drawer; },
      get singlePage() { return mode === "Android"; },
      dispose() {
        window.removeEventListener("resize", fitWindow);
        viewport?.removeEventListener("resize", fitWindow);
        root.style.removeProperty("width");
        root.style.removeProperty("height");
        document.removeEventListener("keydown", keydown);
        compact.removeEventListener("change", refresh);
        for (const row of list.querySelectorAll(".session-row")) row.hidden = false;
        start.remove();
        group.remove();
        empty.remove();
        root.insertBefore(rail, sidebar);
        delete root.dataset.chatLayout;
        root.removeAttribute("data-chat-drawer");
        root.style.removeProperty("--sidebar-width");
        root.style.removeProperty("--rail-width");
      },
    };
  },
};
