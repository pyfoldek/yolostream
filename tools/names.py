#!/usr/bin/env python3
"""Packs the Russian names of films from Wikidata (CC0) into app/src/main/assets/names.bin.

Usage: names.py names.tsv kinds.tsv out.bin
names.tsv: imdb id, Russian label, number of Wikipedias. kinds.tsv: imdb id, item, year, whether a series.
A record is id, item (4 bytes each), year (2), popularity with the top bit for a series (1), length (1).
"""
import re, struct, sys

names, kinds, out = sys.argv[1:]
kind = {}
for line in open(kinds, encoding="utf-8"):
    p = line.rstrip("\n").split("\t")
    m = re.match(r'"tt(\d+)"$', p[0])
    if m:
        y = re.search(r"-?\d+", p[2]) if p[2] else None
        kind[int(m[1])] = (int(p[1].rsplit("/Q", 1)[1].rstrip(">")), int(y[0]) if y else 0, p[3].strip('"')[:1] not in ("", "0"))
best = {}
for line in open(names, encoding="utf-8"):
    p = line.rstrip("\n").split("\t")
    m = re.match(r'"tt(\d+)"$', p[0])
    n = re.match(r'"(.*)"@ru$', p[1]) if m else None
    if not n:
        continue
    text = n[1].replace('\\"', '"').replace("\\\\", "\\").strip()
    key, links = int(m[1]), int(re.search(r"\d+", p[2])[0])
    if key < 2**31 and re.search("[а-яёА-ЯЁ0-9]", text) and len(text.encode()) < 256 and (key not in best or best[key][1] < links):
        best[key] = (text, links)
head, body = [], []
for key in sorted(best):
    text, links = best[key]
    item, year, series = kind.get(key, (0, 0, False))
    raw = text.encode()
    head.append(struct.pack(">iihBB", key, item, year if 0 < year < 3000 else 0, min(links, 127) | (128 if series else 0), len(raw)))
    body.append(raw)
open(out, "wb").write(struct.pack(">i", len(head)) + b"".join(head) + b"".join(body))
print(len(head), "names")
