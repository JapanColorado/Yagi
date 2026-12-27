"""Collects training episodes into WORK/episodes.jsonl and WORK/words/. Audio is deleted at once.

    harvest.py inserted SHOWS.json WORK --model DIR   seams the encoder left in MP3s
    harvest.py marked   SHOWS.json WORK --model DIR   ads that publishers mark in chapters or notes
    harvest.py text     SHOWS.json WORK               the same for episodes with a published transcript

SHOWS.json is [{"name", "feed"}]; keep every show the detector is tested on out of it. A quarter of
the shows, picked by a hash of the name, is marked held out. Run several at once with --part 0/3; they
share the shows out by feed host, so that no host serves two files at the same time.
"""

import argparse
import hashlib
import json
import random
import re
import subprocess
import time
import urllib.parse
from pathlib import Path

import feeds

HERE = Path(__file__).resolve().parent
SURE = 0.9  # the detector's confidence from which a piece counts as an ad for training
LONG = 300  # of longer pieces only the start is transcribed


def digest(text):
    return hashlib.md5(text.encode()).hexdigest()


def held_out(name):
    return int(digest("w" + name), 16) % 4 == 0


def host(url):
    return ".".join(urllib.parse.urlparse(url).netloc.split(".")[-2:])


class Seams:
    """The app's SpliceAdDetector, kept running."""

    def __init__(self, classes):
        self.process = subprocess.Popen(
            ["java", "-Xmx300m", "-cp", str(classes), "Seams"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
        )

    def find(self, path):
        self.process.stdin.write(f"{path}\n")
        self.process.stdin.flush()
        return json.loads(self.process.stdout.readline())


def merged(parts, gap):
    out = []
    for start, end in sorted(parts):
        if out and start <= out[-1][1] + gap:
            out[-1][1] = max(out[-1][1], end)
        else:
            out.append([start, end])
    return out


def with_show(parts, avoid, duration, length, rnd):
    """Adds one stretch of the show, away from everything that may be an ad."""
    for _ in range(40):
        start = rnd.uniform(60, max(61, duration - length - 60))
        end = start + length
        if end < duration and all(end < a or start > b for a, b in [*parts, *avoid]):
            return sorted([*parts, [start, end]])
    return parts


class Harvest:
    def __init__(self, args):
        self.args = args
        self.words = args.work / "words"
        self.words.mkdir(parents=True, exist_ok=True)
        name = f"{args.kind}.{args.part.replace('/', '-')}"
        self.audio = args.work / f"{name}.mp3"
        self.out = open(args.work / f"{name}.jsonl", "a")
        self.done_file = args.work / f"{name}.done"
        self.done = set(self.done_file.read_text().split()) if self.done_file.exists() else set()
        if args.kind != "text":
            import listen

            self.listen, self.recogniser = listen, listen.recogniser(args.model)
        if args.kind == "inserted":
            self.seams = Seams(args.classes)

    def shows(self):
        part, parts = map(int, self.args.part.split("/"))
        shows = [
            s for s in json.loads(self.args.shows.read_text())
            if int(digest(host(s["feed"])), 16) % parts == part
            and digest(s["name"]) not in self.done
        ]
        random.shuffle(shows)
        return shows

    def run(self):
        for show in self.shows():
            wanted = 1 if held_out(show["name"]) else self.args.episodes
            try:
                language, episodes = feeds.read_feed(feeds.fetch(show["feed"], 3_000_000))
            except Exception as e:
                print(show["name"], "feed", repr(e)[:80], flush=True)
                continue
            found = 0
            if language.startswith("en"):
                episodes = [e for e in episodes if not e["duration"] or 400 < e["duration"] < 7000]
                random.shuffle(episodes)
                for e in episodes[: 2 if self.args.kind == "inserted" else 40]:
                    try:
                        found += self.take(show, e)
                    except Exception as error:
                        print("  ", repr(error)[:80], flush=True)
                    finally:
                        self.audio.unlink(missing_ok=True)
                    if found >= wanted or (self.args.kind == "inserted" and not found):
                        break
            with open(self.done_file, "a") as f:
                f.write(digest(show["name"]) + "\n")
            print(show["name"], found, flush=True)

    def take(self, show, e):
        return {"inserted": self.inserted, "marked": self.marked, "text": self.text}[
            self.args.kind
        ](show, e)

    def save(self, show, e, words, **more):
        key = f"{self.args.kind}-{digest(show['name'])[:8]}-{digest(e['guid'])[:6]}"
        (self.words / f"{key}.json").write_text(json.dumps(words))
        self.out.write(json.dumps({
            "id": key, "show": show["name"], "held_out": held_out(show["name"]),
            "kind": self.args.kind, "notes": feeds.plain(e["notes"])[:8000], **more,
        }) + "\n")
        self.out.flush()
        return True

    def heard(self, parts):
        path = str(self.audio)
        return [w for a, b in parts for w in self.listen.words(self.recogniser, path, a, b)]

    def inserted(self, show, e):
        feeds.download(e["url"], self.audio, 130e6)
        found = self.seams.find(self.audio)
        pieces = found.get("pieces", [])
        if not found["mp3"] or not any(p[1] - p[0] >= 8 and p[2] >= 0.6 for p in pieces):
            return False
        rnd, duration = random.Random(e["guid"]), found["duration"]
        sure = [p for p in pieces if p[2] >= SURE and p[1] - p[0] >= 8]
        rest = [p for p in pieces if 0.6 <= p[2] < SURE and p[1] - p[0] >= 8]
        parts = [[0, min(duration, 70)]]
        for a, b, _ in rnd.sample(sure, min(2, len(sure))) + rest[:3]:
            stop = b + 40 if b - a <= LONG else a + 240
            parts.append([max(0, a - 40), min(duration, stop)])
        near = [[a - 20, b + 20] for a, b, _ in pieces]
        parts = with_show(merged(parts, 15), near, duration, 110, rnd)
        ads = [[a, b, ""] for a, b, c in pieces if c >= SURE]
        return self.save(show, e, self.heard(parts), parts=parts, ads=ads, pieces=pieces)

    def chapters(self, e):
        options = [lambda: feeds.time_list(e["notes"])]
        if e["chapters"]:
            options.append(lambda: feeds.chapter_file(feeds.fetch(e["chapters"], 500_000)))
        if self.args.kind == "marked":
            options.append(lambda: feeds.id3_chapters(feeds.fetch(e["url"], 600_000)))
        for option in options:
            ads = feeds.marked_ads(option())
            if feeds.usable(ads):
                return ads
        return []

    def marked(self, show, e):
        ads = self.chapters(e)
        if not ads:
            return False
        feeds.download(e["url"], self.audio, 160e6)
        duration = float(subprocess.run(
            ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0",
             str(self.audio)], capture_output=True, text=True, check=True,
        ).stdout.split(",")[0])
        if e["duration"] and abs(duration - e["duration"]) > 20:
            return False  # spots inserted into this download have moved the marks
        rnd = random.Random(e["guid"])
        sure = [a for a in feeds.usable(ads) if a[1] <= duration + 1]
        parts = merged(
            [[max(0, a[0] - 90), min(duration, a[1] + 90)] for a in rnd.sample(sure, min(4, len(sure)))],
            10,
        )
        near = [[a[0] - 90, (a[1] or a[0] + 240) + 90] for a in ads]
        parts = with_show(parts, near, duration, 150, rnd)
        return self.save(show, e, self.heard(parts), parts=parts, ads=ads)

    def text(self, show, e):
        kinds = ("json", "vtt", "subrip", "srt")
        ranked = [(kinds.index(k), url) for t, url in e["transcripts"] for k in kinds if k in t]
        ads = self.chapters(e) if ranked else []
        if not ads:
            return False
        rank, url = min(ranked)
        cues = read_cues(kinds[rank], feeds.fetch(url, 3_000_000))
        if len(cues) <= 40:
            return False
        words = [w for cue in cues for w in shared_out(*cue)]
        return self.save(show, e, words, parts=None, ads=ads)


