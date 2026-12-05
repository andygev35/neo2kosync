#!/usr/bin/env python3
"""List which EPUBs in a folder have reading progress stored on a KOSync server.

Usage:
    python3 kosync_lookup.py --server https://kosync.example.com --user NAME /path/to/books [more paths]

Prompts for the password (never stored). For every .epub it computes KOReader's partial-MD5
document hash, asks the server for that document's progress, and prints only the hits:
file, device that pushed it, percentage, and the raw progress string (a crengine xpointer when
KOReader pushed it).
"""
import argparse
import getpass
import hashlib
import json
import os
import sys
import urllib.error
import urllib.request


def partial_md5(path):
    h = hashlib.md5()
    with open(path, "rb") as f:
        for i in range(-1, 11):
            offset = 0 if i < 0 else 1024 << (2 * i)
            f.seek(offset)
            chunk = f.read(1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def lookup(server, user, key, doc):
    req = urllib.request.Request(
        f"{server.rstrip('/')}/syncs/progress/{doc}",
        headers={
            "Accept": "application/vnd.koreader.v1+json",
            "x-auth-user": user,
            "x-auth-key": key,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        if e.code in (401, 403):
            sys.exit(f"Server rejected the login (HTTP {e.code}). Check the user/password, "
                     "or whether this port is the right server (KOSync vs the CWA bridge).")
        return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True)
    ap.add_argument("--user", required=True)
    ap.add_argument("paths", nargs="+")
    a = ap.parse_args()

    files = []
    for raw in a.paths:
        p = raw.strip()
        if os.path.isdir(p):
            for root, _, names in os.walk(p):
                files += [os.path.join(root, n) for n in names if n.lower().endswith(".epub")]
        elif os.path.isfile(p) and p.lower().endswith(".epub"):
            files.append(p)
        else:
            print(f"! not a folder or .epub file: {raw!r}", file=sys.stderr)
    if not files:
        print("No .epub files found; check the path.", file=sys.stderr)
        sys.exit(1)

    key = hashlib.md5(getpass.getpass("Password: ").encode("utf-8")).hexdigest()

    hits = 0
    for f in sorted(files):
        try:
            doc = partial_md5(f)
            body = lookup(a.server, a.user, key, doc)
        except Exception as e:
            print(f"! {os.path.basename(f)}: {e}", file=sys.stderr)
            continue
        if body and body.get("progress"):
            hits += 1
            print(f"{os.path.basename(f)}")
            print(f"    hash       {doc}")
            print(f"    device     {body.get('device')}")
            print(f"    percentage {body.get('percentage')}")
            print(f"    progress   {body.get('progress')}")
    print(f"\nScanned {len(files)} epub(s), {hits} with progress on the server.")


if __name__ == "__main__":
    main()
