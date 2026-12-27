"""train.py WORK OUT.pt --base FOLDER | --init OLD.pt: trains the tagger on WORK/set.pkl.

Half of the windows are around a labelled ad, half anywhere. Ads marked by publishers (mostly read by
the hosts) and ads found by seams (mostly produced spots) are drawn equally often, and within each a
show counts by the square root of its ads, so that neither kind nor one show dominates.
"""

import argparse
import pickle
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F

import model

WINDOW = 384
MASK, UNKNOWN = 103, 100
RARE = 4500  # word pieces from here on are not among the everyday ones
IDS, PAUSE, MARK, INSIDE, START, END = range(6)


def window(e, at, size):
    """Tokens at.. of a stretch: ids, pause class, mark, and the three labels (-1 unknown)."""
    part = slice(at, min(len(e["ids"]), at + size))
    owner = e["owner"][part]
    first = np.r_[True, owner[1:] != owner[:-1]]
    edge = e["edge"][owner]
    labels = [np.where(edge == k, 1, np.where(edge == -1, -1, 0)) for k in (1, 2)]
    for x in labels:
        x[~first] = -1
    return [
        e["ids"][part].astype(np.int64),
        np.where(first, e["pause"][owner], 0).astype(np.int64),
        e["mark"][owner].astype(np.int64) + 1,
        e["inside"][owner].astype(np.int64),
        *labels,
    ]


def transplanted(e, run, show, rng):
    """An ad set into the talk of another show, so that it is not known by its surroundings."""
    a, b = np.searchsorted(e["owner"], [e["owner"][run[0]], e["owner"][run[1] - 1] + 1])
    ad = window(e, a, b - a)
    at = int(rng.integers(0, max(1, len(show["ids"]) - WINDOW)))
    talk = window(show, at, WINDOW)
    if (talk[INSIDE] == 1).any() or len(talk[IDS]) < WINDOW // 2:
        return None
    owner = show["owner"][at : at + WINDOW]
    cut = int(rng.integers(0, len(talk[IDS])))
    while cut > 0 and owner[cut] == owner[cut - 1]:
        cut -= 1
    out = [np.concatenate([t[:cut], x, t[cut:]]) for t, x in zip(talk, ad)]
    end, total = cut + b - a, len(talk[IDS]) + b - a
    out[INSIDE][cut:end] = 1
    out[PAUSE][cut] = rng.integers(2, 6)
    if end < total:
        out[PAUSE][end] = rng.integers(2, 6)
    seam = slice(cut, min(end + 1, total))
    for k in (START, END):
        out[k][seam] = np.where(out[PAUSE][seam] > 0, 0, -1)
    if cut > 0:
        out[START][cut] = 1
    if end < total:
        out[END][end] = 1
    middle = (cut, end, int(rng.integers(cut, end)))[rng.integers(3)]
    at = max(0, min(int(middle - rng.integers(20, WINDOW - 20)), total - 60))
    return [x[at : at + WINDOW].copy() for x in out]


def disturbed(x, rng):
    """Renames what an ad repeats, hides pauses and marks, and garbles words like a recogniser."""
    ids = x[IDS]
    inside = np.flatnonzero(x[INSIDE] == 1)
    if len(inside) and rng.random() < 0.5:
        found, count = np.unique(ids[inside[0] : inside[-1] + 1], return_counts=True)
        for token in found[(count >= 2) & (found > RARE)]:
            if rng.random() < 0.6:
                ids[ids == token] = rng.integers(RARE, 30000)
    if rng.random() < 0.25:
        x[PAUSE][:] = 0
    if rng.random() < 0.25:
        x[MARK][:] = 1
    garbled = rng.random(len(ids)) < rng.choice([0.02, 0.06, 0.12])
    n = int(garbled.sum())
    ids[garbled] = np.where(rng.random(n) < 0.5, MASK, rng.integers(1996, 30000, n))
    return x


