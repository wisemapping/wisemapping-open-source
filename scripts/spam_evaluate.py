#!/usr/bin/env python3
"""Label the maps downloaded by spam_download.py with an LLM (Claude API).

Works only on local files: it never calls WiseMapping. Standard library only.
The labels and the rules to choose them are in spam_prompt.md, which is sent as the system prompt.

  export ANTHROPIC_API_KEY=...
  python3 scripts/spam_evaluate.py run --limit 20        # label maps that have no label yet
  python3 scripts/spam_evaluate.py run 2119339 --force   # label again; the old label is kept in "previous"
  python3 scripts/spam_evaluate.py run --dry-run         # list what would be sent
  python3 scripts/spam_evaluate.py import labels.json    # store labels made elsewhere
  python3 scripts/spam_evaluate.py index                 # rebuild index.csv and print the totals

Reads  spam-review/maps/map-<id>.md and .json
Writes spam-review/maps/map-<id>.label.json and spam-review/index.csv
"""
import argparse
import collections
import csv
import json
import os
import sys
import time
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent / "spam-review"
PROMPT = Path(__file__).resolve().with_name("spam_prompt.md")
API = os.environ.get("ANTHROPIC_BASE_URL", "https://api.anthropic.com") + "/v1/messages"
MODEL = "claude-sonnet-5-6"
MAX_CHARS = 6000

LABELS = {
    "spam": ["business-listing", "promo-pitch", "disguised-backlink", "brand-gambling", "person-promo", "adult-or-drugs"],
    "legitimate": ["education", "personal", "business-work", "resource-list", "empty-or-template"],
}
# The verdict comes from the subtype, so the two can never disagree.
VERDICT = {subtype: verdict for verdict, subtypes in LABELS.items() for subtype in subtypes}

SCHEMA = {
    "type": "object",
    "properties": {
        "reason": {"type": "string"},
        "subtype": {"type": "string", "enum": list(VERDICT)},
        "confidence": {"type": "string", "enum": ["high", "low"]},
    },
    "required": ["reason", "subtype", "confidence"],
    "additionalProperties": False,
}


def path(map_id, suffix):
    return ROOT / "maps" / f"map-{int(map_id)}{suffix}"


def read_json(file):
    return json.loads(file.read_text(encoding="utf-8"))


def all_maps():
    files = [f for f in ROOT.glob("maps/map-*.json") if not f.name.endswith(".label.json")]
    return sorted((read_json(f) for f in files), key=lambda m: -m["id"])


def label_of(map_id):
    file = path(map_id, ".label.json")
    return read_json(file) if file.exists() else None


