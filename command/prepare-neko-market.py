#!/usr/bin/env python3
"""List NEKO market submissions and publish explicitly approved Gist comments."""
import argparse
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import Request, urlopen

KINDS = ("apps", "agentPlugins")
GIST_ID = "fbc0d621e4a5d9b0ccfe1f3b79a321a3"
GIST_REMOTE = f"https://gist.github.com/{GIST_ID}.git"
CATALOG = "index.json"
LEDGER = "published-comment-ids.json"
FENCE = re.compile(r"^```neko-market[ \t]*\r?\n(.*?)^```[ \t]*\r?$", re.MULTILINE | re.DOTALL)
APP_ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
PLUGIN_ID = re.compile(r"[a-z][a-z0-9-]{0,27}")


def read_json(path):
    with Path(path).open(encoding="utf-8-sig") as stream:
        return json.load(stream)


def validate_catalog(value, source):
    if not isinstance(value, dict) or value.get("schema") != 1:
        raise ValueError(f"{source}: expected schema 1 catalog")
    if not any(key in value for key in KINDS):
        raise ValueError(f"{source}: expected apps or agentPlugins")
    for key in KINDS:
        if key in value and not isinstance(value[key], list):
            raise ValueError(f"{source}: {key} must be an array")
    return value


def entry_id(item, source, key, require_download):
    if not isinstance(item, dict):
        raise ValueError(f"{source}: {key} entry must be an object")
    for field in ("id", "name", "version", "url"):
        value = item.get(field)
        if not isinstance(value, str) or not value.strip():
            raise ValueError(f"{source}: {key} entry requires {field}")
    identity = item["id"]
    if identity != identity.strip():
        raise ValueError(f"{source}: id must not have surrounding whitespace")
    if require_download:
        if key == "apps":
            if APP_ID.fullmatch(identity) is None:
                raise ValueError(f"{source}: invalid app id {identity}")
            entry = item.get("entry", "")
            if not isinstance(entry, str) or ".." in entry:
                raise ValueError(f"{source}: invalid app entry")
            alternate = item.get("downloadUrl", "")
            if not isinstance(alternate, str) or (alternate.strip() and alternate.strip() != item["url"].strip()):
                raise ValueError(f"{source}: downloadUrl must match url")
        elif PLUGIN_ID.fullmatch(identity) is None or identity.startswith("official-"):
            raise ValueError(f"{source}: invalid or reserved plugin id {identity}")
        parsed = urlsplit(item["url"])
        if parsed.scheme.lower() != "https" or not parsed.hostname or parsed.username or parsed.password:
            raise ValueError(f"{source}: download URL must be absolute HTTPS")
    return identity


def add_comments(comments, entries):
    if not isinstance(entries, list):
        raise ValueError("expected an array of comments")
    for entry in entries:
        if (not isinstance(entry, dict) or type(entry.get("id")) is not int or
                entry["id"] <= 0 or not isinstance(entry.get("body"), str)):
            raise ValueError("comment needs a positive numeric id and text body")
        if entry["id"] in comments:
            raise ValueError(f"duplicate comment id {entry['id']}")
        comments[entry["id"]] = entry["body"]


def parse_comment_pages(content):
    # gh api --paginate emits consecutive JSON arrays; --slurp emits one array of arrays.
    decoder = json.JSONDecoder()
    position = 0
    comments = {}
    saw_page = False
    while position < len(content):
        while position < len(content) and content[position].isspace():
            position += 1
        if position == len(content):
            break
        page, position = decoder.raw_decode(content, position)
        saw_page = True
        if not isinstance(page, list):
            raise ValueError("comments JSON must contain arrays")
        pages = page if page and all(isinstance(item, list) for item in page) else [page]
        for entries in pages:
            add_comments(comments, entries)
    if not saw_page:
        raise ValueError("comments JSON snapshot is empty")
    return comments


def comment_pages(path):
    return parse_comment_pages(Path(path).read_text(encoding="utf-8-sig"))


def ledger_ids(value):
    if not isinstance(value, dict) or not isinstance(value.get("consumed"), list):
        raise ValueError("consumed JSON must contain an array named consumed")
    values = value["consumed"]
    if any(type(item) is not int or item <= 0 for item in values):
        raise ValueError("consumed IDs must be positive integers")
    return set(values)


def consumed_ids(path):
    return ledger_ids(read_json(path)) if path is not None else set()


def contribution(comment_id, body):
    blocks = FENCE.findall(body)
    if len(blocks) != 1:
        raise ValueError(f"comment {comment_id}: expected exactly one neko-market code fence")
    value = validate_catalog(json.loads(blocks[0]), f"comment {comment_id}")
    count = 0
    for key in KINDS:
        for item in value.get(key, []):
            entry_id(item, f"comment {comment_id}", key, True)
            count += 1
    if count == 0:
        raise ValueError(f"comment {comment_id}: no entries")
    return value


