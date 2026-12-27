"""tune.py WORK MODEL.pt...: scores the held-out shows and lists the settings worth having.

A break counts as found when the player would skip 70 % of its skippable part (../score.py), and
seconds of the show that it would skip count as lost. Words without a known label count neither way.
The setting to take is the one that finds most at no more than 2.7 s lost per hour.
"""

import argparse
import collections
import itertools
import pickle
import sys
from pathlib import Path

import numpy as np
import torch

import model
from decode import Settings, decode

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from score import merge, score_episode  # noqa: E402

WINDOW, STEP = 512, 384


@torch.no_grad()
def scores(m, e):
    """Three scores per word; overlapping windows count most in their middles, as in the app."""
    total, n = len(e["ids"]), len(e["start"])
    starts = [0]
    while starts[-1] + WINDOW < total:
        starts.append(min(starts[-1] + STEP, total - WINDOW))
    out, weight = np.zeros((n, 3)), np.zeros(n)
    for at in starts:
        owner = e["owner"][at : at + WINDOW]
        first = np.r_[True, owner[1:] != owner[:-1]]
        x = [
            e["ids"][at : at + WINDOW],
            np.where(first, e["pause"][owner], 0),
            e["mark"][owner] + 1,
        ]
        x = [torch.from_numpy(a.astype(np.int64))[None] for a in x]
        s = m(*x, torch.ones_like(x[0], dtype=torch.bool))[0].float().numpy()
        begins = np.flatnonzero(first)
        sizes = np.diff(np.r_[begins, len(owner)])
        place = (begins + 0.5) / len(owner)
        w = np.minimum(np.minimum(place, 1 - place) * 4, 1) + 0.02
        words = owner[begins]
        out[words, 0] += np.add.reduceat(s[:, 0], begins) / sizes * w
        out[words, 1:] += s[begins, 1:] * w[:, None]
        weight[words] += w
    return out / np.maximum(weight, 1e-6)[:, None]


def spans(mask, e):
    turns = np.flatnonzero(np.diff(np.r_[0, mask.astype(np.int8), 0]))
    return [
        [float(e["start"][a]), float(e["end"][b - 1])] for a, b in zip(turns[::2], turns[1::2])
    ]


def judge(stretches, settings):
    total = collections.Counter()
    for e, s in stretches:
        ads = [[a - 0.5, b + 0.5] for a, b in spans(e["inside"] == 1, e) if b - a > 8]
        found = [
            {"source": "TRANSCRIPT", "start": a, "end": b, "conf": 1}
            for a, b, _ in decode(s, e["start"], e["end"], e["mark"], settings)
        ]
        r = score_episode(found, (merge(ads, 0.0), spans(e["inside"] == -1, e)), 0)
        total.update({k: r[k] for k in ("breaks", "hit", "lost", "bad")})
        total["hours"] += float(e["end"][-1] - e["start"][0]) / 3600
    return total


def shown(t):
    rate = t["lost"] / t["hours"]
    return f"{t['hit']}/{t['breaks']} lost {rate:.2f} s/h, {t['bad']} false, {t['hours']:.1f} h"


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("work", type=Path)
    p.add_argument("models", type=Path, nargs="+")
    p.add_argument("--limit", type=float, default=2.7)
    a = p.parse_args()
    torch.set_num_threads(1)
    with open(a.work / "set.pkl", "rb") as f:
        held_out = [e for e in pickle.load(f) if e["held_out"]]
    for path in a.models:
        m, cache = model.load(path), path.with_suffix(".scores")
        known = pickle.loads(cache.read_bytes()) if cache.exists() else {}
        for e in held_out:
            if e["id"] not in known:
                known[e["id"]] = scores(m, e).astype(np.float32)
        cache.write_bytes(pickle.dumps(known))
        both = [(e, known[e["id"]]) for e in held_out]
        grid = itertools.product((-5, -4.5, -4, -3.5, -3, -2), (0.05, 0.1, 0.2), (5, 10, 20), (0, 2, 4))
        tried = []
        for bias, scale, turn, sponsor in grid:
            s = Settings(bias=bias, scale=scale, turn=turn, sponsor=sponsor)
            tried.append((judge(both, s), s))
        tried.sort(key=lambda x: x[0]["lost"])
        most = -1
        print(path)
        for t, s in tried:
            if t["hit"] > most:
                most = t["hit"]
                print(f"  {shown(t)} | {s.bias} {s.scale} {s.turn} {s.sponsor}")
        allowed = [x for x in tried if x[0]["lost"] <= a.limit * x[0]["hours"]]
        t, s = max(allowed, key=lambda x: (x[0]["hit"], -x[0]["lost"]))
        print("  best:", shown(t), s)
        for kind in sorted({e["kind"] for e in held_out}):
            print("   ", kind, shown(judge([x for x in both if x[0]["kind"] == kind], s)))


if __name__ == "__main__":
    main()
