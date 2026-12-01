import json
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.parse import urljoin


ROOT = Path(__file__).resolve().parent.parent
QA = (ROOT / "QA").resolve()
COMMAND = ROOT / "command/prepare-neko-market.py"
CATALOG = ROOT / "docs/market/index.json"


def fence(kind, item):
    return "```neko-market\n" + json.dumps({"schema": 1, kind: [item]}) + "\n```"


def run(*args, success=True, env=None):
    result = subprocess.run([sys.executable, str(COMMAND), *map(str, args)],
                            cwd=ROOT, env=env, text=True, encoding="utf-8", capture_output=True)
    assert (result.returncode == 0) == success, (result.stdout, result.stderr)
    return result


def client_pattern(file, name):
    source = (ROOT / file).read_text(encoding="utf-8")
    match = re.search(rf"\b{name}\s*=\s*Regex\(\"([^\"]+)\"\)", source)
    assert match, name
    return re.compile(match.group(1).replace(r"\$", "$"))


def test_publication(root, snapshot, approved_app, approved_plugin, pending_plugin):
    env = dict(os.environ, GIT_AUTHOR_NAME="NEKO QA", GIT_AUTHOR_EMAIL="market@example.invalid",
               GIT_COMMITTER_NAME="NEKO QA", GIT_COMMITTER_EMAIL="market@example.invalid")

    def git(repo, *args):
        return subprocess.run(["git", *map(str, args)], cwd=repo, env=env, check=True,
                              capture_output=True, text=True, encoding="utf-8").stdout.strip()

    remote = root / "isolated.git"
    editor = root / "maintainer"
    git(root, "init", "--bare", "--initial-branch=main", remote)
    git(root, "init", "--initial-branch=main", editor)
    git(editor, "remote", "add", "origin", remote)
    index = editor / "index.json"
    index.write_bytes(CATALOG.read_bytes())
    (editor / "other-gist-file.txt").write_text("another channel\n", encoding="utf-8")
    git(editor, "add", ".")
    git(editor, "commit", "-m", "Seed isolated catalog")
    git(editor, "push", "origin", "main")

    fixed = root / "review.json"
    list_args = ["list", "--local-remote", remote, "--comments-json", snapshot]
    listing = json.loads(run(*list_args, "--snapshot", fixed, env=env).stdout)
    assert listing["revision"] == git(remote, "rev-parse", "HEAD") and len(listing["comments"]) == 7
    batch = ["publish", "--snapshot", fixed, "--local-remote", remote, "--approved-id"]

    # A different maintainer can update another entry while this batch is being reviewed.
    unrelated = dict(approved_app, id="other.app")
    upstream = json.loads(index.read_text(encoding="utf-8"))
    upstream["apps"].append(unrelated)
    index.write_text(json.dumps(upstream), encoding="utf-8")
    git(editor, "commit", "-am", "Another maintainer adds an app")
    git(editor, "push", "origin", "main")

    # The reviewed comment remains fixed even if the submitter edits it later.
    later = json.loads(snapshot.read_text(encoding="utf-8"))
    later[0]["body"] = fence("apps", dict(approved_app, version="unreviewed"))
    snapshot.write_text(json.dumps(later), encoding="utf-8")
    published = json.loads(run(*batch, "1001", env=env).stdout)
    head = git(remote, "rev-parse", "HEAD")
    assert published == {"status": "published", "revision": head, "readBackRevision": head, "publishedIds": [1001]}
    catalog = json.loads(git(remote, "show", "HEAD:index.json"))
    assert unrelated in catalog["apps"] and approved_app in catalog["apps"]
    assert approved_plugin in catalog["agentPlugins"] and pending_plugin not in catalog["agentPlugins"]
    assert json.loads(git(remote, "show", "HEAD:published-comment-ids.json"))["consumed"] == [1001]
    assert git(remote, "show", "HEAD:other-gist-file.txt") == "another channel"
    retry = json.loads(run(*batch, "1001", env=env).stdout)
    assert retry["status"] == "alreadyRecorded" and retry["readBackRevision"] == head
    assert git(remote, "rev-parse", "HEAD") == head
    remaining = json.loads(run(*list_args, env=env).stdout)["comments"]
    assert [item["commentId"] for item in remaining] == list(range(1002, 1008))

    # The same ID changed after review; the original batch must leave that edit intact.
    git(editor, "pull", "--ff-only", "origin", "main")
    catalog["agentPlugins"].append(dict(pending_plugin, version="9"))
    index.write_text(json.dumps(catalog), encoding="utf-8")
    git(editor, "commit", "-am", "Another maintainer updates the reviewed plugin")
    git(editor, "push", "origin", "main")
    conflict_head = git(remote, "rev-parse", "HEAD")
    rejected = run(*batch, "1002", env=env, success=False)
    assert "changed since review" in rejected.stderr and git(remote, "rev-parse", "HEAD") == conflict_head
    assert json.loads(git(remote, "show", "HEAD:published-comment-ids.json"))["consumed"] == [1001]
    print("Local Gist Git: frozen approval, atomic catalog and ledger, readback, repeat and concurrent edits passed")


