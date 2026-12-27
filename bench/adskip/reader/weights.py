"""Reads Google's BERT file, which has the format torch used before version 1.6.

torch's own safe loader (weights_only) does not know that format, and the unsafe one runs whatever code
a file contains. This one can build tensors and dictionaries and nothing else.
"""

import collections
import pickle
import struct

import numpy as np
import torch

MAGIC, PROTOCOL = 0x1950A86A20F9469CFC6C, 1001
Stored = collections.namedtuple("Stored", "key type")


def tensor(stored, offset, size, stride, *_):
    return stored, offset, tuple(size), tuple(stride)


class TensorsOnly(pickle.Unpickler):
    KNOWN = {
        ("collections", "OrderedDict"): collections.OrderedDict,
        ("torch._utils", "_rebuild_tensor"): tensor,
        ("torch._utils", "_rebuild_tensor_v2"): tensor,
        ("torch", "FloatStorage"): "<f4",
        ("torch", "LongStorage"): "<i8",
    }

    def find_class(self, module, name):
        if (module, name) not in self.KNOWN:
            raise pickle.UnpicklingError(f"refused {module}.{name}")
        return self.KNOWN[module, name]

    def persistent_load(self, saved):
        return Stored(saved[2], saved[1])


def read(path):
    with open(path, "rb") as f:
        if TensorsOnly(f).load() != MAGIC or TensorsOnly(f).load() != PROTOCOL:
            raise ValueError("not a torch file of the old format")
        TensorsOnly(f).load()  # about the machine that wrote it
        tensors, keys = TensorsOnly(f).load(), TensorsOnly(f).load()
        types = {t[0].key: t[0].type for t in tensors.values()}
        data = {}
        for key in keys:
            size = struct.unpack("<q", f.read(8))[0] * int(types[key][-1])
            data[key] = np.frombuffer(f.read(size), types[key])
    out = {}
    for name, (stored, offset, size, stride) in tensors.items():
        a = data[stored.key][offset:]
        steps = [s * a.itemsize for s in stride]
        out[name] = torch.from_numpy(np.lib.stride_tricks.as_strided(a, size, steps).copy())
    return out
