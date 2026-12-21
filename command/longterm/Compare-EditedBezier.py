"""Compare the edited curve used for the Android hardware transition test with Qt."""
import csv
import sys
import struct
from PySide6.QtCore import QEasingCurve, QPointF

with open(sys.argv[1], encoding="utf-8-sig") as stream:
    samples = list(csv.reader(stream))
assert len(samples) == 6 * 1001
differences = 0
peak = 0
for index, row in enumerate(samples):
    i = index % 1001
    x1, y1, x2, y2, ms, value = map(float, row)
    if i == 0:
        curve = QEasingCurve(QEasingCurve.Type.BezierSpline)
        curve.addCubicBezierSegment(QPointF(x1, y1), QPointF(x2, y2), QPointF(1, 1))
        before = differences
    assert ms == i
    actual = struct.pack("<f", float(value))
    expected = struct.pack("<f", curve.valueForProgress(i / 1000))
    differences += int(actual != expected)
    if i == 1000:
        print((x1, y1, x2, y2), differences - before)
    peak = max(peak, abs(struct.unpack("<f", actual)[0] - struct.unpack("<f", expected)[0]))
print("different float32 values", differences, "of", len(samples), "peak", peak)
