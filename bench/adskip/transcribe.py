"""Transcribe bench episodes.

  python transcribe.py vosk  [ids...]   -> <id>.vosk.vtt    (what the phone's on-device recognizer produces)
  python transcribe.py whisper [ids...] -> <id>.whisper.vtt (better text, used to label ground truth)

Vosk runs 16 kHz mono PCM from ffmpeg through the small English model in 30 s chunks of the
recognizer, one cue per recognizer result (an utterance), like VoskTranscriber on the phone.
"""
import concurrent.futures as cf
import json
import os
import subprocess
import sys
import time

DATA = os.environ.get("ADBENCH_DATA", os.path.expanduser("~/.cache/yagi-adbench"))
VOSK_MODEL = os.path.join(DATA, "models", "vosk-model-small-en-us-0.15")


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


def vosk_one(ep):
    from vosk import Model, KaldiRecognizer, SetLogLevel
    SetLogLevel(-1)
    out = ep["audio"][:-4] + ".vosk.vtt"
    if os.path.exists(out):
        return out
    model = Model(VOSK_MODEL)
    rec = KaldiRecognizer(model, 16000)
    rec.SetWords(True)
    cues = []

    def take(res):
        r = json.loads(res)
        words = r.get("result") or []
        if words:
            cues.append((words[0]["start"], words[-1]["end"], " ".join(w["word"] for w in words)))

    p = pcm(ep["audio"])
    while True:
        buf = p.stdout.read(8000)
        if not buf:
            break
        if rec.AcceptWaveform(buf):
            take(rec.Result())
    take(rec.FinalResult())
    write_vtt(out, cues)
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


    workers = int(os.environ.get("WORKERS", "6" if engine == "vosk" else "3"))
    fn = vosk_one if engine == "vosk" else whisper_one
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
