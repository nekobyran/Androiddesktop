/**
 * Built-in slash-command templates for hegimi.
 *
 * Argument expansion follows OpenCode command placeholders:
 * https://opencode.ai/docs/commands/
 *
 * Template commands rewrite prompts. Navigation commands only open existing
 * host views and never run tools, issue model requests or commit a plan.
 */

export const OFFICIAL_COMMANDS_ID = "official-commands";

const STORAGE_VERSION = 1;
const COMMAND_NAME = /^[\p{L}\p{N}][\p{L}\p{N}._-]{0,63}$/u;
const LOCAL_COMMANDS = Object.freeze([
  "tool", "help", "clear", "new", "reset", "compact", "undo", "redo", "init",
  "model", "models", "agent", "agents", "skill", "skills", "permission",
  "permissions", "status", "stop", "exit", "share", "export",
]);
const LOCAL_COMMAND_SET = new Set(LOCAL_COMMANDS);
const LOCAL_DIRECTIVE = new RegExp(`^\\/(?:${LOCAL_COMMANDS.join("|")})(?:\\s|$)`, "i");

const BUILTIN_COMMANDS = Object.freeze([
  Object.freeze({
    name: "explain",
    description: "按执行顺序解释代码或现象，不改文件",
    usage: "/explain <代码或现象>",
    template: "请解释下面的代码或现象。先给出结论，再按执行顺序说明关键逻辑、边界条件和可能的坑；不要修改文件。\n\n$ARGUMENTS",
  }),
  Object.freeze({
    name: "review",
    description: "审查改动或方案，按严重程度列出问题和建议",
    usage: "/review <改动或方案>",
    template: "请审查以下改动或方案，按严重程度列出问题、证据和修复建议；没有问题时明确说明。只做审查，不要直接改文件。\n\n$ARGUMENTS",
  }),
  Object.freeze({
    name: "fix",
    description: "定位并最小修复问题，同时说明验证结果",
    usage: "/fix \"问题\" \"补充上下文\"",
    template: "请定位并修复问题：$1\n\n补充上下文：$2\n\n先确认根因，再做最小修复，最后说明验证结果；不要执行无关改动。",
  }),
  Object.freeze({
    name: "plan",
    description: "只制定实施计划，不修改文件",
    usage: "/plan <目标>",
    template: "先不要修改文件。针对以下目标给出可执行计划，列出步骤、涉及文件、风险和验收方式，并指出需要我确认的决策。\n\n$ARGUMENTS",
  }),
]);

const BUILTIN_NAMES = new Set(BUILTIN_COMMANDS.map(({ name }) => name));
let warnedAboutData = false;

function warnOnce(host, message) {
  if (warnedAboutData) return;
  warnedAboutData = true;
  host.notice(message, true);
}

