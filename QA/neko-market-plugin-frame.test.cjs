const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

async function main() {
  const catalog = JSON.parse(fs.readFileSync(process.argv[2], "utf8"));
  const plugin = JSON.parse(fs.readFileSync(process.argv[3], "utf8"));
  const entry = catalog.agentPlugins.find(item => item.id === plugin.id);
  assert.equal(entry.version, plugin.version);
  assert.equal(entry.url, "https://example.org/approved.json");

  const events = [];
  const parent = {};
  const panel = { innerHTML: "", append() {} };
  const port = { postMessage: event => events.push(event) };
  let initialize;
  const window = {
    addEventListener(name, callback) { if (name === "message") initialize = callback; },
    removeEventListener() {},
  };
  const document = { getElementById: () => panel, documentElement: { style: { setProperty() {} } } };
  const source = path.join(__dirname, "../app/src/main/assets/neko-agent/plugin-frame.js");
  vm.runInNewContext(fs.readFileSync(source, "utf8"), { window, document, parent });
  initialize({ source: parent, ports: [port], data: { type: "neko-plugin-init", html: plugin.html,
    script: plugin.script, theme: {}, declaredTools: plugin.tools.map(tool => tool.name) } });
  assert.equal(events.find(event => event.type === "ready")?.success, true);
  await port.onmessage({ data: { type: "tool", callId: "1", name: "version", arguments: {} } });
  assert.equal(events.find(event => event.type === "result")?.result, "qa-market-v1");
  console.log("Approved synthetic plugin initialized and ran in the shipped plugin frame");
}

main().catch(error => { console.error(error); process.exitCode = 1; });
