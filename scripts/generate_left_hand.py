"""Writes left-hand.json: the thirdperson_lefthand transform of every vanilla item, grouped by transform."""
import json
from pathlib import Path

import vanilla_cache

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "src/main/resources/left-hand.json"
VERSION = next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines()
               if line.startswith("viavisuals.vanillaVersion"))


def main():
    mc = Path(vanilla_cache.assets(VERSION))

    def strip(ref):
        return ref.split(":", 1)[-1]

    def display(ref):
        merged = {}
        while ref and not ref.startswith("builtin/"):
            path = mc / "models" / (strip(ref) + ".json")
            if not path.exists():
                break
            model = json.loads(path.read_text(encoding="utf-8"))
            for key, val in model.get("display", {}).items():
                merged.setdefault(key, val)
            ref = strip(model.get("parent", ""))
        return merged

    def held(node):
        kind = strip(node["type"])
        if kind == "model":
            return node["model"]
        if kind == "special":
            return node["base"]
        if kind == "condition":
            return held(node["on_false"])
        if kind == "composite":
            return held(node["models"][0])
        if kind == "select" and strip(node["property"]) == "display_context":
            for case in node["cases"]:
                when = case["when"] if isinstance(case["when"], list) else [case["when"]]
                if "thirdperson_lefthand" in when:
                    return held(case["model"])
        if kind in ("select", "range_dispatch") and "fallback" in node:
            return held(node["fallback"])
        return None

    groups = {}
    for file in sorted((mc / "items").glob("*.json")):
        ref = held(json.loads(file.read_text(encoding="utf-8"))["model"])
        shown = display(ref) if ref else {}
        hand = shown.get("thirdperson_lefthand") or shown.get("thirdperson_righthand")
        if not hand:
            continue
        move = hand.get("translation", [0, 0, 0])
        turn = hand.get("rotation", [0, 0, 0])
        if move[0] == 0 and turn[1] == 0 and turn[2] == 0:
            continue
        groups.setdefault(json.dumps([float(v) for v in move + turn]), []).append(file.stem)
    out = [{"transform": json.loads(key), "items": ids} for key, ids in sorted(groups.items(), key=lambda g: -len(g[1]))]
    OUT.write_text(json.dumps(out, separators=(",", ":")) + "\n", encoding="utf-8", newline="\n")
    for g in out[:40]:
        print(g["transform"], len(g["items"]), g["items"][:6])


if __name__ == "__main__":
    main()
