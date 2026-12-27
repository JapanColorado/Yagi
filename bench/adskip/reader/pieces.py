"""pieces.py WORK MODEL.pt: what the reader makes of the pieces between seams.

SpliceAdDetector calls some pieces ads that are the show: recaps, a second recording, readings, or an
ad encoded together with minutes of talk. AdCombination therefore cuts a long stretch of show out of a
piece. This prints how much that takes, by the shortest stretch it cuts, and what the words are, so
that they can be read. Use the training shows for choosing (--held-out only to check the choice).
"""

import argparse
import json
import pickle
from pathlib import Path

import numpy as np
import torch

import model
from decode import Settings

AVERAGE = 25  # words, about ten seconds of talk
AD_FROM = 0.5  # average probability from which talk counts as an ad


def show_stretches(scores, e, start, end, min_seconds, min_words=60):
    """[(start, end, first word, last word + 1)] inside a piece where nothing sounds like an ad.

    AdReader.Reading.showStretches in the app.
    """
    first, last = np.searchsorted(e["start"], [start - 0.3, end - 0.2])
    n = last - first
    if n < min_words:
        return []
    ad = scores[first:last, model.AD] + Settings().sponsor * (e["mark"][first:last] >= 2)
    total = np.r_[0, np.cumsum(1 / (1 + np.exp(-ad.astype(np.float64))))]
    size = min(AVERAGE, n)
    begin = np.clip(np.arange(n) - size // 2, 0, n - size)
    like_show = (total[begin + size] - total[begin]) / size < AD_FROM
    turns = np.flatnonzero(np.diff(np.r_[0, like_show.astype(np.int8), 0]))
    out = []
    for a, b in zip(turns[::2], turns[1::2]):
        from_time = start if a == 0 else float(e["start"][first + a])
        to_time = end if b == n else float(e["start"][first + b])
        if b - a >= min_words and to_time - from_time >= min_seconds:
            out.append((from_time, to_time, int(first + a), int(first + b)))
    return out


def main():
    import tune

    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("work", type=Path)
    p.add_argument("model", type=Path)
    p.add_argument("--held-out", action="store_true")
    p.add_argument("--seconds", type=float, default=70)
    a = p.parse_args()
    torch.set_num_threads(1)
    m = model.load(a.model)
    with open(a.work / "set.pkl", "rb") as f:
        stretches = {e["id"]: e for e in pickle.load(f)}
    pieces = []
    lines = [x for f in sorted(a.work.glob("inserted*.jsonl")) for x in open(f)]
    for episode in map(json.loads, lines):
        if episode["held_out"] != a.held_out or not episode["pieces"]:
            continue
        words = None
        for k, (part_start, part_end) in enumerate(episode["parts"]):
            e = stretches.get(f"{episode['id']}.{k}")
            here = [
                (s, min(t, part_end), c) for s, t, c in episode["pieces"]
                if c >= 0.6 and t - s >= 8 and part_start - 1 <= s < part_end
            ]
            if e is None or not here:
                continue
            scores = tune.scores(m, e)
            words = words or json.loads((a.work / "words" / f"{episode['id']}.json").read_text())
            said = [w for w, at, _ in words if part_start <= at < part_end]
            for s, t, c in here:
                pieces.append((episode["show"], s, t, c, part_start, scores, e, said))
    heard = sum(t - s for _, s, t, *_ in pieces)
    print(len(pieces), "pieces,", round(heard / 60), "min")
    for seconds in (30, 45, 60, 70, 80, 90):
        cut = [
            c for _, s, t, _, at, scores, e, _ in pieces
            for c in show_stretches(scores, e, s - at, t - at, seconds)
        ]
        print(seconds, "s:", len(cut), "stretches,", round(sum(c[1] - c[0] for c in cut) / 60, 1), "min")
    for show, s, t, c, at, scores, e, said in pieces:
        for x, y, first, last in show_stretches(scores, e, s - at, t - at, a.seconds):
            # as many spoken words as recognised ones, or nearly
            near = len(said) / len(e["start"])
            said_here = said[int(first * near) : int(last * near)]
            print(f"\n{show}, sure {c:.2f}: piece {s:.0f}-{t:.0f}, show {x + at:.0f}-{y + at:.0f}")
            print("  ", " ".join(said_here[:40]), "...", " ".join(said_here[-20:]))


if __name__ == "__main__":
    main()
