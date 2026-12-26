#!/usr/bin/env python3
"""Download WiseMapping maps to disk, to be labeled by spam_evaluate.py.

READ-ONLY against the API: apart from the login it only issues GET requests. Standard library only.
See "Reviewing maps for SEO spam" in CLAUDE.md for the process.

  python3 scripts/spam_download.py --months 1    # public maps + maps hidden by a spam mark

Files, under spam-review/maps/ (ignored by git, nothing is ever deleted):
  map-<id>.xml   map content as returned by the API
  map-<id>.md    compact Markdown outline of the XML, the input of the evaluation
  map-<id>.json  metadata and the result of the automatic detector

Welcome maps that the user never changed are skipped. A welcome map with any added text, link or
description is kept: spammers edit it. It never reads or writes labels (map-<id>.label.json).
"""
import argparse
import getpass
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

API = os.environ.get("WISEMAPPING_API", "https://api.wisemapping.com") + "/api/restful"
ROOT = Path(__file__).resolve().parent.parent / "spam-review"
BUNDLES = Path(__file__).resolve().parent.parent / "wise-api/src/main/resources"
PAGE_SIZE = 200  # server cap
URL = re.compile(r"(?:https?://|www\.)[^\s\"'<>)]+", re.I)


# --- API ---------------------------------------------------------------------------------------

def request(path, token=None, params=None, body=None):
    url = API + path + ("?" + urllib.parse.urlencode(params) if params else "")
    headers = {"Accept": "*/*", "User-Agent": "wisemapping-spam-download"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if body is not None:
        headers["Content-Type"] = "application/json"
        body = json.dumps(body).encode()
    for attempt in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, body, headers), timeout=60) as res:
                return res.read().decode("utf-8")
        except urllib.error.HTTPError as e:
            if e.code not in (429, 502, 503, 504) or attempt == 3:
                raise
        except urllib.error.URLError:
            if attempt == 3:
                raise
        time.sleep(2 ** attempt)


def login():
    """The token only lives in memory: it is never printed or written to disk."""
    token = os.environ.get("WISEMAPPING_JWT")
    if token:
        return token.strip()
    email = input("Admin email: ")
    password = getpass.getpass("Password (empty to paste a JWT instead): ")
    if not password:
        return getpass.getpass("JWT: ").strip()
    return request("/authenticate", body={"email": email, "password": password}).strip().strip('"')


def list_maps(token, **filters):
    page = 0
    while True:
        data = json.loads(request("/admin/maps", token, {**filters, "page": page, "pageSize": PAGE_SIZE}))
        yield from data["data"]
        if not data["hasNext"]:
            return
        page += 1


# --- XML -> Markdown ---------------------------------------------------------------------------

def clean(text):
    return " ".join(re.sub(r"<[^>]+>", " ", text or "").replace("&nbsp;", " ").split())


def outline(meta, xml, max_note=280, max_chars=6000):
    """Returns (markdown, topic count, linked domains)."""
    if "<!DOCTYPE" in xml or "<!ENTITY" in xml:
        raise ValueError("unexpected DTD in map XML")
    lines, urls, texts, count = [], [], [meta.get("title") or "", meta.get("description") or ""], 0

    def value(topic, tag):
        el = topic.find(tag)
        return "" if el is None else clean(el.get("text") or "".join(el.itertext()))

    stack = [(t, 0) for t in reversed(ET.fromstring(xml).findall("topic"))]
    while stack:
        topic, level = stack.pop()
        count += 1
        text, note = clean(topic.get("text")) or value(topic, "text"), value(topic, "note")
        link = topic.find("link")
        url = link.get("url") if link is not None else None
        texts += [text, note]
        if url:
            urls.append(url)
        lines.append("  " * level + "- " + text[:300] + (f" <{url[:120]}>" if url else "")
                     + (f" // {note[:max_note]}" if note else ""))
        stack += [(t, level + 1) for t in reversed(topic.findall("topic"))]
    urls += URL.findall(" ".join(texts))
    domains = []
    for url in urls:
        try:
            host = urllib.parse.urlsplit(url if url.lower().startswith("http") else "http://" + url).hostname or ""
        except ValueError:
            continue
        host = host.lower().removeprefix("www.")
        if host and host not in domains:
            domains.append(host)
    head = f"## {meta['id']} | {meta.get('title')} | user {meta.get('createdById')} | topics {count}"
    if meta.get("description"):
        head += "\n> " + clean(meta["description"])[:300]
    return head + "\n" + "\n".join(lines)[:max_chars] + "\n", count, domains


# --- Welcome maps ------------------------------------------------------------------------------

