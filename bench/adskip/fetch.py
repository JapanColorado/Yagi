"""Pick episodes from each show's feed and download them, with their published transcripts and chapters.

Writes DATA/manifest.json (one entry per episode) and DATA/<show>/<n>.mp3 (+ .transcript.*, .chapters.json).
Usage: python fetch.py [--only show,show]
"""
import argparse
import concurrent.futures as cf
import json
import os
import random
import subprocess
import sys
import xml.etree.ElementTree as ET
from email.utils import parsedate_to_datetime

import requests

DATA = os.environ.get("ADBENCH_DATA", os.path.expanduser("~/.cache/yagi-adbench"))
UA = "Mozilla/5.0 (Linux; Android 16) Yagi/1.0"

# show key -> (feed url, episodes wanted, ad-free check only)
SHOWS = {
    "distractible": ("https://feeds.megaphone.fm/QCD8163454930", 10),
    "moneystuff": ("https://www.omnycontent.com/d/playlist/e73c998e-6e60-432f-8610-ae210140c5b1/ee4336cb-155f-4488-90e0-b1400134e40e/77e6a3a7-290d-4a82-8164-b14001353ef2/podcast.rss", 10),
    "complexsystems": ("https://feeds.transistor.fm/complex-systems-with-patrick-mckenzie-patio11", 10),
    "cwt": ("https://rss.libsyn.com/shows/137081/destinations/850607.xml", 10),
    "clearerthinking": ("https://podcast.clearerthinking.org/rss.xml", 10),
    "acx": ("https://rss.libsyn.com/shows/108018/destinations/586545.xml", 10),
    "pivot": ("https://feeds.megaphone.fm/pivot", 10),
    "hardfork": ("https://feeds.simplecast.com/6HKOhNgS", 10),
    "oddlots": ("https://www.omnycontent.com/d/playlist/e73c998e-6e60-432f-8610-ae210140c5b1/8a94442e-5a74-4fa2-8b8d-ae27003a8d6b/982f5071-765c-403d-969d-ae27003a8d83/podcast.rss", 10),
    "dwarkesh": ("https://apple.dwarkesh-podcast.workers.dev/feed.rss", 10),
    "freakonomics": ("https://feeds.simplecast.com/Y8lFbOT4", 10),
    "planetmoney": ("https://feeds.npr.org/510289/podcast.xml", 10),
    "dwatv": ("https://api.substack.com/feed/podcast/2809465.rss", 5),
    "lesswrong": ("https://rss.buzzsprout.com/2037297.rss", 5),
}

NS = {
    "itunes": "http://www.itunes.com/dtds/podcast-1.0.dtd",
    "podcast": "https://podcastindex.org/namespace/1.0",
}
TRANSCRIPT_RANK = ["application/json", "text/vtt", "application/x-subrip", "application/srt", "text/srt", "text/html", "text/plain"]


def get(url, **kw):
    r = requests.get(url, headers={"User-Agent": UA}, timeout=120, **kw)
    r.raise_for_status()
    return r


def parse_duration(s):
    if not s:
        return 0
    try:
        parts = [float(p) for p in s.strip().split(":")]
    except ValueError:
        return 0
    t = 0
    for p in parts:
        t = t * 60 + p
    return t


def items(show, url):
    root = ET.fromstring(get(url).content)
    channel = root.find("channel")
    out = []
    for it in channel.findall("item"):
        enc = it.find("enclosure")
        if enc is None or not enc.get("url"):
            continue
        mime = enc.get("type", "")
        if mime and not mime.startswith("audio"):
            continue
        pub = it.findtext("pubDate")
        try:
            date = parsedate_to_datetime(pub).date().isoformat()
        except Exception:
            date = ""
        trs = [(t.get("type", ""), t.get("url")) for t in it.findall("podcast:transcript", NS)]
        trs.sort(key=lambda t: TRANSCRIPT_RANK.index(t[0]) if t[0] in TRANSCRIPT_RANK else 99)
        ch = it.find("podcast:chapters", NS)
        out.append({
            "show": show,
            "podcast": channel.findtext("title"),
            "link": channel.findtext("link") or "",
            "title": it.findtext("title"),
            "guid": it.findtext("guid") or enc.get("url"),
            "date": date,
            "url": enc.get("url"),
            "duration_feed": parse_duration(it.findtext("itunes:duration", namespaces=NS)),
            "description": (it.findtext("description") or "")[:4000],
            "transcript": trs[0] if trs else None,
            "chapters_url": ch.get("url") if ch is not None else None,
        })
    return out


