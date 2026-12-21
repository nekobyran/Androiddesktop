"""Compare Android navigation frames against the same Qt Quick capture and palette."""
import sys
from pathlib import Path
import numpy as np
from PIL import Image


def read_frames(stem):
    data = np.loadtxt(stem.with_suffix(".csv"), delimiter=",", skiprows=1)
    pixels = np.asarray(Image.open(stem.with_suffix(".png")).convert("RGB"), dtype=np.int16)
    assert pixels.shape == (len(data) * 136, 480, 3)
    return data, pixels.reshape(len(data), 136, 480, 3)


android, rendered = read_frames(Path(sys.argv[1]))
qt, reference = read_frames(Path(sys.argv[2]))
assert np.array_equal(android[:, :2], qt[:, :2])
for region, columns, dtype in [("corners", slice(2, 4), "<f4"), ("colors", slice(4, 6), "<i4")]:
    actual = android[:, columns].astype(dtype).tobytes()
    expected = qt[:, columns].astype(dtype).tobytes()
    print(region, "different bytes", sum(a != b for a, b in zip(actual, expected)), "of", len(expected))

delta = abs(rendered - reference)
changed = delta.max(axis=3) > 0
print("pixels", int(changed.sum()), "of", changed.size, "max", int(delta.max()))
print("interior", int(changed[:, :, 68:-68].sum()), "channels above 1", int((delta > 1).sum()))
for selected in (1, 0):
    group = changed[android[:, 0] == selected]
    print("selected", selected, "total", int(group.sum()), "initial", int(group[0].sum()), "final", int(group[-1].sum()))
