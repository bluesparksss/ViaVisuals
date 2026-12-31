#!/usr/bin/env python3
"""Jab poses of the spears (vanilla SpearAnimations) and the cooldown range of every jab and charge pose."""

import json
import math
import struct
import sys
from pathlib import Path

PLUGIN = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(PLUGIN / "scripts"))
import generate_custom_items as gci  # noqa: E402

FORWARD = 0.38
PING_TICKS = 3
MIN_GAP = 5e-5
FRAME_TOL_PX = 0.02
FRAME_TOL_DEG = 0.1
VANILLA_ARM_X = math.degrees(-math.pi / 2 + 0.8)
VANILLA_ARM_Y = math.degrees(-0.1)
LEGACY_ARM_X = -18.0
CONTEXTS = ("firstperson_righthand", "firstperson_lefthand", "thirdperson_righthand", "thirdperson_lefthand",
            "viewer_righthand", "viewer_lefthand")
ARM_UP = (0.13, 0.72)


def load_spears():
    items = json.loads((PLUGIN / "src/main/resources/custom-items.json").read_text(encoding="utf-8"))["items"]
    return {i["id"]: i["spear"] for i in items if "spear" in i}


def base_display():
    path = gci.find_source("assets/minecraft/models/item/spear_in_hand.json")
    return json.loads(path.read_text(encoding="utf-8"))["display"]


def ease_in_out_sine(x):
    return -(math.cos(math.pi * x) - 1) / 2


def ease_in_out_expo(x):
    if x <= 0 or x >= 1:
        return min(max(x, 0.0), 1.0)
    if x < 0.5:
        return 2 ** (20 * x - 10) / 2
    return (2 - 2 ** (-20 * x + 10)) / 2


def first_person_matrix(swing, side):
    start = ease_in_out_sine(gci.progress(swing, 0, 0.05))
    middle = gci.ease_out_back(gci.progress(swing, 0.05, 0.2))
    end = ease_in_out_expo(gci.progress(swing, 0.4, 1))
    m = gci.mat_translate(side * 0.1 * (start - middle), -0.075 * (start - end), 0.65 * (start - middle))
    m = gci.mat_mul(m, gci.mat_rot("x", -70 * (start - end)))
    return gci.mat_mul(m, gci.mat_translate(0, 0, -0.25 * (end - middle)))


def third_person_item(swing):
    push = gci.progress(swing, 0.05, 0.2) ** 2 - ease_in_out_expo(gci.progress(swing, 0.4, 1))
    return gci.mat_mul(gci.rotate_around("x", -70 * push, [0, -0.125, 0.125]),
                       gci.mat_translate(0, FORWARD * push, 0))


def arm_swing_degrees(swing):
    return (90 * ease_in_out_sine(gci.progress(swing, 0, 0.05)) - 120 * gci.progress(swing, 0.05, 0.2) ** 2
            + 30 * ease_in_out_expo(gci.progress(swing, 0.4, 1)))


def shoulder_shift(swing, side):
    body = side * 0.2 * math.sin(math.sqrt(swing) * 2 * math.pi)
    return gci.mat_translate(side * 5 * (1 - math.cos(body)) / 16, 0, side * 5 * math.sin(body) / 16)


def hand_matrix(side):
    return gci.mat_mul(gci.mat_mul(gci.mat_rot("x", -90), gci.mat_rot("y", 180)),
                       gci.mat_translate(side / 16, 2 / 16, -10 / 16))


def third_person_matrix(swing, side, display, viewer):
    """display: matrix of the item's own transform. Other players see a blocking arm in the ARM_UP part of the jab."""
    legacy = gci.arm_rotation(LEGACY_ARM_X, 0, 0)
    rest = gci.arm_rotation(VANILLA_ARM_X, VANILLA_ARM_Y * side, 0)
    vanilla = gci.mat_mul(shoulder_shift(swing, side),
                          gci.arm_rotation(VANILLA_ARM_X + arm_swing_degrees(swing), VANILLA_ARM_Y * side, 0))
    item = third_person_item(swing)
    if viewer and ARM_UP[0] <= swing < ARM_UP[1]:
        hand = hand_matrix(side)
        block = gci.arm_rotation(math.degrees(-0.9424779), -30 * side, 0)
        return gci.mat_mul(gci.mat_inverse_rigid(gci.mat_mul(block, hand)),
                           gci.mat_mul(gci.mat_mul(gci.mat_mul(vanilla, hand), item), display))
    return gci.held_spear(legacy, vanilla, item, display, side, rest)


def client_matrix(transform, side):
    t, r = transform["translation"], transform["rotation"]
    return gci.display_matrix({"translation": [side * t[0], t[1], t[2]], "rotation": [r[0], side * r[1], side * r[2]]})


def to_transform(matrix, scale, side):
    out = gci.decompose_display(matrix, list(scale))
    if any(abs(matrix[i][3] * 16) > 80 for i in range(3)) or max(scale) > 4:
        raise ValueError("display transform outside the legacy limits")
    t, r = out["translation"], out["rotation"]
    out["translation"] = [side * t[0] + 0.0, t[1] + 0.0, t[2] + 0.0]
    out["rotation"] = [r[0] + 0.0, side * r[1] + 0.0, side * r[2] + 0.0]
    return out