def list_pending(comments, consumed):
    pending = []
    for comment_id, body in comments.items():
        if comment_id in consumed or "```neko-market" not in body:
            continue
        try:
            value = contribution(comment_id, body)
            items = [{"type": key, "id": item["id"], "name": item["name"], "version": item["version"]}
                     for key in KINDS for item in value.get(key, [])]
            pending.append({"commentId": comment_id, "entries": items})
        except ValueError as error:
            pending.append({"commentId": comment_id, "error": str(error)})
    return {"comments": pending}


def prepare_catalog(catalog, selected, baseline=None):
    positions = {}
    for key in KINDS:
        positions[key] = {}
        for index, item in enumerate(catalog.get(key, [])):
            identity = entry_id(item, "catalog", key, False)
            if identity in positions[key]:
                raise ValueError(f"catalog: duplicate {key} id {identity}")
            positions[key][identity] = index
    incoming = set()
    reviewed_entries = {key: {item["id"]: item for item in baseline.get(key, [])} for key in KINDS} if baseline else {}
    for comment_id, content in selected:
        value = contribution(comment_id, content)
        for key in KINDS:
            for item in value.get(key, []):
                identity = item["id"]
                if (key, identity) in incoming:
                    raise ValueError(f"comment {comment_id}: duplicate reviewed {key} id {identity}")
                incoming.add((key, identity))
                entries = catalog.setdefault(key, [])
                position = positions[key].get(identity)
                current = entries[position] if position is not None else None
                if baseline is not None and reviewed_entries[key].get(identity) != current and current != item:
                    raise ValueError(f"comment {comment_id}: {key}/{identity} changed since review; list a new snapshot")
                if identity in positions[key]:
                    entries[positions[key][identity]] = item
                else:
                    positions[key][identity] = len(entries)
                    entries.append(item)
    return catalog


def json_text(value):
    return json.dumps(value, ensure_ascii=False, indent=2) + "\n"


def run_command(command, directory=None):
    result = subprocess.run(command, cwd=directory, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            encoding="utf-8", errors="replace")
    if result.returncode:
        raise ValueError(result.stderr.strip() or f"{command[0]} failed ({result.returncode})")
    return result.stdout


def git(repository, *args):
    return run_command(["git", *args], repository).strip()


def read_catalog(repository, revision):
    return validate_catalog(json.loads(git(repository, "show", f"{revision}:{CATALOG}")), CATALOG)


def read_ledger(repository, revision):
    if not git(repository, "ls-tree", "--name-only", revision, "--", LEDGER):
        return {"consumed": []}
    return json.loads(git(repository, "show", f"{revision}:{LEDGER}"))


def selected_comments(comments, approved):
    if len(approved) != len(set(approved)):
        raise ValueError("approved IDs must not repeat")
    for comment_id in approved:
        if comment_id not in comments:
            raise ValueError(f"comment {comment_id}: absent from snapshot")
    return [(comment_id, comments[comment_id]) for comment_id in approved]


def list_remote(args, repository, remote):
    if args.local_remote:
        if not args.comments_json:
            raise ValueError("a local test remote requires --comments-json")
        comments = comment_pages(args.comments_json)
    else:
        if args.comments_json:
            raise ValueError("a live Gist review snapshot uses the Gist comments API")
        pages = run_command(["gh", "api", "--method", "GET", "--paginate", "--slurp",
                             f"gists/{GIST_ID}/comments?per_page=100"])
        comments = parse_comment_pages(pages)
    revision = git(repository, "rev-parse", "HEAD")
    recorded = ledger_ids(read_ledger(repository, revision))
    legacy = consumed_ids(args.consumed_json) - recorded
    result = list_pending(comments, recorded | legacy)
    result["revision"] = revision
    if args.snapshot:
        snapshot = {
            "schema": 1, "remote": remote, "revision": revision, "legacyConsumed": sorted(legacy),
            "comments": [{"id": item["commentId"], "body": comments[item["commentId"]]} for item in result["comments"]],
        }
        with Path(args.snapshot).open("x", encoding="utf-8", newline="\n") as target:
            target.write(json_text(snapshot))
        result["snapshot"] = str(args.snapshot)
    return result


def fetch_branch(repository, branch):
    git(repository, "fetch", "--quiet", "--no-tags", "origin", f"refs/heads/{branch}")
    return git(repository, "rev-parse", "FETCH_HEAD")


def confirm_readback(repository, remote, revision, approved):
    catalog = read_catalog(repository, revision)
    ledger = read_ledger(repository, revision)
    if not set(approved) <= ledger_ids(ledger):
        raise ValueError(f"missing publication record at {revision}")
    if remote == GIST_REMOTE:
        base = f"https://gist.githubusercontent.com/nekobyran/{GIST_ID}/raw/{revision}"
        try:
            for name, expected in ((CATALOG, catalog), (LEDGER, ledger)):
                request = Request(f"{base}/{name}", headers={"User-Agent": "NEKO-market-readback"})
                with urlopen(request, timeout=20) as response:
                    if json.load(response) != expected:
                        raise ValueError(f"public {name} differs from Git")
        except (OSError, ValueError) as error:
            raise ValueError(f"Git contains {revision}; public readback failed: {error}; rerun this approved batch") from error
    return catalog, ledger


