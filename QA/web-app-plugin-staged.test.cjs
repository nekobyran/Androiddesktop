const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const root = path.join(__dirname, "../app/src/main/assets");
const frameSource = fs.readFileSync(path.join(root, "neko-agent/plugin-frame.js"), "utf8");

class Port {
  postMessage(data) {
    if (!this.closed && this.peer && !this.peer.closed) {
      queueMicrotask(() => { if (!this.peer.closed) this.peer.onmessage?.({ data }); });
    }
  }
  close() { this.closed = true; }
  start() {}
}
class Channel {
  constructor() { this.port1 = new Port(); this.port2 = new Port(); this.port1.peer = this.port2; this.port2.peer = this.port1; }
}
class Element {
  constructor(tag = "div") {
    this.tag = tag; this.children = []; this.handlers = {}; this.dataset = {};
    this.style = { setProperty() {} };
    this.classList = { add() {}, toggle() {} };
    if (tag === "iframe") this.contentWindow = { postMessage: (data, _, ports) => bootFrame(data, ports[0]) };
  }
  append(...children) {
    for (const child of children) {
      if (child.parentNode) child.parentNode.children = child.parentNode.children.filter(item => item !== child);
      child.parentNode = this; this.children.push(child);
      if (this.tag === "select" && this.children.length === 1) this.value = child.value;
    }
  }
  prepend(...children) {
    for (const child of children.reverse()) {
      if (child.parentNode) child.parentNode.children = child.parentNode.children.filter(item => item !== child);
      child.parentNode = this; this.children.unshift(child);
    }
  }
  replaceChildren(...children) {
    for (const child of this.children) child.parentNode = null;
    this.children = []; this.append(...children);
  }
  addEventListener(name, callback) { this.handlers[name] = callback; }
  setAttribute() {}
  remove() {
    this.removed = true;
    if (this.parentNode) this.parentNode.children = this.parentNode.children.filter(item => item !== this);
    this.parentNode = null;
  }
  getBoundingClientRect() { return { height: 64 }; }
}

function bootFrame(data, port) {
  const parent = {};
  let initialize;
  const window = {
    addEventListener(name, callback) { if (name === "message") initialize = callback; },
    removeEventListener() {},
  };
  const panel = new Element();
  const document = { getElementById: () => panel, documentElement: new Element("html") };
  vm.runInNewContext(frameSource, { window, document, parent });
  initialize({ source: parent, ports: [port], data });
}

async function tick() { await new Promise(resolve => setImmediate(resolve)); }

