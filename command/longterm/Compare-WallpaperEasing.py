"""Compare Android wallpaper easing against Qt 6.10.2 using IEEE float32 samples."""
import csv
import struct
import sys
from PySide6.QtCore import QEasingCurve, QPointF

keys = ["linear", "quad", "cubic", "quart", "quint", "sine", "expo", "circ", "customBezier"]
curves = [QEasingCurve(getattr(QEasingCurve.Type, name)) for name in (
    "Linear", "InOutQuad", "InOutCubic", "InOutQuart", "InOutQuint", "InOutSine",
    "InOutExpo", "InOutCirc", "BezierSpline")]
curves[-1].addCubicBezierSegment(QPointF(.43, 1.19), QPointF(1, .4), QPointF(1, 1))
with open(sys.argv[1], encoding="utf-8-sig") as source:
    rows = csv.reader(source)
    for name, curve in zip(keys, curves):
        mismatches = 0
        max_delta = 0
        for step in range(1001):
            key, ms, value = next(rows)
            assert (key, int(ms)) == (name, step)
            actual = struct.pack("<f", float(value))
            expected = struct.pack("<f", curve.valueForProgress(step / 1000))
            mismatches += int(actual != expected)
            max_delta = max(max_delta, abs(struct.unpack("<f", actual)[0] - struct.unpack("<f", expected)[0]))
        print(name, "sample differences", mismatches, "peak", max_delta)
    assert next(rows, None) is None