def publish(args, repository, remote):
    snapshot = read_json(args.snapshot)
    if not isinstance(snapshot, dict) or snapshot.get("schema") != 1 or snapshot.get("remote") != remote:
        raise ValueError("snapshot does not belong to this Gist or local remote")
    reviewed = snapshot.get("revision")
    if not isinstance(reviewed, str) or not re.fullmatch(r"(?:[0-9a-f]{40}|[0-9a-f]{64})", reviewed):
        raise ValueError("invalid review revision")
    comments = {}
    add_comments(comments, snapshot.get("comments"))
    selected = selected_comments(comments, args.approved_id)
    legacy = ledger_ids({"consumed": snapshot.get("legacyConsumed", [])})
    branch = git(repository, "symbolic-ref", "--short", "HEAD")
    tip = git(repository, "rev-parse", "HEAD")
    baseline = None
    for attempt in range(2):
        ledger = read_ledger(repository, tip)
        consumed = ledger_ids(ledger)
        pending = [(comment_id, body) for comment_id, body in selected if comment_id not in consumed]
        if not pending:
            confirm_readback(repository, remote, tip, args.approved_id)
            return {"status": "alreadyRecorded", "readBackRevision": tip, "approvedIds": args.approved_id}
        if tip != reviewed and baseline is None:
            git(repository, "fetch", "--quiet", "--no-tags", "--depth=1", "origin", reviewed)
            baseline = read_catalog(repository, reviewed)
        catalog = prepare_catalog(read_catalog(repository, tip), pending, baseline)
        ledger["consumed"] = sorted(consumed | legacy | set(args.approved_id))
        for name, value in ((CATALOG, catalog), (LEDGER, ledger)):
            (repository / name).write_text(json_text(value), encoding="utf-8", newline="\n")
        git(repository, "add", "--", CATALOG, LEDGER)
        ids = [comment_id for comment_id, _ in pending]
        git(repository, "commit", "--quiet", "-m", "Publish NEKO market comments " + ", ".join(map(str, ids)))
        commit = git(repository, "rev-parse", "HEAD")
        try:
            git(repository, "push", "--quiet", "origin", f"HEAD:refs/heads/{branch}")
        except ValueError:
            latest = fetch_branch(repository, branch)
            if latest == tip or attempt > 0:
                raise
            git(repository, "switch", "--quiet", "--detach", latest)
            tip = latest
            continue
        latest = fetch_branch(repository, branch)
        git(repository, "merge-base", "--is-ancestor", commit, latest)
        observed = confirm_readback(repository, remote, latest, args.approved_id)
        published = observed if latest == commit else (read_catalog(repository, commit), read_ledger(repository, commit))
        if published != (catalog, ledger):
            raise ValueError(f"remote readback differs after commit {commit}; rerun this approved batch")
        return {"status": "published", "revision": commit, "readBackRevision": latest, "publishedIds": ids}


def with_remote(args):
    remote = Path(args.local_remote).resolve(strict=True).as_uri() if args.local_remote else GIST_REMOTE
    directory = Path(args.snapshot).resolve().parent if args.snapshot else None
    with tempfile.TemporaryDirectory(prefix="neko-market-", dir=directory) as temporary:
        repository = Path(temporary)
        git(repository, "clone", "--quiet", "--depth=1", "--no-tags", "--", remote, ".")
        if args.action == "list":
            return list_remote(args, repository, remote)
        return publish(args, repository, remote)


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    for name in ("list", "prepare", "publish"):
        command = sub.add_parser(name)
        if name in ("list", "prepare"):
            command.add_argument("--comments-json", required=name == "prepare", help="offline Gist comments JSON")
            command.add_argument("--consumed-json", help="local JSON file containing verified published comment IDs")
        if name in ("list", "publish"):
            command.add_argument("--snapshot", required=name == "publish", help="fixed review snapshot JSON")
            command.add_argument("--local-remote", help="isolated local Git repository for a test publication")
        if name == "prepare":
            command.add_argument("--catalog", required=True, help="current NEKO index.json")
        if name in ("prepare", "publish"):
            command.add_argument("--approved-id", type=int, action="append", required=True, help="reviewed comment ID; repeatable")
    args = parser.parse_args()
    try:
        if args.action == "prepare":
            selected = selected_comments(comment_pages(args.comments_json), args.approved_id)
            consumed = consumed_ids(args.consumed_json)
            for comment_id, _ in selected:
                if comment_id in consumed:
                    raise ValueError(f"comment {comment_id}: already recorded as published")
            catalog = validate_catalog(read_json(args.catalog), "catalog")
            result = prepare_catalog(catalog, selected)
        elif args.action == "list" and args.comments_json and not args.snapshot and not args.local_remote:
            result = list_pending(comment_pages(args.comments_json), consumed_ids(args.consumed_json))
        else:
            result = with_remote(args)
        sys.stdout.write(json_text(result))
    except (OSError, ValueError) as error:
        print(f"market review failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
