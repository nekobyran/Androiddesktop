"use strict";

// Each Chromium item stylesheet uses :host and local IDs. Keep its DOM scoped
// to the row, and keep navigation and downloads on the existing native bridge.
const browserItems = (() => {
  const day = new Intl.DateTimeFormat("zh-CN", { year: "numeric", month: "long", day: "numeric", weekday: "long" });
  const time = new Intl.DateTimeFormat("zh-CN", { hour: "2-digit", minute: "2-digit", hour12: false });

  function node(tag, id, value) {
    const part = element(tag, "", value);
    part.id = id;
    return part;
  }

  function root(host, kind) {
    const shadow = host.attachShadow({ mode: "open" });
    for (const path of [kind + "_item.css", "browser-item-bindings.css"]) {
      const sheet = document.createElement("link");
      sheet.rel = "stylesheet";
      sheet.href = path;
      shadow.append(sheet);
    }
    return shadow;
  }

  function openButton(run) {
    const link = document.createElement("button");
    link.type = "button";
    link.className = "open";
    link.addEventListener("click", () => run(false));
    link.addEventListener("auxclick", event => {
      if (event.button === 1) run(true);
    });
    return link;
  }

  function menu(container, host, actions, title) {
    const more = node("button", "menuButton");
    more.type = "button";
    more.setAttribute("aria-label", "更多操作 · " + title);
    more.setAttribute("aria-expanded", "false");
    actions.hidden = true;
    const toggle = visible => {
      more.setAttribute("aria-expanded", String(visible));
      host.toggleAttribute("is-selected-item_", visible);
      actions.hidden = !visible;
    };
    more.addEventListener("click", () => toggle(actions.hidden));
    container.addEventListener("keydown", event => {
      if (event.key === "Escape" && !actions.hidden) {
        event.stopPropagation();
        toggle(false);
        more.focus();
      }
    });
    return more;
  }

  function library(current, entry, index, open, actions) {
    const history = current.kind === "history";
    const container = element("section", "browser-record");
    const host = element("div", history ? "visit" : "bookmark");
    container.append(host, actions);
    const shadow = root(host, current.kind);
    const title = entry.title || "未命名";
    const more = menu(container, host, actions, title);
    const link = openButton(open);
    link.title = entry.url;
    link.setAttribute("aria-label", title + " · " + entry.url);
    if (!history) {
      const icon = node("span", "icon");
      icon.setAttribute("aria-hidden", "true");
      link.id = "website-text";
      const name = node("span", "website-title", title);
      const url = node("span", "website-url", entry.url);
      name.className = url.className = "elided-text";
      link.append(name, url);
      shadow.append(icon, link, more);
      return container;
    }

    const stamp = new Date(entry.timestamp);
    const date = day.format(stamp);
    const sameDay = item => item && day.format(new Date(item.timestamp)) === date;
    host.toggleAttribute("is-card-start", !sameDay(current.entries[index - 1]));
    host.toggleAttribute("is-card-end", !sameDay(current.entries[index + 1]));
    const main = node("div", "main-container");
    const header = node("div", "date-accessed", date);
    header.setAttribute("role", "heading");
    header.setAttribute("aria-level", "3");
    const item = node("div", "item-container");
    const info = node("div", "item-info");
    const row = node("div", "item-info-row");
    const when = node("time", "timeAccessed", time.format(stamp));
    when.dateTime = stamp.toISOString();
    const site = node("div", "title-and-domain");
    const icon = element("span", "website-icon");
    icon.setAttribute("aria-hidden", "true");
    link.classList.add("website-link");
    const domain = entry.url.replace(/^https?:\/\//i, "").split("/")[0];
    link.append(icon, element("span", "website-title", title), node("span", "domain", domain));
    site.append(link);
    row.append(when, site);
    info.append(row);
    const controls = node("div", "options");
    controls.append(more);
    item.append(info, controls);
    main.append(header, item);
    shadow.append(main);
    return container;
  }

  function download(record, description, action) {
    const host = element("div", "download");
    const shadow = root(host, "downloads");
    const card = node("section", "content");
    card.classList.toggle("is-active", record.active || record.status === 8);
    const body = node("div", "main-content");
    const icon = element("span", "icon-wrapper");
    icon.setAttribute("aria-hidden", "true");
    const details = node("div", "details");
    const name = node("div", "name", record.title || record.fileName);
    name.title = name.textContent;
    const status = element("div", "description", description);
    if (record.status === 16) status.setAttribute("description-color", "red");
    details.append(name, status);
    if (record.active) {
      const progress = node("progress", "progress");
      progress.setAttribute("aria-label", name.textContent);
      if (record.totalBytes > 0) {
        progress.max = record.totalBytes;
        progress.value = record.bytesDownloaded;
      }
      details.append(progress);
    }
    const controls = element("div", "controls");
    controls.append(action);
    details.append(controls);
    body.append(icon, details);
    card.append(body);
    shadow.append(card);
    return host;
  }

  return { library, download };
})();