def pick(show, eps, n):
    """Newest n/2 plus a seeded random spread over the rest of the last ~3 years."""
    eps = [e for e in eps if e["duration_feed"] == 0 or e["duration_feed"] >= 300]  # no trailers
    newest = eps[: (n + 1) // 2]
    rest = [e for e in eps[len(newest):] if e["date"] >= "2023-06-01"]
    rng = random.Random(show)
    older = rng.sample(rest, min(n - len(newest), len(rest)))
    return newest + older


def download(ep):
    d = os.path.join(DATA, ep["show"])
    os.makedirs(d, exist_ok=True)
    base = os.path.join(d, ep["id"])
    mp3 = base + ".mp3"
    if not os.path.exists(mp3):
        tmp = mp3 + ".part"
        with get(ep["url"], stream=True) as r, open(tmp, "wb") as f:
            for chunk in r.iter_content(1 << 20):
                f.write(chunk)
        os.rename(tmp, mp3)
    out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", mp3],
                         capture_output=True, text=True)
    ep["duration"] = float(out.stdout.strip() or 0)
    ep["audio"] = mp3
    if ep["transcript"]:
        mime, turl = ep["transcript"]
        ext = {"application/json": "json", "text/vtt": "vtt", "application/x-subrip": "srt", "application/srt": "srt",
               "text/srt": "srt", "text/html": "html"}.get(mime, "txt")
        path = base + ".transcript." + ext
        if not os.path.exists(path):
            try:
                open(path, "wb").write(get(turl).content)
            except Exception as e:
                print("transcript failed", ep["id"], e, file=sys.stderr)
                path = None
        ep["transcript_file"] = path
        ep["transcript_mime"] = mime
    if ep["chapters_url"]:
        path = base + ".chapters.json"
        if not os.path.exists(path):
            try:
                open(path, "wb").write(get(ep["chapters_url"]).content)
            except Exception as e:
                print("chapters failed", ep["id"], e, file=sys.stderr)
                path = None
        ep["chapters_file"] = path
    return ep


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", default="")
    args = ap.parse_args()
    only = set(filter(None, args.only.split(",")))
    manifest_path = os.path.join(DATA, "manifest.json")
    manifest = json.load(open(manifest_path)) if os.path.exists(manifest_path) else []
    have = {e["id"] for e in manifest}
    todo = []
    for show, (url, n) in SHOWS.items():
        if only and show not in only:
            continue
        if any(e["show"] == show for e in manifest):
            continue
        try:
            eps = pick(show, items(show, url), n)
        except Exception as e:
            print("feed failed", show, e, file=sys.stderr)
            continue
        for i, ep in enumerate(eps):
            ep["id"] = f"{show}-{i:02d}"
            if ep["id"] not in have:
                todo.append(ep)
        print(show, len(eps), "episodes", file=sys.stderr)
    with cf.ThreadPoolExecutor(6) as ex:
        for ep in ex.map(lambda e: _safe(download, e), todo):
            if ep:
                manifest.append(ep)
                print("ok", ep["id"], round(ep["duration"]), ep["title"][:60], file=sys.stderr)
    manifest.sort(key=lambda e: e["id"])
    json.dump(manifest, open(manifest_path, "w"), indent=1)


def _safe(fn, ep):
    try:
        return fn(ep)
    except Exception as e:
        print("download failed", ep["id"], e, file=sys.stderr)
        return None


if __name__ == "__main__":
    main()