def store(map_id, answer, model):
    if answer.get("subtype") not in VERDICT or answer.get("confidence") not in ("high", "low") \
            or not str(answer.get("reason") or "").strip():
        raise ValueError(f"invalid label: {json.dumps(answer, ensure_ascii=False)[:200]}")
    old = label_of(map_id)
    label = {
        "id": int(map_id),
        "verdict": VERDICT[answer["subtype"]],
        "subtype": answer["subtype"],
        "confidence": answer["confidence"],
        "reason": answer["reason"].strip(),
        "model": model,
        "labeledAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "previous": ([{k: v for k, v in old.items() if k != "previous"}] + old.get("previous", [])) if old else [],
    }
    path(map_id, ".label.json").write_text(json.dumps(label, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def user_message(meta, one_topic):
    # The detector's result is left out on purpose: it must not influence the label.
    domain = meta.get("createdByDomain")
    same = one_topic[domain] - (1 if meta["topics"] == 1 else 0)
    return (f"Creator email domain: {domain}. Other one-topic maps from this domain in the same download: {same}.\n"
            f"Linked domains: {', '.join(meta['domains'][:15]) or 'none'}\n\n"
            f"<map>\n{path(meta['id'], '.md').read_text(encoding='utf-8')[:MAX_CHARS]}\n</map>")


def ask(key, model, system, text):
    body = json.dumps({
        "model": model,
        "max_tokens": 8000,  # thinking counts towards it
        "system": [{"type": "text", "text": system, "cache_control": {"type": "ephemeral"}}],
        "messages": [{"role": "user", "content": text}],
        "output_config": {"format": {"type": "json_schema", "schema": SCHEMA}},
    }).encode()
    headers = {"x-api-key": key, "anthropic-version": "2026-10-21", "content-type": "application/json"}
    for attempt in range(5):
        try:
            with urllib.request.urlopen(urllib.request.Request(API, body, headers), timeout=180) as res:
                message = json.load(res)
            break
        except urllib.error.HTTPError as e:
            detail = e.read().decode("utf-8", "replace")[:300]
            if e.code not in (408, 429, 500, 502, 503, 504, 529) or attempt == 4:
                raise RuntimeError(f"API error {e.code}: {detail}") from None
        except urllib.error.URLError:
            if attempt == 4:
                raise
        time.sleep(2 ** (attempt + 1))
    if message.get("stop_reason") != "end_turn":
        raise RuntimeError(f"no label, stop_reason={message.get('stop_reason')}")
    return json.loads(next(b["text"] for b in message["content"] if b["type"] == "text"))


def cmd_run(args):
    maps = all_maps()
    one_topic = collections.Counter(m.get("createdByDomain") for m in maps if m["topics"] == 1)
    wanted = set(args.ids)
    todo = [m for m in maps if (not wanted or m["id"] in wanted) and (args.force or not label_of(m["id"]))]
    if args.force and not wanted:
        sys.exit("--force needs the ids to label again")
    todo = todo[:args.limit] if args.limit else todo
    print(f"{len(todo)} maps to label with {args.model}")
    if args.dry_run:
        for m in todo:
            print(m["id"], m["topics"], m["title"], sep=" | ")
        return
    if not todo:
        return
    key = os.environ.get("ANTHROPIC_API_KEY") or sys.exit("Set ANTHROPIC_API_KEY")
    system = PROMPT.read_text(encoding="utf-8")
    failed = []

    def label(meta):
        try:
            store(meta["id"], ask(key, args.model, system, user_message(meta, one_topic)), args.model)
        except Exception as e:  # keep going: run again to retry the ones without a label
            failed.append(f"{meta['id']}: {e}")

    label(todo[0])  # alone first: fails fast on a bad key or request and fills the prompt cache
    if failed and "API error" in failed[0]:
        sys.exit(failed[0])
    with ThreadPoolExecutor(args.parallel) as pool:
        for i, _ in enumerate(pool.map(label, todo[1:]), 2):
            print(f"\r{i}/{len(todo)}", end="", file=sys.stderr)
    print()
    cmd_index(args)
    if failed:
        sys.exit(f"Failed ({len(failed)}), run again to retry:\n" + "\n".join(failed))


def cmd_import(args):
    labels = read_json(Path(args.file))
    for item in labels:
        if not path(item["id"], ".json").exists():
            sys.exit(f"Map {item['id']} is not downloaded")
        store(item["id"], item, args.model)
    print(f"{len(labels)} labels stored")
    cmd_index(args)


def cmd_index(_):
    totals = collections.Counter()
    with ROOT.joinpath("index.csv").open("w", newline="", encoding="utf-8-sig") as f:
        out = csv.writer(f)
        out.writerow(["id", "title", "verdict", "subtype", "confidence", "reason", "model", "marked_as_spam",
                      "detector_type", "topics", "domains", "user_id", "email_domain", "created"])
        for m in all_maps():
            label = label_of(m["id"]) or {}
            totals[label.get("verdict", "-"), label.get("subtype", "pending")] += 1
            row = [m["id"], m["title"], label.get("verdict"), label.get("subtype", "pending"), label.get("confidence"),
                   label.get("reason"), label.get("model"), m["detector"]["markedAsSpam"], m["detector"]["type"],
                   m["topics"], " ".join(m["domains"][:5]), m["createdById"], m["createdByDomain"], m["creationTime"]]
            # Titles are untrusted: stop spreadsheets from running them as formulas.
            out.writerow(["'" + v if isinstance(v, str) and v[:1] in "=+-@" else v for v in row])
    for (verdict, subtype), n in sorted(totals.items(), key=lambda t: (t[0][0], -t[1])):
        print(f"{verdict:12}{subtype:20}{n:5}")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(required=True)
    p = sub.add_parser("run")
    p.add_argument("ids", nargs="*", type=int)
    p.add_argument("--model", default=MODEL)
    p.add_argument("--limit", type=int)
    p.add_argument("--parallel", type=int, default=4)
    p.add_argument("--force", action="store_true")
    p.add_argument("--dry-run", action="store_true")
    p.set_defaults(run=cmd_run)
    p = sub.add_parser("import")
    p.add_argument("file", help='[{"id": 1, "subtype": "...", "confidence": "high|low", "reason": "..."}]')
    p.add_argument("--model", required=True, help="who made the labels")
    p.set_defaults(run=cmd_import)
    sub.add_parser("index").set_defaults(run=cmd_index)
    args = parser.parse_args()
    args.run(args)


if __name__ == "__main__":
    main()