async function main() {
  const elements = new Map();
  const get = id => { if (!elements.has(id)) elements.set(id, new Element()); return elements.get(id); };
  const windowEvents = {}, bridgeEvents = {};
  let current;
  let pendingOpen;
  const bridge = {
    on(name, listener) { bridgeEvents[name] = listener; },
    request(method) {
      if (method === "plugins.open") {
        if (pendingOpen) return pendingOpen();
        return current ? Promise.resolve(current) : Promise.reject(new Error("插件未启用或已移除"));
      }
      if (method === "plugins.list") return Promise.resolve(current ? [current] : []);
      return Promise.resolve({});
    },
    receive() {}, close() {},
  };
  const window = { innerWidth: 600, addEventListener(name, listener) { windowEvents[name] = listener; },
    visualViewport: { width: 600, addEventListener() {} } };
  const document = { getElementById: get, createElement: tag => new Element(tag), addEventListener() {}, documentElement: new Element("html") };
  let timerSequence = 0;
  const timers = new Map();
  const sandbox = { window, document, MessageChannel: Channel, ResizeObserver: class { observe() {} },
    setTimeout: (callback, delay) => { const id = ++timerSequence; timers.set(id, { callback, delay }); return id; },
    clearTimeout: id => timers.delete(id), console, AinavolWebBridge: { VERSION: "1.0.0", create: () => bridge } };
  vm.createContext(sandbox);
  vm.runInContext(fs.readFileSync(path.join(root, "neko-web-app/shell.js"), "utf8") +
    "\nglobalThis.testShell={showPlugins,openPlugin,closeDrawer,get active(){return activePlugin},get staged(){return typeof stagedPlugin==='undefined'?null:stagedPlugin}};", sandbox);
  windowEvents.message({ source: null, ports: [new Port()], data: { type: "ainavol:init", session: "test" } });
  const shell = sandbox.testShell;
  const plugin = (version, hook = "") => ({ id: "demo", name: "Demo", version, html: `<p>${version}</p>`,
    script: `${hook} neko.registerTool('version',()=> '${version}');`, tools: [{ name: "version" }], webSearch: false });
  const load = async instance => { instance.frame.handlers.load(); await tick(); };
  const run = async instance => { await instance.run.handlers.click(); await tick(); return instance.output.textContent; };

  current = plugin("v1");
  await shell.showPlugins(); await shell.openPlugin("demo");
  const first = shell.active;
  await load(first);
  assert.equal(await run(first), "v1", "the original plugin tool runs");

  current = plugin("v2", "neko.onInstall(()=>{throw Error('synthetic-init-failure')});");
  await bridgeEvents["plugins.changed"]();
  const failed = shell.staged || shell.active;
  await load(failed);
  assert.equal(shell.active, first, "failed initialization must retain the previous frame");
  assert.notEqual(first.container?.removed ?? first.frame.removed, true, "the previous iframe remains mounted");
  assert.equal(await run(first), "v1", "the old panel remains usable after a failed update");

  current = plugin("v3");
  await bridgeEvents["plugins.changed"]();
  const good = shell.staged || shell.active;
  assert.equal(shell.active, first, "the old version remains active until candidate ready");
  await load(good);
  assert.equal(shell.active.plugin.version, "v3");
  assert.equal(first.container.removed, true);
  assert.equal(await run(shell.active), "v3");

  current = plugin("v4", "neko.onInstall(()=>new Promise(()=>{}));");
  await bridgeEvents["plugins.changed"]();
  const slow = shell.staged || shell.active;
  await load(slow);
  assert.equal(shell.active.plugin.version, "v3");
  current = plugin("v5");
  await bridgeEvents["plugins.changed"]();
  const latest = shell.staged || shell.active;
  assert.equal(slow.container.removed, true, "superseded candidate is removed");
  await load(latest);
  assert.equal(shell.active.plugin.version, "v5");
  assert.equal(await run(shell.active), "v5");

  current = plugin("timeout", "neko.onInstall(()=>new Promise(()=>{}));");
  await bridgeEvents["plugins.changed"]();
  const timed = shell.staged;
  await load(timed);
  const timeout = Array.from(timers.values()).find(item => item.delay === 20000);
  assert.ok(timeout, "candidate timeout is armed");
  timeout.callback();
  assert.equal(timed.container.removed, true);
  assert.equal(shell.active.plugin.version, "v5");
  assert.equal(await run(shell.active), "v5", "the old tool still works after candidate timeout");

  current = plugin("v6");
  await bridgeEvents["plugins.changed"]();
  const readyWhileFetching = shell.staged;
  let finishNewest;
  pendingOpen = () => new Promise(resolve => { finishNewest = resolve; });
  const newestSync = bridgeEvents["plugins.changed"]();
  pendingOpen = undefined;
  await load(readyWhileFetching);
  assert.equal(shell.active.plugin.version, "v6");
  current = plugin("v7");
  finishNewest(current); await newestSync;
  assert.equal(shell.staged.plugin.version, "v7", "a newer response is applied after an earlier candidate activates");
  await load(shell.staged);
  assert.equal(shell.active.plugin.version, "v7");

  current = plugin("v8", "neko.onInstall(()=>new Promise(()=>{}));");
  await bridgeEvents["plugins.changed"]();
  const switching = shell.staged;
  await load(switching);
  const beforeSwitch = shell.active;
  await shell.showPlugins();
  assert.equal(switching.container.removed, true, "switching away removes the candidate");
  assert.equal(beforeSwitch.container.removed, true, "switching away removes the old iframe");
  assert.equal(shell.staged, null);
  current = plugin("v7");
  await shell.openPlugin("demo"); await load(shell.active);

  let resolveOld;
  pendingOpen = () => new Promise(resolve => { resolveOld = resolve; });
  const oldSync = bridgeEvents["plugins.changed"]();
  pendingOpen = undefined;
  current = plugin("v9", "neko.onInstall(()=>new Promise(()=>{}));");
  await bridgeEvents["plugins.changed"]();
  const closing = shell.staged || shell.active;
  await load(closing);
  shell.closeDrawer();
  resolveOld(plugin("stale")); await oldSync;
  assert.equal(shell.active, null);
  assert.equal(closing.container.removed, true, "closing removes an unready candidate");
  assert.equal(get("drawer-body").children.length, 0, "closing leaves no frames or controls");
  console.log("Web staged plugins: failure preserves a working old frame; ready, supersession, stale response and close passed");
}

main().catch(error => { console.error(error); process.exitCode = 1; });
