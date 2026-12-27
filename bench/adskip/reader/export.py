"""export.py CHECKPOINT MODEL.bin: the file ReaderNet.java reads.

Big-endian. Word embeddings have 8 bits a weight and the other matrices 16, with a scale per row;
8 bits everywhere moved the ends of some reads.
"""

import struct
import sys

import numpy as np
import torch

MAGIC, VERSION = 0x59524452, 2


def matrix(a, bits):
    top = 2 ** (bits - 1) - 1
    scale = np.abs(a).max(1) / top
    scale[scale == 0] = 1e-9
    whole = np.clip(np.round(a / scale[:, None]), -top, top)
    return scale.astype(">f4").tobytes() + whole.astype(">i2" if bits == 16 else "i1").tobytes()


def export(saved, path):
    c = saved["cfg"]
    w = {k: v.float().numpy() for k, v in saved["sd"].items()}

    def vector(name):
        return w[name].astype(">f4").tobytes()

    def dense(name):
        return matrix(w[name + ".weight"].T, 16) + vector(name + ".bias")

    def norm(name):
        return vector(name + ".weight") + vector(name + ".bias")

    with open(path, "wb") as f:
        f.write(struct.pack(
            ">11i", MAGIC, VERSION, len(w["we.weight"]), c["e"], c["d"], c["h"], c["ff"], c["L"],
            len(w["pe.weight"]), len(w["ge.weight"]), len(w["fe.weight"]),
        ))
        f.write(matrix(w["we.weight"], 8))
        f.write(matrix(w["pe.weight"] + w["te.weight"][0], 16))
        f.write(matrix(w["ge.weight"], 16) + matrix(w["fe.weight"], 16) + norm("n"))
        for i in range(c["L"]):
            f.write(b"".join(dense(f"b.{i}.{n}") for n in "qkvo") + norm(f"b.{i}.n1"))
            f.write(dense(f"b.{i}.f1") + dense(f"b.{i}.f2") + norm(f"b.{i}.n2"))
        f.write(dense("head"))


if __name__ == "__main__":
    export(torch.load(sys.argv[1], weights_only=True), sys.argv[2])
