"""Turns the three scores per word into whole reads, as AdReader.java does in the app."""

import dataclasses

import numpy as np

from model import AD, END, START


@dataclasses.dataclass
class Settings:
    """AdReader.Config in the app has the same fields."""

    bias: float = -4.0
    scale: float = 0.05
    turn: float = 5.0
    sponsor: float = 4.0
    clip: float = 4.0
    min_seconds: float = 15.0
    max_seconds: float = 420.0


def decode(scores, starts, ends, marks, s):
    """[(start, end, mean probability)]: the best path through the states "show" and "ad"."""
    n = len(starts)
    if n == 0:
        return []
    ad = np.clip(scores[:, AD] + s.bias + s.sponsor * (marks >= 2), -s.clip, s.clip) * s.scale
    enter = s.turn - np.clip(scores[:, START] + 4, 0, 8)
    leave = s.turn - np.clip(scores[:, END] + 4, 0, 8)
    show, inside = 0.0, ad[0] - s.turn / 2
    left, entered = np.zeros(n, bool), np.zeros(n, bool)
    for i in range(1, n):
        out, into = inside - leave[i], show - enter[i]
        left[i], entered[i] = out > show, into > inside
        show, inside = max(show, out), max(inside, into) + ad[i]
    runs, state, end = [], inside - s.turn / 2 > show, n
    for i in range(n - 1, 0, -1):
        if state and entered[i]:
            runs.append((i, end))
            state = False
        elif not state and left[i]:
            state, end = True, i
    if state:
        runs.append((0, end))
    reads = []
    for a, b in reversed(runs):
        start, stop = float(starts[a]), float(ends[b - 1])
        if s.min_seconds <= stop - start <= s.max_seconds:
            reads.append((start, stop, float((1 / (1 + np.exp(-scores[a:b, AD]))).mean())))
    return reads