class Sampler:
    def __init__(self, stretches, seed):
        self.rng = np.random.default_rng(seed)
        self.pools = {"publisher": {}, "seams": {}}
        for e in stretches:
            inside = (e["inside"][e["owner"]] == 1).astype(np.int8)
            turns = np.flatnonzero(np.diff(np.r_[0, inside, 0]))
            runs = [(a, b) for a, b in zip(turns[::2], turns[1::2]) if b - a > 15]
            if runs:
                pool = self.pools["seams" if e["kind"] == "inserted" else "publisher"]
                pool.setdefault(e["show"], []).append((e, runs))
        self.weights = {}
        for name, pool in self.pools.items():
            w = np.array([sum(len(r) for _, r in pool[s]) ** 0.5 for s in sorted(pool)])
            self.weights[name] = w / w.sum()
            print(name, len(pool), "shows", int((w**2).sum()), "ads", flush=True)
        self.long = [e for e in stretches if len(e["ids"]) > 200]
        w = np.array([len(e["ids"]) ** 0.5 for e in self.long])
        self.long_weights = w / w.sum()

    def ad(self):
        name = "publisher" if self.rng.random() < 0.5 else "seams"
        shows = sorted(self.pools[name])
        found = self.pools[name][shows[self.rng.choice(len(shows), p=self.weights[name])]]
        e, runs = found[self.rng.integers(len(found))]
        return e, runs[self.rng.integers(len(runs))]

    def anywhere(self):
        return self.long[self.rng.choice(len(self.long), p=self.long_weights)]

    def example(self):
        rng, x = self.rng, None
        if rng.random() < 0.3:
            x = transplanted(*self.ad(), self.anywhere(), rng)
        if x is None:
            if rng.random() < 0.5:
                e, (a, b) = self.ad()
                middle = (a, b, rng.integers(a, b))[rng.integers(3)]
                at = int(middle - rng.integers(20, WINDOW - 20))
            else:
                e = self.anywhere()
                at = int(rng.integers(0, max(1, len(e["ids"]) - WINDOW + 1)))
            x = [a.copy() for a in window(e, max(0, min(at, len(e["ids"]) - 60)), WINDOW)]
        return disturbed(x, rng)

    def batch(self, size):
        rows = [self.example() for _ in range(size)]

        def padded(k, value):
            return torch.from_numpy(np.stack([
                np.r_[r[k], np.full(WINDOW - len(r[k]), value)].astype(np.int64) for r in rows
            ]))

        mask = torch.from_numpy(np.stack([np.arange(WINDOW) < len(r[IDS]) for r in rows]))
        labels = [padded(k, -1) for k in (INSIDE, START, END)]
        return padded(IDS, 0), padded(PAUSE, 0), padded(MARK, 0), mask, labels


def loss(scores, labels):
    total = 0
    for k, label in enumerate(labels):
        known = label >= 0
        if known.any():
            # an edge is one word in hundreds
            weight = None if k == model.AD else torch.tensor(30.0)
            part = F.binary_cross_entropy_with_logits(
                scores[..., k][known], label[known].float(), pos_weight=weight
            )
            total = total + (part if k == model.AD else part / 2)
    return total


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("work", type=Path)
    p.add_argument("out", type=Path)
    start = p.add_mutually_exclusive_group(required=True)
    start.add_argument("--base", type=Path, help="folder of the untrained BERT-mini")
    start.add_argument("--init", type=Path, help="an earlier checkpoint to go on from")
    p.add_argument("--steps", type=int, default=1800)
    p.add_argument("--batch", type=int, default=16)
    p.add_argument("--rate", type=float, default=1.5e-4)
    p.add_argument("--threads", type=int, default=2)
    p.add_argument("--seed", type=int, default=0)
    a = p.parse_args()
    torch.set_num_threads(a.threads)
    torch.manual_seed(a.seed)
    with open(a.work / "set.pkl", "rb") as f:
        sampler = Sampler([e for e in pickle.load(f) if not e["held_out"]], a.seed)
    if a.init:
        saved = torch.load(a.init, weights_only=True)
        m = model.Tagger(**saved["cfg"])
        m.load_state_dict(saved["sd"])
    else:
        m = model.pretrained(a.base)
    m.train()
    groups = [
        {"params": [x for x in m.parameters() if x.ndim > 1], "weight_decay": 0.01},
        {"params": [x for x in m.parameters() if x.ndim <= 1], "weight_decay": 0},
    ]
    optimiser = torch.optim.AdamW(groups, lr=a.rate)
    schedule = torch.optim.lr_scheduler.LambdaLR(
        optimiser, lambda s: min(1, (s + 1) / 100) * max(0.02, 1 - s / a.steps)
    )
    begun, mean = time.time(), None
    for step in range(a.steps):
        ids, pause, mark, mask, labels = sampler.batch(a.batch)
        with torch.autocast("cpu", torch.bfloat16):
            scores = m(ids, pause, mark, mask)
        value = loss(scores.float(), labels)
        optimiser.zero_grad()
        value.backward()
        torch.nn.utils.clip_grad_norm_(m.parameters(), 1.0)
        optimiser.step()
        schedule.step()
        mean = value.item() if mean is None else 0.97 * mean + 0.03 * value.item()
        last = step == a.steps - 1
        if step % 50 == 0 or last:
            print(step, round(mean, 4), round(time.time() - begun), "s", flush=True)
        if step % 250 == 249 or last:
            torch.save({"cfg": m.cfg, "sd": m.state_dict()}, a.out)


if __name__ == "__main__":
    main()