def main():
    app_id = client_pattern("app/src/main/java/io/github/androiddesktop/AppManifestContract.kt", "RE_ID")
    plugin_id = client_pattern("app/src/main/java/io/github/androiddesktop/NekoAgentPluginStore.kt", "ID_RE")
    client_source = (ROOT / "app/src/main/java/io/github/androiddesktop/AppManifestContract.kt").read_text(encoding="utf-8")
    assert 'json.optString("downloadUrl").trim().ifEmpty { json.optString("url").trim() }' in client_source
    approved = {"id": "qa-approved", "name": "批准插件", "version": "1.0.0",
                "url": "https://example.org/approved.json", "permissions": []}
    approved_app = {"id": "qa.app", "name": "批准应用", "version": "1.0.0", "kind": "web",
                    "url": "https://example.org/app.zip", "downloadUrl": "https://example.org/app.zip",
                    "entry": "index.html"}
    pending = {"id": "qa-pending", "name": "待审插件", "version": "1.0.0",
               "url": "https://example.org/pending.json", "permissions": []}
    bad_app = {"id": "bad id", "name": "bad", "version": "1", "url": "https://example.org/app.zip"}
    bad_plugin = {"id": "official-demo", "name": "bad", "version": "1", "url": "https://example.org/plugin.json"}
    bad_override = {"id": "bad.override", "name": "bad", "version": "1", "url": "https://example.org/good.zip",
                    "downloadUrl": "http://example.org/other.zip"}
    bad_entry = {"id": "bad.entry", "name": "bad", "version": "1", "url": "https://example.org/app.zip",
                 "entry": "../index.html"}
    bad_plugin_case = {"id": "Bad-Plugin", "name": "bad", "version": "1", "url": "https://example.org/plugin.json"}
    comments = [
        {"id": 1001, "body": "```neko-market\n" + json.dumps({"schema": 1, "apps": [approved_app],
                                                                  "agentPlugins": [approved]}) + "\n```"},
        {"id": 1002, "body": fence("agentPlugins", pending)},
        {"id": 1003, "body": fence("apps", bad_app)},
        {"id": 1004, "body": fence("agentPlugins", bad_plugin)},
        {"id": 1005, "body": fence("apps", bad_override)},
        {"id": 1006, "body": fence("apps", bad_entry)},
        {"id": 1007, "body": fence("agentPlugins", bad_plugin_case)},
    ]
    with tempfile.TemporaryDirectory(prefix="market-review-", dir=QA) as temporary:
        root = Path(temporary).resolve(strict=True)
        assert root.parent == QA and root.name.startswith("market-review-")
        snapshot = root / "comments.json"
        consumed = root / "consumed.json"
        snapshot.write_text(json.dumps(comments, ensure_ascii=False), encoding="utf-8")
        consumed.write_text('{"consumed":[]}', encoding="utf-8")
        listed = json.loads(run("list", "--comments-json", snapshot, "--consumed-json", consumed).stdout)["comments"]
        assert [item["commentId"] for item in listed] == list(range(1001, 1008))
        assert all("error" in item for item in listed[2:])
        candidate = json.loads(run("prepare", "--comments-json", snapshot, "--consumed-json", consumed,
                                   "--catalog", CATALOG, "--approved-id", "1001").stdout)
        plugins = {item["id"]: item for item in candidate["agentPlugins"]}
        assert set(plugins) == {"text-counter", "qa-approved"} and "qa-pending" not in plugins
        assert plugins["qa-approved"] == approved
        assert candidate["apps"][1] == approved_app
        package = {"id": approved["id"], "name": approved["name"], "version": approved["version"],
                   "html": "<p>合成插件</p>", "script": "neko.registerTool('version', () => 'qa-market-v1');",
                   "tools": [{"name": "version", "description": "返回版本", "parameters": {"type": "object"}}]}
        candidate_file = root / "candidate.json"
        package_file = root / "approved.json"
        candidate_file.write_text(json.dumps(candidate, ensure_ascii=False), encoding="utf-8")
        package_file.write_text(json.dumps(package, ensure_ascii=False), encoding="utf-8")
        frame = subprocess.run(["node", str(QA / "neko-market-plugin-frame.test.cjs"),
                                str(candidate_file), str(package_file)], cwd=ROOT,
                               text=True, encoding="utf-8", capture_output=True)
        assert frame.returncode == 0, (frame.stdout, frame.stderr)
        print(frame.stdout.strip())
        base = "https://gist.githubusercontent.com/nekobyran/fbc0d621e4a5d9b0ccfe1f3b79a321a3/raw/index.json"
        assert urljoin(base, candidate["apps"][0]["url"]).endswith("/raw/focus-desk.html")
        for app in candidate["apps"]:
            assert app_id.fullmatch(app["id"])
            actual_url = app.get("downloadUrl", "").strip() or app["url"].strip()
            assert urljoin(base, actual_url).startswith("https://") and ".." not in app.get("entry", "")
        for plugin in plugins.values():
            assert plugin_id.fullmatch(plugin["id"]) and not plugin["id"].startswith("official-")
            assert urljoin(base, plugin["url"]).startswith("https://")
        for bad_id in range(1003, 1008):
            run("prepare", "--comments-json", snapshot, "--catalog", CATALOG,
                "--approved-id", str(bad_id), success=False)
        consumed.write_text('{"consumed":[1001]}', encoding="utf-8")
        remaining = json.loads(run("list", "--comments-json", snapshot, "--consumed-json", consumed).stdout)["comments"]
        assert 1001 not in [item["commentId"] for item in remaining]
        run("prepare", "--comments-json", snapshot, "--consumed-json", consumed, "--catalog", CATALOG,
            "--approved-id", "1001", success=False)
        test_publication(root, snapshot, approved_app, approved, pending)
    print("Market review: approved plugin, pending exclusion, client ID/URL rules, invalid input and consumed IDs passed")


if __name__ == "__main__":
    main()
