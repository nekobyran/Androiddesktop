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

// CodexMax control-center.js uses grapheme clusters, a 48-glyph tail and eight 24 ms steps.
const segmenter=typeof Intl.Segmenter==="function" ? new Intl.Segmenter(undefined,{granularity:"grapheme"}) : null;
const sparks=["#ff5368","#ff9c43","#f5d343","#65cf80","#42c8d6","#7885f5","#cf73e7"];
let lastBurst=0;
function burst(el) {
  const now=performance.now();
  if(now-lastBurst<50 || document.hidden || !el.isConnected)return;
  lastBurst=now;
  const rect=el.getBoundingClientRect();
  if(!rect.width || rect.bottom<0 || rect.top>innerHeight)return;
  for(const color of sparks){
    const piece=document.createElement("i");
    piece.setAttribute("aria-hidden","true");
    piece.className="reply-spark";
    piece.style.cssText="position:fixed;left:"+(rect.left+rect.width/2)+"px;top:"+(rect.top+rect.height/2)+"px;width:4px;height:7px;pointer-events:none;z-index:2147483647;border-radius:1px;background:"+color;
    document.body.append(piece);
    const angle=Math.random()*Math.PI*2, distance=14+Math.random()*22;
    const animation=piece.animate([{transform:"translate(-50%,-50%) rotate(0deg)",opacity:1},
      {transform:"translate("+Math.cos(angle)*distance+"px,"+(Math.sin(angle)*distance+18)+"px) rotate("+(Math.random()*420-210)+"deg)",opacity:0}],
      {duration:550+Math.random()*250,easing:"ease-out"});
    animation.onfinish=()=>piece.remove();
  }
}
export function streamReply(progress,session) {
  const text=session?.busy ? session.partial || "" : "";
  if(!text){
    const status=session?.busy?"正在处理…":"";
    if(progress.textContent!==status || progress.firstElementChild) progress.textContent=status;
    return;
  }
  let line=progress.firstElementChild;
  if(!line || line.dataset.session!==String(session.id)){
    line=document.createElement("span");
    line.className="reply-stream";
    line.dataset.session=String(session.id);
    progress.replaceChildren(line);
  }
  const old=line.textContent;
  if(old===text)return;
  const chunk=text.slice(old.length);
  if(!text.startsWith(old) || chunk.length>512 || text.length>16384 || document.hidden ||
    document.documentElement.matches('[data-reduced-motion],[data-pref-motion=reduce]') ||
    matchMedia('(prefers-reduced-motion:reduce)').matches){
    line.textContent=text;
    return;
  }
  const parts=segmenter ? Array.from(segmenter.segment(chunk),s=>s.segment) : Array.from(chunk);
  if(parts.length>48)line.append(parts.splice(0,parts.length-48).join(""));
  const interval=960/(30+(text.length>4096?text.length:text.replace(/\s/gu,"").length));
  let index=0;
  for(const part of parts){
    if(!part.trim()){line.append(part);continue;}
    const el=document.createElement("span");
    el.className="reply-glyph";
    el.textContent=part;
    el.style.setProperty("--glyph-delay",Math.round(index++*interval)+"ms");
    el.onanimationstart=()=>burst(el);
    el.onanimationend=()=>{
      if(el.previousSibling?.nodeType===3){el.previousSibling.appendData(part);el.remove();}
      else el.replaceWith(part);
    };
    line.append(el);
  }
  while(line.childElementCount>48)line.firstElementChild.replaceWith(line.firstElementChild.textContent);
}
