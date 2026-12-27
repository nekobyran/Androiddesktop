import { copyText } from "./agent-clipboard.js";

const tags = Object.freeze({
  Paragraph: "p", BlockQuote: "blockquote", Item: "li", Emphasis: "em", Strong: "strong",
  Strikethrough: "del", HtmlBlock: "pre", TableRow: "tr",
});
const heading = { H1: "h2", H2: "h3", H3: "h4", H4: "h5", H5: "h6", H6: "h6" };

// The parser supplies tokens, never HTML. Even raw tags are displayed as text.
// Images are represented by their alt text, without fetching third-party content.
export function renderReply(message, { make, button, icon, notice, visit, plan }) {
  const root = make("article", "message message-assistant reply");
  const body = make("div", "reply-body");
  const stack = [body];
  const parent = () => stack[stack.length - 1];

  function start(tag) {
    const name = typeof tag === "string" ? tag : Object.keys(tag)[0];
    const args = tag[name];
    let node;
    if (name === "CodeBlock") {
      const box = make("section", "reply-snippet");
      const bar = make("div", "reply-code-bar");
      const language = args?.Fenced?.trim().split(/\s+/)[0] || "代码";
      const code = make("code");
      const pre = make("pre");
      const copy = button("复制", () => copyText(box, code.textContent, notice, "代码已复制"), "reply-action");
      copy.setAttribute("aria-label", "复制代码");
      bar.append(make("span", "", language), copy);
      pre.tabIndex = 0;
      pre.append(code);
      box.append(bar, pre);
      parent().append(box);
      return stack.push(code);
    }
    if (name === "Table") {
      const scroller = make("div", "reply-table");
      scroller.tabIndex = 0;
      const table = make("table");
      scroller.append(table);
      parent().append(scroller);
      return stack.push(table);
    }
    if (name === "TableHead") {
      node = make("tr", "reply-head");
    } else if (name === "TableCell") {
      node = make(parent().classList.contains("reply-head") ? "th" : "td");
    } else if (name === "Heading") {
      node = make(heading[args.level] || "h4");
    } else if (name === "List") {
      node = make(args == null ? "ul" : "ol");
      if (args != null) node.start = args;
    } else if (name === "Link" && /^https?:\/\//i.test(args.dest_url) && visit) {
      node = button("", () => visit(args.dest_url), "reply-link");
      node.title = args.dest_url;
    } else {
      node = make(tags[name] || "span");
    }
    parent().append(node);
    stack.push(node);
  }

  for (const entry of message.presentation) {
    if (typeof entry === "string") {
      if (entry === "SoftBreak") parent().append("\n");
      if (entry === "HardBreak") parent().append(make("br"));
      if (entry === "Rule") parent().append(make("hr"));
    } else if ("Start" in entry) start(entry.Start);
    else if ("End" in entry) stack.pop();
    else if ("Code" in entry) parent().append(make("code", "", entry.Code));
    else if ("TaskListMarker" in entry) {
      const tick = make("input");
      tick.type = "checkbox";
      tick.disabled = true;
      tick.checked = entry.TaskListMarker;
      parent().append(tick);
    } else parent().append(entry.Text ?? entry.Html ?? entry.InlineHtml ?? "");
  }

  const footer = make("div", "reply-actions");
  if (message.attribution) {
    const label = make("small", "", message.attribution);
    label.title = message.attribution;
    footer.append(label);
  }
  if (plan) {
    const items = [...body.querySelectorAll(":scope > ol > li, :scope > ul > li")];
    if (items.length) footer.append(button("转为计划", () => plan(items.map(item => ({
      text: item.textContent.trim(), status: item.querySelector(":scope > input:checked") ? "completed" : "pending",
    }))), "reply-action"));
  }
  const copy = button("复制", () => copyText(root, message.text, notice, "回复已复制"), "reply-action");
  copy.setAttribute("aria-label", "复制整条回复");
  footer.append(copy);
  root.append(body, footer);
  return root;
}
