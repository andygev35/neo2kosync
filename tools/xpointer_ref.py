#!/usr/bin/env python3
"""Reference port of EpubPos.kt: percentage -> crengine-style xpointer for an EPUB.

Usage: python3 xpointer_ref.py book.epub 0.35
Prints e.g. /body/DocFragment[14]/body/div[3]/p[25].0

Chapters are weighted by visible text length (not file size); inside the chosen chapter the
position is mapped to the block element (p, div, h1...) containing that text offset. Sibling
indices are written only where a parent has more than one child with the same tag, matching
what KOReader itself stores (e.g. /body/DocFragment[134]/body/section/p[25]/text().0).
"""
import re
import sys
import zipfile
from urllib.parse import unquote
from xml.dom import minidom
import posixpath

VOID = {"br", "hr", "img", "input", "meta", "link", "col", "area", "base", "wbr",
        "embed", "source", "track", "param"}
BLOCK = {"p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "section",
         "article", "aside", "pre", "figure", "figcaption", "dd", "dt", "td", "th", "tr",
         "table", "ul", "ol", "dl", "body"}
TOKEN = re.compile(r"<!--.*?-->|<!\[CDATA\[.*?\]\]>|<\?.*?\?>|<(/?)([A-Za-z][A-Za-z0-9:_.-]*)([^>]*)>", re.S)
BODY_OPEN = re.compile(r"<body[\s>]", re.I)
WS = re.compile(r"\s+")
ENTITY = re.compile(r"&#?\w+;")


class Node:
    def __init__(self, tag, parent):
        self.tag, self.parent = tag, parent
        self.children = []
        self.start = 0
        self.end = 0


def text_len(t):
    if not t:
        return 0
    c = ENTITY.sub("x", WS.sub(" ", t))
    return 0 if not c.strip() else len(c)


def parse(xhtml):
    m = BODY_OPEN.search(xhtml)
    if not m:
        return None
    s = xhtml[m.start():]
    root = Node("body", None)
    cur, n, last, seen = root, 0, 0, False
    for t in TOKEN.finditer(s):
        n += text_len(s[last:t.start()])
        last = t.end()
        name = t.group(2)
        if name is None:
            continue
        name = name.lower()
        closing = t.group(1) == "/"
        if not seen:
            if name == "body" and not closing:
                seen = True
            continue
        if not closing:
            node = Node(name, cur)
            node.start = n
            cur.children.append(node)
            if t.group(3).rstrip().endswith("/") or name in VOID:
                node.end = n
            else:
                cur = node
        else:
            if name == "body":
                break
            target = cur
            while target is not None and target is not root and target.tag != name:
                target = target.parent
            if target is not None and target is not root:
                c = cur
                while c is not target:
                    c.end = n
                    c = c.parent
                target.end = n
                cur = target.parent or root
    c = cur
    while c is not None and c is not root:
        c.end = n
        c = c.parent
    root.end = n
    return root, n


def block_at(root, off):
    n = root
    while True:
        nxt = next((c for c in n.children if c.end > off), None)
        if nxt is None or nxt.tag not in BLOCK:
            return n
        n = nxt


def path_of(node):
    parts = []
    c = node
    while c.parent is not None:
        same = [x for x in c.parent.children if x.tag == c.tag]
        parts.append(f"{c.tag}[{same.index(c) + 1}]" if len(same) > 1 else c.tag)
        c = c.parent
    parts.reverse()
    return "" if not parts else "/" + "/".join(parts) + ".0"


def spine_docs(z):
    cont = minidom.parseString(z.read("META-INF/container.xml"))
    opf_path = cont.getElementsByTagName("rootfile")[0].getAttribute("full-path")
    opf = minidom.parseString(z.read(opf_path))
    base = posixpath.dirname(opf_path)
    manifest = {i.getAttribute("id"): i.getAttribute("href") for i in opf.getElementsByTagName("item")}
    docs = []
    for r in opf.getElementsByTagName("itemref"):
        href = manifest.get(r.getAttribute("idref"))
        docs.append(posixpath.normpath(posixpath.join(base, unquote(href))) if href else "")
    return docs


def xpointer_at(path, fraction):
    with zipfile.ZipFile(path) as z:
        docs = spine_docs(z)
        parsed = []
        for d in docs:
            try:
                parsed.append(parse(z.read(d).decode("utf-8", "replace")) if d else None)
            except KeyError:
                parsed.append(None)
        lengths = [p[1] if p else 0 for p in parsed]
        total = sum(lengths)
        if total <= 0:
            return None
        target = min(max(fraction, 0.0), 1.0) * total
        cum, idx, off = 0, -1, 0
        for i, l in enumerate(lengths):
            if l > 0 and target < cum + l:
                idx, off = i, int(target - cum)
                break
            cum += l
        if idx < 0:
            idx = max(i for i, l in enumerate(lengths) if l > 0)
            off = max(0, lengths[idx] - 1)
        node = block_at(parsed[idx][0], off)
        return f"/body/DocFragment[{idx + 1}]/body" + path_of(node)


if __name__ == "__main__":
    print(xpointer_at(sys.argv[1], float(sys.argv[2])))
