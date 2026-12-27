"""Transcribe bench episodes.

  python transcribe.py phone [ids...]   -> <id>.phone.vtt   (what the phone's on-device recogniser produces)
  python transcribe.py whisper [ids...] -> <id>.whisper.vtt (better text, used to label ground truth)

"phone" runs 16 kHz mono PCM from ffmpeg through the model the app downloads (SpeechModel.java names
its files), in the same pieces and with the same cues as OnDeviceTranscriber on the phone.
"""
import concurrent.futures as cf
import hashlib
import json
import os
import re
import subprocess
import sys
import time

import requests

DATA = os.environ.get("ADBENCH_DATA", os.path.expanduser("~/.cache/yagi-adbench"))
SPEECH_MODEL_JAVA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..",
                                 "core/src/main/java/dev/russell/yagi/core/adskip/SpeechModel.java")
RATE = 16000


def ts(t):
    h = int(t // 3600)
    m = int(t % 3600 // 60)
    s = t % 60
    return f"{h:02d}:{m:02d}:{s:06.3f}"


def write_vtt(path, cues):
    with open(path + ".part", "w") as f:
        f.write("WEBVTT\n\n")
        for s, e, text in cues:
            f.write(f"{ts(s)} --> {ts(e)}\n{text}\n\n")
    os.rename(path + ".part", path)


def pcm(audio):
    return subprocess.Popen(["ffmpeg", "-v", "error", "-i", audio, "-ac", "1", "-ar", "16000", "-f", "s16le", "-"],
                            stdout=subprocess.PIPE)


def phone_model():
    """The model's files as SpeechModel pins them, downloaded on first use."""
    java = open(SPEECH_MODEL_JAVA).read()
    name, revision = (re.search(rf'String {k} = "([^"]+)"', java).group(1) for k in ("NAME", "REVISION"))
    names = dict(re.findall(r'String (ENCODER|DECODER|JOINER|TOKENS) = "([^"]+)"', java))
    sums = dict(re.findall(r'new ModelFile\((\w+), [\d_]+,\s*"([0-9a-f]{64})"', java))
    folder = os.path.join(DATA, "models", name)
    os.makedirs(folder, exist_ok=True)
    paths = {}
    for key, file in names.items():
        paths[key.lower()] = path = os.path.join(folder, file)
        if os.path.exists(path):
            continue
        r = requests.get(f"https://huggingface.co/k2-fsa/{name}/resolve/{revision}/{file}", timeout=300)
        r.raise_for_status()
        if hashlib.sha256(r.content).hexdigest() != sums[key]:
            raise ValueError(f"{file} is not the file the app expects")
        with open(path + ".part", "wb") as f:
            f.write(r.content)
        os.rename(path + ".part", path)
    return paths


def pieces(audio):
    """The pieces SpeechPieces makes, as (start in s, samples): at most 28 s, cut in the middle of the
    quietest 0.3 s of the last 6 s."""
    import numpy as np
    size, search, quiet = 28 * RATE, 6 * RATE, 3 * RATE // 10
    p = pcm(audio)
    rest, at, more = np.zeros(0, np.float32), 0, True
    while more or len(rest) > RATE // 10:
        while more and len(rest) <= size:
            raw = p.stdout.read(2 * size)
            more = bool(raw)
            rest = np.concatenate([rest, np.frombuffer(raw, np.int16).astype(np.float32) / 32768])
        cut = min(len(rest), size)
        if len(rest) > size:
            power = np.cumsum(np.concatenate([[0], rest[cut - search:cut].astype(np.float64) ** 2]))
            cut += quiet // 2 - search + int((power[quiet:] - power[:-quiet])[::RATE // 100].argmin()) * (RATE // 100)
        if cut > RATE // 10:
            yield at / RATE, rest[:cut]
        rest = rest[cut:]
        at += cut
    p.wait()


def words_of(start, tokens, times):
    """[text, start, end] in ms, as RecognizedSpeech.Piece makes them."""
    words = []
    for token, t in zip(tokens, times):
        if not token or token.startswith("<"):
            continue
        ms = round(start * 1000 + t * 1000)
        if token[0] in " \u2581" or not words:
            words.append([token[1:] if token[0] in " \u2581" else token, ms, ms + 120])
        else:
            words[-1][0] += token
            words[-1][2] = ms + 120
    return [[w.strip().lower(), s, e] for w, s, e in words if w.strip()]


def cues_of(words):
    """The cues RecognizedSpeech makes: up to a pause of 1.2 s, of 0.3 s from 6 s on, or 12 s."""
    cue = []
    for word in words:
        if cue:
            pause = word[1] - cue[-1][2]
            if (pause >= 1200 or cue[-1][2] - cue[0][1] >= 6000 and pause >= 300
                    or word[2] - cue[0][1] > 12000):
                yield cue[0][1] / 1000, cue[-1][2] / 1000, " ".join(w[0] for w in cue)
                cue = []
        cue.append(word)
    if cue:
        yield cue[0][1] / 1000, cue[-1][2] / 1000, " ".join(w[0] for w in cue)


_recognizer = None


def phone_one(ep):
    global _recognizer
    out = ep["audio"][:-4] + ".phone.vtt"
    if os.path.exists(out):
        return out
    import sherpa_onnx
    if _recognizer is None:
        _recognizer = sherpa_onnx.OfflineRecognizer.from_transducer(num_threads=1, **phone_model())
    words = []
    for start, samples in pieces(ep["audio"]):
        stream = _recognizer.create_stream()
        stream.accept_waveform(RATE, samples)
        _recognizer.decode_stream(stream)
        words += words_of(start, stream.result.tokens, stream.result.timestamps)
    write_vtt(out, cues_of(words))
    return out


_whisper = None


def whisper_one(ep):
    global _whisper
    out = ep["audio"][:-4] + ".whisper.vtt"
    if os.path.exists(out):
        return out
    from faster_whisper import WhisperModel
    if _whisper is None:
        _whisper = WhisperModel(os.environ.get("WHISPER_MODEL", "small.en"), device="cpu", compute_type="int8",
                                cpu_threads=int(os.environ.get("WHISPER_THREADS", "4")))
    import numpy as np
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", ep["audio"], "-ac", "1", "-ar", "16000", "-f", "f32le", "-"],
                         capture_output=True, check=True).stdout
    segs, _ = _whisper.transcribe(np.frombuffer(raw, dtype=np.float32), beam_size=1, vad_filter=True, condition_on_previous_text=False,
                                  language="en")
    write_vtt(out, [(s.start, s.end, s.text.strip()) for s in segs])
    return out


def main():
    engine = sys.argv[1]
    ids = set(sys.argv[2:])
    manifest = json.load(open(os.path.join(DATA, "manifest.json")))
    eps = [e for e in manifest if not ids or e["id"] in ids or e["show"] in ids]
    order = os.environ.get("ORDER", "")
    if order:
        rank = {s: i for i, s in enumerate(order.split(","))}
        eps.sort(key=lambda e: (rank.get(e["id"], rank.get(e["show"], 99)), e["id"]))


    workers = int(os.environ.get("WORKERS", "4" if engine == "phone" else "3"))
    fn = phone_one if engine == "phone" else whisper_one
    if engine == "phone":
        phone_model()  # once, before the workers all want it
    t0 = time.time()
    with cf.ProcessPoolExecutor(workers) as ex:
        futs = {ex.submit(fn, e): e for e in eps}
        for f in cf.as_completed(futs):
            e = futs[f]
            try:
                f.result()
                print(f"{engine} {e['id']} done {time.time() - t0:.0f}s", flush=True)
            except Exception as err:
                print(f"{engine} {e['id']} FAILED {err}", flush=True)


if __name__ == "__main__":
    main()