def welcome_texts():
    """Texts of samples/tutorial.vm in every language, from the message bundles."""
    texts = {""}
    for file in BUNDLES.glob("messages*.properties"):
        for line in file.read_text(encoding="utf-8").splitlines():
            if line.startswith("TUTORIAL.") and "=" in line:
                value = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m[1], 16)), line.split("=", 1)[1])
                texts.add(clean(value.replace("''", "'")))
    if len(texts) < 26:
        sys.exit(f"Welcome map texts not found in {BUNDLES}")
    return texts


def is_untouched_welcome(meta, xml, texts):
    if clean(meta.get("description")) or URL.search(meta.get("title") or ""):
        return False
    topics = list(ET.fromstring(xml).iter("topic"))
    if len(topics) < 10:  # nearly empty maps are not welcome maps
        return False
    for topic in topics:
        for value in [topic.get("text")] + [e.get("text") or "".join(e.itertext())
                                            for tag in ("text", "note") for e in topic.findall(tag)]:
            if clean(value).replace("''", "'") not in texts:
                return False
        if any(not re.fullmatch(r"https?://www\.google\.com/?", link.get("url") or "") for link in topic.findall("link")):
            return False
    return True


# --- Files -------------------------------------------------------------------------------------

def paths(map_id):
    base = ROOT / "maps" / f"map-{int(map_id)}"
    return base.with_suffix(".xml"), base.with_suffix(".md"), base.with_suffix(".json")


def save(meta, xml, fetched_at):
    """Writes the three files of a map. An older XML with other content is kept."""
    ROOT.joinpath("maps").mkdir(parents=True, exist_ok=True)
    ROOT.joinpath(".gitignore").write_text("*\n", encoding="utf-8")  # user content: never commit it
    xml_path, md_path, json_path = paths(meta["id"])
    if xml_path.exists() and xml_path.read_bytes() != xml.encode("utf-8"):  # bytes: read_text would hide \r
        xml_path.rename(xml_path.with_name(f"{xml_path.stem}.until-{re.sub(r'[^0-9]', '', fetched_at)[:14]}.xml"))
    xml_path.write_text(xml, encoding="utf-8")
    markdown, topics, domains = outline(meta, xml)
    md_path.write_text(markdown, encoding="utf-8")
    email = meta.get("createdBy") or ""
    json_path.write_text(json.dumps({
        "id": meta["id"],
        "title": meta.get("title"),
        "description": meta.get("description"),
        "createdById": meta.get("createdById"),
        "createdByDomain": meta.get("createdByDomain") or (email.split("@")[1] if "@" in email else None),
        "creationTime": meta.get("creationTime"),
        "public": meta.get("public"),
        "topics": topics,
        "domains": domains,
        "fetchedAt": fetched_at,
        "detector": {
            "markedAsSpam": bool(meta.get("spam")),
            "type": meta.get("spamType"),
            "description": meta.get("spamDescription"),
            "date": meta.get("spamDetectedDate"),
        },
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def download(args):
    token = login()
    fetched_at = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    # One pool. Marked maps are not public any more, so they need their own query, but the mark itself is
    # not trusted: it is only stored as metadata. Other private maps are never downloaded.
    maps = {m["id"]: m for m in list_maps(token, filterPublic="true", dateFilter=args.months)}
    maps.update({m["id"]: m for m in list_maps(token, filterSpam="true", dateFilter=args.months)})
    print(f"{len(maps)} maps found")
    texts, welcome, failed = welcome_texts(), [], []

    def fetch(meta):
        try:
            xml = request(f"/admin/maps/{meta['id']}/xml", token)
            if is_untouched_welcome(meta, xml, texts):
                welcome.append(meta["id"])
            else:
                save(meta, xml, fetched_at)
        except Exception as e:  # keep going: one broken map must not stop the run
            failed.append(f"{meta['id']}: {e}")

    with ThreadPoolExecutor(args.parallel) as pool:
        for i, _ in enumerate(pool.map(fetch, maps.values()), 1):
            print(f"\r{i}/{len(maps)}", end="", file=sys.stderr)
    print(f"\n{len(welcome)} untouched welcome maps skipped")
    print(f"{len(maps) - len(welcome) - len(failed)} maps saved to {ROOT}" + (f"\nFailed ({len(failed)}):\n" + "\n".join(failed) if failed else ""))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--months", default="1", help="months back, or 'all'")
    parser.add_argument("--parallel", type=int, default=4, help="keep it low: this is production")
    args = parser.parse_args()
    try:
        download(args)
    except urllib.error.HTTPError as e:
        hint = " (wrong credentials, expired JWT or not an admin account)" if e.code in (400, 401, 403) else ""
        sys.exit(f"API error {e.code} on {e.url.split('?')[0]}{hint}")


if __name__ == "__main__":
    main()