def clock(text):
    t = 0
    for part in text.replace(",", ".").split(":"):
        t = t * 60 + float(part)
    return t


def read_cues(kind, data):
    """[(start, end, text)] of a published transcript, without speaker names."""
    text = data.decode("utf-8-sig", "replace")
    if kind == "json":
        return [
            (float(s["startTime"]), float(s.get("endTime") or s["startTime"]), s.get("body") or "")
            for s in json.loads(text).get("segments", [])
        ]
    stamp = r"((?:\d+:)?\d+:\d+[.,]\d+)"
    cue = re.compile(stamp + r"\s*-->\s*" + stamp + r"[^\n]*\n(.*?)(?:\n\s*\n|\Z)", re.S)
    out = []
    for m in cue.finditer(text.replace("\r\n", "\n").replace("\r", "\n")):
        line = " ".join(feeds.plain(m[3]).split())
        out.append((clock(m[1]), clock(m[2]), re.sub(r"^[A-Z][\w .'-]{1,30}: ", "", line)))
    return out


def shared_out(start, end, text):
    """The words of a cue, its time shared out by letters as AdReader.words does."""
    words, at = text.split(), 0
    letters = sum(len(w) + 1 for w in words)
    for w in words:
        step = (end - start) / letters
        yield w, start + step * at, start + step * (at + len(w))
        at += len(w) + 1


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    p.add_argument("kind", choices=("inserted", "marked", "text"))
    p.add_argument("shows", type=Path)
    p.add_argument("work", type=Path)
    p.add_argument("--model", type=Path, help="folder of the speech model")
    p.add_argument("--classes", type=Path, default=HERE / "build", help="output of build.sh")
    p.add_argument("--part", default="0/1")
    p.add_argument("--episodes", type=int, default=2, help="per show; held-out shows give one")
    Harvest(p.parse_args()).run()
