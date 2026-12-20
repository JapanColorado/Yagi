"""Turns Opus's labels (DATA/truth/<id>.opus.json) into truth files (DATA/truth/<id>.json) with times
taken from the transcript lines, and applies the hand corrections in corrections.json.

  python truth.py            build every truth file
  python truth.py show ID    print the labels with the transcript lines around each
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from label import DATA, TRUTH, lines_of, fmt

HERE = os.path.dirname(os.path.abspath(__file__))


def build(ep):
    path = os.path.join(TRUTH, ep["id"] + ".opus.json")
    if not os.path.exists(path):
        return None
    lines = lines_of(ep["audio"][:-4] + ".vosk.vtt")
    out = []
    for ad in json.load(open(path))["ads"]:
        a, b = ad["start_line"], ad["end_line"]
        if not (0 <= a <= b < len(lines)):
            print("bad lines", ep["id"], ad, file=sys.stderr)
            continue
        s, e = lines[a][0], lines[b][1]
        # Opus may place an edge inside a long line; trust that only within the line.
        if lines[a][0] <= ad["start_s"] <= lines[a][1]:
            s = ad["start_s"]
        if lines[b][0] <= ad["end_s"] <= lines[b][1]:
            e = ad["end_s"]
        out.append({"start": round(s, 2), "end": round(e, 2), "kind": ad["kind"],
                    "certainty": ad["certainty"], "advertiser": ad["advertiser"], "note": ad["note"]})
    return out


def corrections():
    path = os.path.join(HERE, "corrections.json")
    return json.load(open(path)) if os.path.exists(path) else {}


def apply(eid, labels, fixes):
    """fixes[eid] is a list of {"op": "add"|"drop"|"set", ...}: add a label, drop the label that
    contains "at", or change fields of the label that contains "at"."""
    for fix in fixes.get(eid, []):
        if fix["op"] == "add":
            labels.append({k: fix[k] for k in ("start", "end", "kind")} | {"note": fix.get("note", "hand")})
        else:
            hit = [l for l in labels if l["start"] - 1 <= fix["at"] <= l["end"] + 1]
            if not hit:
                print("correction matched nothing", eid, fix, file=sys.stderr)
            for l in hit:
                if fix["op"] == "drop":
                    labels.remove(l)
                else:
                    l.update({k: v for k, v in fix.items() if k not in ("op", "at")})
    labels.sort(key=lambda l: l["start"])
    return labels


def main():
    manifest = json.load(open(os.path.join(DATA, "manifest.json")))
    fixes = corrections()
    if len(sys.argv) > 2 and sys.argv[1] == "show":
        ids = set(sys.argv[2:])
        for ep in manifest:
            if ep["id"] not in ids and ep["show"] not in ids:
                continue
            labels = apply(ep["id"], build(ep) or [], fixes)
            lines = lines_of(ep["audio"][:-4] + ".vosk.vtt")
            print(f"#### {ep['id']} {ep['title']} ({fmt(ep['duration'])})")
            for l in labels:
                print(f"  [{l['kind']}/{l.get('certainty', '-')}] {fmt(l['start'])}-{fmt(l['end'])} "
                      f"({l['end'] - l['start']:.0f}s) {l.get('advertiser', '')}: {l.get('note', '')}")
        return
    n = 0
    for ep in manifest:
        labels = build(ep)
        if labels is None:
            continue
        labels = apply(ep["id"], labels, fixes)
        json.dump(labels, open(os.path.join(TRUTH, ep["id"] + ".json"), "w"), indent=1)
        n += 1
    print("truth files:", n)


if __name__ == "__main__":
    main()
