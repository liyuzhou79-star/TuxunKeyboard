#!/usr/bin/env python3
"""Build app/src/main/assets/emoji_kitchen/index.bin from the community Emoji Kitchen metadata
(https://github.com/xsalazar/emoji-kitchen-backend, app/metadata.json).

Only the pair index is shipped; images are downloaded on the device from gstatic using
  https://www.gstatic.com/android/keyboard/emojikitchen/{date}/{L}/{L}_{R}.png
with L/R = "u" + codepoint string where "-" becomes "-u".

Binary format (big endian), read by helium314.keyboard.keyboard.emoji.kitchen.EmojiKitchenIndex:
  "HBEK", int version=1,
  int nDates, int[nDates] dates (yyyymmdd),
  int nEmoji, nEmoji x (u8 length, ASCII codepoint string such as "1f32a-fe0f"), ordered like Gboard,
  int nRecords, nRecords x (u16 left, u16 right, u8 dateIndex, u8 flags[bit0 = latest version of this pair])
"""
import json, struct, sys

def main(src, out):
    m = json.load(open(src, encoding="utf-8"))
    data = m["data"]
    emoji = sorted(data.values(), key=lambda v: (v.get("gBoardOrder", 1 << 30), v["emojiCodepoint"]))
    eidx = {v["emojiCodepoint"]: i for i, v in enumerate(emoji)}
    recs, dates = {}, set()
    for v in data.values():
        for lst in v["combinations"].values():
            for c in lst:
                l, r = c["leftEmojiCodepoint"], c["rightEmojiCodepoint"]
                if l not in eidx or r not in eidx:
                    continue
                dates.add(c["date"])
                key = (eidx[l], eidx[r], c["date"])
                recs[key] = recs.get(key, False) or bool(c["isLatest"])
    dates = sorted(dates)
    didx = {d: i for i, d in enumerate(dates)}
    assert len(dates) < 256 and len(emoji) < 65536
    with open(out, "wb") as f:
        f.write(b"HBEK" + struct.pack(">i", 1))
        f.write(struct.pack(">i", len(dates)) + b"".join(struct.pack(">i", int(d)) for d in dates))
        f.write(struct.pack(">i", len(emoji)))
        for v in emoji:
            cp = v["emojiCodepoint"].encode("ascii")
            f.write(struct.pack(">B", len(cp)) + cp)
        f.write(struct.pack(">i", len(recs)))
        for (l, r, d), latest in sorted(recs.items()):
            f.write(struct.pack(">HHBB", l, r, didx[d], 1 if latest else 0))
    latest = sum(recs.values())
    print(f"{out}: {len(emoji)} emoji, {len(recs)} records ({latest} latest), {len(dates)} dates", file=sys.stderr)

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
