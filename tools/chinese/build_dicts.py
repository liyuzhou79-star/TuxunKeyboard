#!/usr/bin/env python3
"""Build the compact Chinese conversion dictionaries shipped in app/src/main/assets/chinese/.

Sources (pass their checkout paths):
  --rime-ice       https://github.com/iDvel/rime-ice            (GPL-3.0)  -> pinyin_simp.dict
  --chewing-data   https://codeberg.org/chewing/libchewing-data (LGPL-2.1) -> zhuyin_trad.dict

Binary format (big endian), read by helium314.keyboard.latin.chinese.ConversionDictionary:
  magic "HBZD", int version=1, int count, int[count] offsets (relative to data start), data.
  Each entry is UTF-8 "key\\tword\\tfreq\\n". Entries are sorted by UTF-8 bytes of key,
  then by freq descending. Keys are syllables separated by single spaces.

Supplement (optional, --supplement): tools/chinese/supplement_phrases.tsv,
product-decided pinyin entries that are NOT from rime-ice (see DESIGN.md
v1.0.40 card). Merged into the pinyin entries after dedupe; on a
(key, word) conflict the supplement weight wins, otherwise entries append.
"""
import argparse, os, re, struct, sys

PINYIN_RE = re.compile(r"^[a-z]+( [a-z]+)*$")

def read_rime(path, min_weight):
    entries = []
    with open(path, encoding="utf-8") as f:
        body = False
        for line in f:
            line = line.rstrip("\n")
            if not body:
                body = line == "..."
                continue
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 3:
                continue
            word, key, weight = parts[0], parts[1], parts[2]
            try:
                w = int(weight)
            except ValueError:
                continue
            if w < min_weight or not PINYIN_RE.match(key):
                continue
            entries.append((key, word, w))
    return entries

def read_chewing(path):
    entries = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("#"):
                continue
            parts = line.rstrip("\n").split(",")
            if len(parts) < 3:
                continue
            word, freq, key = parts[0], parts[1], parts[2].strip()
            if not key or not word:
                continue
            entries.append((key, word, int(freq or 0)))
    return entries

def dedupe(entries):
    best = {}
    for key, word, w in entries:
        k = (key, word)
        if best.get(k, -1) < w:
            best[k] = w
    return [(k[0], k[1], w) for k, w in best.items()]

def read_supplement(path):
    """Product-decided pinyin entries, TSV "key\\tword\\tfreq" (# comments)."""
    entries = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 3:
                continue
            key, word, freq = parts[0], parts[1], parts[2]
            try:
                w = int(freq)
            except ValueError:
                continue
            if not PINYIN_RE.match(key):
                continue
            entries.append((key, word, w))
    return entries

def apply_supplement(entries, supp):
    """Merge supplement entries in: supplement wins on (key, word) conflict."""
    best = {(k, w): f for k, w, f in entries}
    for k, w, f in supp:
        best[(k, w)] = f
    return [(k, w, f) for (k, w), f in best.items()]

def write(entries, out):
    entries.sort(key=lambda e: (e[0].encode("utf-8"), -e[2], e[1]))
    blobs = [f"{k}\t{w}\t{f}\n".encode("utf-8") for k, w, f in entries]
    offsets, pos = [], 0
    for b in blobs:
        offsets.append(pos)
        pos += len(b)
    with open(out, "wb") as f:
        f.write(b"HBZD")
        f.write(struct.pack(">ii", 1, len(blobs)))
        f.write(struct.pack(">%di" % len(offsets), *offsets))
        for b in blobs:
            f.write(b)
    print(f"{out}: {len(blobs)} entries, {os.path.getsize(out) / 1e6:.1f} MB", file=sys.stderr)

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--rime-ice", required=True)
    ap.add_argument("--chewing-data", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--pinyin-min-weight", type=int, default=10)
    ap.add_argument("--supplement", nargs="?", const=os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "supplement_phrases.tsv"),
        default=None,
        help="merge supplement_phrases.tsv into pinyin entries (default: the "
             "TSV next to this script); supplement wins on (key, word) conflict")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)

    py = read_rime(os.path.join(a.rime_ice, "cn_dicts", "8105.dict.yaml"), 0)
    py += read_rime(os.path.join(a.rime_ice, "cn_dicts", "base.dict.yaml"), a.pinyin_min_weight)
    py = dedupe(py)
    if a.supplement:
        py = apply_supplement(py, read_supplement(a.supplement))
    write(py, os.path.join(a.out, "pinyin_simp.dict"))

    d = os.path.join(a.chewing_data, "dict", "chewing")
    zy = read_chewing(os.path.join(d, "tsi.csv")) + read_chewing(os.path.join(d, "word.csv"))
    write(dedupe(zy), os.path.join(a.out, "zhuyin_trad.dict"))

if __name__ == "__main__":
    main()
