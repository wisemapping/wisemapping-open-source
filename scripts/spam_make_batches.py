#!/usr/bin/env python3
"""Build offline review batches from downloaded, unlabeled WiseMapping maps.

This script reads only spam-review/maps.  It never calls WiseMapping and always
excludes restricted map 2114261.  Existing batch files are never replaced.
"""
import argparse
import collections
import json
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent / "spam-review"
MAPS = ROOT / "maps"
BATCHES = ROOT / "batches"
RESTRICTED_IDS = {2114261}
MAX_CHARS = 6000


def read_json(file):
    return json.loads(file.read_text(encoding="utf-8"))


def all_maps():
    files = (p for p in MAPS.glob("map-*.json") if not p.name.endswith(".label.json"))
    return sorted((read_json(p) for p in files), key=lambda item: -item["id"])


def selected_maps(maps):
    return [item for item in maps if item["id"] not in RESTRICTED_IDS
            and not (MAPS / f"map-{item['id']}.label.json").exists()]


def batch_text(item, one_topic):
    domain = item.get("createdByDomain")
    same = one_topic[domain] - (1 if item.get("topics") == 1 else 0)
    outline = (MAPS / f"map-{item['id']}.md").read_text(encoding="utf-8")[:MAX_CHARS]
    domains = ", ".join(item.get("domains", [])[:15]) or "none"
    return (f"===== MAP {item['id']} =====\n"
            f"Creator email domain: {domain}. Other one-topic maps from this domain in the same download: {same}.\n"
            f"Linked domains: {domains}\n\n"
            f"<map>\n{outline}\n</map>\n\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--start", type=int, required=True, help="first new batch number")
    parser.add_argument("--batches", type=int, default=1, help="number of batches to create")
    parser.add_argument("--size", type=int, default=36, help="maps per batch")
    args = parser.parse_args()
    if args.start < 1 or args.batches < 1 or args.size < 1:
        parser.error("--start, --batches and --size must be positive")

    manifest_file = BATCHES / "ids.json"
    manifest = read_json(manifest_file)
    target_numbers = [str(args.start + offset) for offset in range(args.batches)]
    for number in target_numbers:
        if number in manifest or (BATCHES / f"batch-{int(number):02}.txt").exists():
            parser.error(f"batch {number} already exists; refusing to replace it")

    maps = all_maps()
    eligible = selected_maps(maps)
    wanted = args.batches * args.size
    if len(eligible) < wanted:
        parser.error(f"only {len(eligible)} eligible unlabeled maps; need {wanted}")
    one_topic = collections.Counter(item.get("createdByDomain") for item in maps
                                    if item.get("topics") == 1)
    for offset, number in enumerate(target_numbers):
        group = eligible[offset * args.size:(offset + 1) * args.size]
        file = BATCHES / f"batch-{int(number):02}.txt"
        file.write_text("".join(batch_text(item, one_topic) for item in group), encoding="utf-8")
        manifest[number] = [item["id"] for item in group]
        print(f"batch {number}: {len(group)} maps -> {file.name}")
    manifest_file.write_text(json.dumps(manifest, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
