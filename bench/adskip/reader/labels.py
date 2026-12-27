"""labels.py WORK --vocab vocab.txt [--doubt MODEL.pt]: WORK/*.jsonl of harvest.py -> WORK/set.pkl, tokens and labels.

Every word gets 1 (ad), 0 (show) or -1 (unknown, not trained on). Publishers' marks and seams are
often a little off or plain wrong, so a label counts only when something in its words or in the show
notes speaks for an ad, and words that sound like an ad outside all labels count as unknown.

Some pieces between seams are the show, or an ad with minutes of show behind it. With --doubt, a model
that was not trained on these shows takes the label off long stretches that it reads as show.
"""

import argparse
import collections
import json
import pickle
import re
from pathlib import Path

import numpy as np
import torch

import model
import notes
import pieces
import spoken
import tune

NO_END = 240  # seconds after a mark without an end that may still be the ad
DOUBT = 60  # seconds of show inside a piece that take its label off
FALSE_LENGTH = 420  # an uncertain piece longer than any ad break is the show

SALES = re.compile(
    r"\b(?:dot (?:com|io|ai|co|org|net|gg|app|shop) (?:forward )?slash|"
    r"(?:promo|offer|discount|coupon) code|use (?:the |my |our )?code|with code|"
    r"code \w+ (?:at|for|to get)|(?:brought|presented|sponsored|supported|powered) (?:to you )?by|"
    r"(?:to|by|is|our|todays|today ' s|presenting|this) sponsors?|"
    r"sponsors? of (?:this|today|the)|percent off|dollars off|free trial|risk free|"
    r"terms (?:and conditions )?apply|gambling problem|free shipping|money back|member f d i c|"
    r"first (?:month|order|purchase|box|season)(?: is)? free|get started (?:at|today)|"
    r"sign up (?:today|now|at)|(?:head|go|visit|over) (?:on )?(?:over )?(?:to |at )?"
    r"(?:\w+ ){1,4}dot (?:com|io|ai|co|org|net|gg|app)|learn more (?:at|about))\b"
)
GENERIC = set(
    "sponsor sponsors sponsored sponsorship ad ads read break message promo segment midroll "
    "preroll commercial commercials advertisement advertisements shoutout shoutouts quick word "
    "from our partner thanks".split()
)


class Labeller:
    def __init__(self, vocab):
        self.pieces = model.Pieces(vocab)
        self.notes = notes.NoteReader(self.pieces)
        self.count = collections.Counter()

    def features(self, words, show, show_notes):
        """What the network sees of a transcript; words are [(word, start, end)]."""
        sentence_ends = {round(w[2], 3) for w in words if w[0][-1:] in ".?!"}
        words = spoken.expand(words)
        tokens = [self.pieces.word(w[0]) for w in words]
        marks, clusters = self.notes.marks([w[0] for w in words], show_notes, show)
        return {
            "words": words,
            "sentence_ends": sentence_ends,
            "clusters": clusters,
            "ids": np.array([i for t in tokens for i in t], np.int32),
            "owner": np.repeat(np.arange(len(words)), [len(t) for t in tokens]).astype(np.int32),
            "pause": model.pause_classes(words),
            "mark": np.array(marks, np.int8),
            "start": np.array([w[1] for w in words], np.float32),
            "end": np.array([w[2] for w in words], np.float32),
        }

    def stretch(self, episode, words, ads, unsure):
        """One transcribed part of an episode with its labels; all times are relative to it."""
        e = self.features(words, episode["show"], episode["notes"])
        n = len(e["words"])
        inside, edge = np.zeros(n, np.int8), np.zeros(n, np.int8)
        starts, reads = e["start"].astype(np.float64), []
        for start, end, title in ads:
            if end is None:
                unknown = (starts >= start - 3) & (starts < start + NO_END)
                inside[unknown] = edge[unknown] = -1
                continue
            a = nearest_break(e, start) if start > 0 else 0
            b = nearest_break(e, end) if end < e["words"][-1][2] else n
            inside[a:b] = np.where(inside[a:b] < 0, -1, 1)
            reads.append((a, max(a + 1, min(b, n)), title))
            for at, kind in ((a, 1), (b, 2)):
                if 0 < at < n:
                    around = slice(max(0, at - 6), min(n, at + 7))
                    edge[around] = np.where(edge[around] > 0, edge[around], -1)
                    edge[at] = kind
                    inside[max(0, at - 2) : at + 2] = -1
        self.clean(e, inside, edge, reads, episode["kind"] == "inserted")
        self.doubtful(e, inside, edge, unsure)
        for name in ("words", "sentence_ends", "clusters"):
            del e[name]
        e.update(
            id=episode["id"], show=episode["show"], held_out=episode["held_out"],
            kind=episode["kind"], inside=inside, edge=edge,
        )
        return e

    def clean(self, e, inside, edge, reads, seams):
        """Drops labels that nothing speaks for, and unlabelled words that sound like an ad."""
        words, n = e["words"], len(e["words"])
        start = np.array([w[1] for w in words])
        end = np.array([w[2] for w in words])
        signs = [*sales_talk(words), *((c.start, c.end) for c in e["clusters"])]
        trusted = np.zeros(n, bool)

        def unknown(from_time, to_time):
            part = slice(*np.searchsorted(start, [from_time, to_time]))
            doubt = ~trusted[part]
            inside[part][doubt] = edge[part][doubt] = -1

        for a, b, title in reads:
            # a seam in the middle of a file is evidence enough
            if (seams and a > 0) or any(x < b + 6 and y > a - 6 for x, y in signs) or (
                says(words[max(0, a - 10) : b], brands(title, self.pieces.ids))
            ):
                trusted[max(0, a - 3) : b + 3] = True
                self.count["labels kept"] += 1
            else:
                unknown(start[a] - NO_END, start[min(b, n - 1)] + NO_END)
                self.count["labels dropped"] += 1
        for a, b in signs:
            if not trusted[a:b].any():
                unknown(start[a] - 45, end[b - 1] + 25)
        for c in e["clusters"]:
            long_enough = end[c.end - 1] - start[c.start] >= 10
            if c.score >= 8 and c.exact and long_enough and not trusted[c.start : c.end].any():
                inside[c.start : c.end] = 1
                self.count["labels from notes"] += 1

    def doubtful(self, e, inside, edge, unsure):
        """Pieces between seams that the detector was unsure about: known only when too long."""
        start = e["start"]
        for a, b, _ in unsure:
            part = slice(*np.searchsorted(start, [a, b - 0.2]))
            show = b - a > FALSE_LENGTH
            if show:
                kept = inside[part] == 1
                inside[part] = np.where(kept, 1, np.where(inside[part] < 0, inside[part], 0))
            else:
                around = slice(max(0, part.start - 3), part.stop + 3)
                inside[around] = edge[around] = -1
            self.count["long pieces" if show else "doubtful pieces"] += 1

    def doubt(self, e, scores, ads):
        for start, end, _ in ads:
            if end is None:
                continue
            for _, _, a, b in pieces.show_stretches(scores, e, start, end, DOUBT):
                e["inside"][a:b] = -1
                edge = slice(max(0, a - 6), b + 7)
                e["edge"][edge] = -1
                self.count["stretches doubted"] += 1