def pose_at(swing, display=None):
    display = display or base_display()
    out = {}
    for ctx in CONTEXTS:
        side = 1 if ctx.endswith("righthand") else -1
        base = display[ctx.replace("viewer", "thirdperson")]
        own = client_matrix(base, side)
        pose = gci.mat_mul(first_person_matrix(swing, side), own) if ctx.startswith("first") \
            else third_person_matrix(swing, side, own, ctx.startswith("viewer"))
        out[ctx] = to_transform(pose, base["scale"], side)
    return out


def pose_distance(a, b):
    px = deg = 0.0
    for ctx in CONTEXTS:
        side = 1 if ctx.endswith("righthand") else -1
        p, d = matrix_distance(client_matrix(a[ctx], side), client_matrix(b[ctx], side))
        px, deg = max(px, p), max(deg, d)
    return px, deg


def matrix_distance(a, b):
    px = 16 * math.dist([a[i][3] for i in range(3)], [b[i][3] for i in range(3)])
    chord = math.sqrt(sum((a[i][j] - b[i][j]) ** 2 for i in range(3) for j in range(3)))
    return px, math.degrees(2 * math.asin(min(1.0, chord / (2 * math.sqrt(2)))))


def jab_lengths_of(spear):
    n = spear["attackDurationTicks"]
    return [n - i for i in range(PING_TICKS + 1)]


def jab_frames(spear_id, lengths=None, tol_px=FRAME_TOL_PX, tol_deg=FRAME_TOL_DEG):
    lengths = lengths or jab_lengths_of(load_spears()[spear_id])
    display = base_display()
    frames, timelines = [pose_at(0.0, display)], {}
    for length in lengths:
        line = []
        for k in range(length):
            pose = pose_at(k / length, display)
            best = None
            for i, frame in enumerate(frames):
                px, deg = pose_distance(pose, frame)
                if px <= tol_px and deg <= tol_deg and (best is None or px + deg < best[0]):
                    best = (px + deg, i)
            if best is None:
                frames.append(pose)
                best = (0, len(frames) - 1)
            line.append(best[1])
        timelines[length] = line
    return {"frames": frames, "timelines": timelines}


def f32(v):
    return struct.unpack("f", struct.pack("f", v))[0]


def wanted_values(charge_line, charge_length, jab_lines):
    wanted = {1.0: ("jab", 0)}
    for kind, length, line in [("charge", charge_length, charge_line)] + [("jab", m, l) for m, l in jab_lines.items()]:
        for left in range(1, length):
            value = f32(left / length)
            pose = (kind, line[min(length - left, len(line) - 1)])
            if wanted.setdefault(value, pose) != pose:
                raise ValueError(f"cooldown {left}/{length}: {pose} overlaps {wanted[value]}")
    return wanted


def ranges_for(charge_line, charge_length, jab_lines):
    wanted = wanted_values(charge_line, charge_length, jab_lines)
    out, below = [], 0.0
    for value in sorted(wanted):
        if not out or out[-1][1:] != wanted[value]:
            if value - below < MIN_GAP:
                raise ValueError(f"cooldown values {below} and {value} are too close")
            out.append((f32((below + value) / 2), *wanted[value]))
        below = value
    return out


def cooldown_ranges(spears, jab_lengths, max_extra=200, verbose=True):
    """spears: id -> charge timeline; jab_lengths: id -> {length: timeline}."""
    out = {}
    for spear_id, line in spears.items():
        for extra in range(max_extra + 1):
            try:
                overrides = ranges_for(line, len(line) + extra, jab_lengths[spear_id])
                break
            except ValueError as ex:
                last = ex
        else:
            raise ValueError(f"{spear_id}: no charge length without overlap up to +{max_extra} ticks ({last})")
        out[spear_id] = {"extra": extra, "chargeTicks": len(line) + extra, "overrides": overrides}
        if verbose:
            print(f"{spear_id}: charge {len(line)}+{extra} ticks, {len(overrides)} overrides")
    return out


def add_jab(spear_id, spear):
    """Adds the jab to a generated spear entry: its poses follow the charge poses in "frames"."""
    charge = spear["timeline"]
    first = len(spear["frames"])
    jab = jab_frames(spear_id, jab_lengths_of(spear))
    ranges = cooldown_ranges({spear_id: charge}, {spear_id: jab["timelines"]})[spear_id]
    spear["frames"] = spear["frames"] + jab["frames"]
    spear["armUp"] = list(ARM_UP)
    spear["restFrame"] = first
    spear["chargeTicks"] = ranges["chargeTicks"]
    spear["jabTimelines"] = {str(n): [first + i for i in line] for n, line in jab["timelines"].items()}
    spear["poses"] = [[round(at, 7), i + (first if kind == "jab" else 0)] for at, kind, i in ranges["overrides"]]
