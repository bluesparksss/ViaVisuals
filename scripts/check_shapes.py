#!/usr/bin/env python3
"""Compares the collision of every backported block state with that of its stand-in on old clients."""
import json
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CATALOG = json.loads((ROOT / "src/main/resources/block-catalog.json").read_text(encoding="utf-8"))["blocks"]
BLOCKS = json.loads((ROOT / "resource-pack-src/vanilla-blocks.json").read_text(encoding="utf-8"))


def props(text):
    return dict(p.split("=") for p in text.split(",") if p)


def boxes(block, wanted):
    for state in BLOCKS[block]["states"]:
        have = props(state["props"])
        if all(have.get(k, v) == v for k, v in wanted.items()):
            return state["collision"]
    raise KeyError(f"{block}[{wanted}]")


def cells(shape):
    return {(x, y, z) for b in shape for x in range(16) for y in range(24) for z in range(16)
            if b[0] * 16 <= x + .5 < b[3] * 16 and b[1] * 16 <= y + .5 < b[4] * 16 and b[2] * 16 <= z + .5 < b[5] * 16}


def main():
    cache, worst = {}, defaultdict(lambda: [0, 0, 0, ""])
    total = 0
    for block, entry in CATALOG.items():
        for state, got in entry["states"].items():
            total += 1
            name, _, rest = got["client"].partition("[")
            key = (str(boxes(block, props(state))), str(boxes(name, props(rest.rstrip("]")))))
            if key not in cache:
                real, fake = cells(eval(key[0])), cells(eval(key[1]))
                top = lambda c: max((y + 1 for _, y, _ in c), default=0)
                cache[key] = (len(real - fake) / len(real) if real else 0, top(fake) - top(real), len(fake - real))
            missing, higher, extra = cache[key]
            w = worst[block]
            if (missing, abs(higher), extra) > (w[0], abs(w[1]), w[2]):
                worst[block] = [missing, higher, extra, f"{state} -> {got['client']}"]
    fall = {b: w for b, w in worst.items() if w[0] > .25}
    print(f"{total} states of {len(CATALOG)} blocks")
    print(f"part of the block has nothing to stand on (>25% missing): {len(fall)}")
    for b, w in sorted(fall.items(), key=lambda i: -i[1][0]):
        print(f"  {b}: {w[0]:.0%} missing, top {w[1]:+d} px  {w[3][:150]}")
    print("top differs by more than 3 px:")
    for b, w in sorted(worst.items()):
        if b not in fall and abs(w[1]) > 3:
            print(f"  {b}: {w[1]:+d} px")


if __name__ == "__main__":
    main()