def nearest_break(e, time):
    """The word that starts nearest to a time, preferring one after a pause or a sentence."""
    words = e["words"]
    first = int(np.searchsorted([w[1] for w in words], time))
    best, best_score = min(first, len(words)), None
    for i in range(max(1, first - 14), min(len(words), first + 15)):
        away = abs(words[i][1] - time)
        if away <= 2.5:
            pause = words[i][1] - words[i - 1][2]
            sentence = round(words[i - 1][2], 3) in e["sentence_ends"]
            score = min(pause, 1.5) * 1.6 + sentence - away * 0.8
            if best_score is None or score > best_score:
                best, best_score = i, score
    return best


def sales_talk(words):
    text, owner = "", []
    for i, w in enumerate(words):
        piece = " ".join(re.findall(r"[a-z0-9]+|[^\sa-z0-9]", w[0].lower())) + " "
        text += piece
        owner += [i] * len(piece)
    return [(owner[m.start()], owner[m.end() - 1] + 1) for m in SALES.finditer(text)]


def brands(title, rank):
    """Names in a chapter title such as "Sponsor: Acme Cloud"."""
    words = [
        w for w in re.split(r"[^A-Za-z0-9.&'-]+", title)
        if w and notes.squash(w) not in GENERIC
    ]
    out = set()
    for i, w in enumerate(words):
        if w[0].isupper() or w[0].isdigit():
            for size in (1, 2):
                name = notes.name_of(" ".join(words[i : i + size]))
                everyday = size == 1 and rank.get(name, 99999) < 4000
                if len(name) >= 4 and not everyday:
                    out.add(name)
    return out


def says(words, names):
    if not names:
        return False
    words = [notes.squash(w[0]) for w in words]
    for i in range(len(words)):
        for size in range(1, notes.JOIN + 1):
            heard = "".join(words[i : i + size])
            if len(heard) >= 4 and any(notes.sounds_like(n, heard) for n in names):
                return True
    return False


def parts_of(episode, words):
    """(words, ads, doubtful pieces) of every transcribed part, times relative to its start."""
    whole = [[0, words[-1][2] + 1]] if words else []
    for start, end in episode["parts"] or whole:
        part = [(w, a - start, b - start) for w, a, b in words if start <= a < end]
        if len(part) <= 20:
            continue
        ads = [
            (max(0, a - start), min(end - start, b - start) if b else None, title)
            for a, b, title in episode["ads"]
            if a < end and (b or a + 1) > start
        ]
        unsure = [
            (a - start, b - start, sure)
            for a, b, sure in episode.get("pieces", [])
            if sure < 0.9 and a < end and b > start
        ]
        yield part, ads, unsure


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("work", type=Path)
    p.add_argument("--vocab", type=Path, required=True)
    p.add_argument("--doubt", type=Path)
    args = p.parse_args()
    labeller, out = Labeller(args.vocab), []
    doubter = model.load(args.doubt) if args.doubt else None
    torch.set_num_threads(1)
    for file in sorted(args.work.glob("*.jsonl")):
        for line in open(file):
            episode = json.loads(line)
            words = json.loads((args.work / "words" / f"{episode['id']}.json").read_text())
            for k, (part, ads, unsure) in enumerate(parts_of(episode, words)):
                e = labeller.stretch(episode, part, ads, unsure)
                e["id"] += f".{k}"
                if doubter and episode["kind"] == "inserted" and not episode["held_out"]:
                    labeller.doubt(e, tune.scores(doubter, e), ads)
                out.append(e)
    with open(args.work / "set.pkl", "wb") as f:
        pickle.dump(out, f)
    print(dict(labeller.count))
    for kind in sorted({e["kind"] for e in out}):
        some = [e for e in out if e["kind"] == kind]
        print(
            kind, len(some), "stretches", len({e["show"] for e in some}), "shows",
            sum(len(e["start"]) for e in some), "words",
            sum(int((e["inside"] == 1).sum()) for e in some), "in ads",
            sum(e["held_out"] for e in some), "held out",
        )
