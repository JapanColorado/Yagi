"""Scores what each method found (DATA/out/<tag>/<id>.json) against the labels (DATA/truth/<id>.json).

It simulates the player: a segment that passes the sensitivity threshold is skipped from 3 s after
its start (the default "Wait before skipping", AdSkipPrefs.DEFAULT_DELAY_SECS) to 3 s before its end
(PlaybackServiceAdSkipper.END_MARGIN_MS), and only when that leaves at least 3 s to jump. Then, per method and threshold:
  breaks   ad breaks (ads less than 5 s apart joined) of which at least 70 % of the skippable part
           was skipped, out of all breaks
  ad%      share of ad time skipped (of the skippable part: each break minus its 3 s margins)
  lost     seconds of show content skipped (neither ad, self-promotion nor neutral)
  bad      skips that cost more than 5 s of content
Usage: python score.py [--tag base] [--methods a,b] [--by-show] [--thresholds 0.45,0.6,0.75] [--detail]
"""
import argparse
import collections
import json
import os

DATA = os.environ.get("ADBENCH_DATA", os.path.expanduser("~/.cache/yagi-adbench"))
BUF = 3.0
MIN_SKIP = 3.0


def merge(spans, gap=0.0):
    out = []
    for s, e in sorted(spans):
        if out and s <= out[-1][1] + gap:
            out[-1][1] = max(out[-1][1], e)
        else:
            out.append([s, e])
    return out


def overlap(spans, s, e):
    return sum(max(0.0, min(e, b) - max(s, a)) for a, b in spans)


def skips(segments, threshold, self_promo=False):
    out = []
    for seg in segments:
        src = seg["source"]
        if src == "SELF_PROMO" and not self_promo:
            continue
        if src not in ("CHAPTER", "MANUAL") and seg["conf"] < threshold:
            continue
        s, e = seg["start"] + BUF, seg["end"] - BUF
        if e - s >= MIN_SKIP:
            out.append([s, e])
    return merge(out)


SELF_PROMO = False


def load_truth(eid):
    path = os.path.join(DATA, "truth", eid + ".json")
    if not os.path.exists(path):
        return None
    t = json.load(open(path))
    wanted = ("ad", "self_promo") if SELF_PROMO else ("ad",)
    ads = merge([[a["start"], a["end"]] for a in t if a["kind"] in wanted])
    other = merge([[a["start"], a["end"]] for a in t if a["kind"] not in wanted])
    return ads, other


def score_episode(segments, truth, threshold):
    ads, other = truth
    breaks = merge(ads, gap=5)
    sk = skips(segments, threshold, SELF_PROMO)
    hit = 0
    ad_total = ad_skipped = 0.0
    missed = []
    for s, e in breaks:
        a, b = s + BUF, e - BUF
        if b - a < 1:
            a, b = s, e
        total = b - a
        got = overlap(sk, a, b)
        ad_total += total
        ad_skipped += min(got, total)
        if got >= 0.7 * total:
            hit += 1
        else:
            missed.append((round(s), round(e), round(got)))
    lost = 0.0
    bad = []
    covered = merge(ads + other)
    for s, e in sk:
        content = (e - s) - overlap(covered, s, e)
        lost += content
        if content > 5:
            bad.append((round(s), round(e), round(content)))
    return {"breaks": len(breaks), "hit": hit, "ad_total": ad_total, "ad_skipped": ad_skipped,
            "lost": lost, "bad": len(bad), "missed": missed, "bad_list": bad}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag", default="base")
    ap.add_argument("--methods", default="")
    ap.add_argument("--thresholds", default="0.45,0.6,0.75")
    ap.add_argument("--by-show", action="store_true")
    ap.add_argument("--detail", action="store_true")
    ap.add_argument("--only", default="")
    ap.add_argument("--self-promo", action="store_true", help="also skip (and expect skips of) self promotion")
    args = ap.parse_args()
    global SELF_PROMO
    SELF_PROMO = args.self_promo
    thresholds = [float(t) for t in args.thresholds.split(",")]
    only = set(filter(None, args.only.split(",")))
    manifest = json.load(open(os.path.join(DATA, "manifest.json")))
    outdir = os.path.join(DATA, "out", args.tag)
    # method -> threshold -> show -> totals
    agg = collections.defaultdict(lambda: collections.defaultdict(lambda: collections.defaultdict(collections.Counter)))
    hours = collections.Counter()
    for ep in manifest:
        if only and ep["id"] not in only and ep["show"] not in only:
            continue
        truth = load_truth(ep["id"])
        path = os.path.join(outdir, ep["id"] + ".json")
        if truth is None or not os.path.exists(path):
            continue
        hours[ep["show"]] += ep["duration"] / 3600
        out = json.load(open(path))["methods"]
        methods = [m for m in out if not args.methods or m in args.methods.split(",")]
        for m in methods:
            for t in thresholds:
                r = score_episode(out[m], truth, t)
                c = agg[m][t][ep["show"]]
                for k in ("breaks", "hit", "ad_total", "ad_skipped", "lost", "bad"):
                    c[k] += r[k]
                c["episodes"] += 1
                if args.detail and t == thresholds[len(thresholds) // 2] and (r["missed"] or r["bad_list"]):
                    print(f"  {m:24s} {ep['id']:18s} missed={r['missed']} bad={r['bad_list']}")
    for m in agg:
        print(f"\n== {m}")
        for t in thresholds:
            shows = agg[m][t]
            tot = collections.Counter()
            for c in shows.values():
                tot.update(c)
            line = fmt(tot)
            print(f"  {t:.2f}  ALL ({sum(hours.values()):.0f} h) {line}")
            if args.by_show:
                for show in sorted(shows):
                    print(f"        {show:16s} {fmt(shows[show])}")


def fmt(c):
    pct = 100 * c["ad_skipped"] / c["ad_total"] if c["ad_total"] else 100
    return (f"breaks {c['hit']}/{c['breaks']}  ad {pct:5.1f}%  lost {c['lost'] / 60:5.1f} min"
            f"  bad {c['bad']}")


if __name__ == "__main__":
    main()
