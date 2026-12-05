#!/usr/bin/env python3
"""Reference implementation of KOReader's default 'binary' document hash (util.partialMD5).

Usage: python3 partial_md5.py book.epub
Compare the output with a hash already stored by a KOReader device on your KOSync server;
if they match, the app's Hashing.partialMd5 (same algorithm) will match too.
"""
import hashlib
import sys


def partial_md5(path):
    h = hashlib.md5()
    with open(path, "rb") as f:
        for i in range(-1, 11):
            # LuaJIT lshift(1024, 2*i) with i = -1 wraps to offset 0
            offset = 0 if i < 0 else 1024 << (2 * i)
            f.seek(offset)
            chunk = f.read(1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


if __name__ == "__main__":
    for p in sys.argv[1:]:
        print(partial_md5(p), p)