function normalizeName(value) {
  return String(value ?? "").trim().replace(/^\//, "").toLowerCase();
}

function analyzeTemplate(template) {
  let hasArguments = false;
  let highest = 0;
  const pattern = /\$ARGUMENTS|\$(\d+)/g;
  let match = pattern.exec(template);
  while (match) {
    if (match[0] === "$ARGUMENTS") {
      hasArguments = true;
    } else {
      const index = Number(match[1]);
      if (Number.isSafeInteger(index) && index > 0) highest = Math.max(highest, index);
    }
    match = pattern.exec(template);
  }
  return { hasArguments, highest, hasPositional: highest > 0 };
}

function splitArguments(raw) {
  const tokens = [];
  let current = "";
  let quote = "";
  let started = false;
  for (const character of raw) {
    if (quote) {
      if (character === quote) quote = "";
      else current += character;
      started = true;
      continue;
    }
    if (character === "\"" || character === "'") {
      quote = character;
      started = true;
    } else if (/\s/.test(character)) {
      if (started) {
        tokens.push(current);
        current = "";
        started = false;
      }
    } else {
      current += character;
      started = true;
    }
  }
  if (quote) throw new Error(quote === "\"" ? "双引号未闭合" : "单引号未闭合");
  if (started) tokens.push(current);
  return tokens;
}

function neutralizeLocalDirective(text) {
  if (!text || !LOCAL_DIRECTIVE.test(text)) return text;
  return `请按以下提示词执行：\n\n${text}`;
}

function renderCommand(command, rawArguments) {
  const raw = String(rawArguments ?? "").trim();
  const info = analyzeTemplate(command.template);
  let output;
  if (info.hasArguments || info.hasPositional) {
    const tokens = info.hasPositional ? splitArguments(raw) : [];
    output = command.template.replace(/\$ARGUMENTS|\$(\d+)/g, (match, digits) => {
      if (match === "$ARGUMENTS") return raw;
      const index = Number(digits);
      if (!Number.isSafeInteger(index) || index < 1) return match;
      if (index === info.highest) return tokens.slice(index - 1).join(" ");
      return tokens[index - 1] ?? "";
    });
  } else {
    output = raw ? `${command.template.trimEnd()}\n\n${raw}` : command.template;
  }
  return neutralizeLocalDirective(output.trim());
}

function usageFor(command) {
  if (command.usage) return command.usage;
  const info = analyzeTemplate(command.template);
  if (info.hasArguments) return `/${command.name} <参数>`;
  if (info.hasPositional) {
    const count = Math.min(info.highest, 3);
    const placeholders = Array.from({ length: count }, (_, index) => `<参数${index + 1}>`);
    return `/${command.name} ${placeholders.join(" ")}${info.highest > count ? " …" : ""}`;
  }
  return `/${command.name}`;
}

function parseInvocation(text) {
  const value = String(text ?? "").trim();
  const match = /^\/([^\s/]+)([\s\S]*)$/.exec(value);
  if (!match) return null;
  return {
    name: normalizeName(match[1]),
    rawArguments: match[2].replace(/^\s+/, "").trimEnd(),
  };
}

function draftArguments(text, name) {
  const invocation = parseInvocation(text);
  return invocation && invocation.name === name ? invocation.rawArguments : "";
}

function readCommands(host) {
  let data;
  try {
    data = host.readData();
  } catch (error) {
    warnOnce(host, `读取命令数据失败：${error?.message || "未知错误"}`);
    return [];
  }

  let rows;
  if (Array.isArray(data)) rows = data;
  else if (data && typeof data === "object" && Array.isArray(data.commands)) rows = data.commands;
  else rows = null;
  if (rows === null) {
    if (data != null) warnOnce(host, "命令数据格式无法识别，已使用内置命令。");
    return [];
  }

  const used = new Set([...BUILTIN_NAMES, ...LOCAL_COMMAND_SET]);
  const commands = [];
  let invalid = 0;
  for (const row of rows) {
    if (!row || typeof row !== "object" || Array.isArray(row)) {
      invalid += 1;
      continue;
    }
    const name = normalizeName(row.name);
    const template = typeof row.template === "string" ? row.template : "";
    if (!COMMAND_NAME.test(name) || used.has(name) || !template.trim()) {
      invalid += 1;
      continue;
    }
    const description = typeof row.description === "string" ? row.description.trim() : "";
    commands.push({ name, description, template });
    used.add(name);
  }
  if (invalid) warnOnce(host, "部分自定义命令无效，已忽略。");
  return commands;
}

function persist(host, commands) {
  const value = {
    version: STORAGE_VERSION,
    commands: commands.map(({ name, description, template }) => ({ name, description, template })),
  };
  try {
    host.writeData(value);
    return true;
  } catch (error) {
    host.notice(`保存命令失败：${error?.message || "未知错误"}`, true);
    return false;
  }
}

function validateName(host, value, commands, previousName) {
  const name = normalizeName(value);
  if (!name) {
    host.notice("请输入命令名。", true);
    return "";
  }
  if (!COMMAND_NAME.test(name)) {
    host.notice("命令名需为 1 至 64 个字母、数字、汉字、点、横线或下划线。", true);
    return "";
  }
  if (LOCAL_COMMAND_SET.has(name)) {
    host.notice(`/${name} 是宿主本地指令，不能覆盖。`, true);
    return "";
  }
  if (BUILTIN_NAMES.has(name)) {
    host.notice(`/${name} 是内置命令，不能覆盖。`, true);
    return "";
  }
  if (commands.some((command) => command.name === name && command.name !== previousName)) {
    host.notice(`/${name} 已存在。`, true);
    return "";
  }
  return name;
}

function validateTemplate(host, value) {
  const template = String(value ?? "");
  if (!template.trim()) {
    host.notice("请输入命令模板。", true);
    return "";
  }
  if (LOCAL_DIRECTIVE.test(template.trim())) {
    host.notice("模板不能以宿主本地指令开头。", true);
    return "";
  }
  return template;
}

function showManager(host) {
  const custom = readCommands(host);
  const commands = [
    ...BUILTIN_COMMANDS.map((command) => ({ ...command, builtin: true })),
    ...custom.map((command) => ({ ...command, builtin: false })),
  ];

  const search = host.inputField("", "search");
  search.placeholder = "搜索名称、说明或模板";
  search.setAttribute("aria-label", "搜索命令");
  const count = host.make("p", "muted");
  const list = host.make("div", "list");

  const makeRow = (command) => {
    const row = host.make("div", "list-item");
    const title = host.button("", () => showPreview(host, command), "row-title");
    title.append(host.make("strong", "", `/${command.name}`));
    if (command.description) title.append(host.make("small", "", command.description));
    title.append(host.make("small", "", usageFor(command)));
    row.append(title, host.button("预览", () => showPreview(host, command)));
    if (!command.builtin) row.append(host.button("编辑", () => showEditor(host, command)));
    return row;
  };

  const render = () => {
    const query = search.value.trim().toLowerCase();
    const matches = commands.filter((command) => !query ||
      [command.name, command.description, command.template, command.usage || "",
        command.builtin ? "内置" : "自定义"].join("\n").toLowerCase().includes(query));
    const builtins = matches.filter((command) => command.builtin);
    const customs = matches.filter((command) => !command.builtin);
    list.replaceChildren();
    if (builtins.length) {
      list.append(host.make("p", "muted", "内置命令"));
      for (const command of builtins) list.append(makeRow(command));
    }
    if (customs.length) {
      list.append(host.make("p", "muted", "自定义命令"));
      for (const command of customs) list.append(makeRow(command));
    }
    if (!matches.length) list.append(host.make("p", "muted", "没有匹配的命令。"));
    count.textContent = query
      ? `匹配 ${matches.length} 个命令`
      : `内置 ${builtins.length} 个 · 自定义 ${custom.length} 个`;
  };

  search.addEventListener("input", render);
  host.showDialog(
    OFFICIAL_COMMANDS_ID,
    "自定义命令",
    host.make("p", "", "把常用提示词保存为斜杠命令。发送时只展开为文本，不执行 shell。"),
    host.make("p", "muted",
      "支持 $ARGUMENTS、$1、$2；引号可保留带空格的参数；模板没有占位符时，参数会追加到末尾。宿主本地指令不可覆盖。"),
    host.field("搜索", search),
    count,
    list,
    host.controls(
      host.button("新建命令", () => showEditor(host), "small primary"),
      host.button("关闭", () => host.close()),
    ),
  );
  render();
}

function showPreview(host, command) {
  const args = host.inputField(draftArguments(host.getInput(), command.name));
  args.placeholder = usageFor(command);
  args.setAttribute("aria-label", "命令参数");
  const output = host.make("pre", "detail-code");
  output.setAttribute("aria-live", "polite");
  const status = host.make("p", "muted");
  status.setAttribute("role", "status");
  const fillButton = host.button("填入草稿", () => {
    try {
      const prompt = renderCommand(command, args.value);
      if (!prompt) {
        host.notice("命令展开后为空，请补充参数。", true);
        return;
      }
      host.fill(prompt);
      host.close();
      host.focus();
    } catch (error) {
      host.notice(`参数错误：${error.message}`, true);
    }
  }, "small primary");

  const update = () => {
    try {
      const prompt = renderCommand(command, args.value);
      output.textContent = prompt || "（空）";
      status.textContent = prompt ? "确认后填入输入框，不会直接发送。" : "命令展开后为空，请补充参数。";
      status.classList.toggle("settings-error", !prompt);
      fillButton.disabled = !prompt;
    } catch (error) {
      output.textContent = "参数错误";
      status.textContent = error.message;
      status.classList.add("settings-error");
      fillButton.disabled = true;
    }
  };
  args.addEventListener("input", update);

  const body = [host.make("p", "muted", command.builtin ? "内置命令" : "自定义命令")];
  if (command.description) body.push(host.make("p", "", command.description));
  body.push(
    host.field("参数", args),
    host.make("p", "muted", "生成结果"),
    output,
    status,
    host.controls(
      host.button("返回列表", () => showManager(host)),
      fillButton,
    ),
  );
  host.showDialog(OFFICIAL_COMMANDS_ID, `预览 /${command.name}`, ...body);
  update();
}

function showEditor(host, command) {
  if (command?.builtin) {
    showPreview(host, command);
    return;
  }
  const custom = readCommands(host);
  const previousName = command?.name || "";
  const name = host.inputField(command?.name || "");
  name.placeholder = "例如 review";
  name.autocomplete = "off";
  const description = host.inputField(command?.description || "");
  description.placeholder = "一句话说明用途";
  description.autocomplete = "off";
  const template = host.make("textarea", "code-input");
  template.value = command?.template || "";
  template.rows = 10;
  template.placeholder = "请检查以下内容：\n\n$ARGUMENTS";
  template.spellcheck = false;

  const save = host.button(command ? "保存修改" : "创建命令", () => {
    const nextName = validateName(host, name.value, custom, previousName);
    if (!nextName) return;
    const nextTemplate = validateTemplate(host, template.value);
    if (!nextTemplate) return;
    const nextCommand = {
      name: nextName,
      description: description.value.trim(),
      template: nextTemplate,
    };
    const next = custom.slice();
    const index = next.findIndex((item) => item.name === previousName);
    if (index >= 0) next.splice(index, 1, nextCommand);
    else next.push(nextCommand);
    if (!persist(host, next)) return;
    host.notice(`已保存 /${nextName}`);
    showManager(host);
  }, "small primary");

  const actions = [host.button("返回列表", () => showManager(host)), save];
  if (command) actions.push(host.button("删除", () => showDelete(host, command), "small danger"));

  host.showDialog(
    OFFICIAL_COMMANDS_ID,
    command ? `编辑 /${command.name}` : "新建命令",
    host.field("命令名", name),
    host.field("说明", description),
    host.field("模板", template),
    host.make("p", "muted",
      "命令名不含斜杠。模板里的 $ARGUMENTS 会替换为完整参数，$1、$2 按空格或引号分组取参数；没有占位符时，参数追加到模板末尾。"),
    host.controls(...actions),
  );
}

function showDelete(host, command) {
  host.showDialog(
    OFFICIAL_COMMANDS_ID,
    "删除命令",
    host.make("p", "", `删除 /${command.name}？此操作不可撤销。`),
    host.controls(
      host.button("取消", () => showEditor(host, command)),
      host.button("删除", () => {
        const custom = readCommands(host);
        if (!custom.some((item) => item.name === command.name)) {
          host.notice("命令已不存在。", true);
          showManager(host);
          return;
        }
        if (!persist(host, custom.filter((item) => item.name !== command.name))) return;
        host.notice(`已删除 /${command.name}`);
        showManager(host);
      }, "small danger"),
    ),
  );
}

function allCommands(host) {
  return [
    ...BUILTIN_COMMANDS.map((command) => ({ ...command, builtin: true })),
    ...readCommands(host).map((command) => ({ ...command, builtin: false })),
  ];
}

export function open(host) {
  showManager(host);
}

const destinations = [
  ["models", "选择模型", "detail", "模型选择器 切换 select model"],
  ["connect", "连接供应商", "plugin", "账号 登录 服务商 provider API ChatGPT"],
  ["effort", "思考档位", "detail", "推理强度 reasoning variant"],
  ["context", "模型偏好", "settings", "上下文 长度 预留 tokens"],
  ["goal", "目标与计划", "plan", "计划 进度 goal plan"],
  ["plan", "切换到计划模式", "plan", "只制定计划，不执行设备操作"],
  ["tools", "工具列表", "term", "工具 状态 tool"],
  ["permissions", "工具权限", "check", "允许 询问 拒绝 permission"],
  ["history", "上下文精简", "history", "压缩 历史 compact"],
  ["settings", "设置", "settings", "偏好 外观 快捷键 settings"],
  ["new", "新聊天", "compose", "新建会话 new chat"],
  ["browser", "浏览器", "browser", "网页 web"],
  ["files", "文件预览", "document", "代码 图片 PDF file"],
  ["notes", "批注", "notes", "标记 annotation"],
  ["windows", "窗口授权与状态", "side", "桌面 核验 焦点 window"],
  ["references", "会话资料", "book", "检索 引用 材料"],
  ["journal", "执行记录", "history", "异常 交接 工具结果"],
  ["agents", "子代理", "side", "委派 subagent"],
  ["skills", "技能库", "book", "skill"],
  ["plugins", "插件管理", "plugin", "管理 扩展 plugin"],
  ["mcp", "MCP 服务器", "plugin", "工具 连接 server"],
];

// Navigation opens a local panel. A template fills the composer and waits for confirmation.
export function commandChoices(host) {
  const templates = allCommands(host);
  const names = new Set(templates.map(c => c.name));
  const choices = destinations.filter(([name]) => host.hasDestination(name)).map(([name, label, glyph, terms]) =>
    ({ name, label, glyph, terms, shortcut: !names.has(name) || name === "plan", run: () => host.navigate(name) }));
  for (const command of templates) {
    if (command.name === "plan") continue;
    choices.push({ name: command.name, label: command.description || command.name, glyph: "term",
      terms: usageFor(command), shortcut: true, run() {
        const draft = host.getInput();
        host.close();
        host.fill("/" + command.name + " " + draft);
        host.focus();
      } });
  }
  return choices;
}

export function commandMenu(host) {
  const { make, button, inputField, icon } = host;
  const wrap = make("div", "command-destinations");
  const search = inputField("", "search");
  search.setAttribute("aria-label", "搜索快捷操作");
  search.placeholder = "搜索操作或输入 / 命令";
  const list = make("div", "command-list");
  const rows = [];
  for (const { name, label, glyph, terms, shortcut, run } of commandChoices(host)) {
    const row = button("", run, "command-nav");
    row.append(icon(glyph), make("span", "", label));
    if (shortcut) row.append(make("kbd", "", "/" + name));
    rows.push({ row, text: [name, label, terms].join(" ").toLowerCase() });
    list.append(row);
  }
  const empty = make("p", "muted", "没有匹配的操作");
  empty.hidden = true;
  search.addEventListener("input", () => {
    const q = search.value.trim().replace(/^\//, "").toLowerCase();
    rows.forEach(x => { x.row.hidden = !x.text.includes(q); });
    empty.hidden = rows.some(x => !x.row.hidden);
  });
  wrap.addEventListener("keydown", e => {
    if (e.isComposing) return;
    const options = rows.map(x => x.row).filter(x => !x.hidden);
    if (!options.length) return;
    if (e.target === search && e.key === "Enter") { e.preventDefault(); options[0].click(); return; }
    if (!["ArrowDown", "ArrowUp"].includes(e.key)) return;
    e.preventDefault();
    const choices = [search, ...options];
    const next = (choices.indexOf(e.target) + (e.key === "ArrowDown" ? 1 : -1) + choices.length) % choices.length;
    choices[next].focus();
  });
  wrap.append(search, list, empty);
  return wrap;
}

export function transform(host, text) {
  const invocation = parseInvocation(text);
  if (!invocation) return text;
  const command = allCommands(host).find((item) => item.name === invocation.name);
  const name = invocation.name;
  if ((!command || (name === "plan" && !invocation.rawArguments)) && destinations.some(entry => entry[0] === name) &&
      (!invocation.rawArguments || name === "goal")) {
    if (!host.hasDestination(name)) {
      host.notice("此快捷操作对应的插件已停用。", true);
      return null;
    }
    host.fill("");
    host.navigate(name, invocation.rawArguments);
    return null;
  }
  if (!command) return text;
  try {
    const prompt = renderCommand(command, invocation.rawArguments);
    if (!prompt) {
      host.notice(`/${command.name} 展开后为空，请补充参数。`, true);
      return null;
    }
    return prompt;
  } catch (error) {
    host.notice(`/${command.name} 参数错误：${error.message}`, true);
    return null;
  }
}

const officialCommands = Object.freeze({
  id: OFFICIAL_COMMANDS_ID,
  open,
  transform,
});

export default officialCommands;
