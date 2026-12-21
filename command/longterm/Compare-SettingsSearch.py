"""Compare the full NexusSearchBar background during hover, press and focus."""
import csv
import os
from pathlib import Path
import sys
os.environ.update(QT_QPA_PLATFORM="offscreen", QT_QUICK_BACKEND="software", QT_SCALE_FACTOR="1")
from PySide6.QtCore import Qt, QUrl
from PySide6.QtGui import QColor, QGuiApplication, QImage
from PIL import Image
import numpy as np
from PySide6.QtQuick import QQuickView

app = QGuiApplication([])


def premultiply(rgba):
    result = rgba.astype(int)
    result[:, :, :3] = (result[:, :, :3] * result[:, :, 3:4] + 127) // 255
    return result


window = QQuickView()
window.setColor(Qt.transparent)
source = Path(__file__).resolve().parents[2] / "test/longterm/SettingsSearchField.qml"
window.setSource(QUrl.fromLocalFile(str(source)))
bar = window.rootObject()
samples = list(csv.DictReader(open(sys.argv[1], encoding="utf-8-sig")))
assert len(samples) == 93
images = np.array(Image.open(Path(sys.argv[1]).with_suffix(".png")).convert("RGBA")).reshape(93, 56, 180, 4)
bar.setProperty("color", QColor.fromRgba(int(samples[0]["base"]) & 0xffffffff))
bar.setProperty("foreground", QColor.fromRgba(int(samples[0]["ink"]) & 0xffffffff))
window.show()
for index, stage in enumerate(("hover", "press", "focus")):
    mismatches = 0
    different_pixels = 0
    premultiplied_differences = 0
    identical = 0
    max_delta = 0
    peak = 0
    endpoints = []
    for i in range(31):
        row = samples[index * 31 + i]
        ms = i * 5
        assert row["stage"] == stage and int(row["ms"]) == ms
        bar.setProperty("elapsed", index * 150 + ms)
        app.processEvents()
        frame = window.grabWindow()
        assert (frame.width(), frame.height()) == (180, 56)
        qt = frame.pixel(90, 28)
        image = frame.convertToFormat(QImage.Format_RGBA8888)
        pixels = np.frombuffer(image.bits(), dtype=np.uint8).reshape(56, 180, 4)
        delta = abs(pixels.astype(int) - images[index * 31 + i])
        premultiplied_differences += int(np.count_nonzero(np.any(
            premultiply(pixels) != premultiply(images[index * 31 + i]), axis=2)))
        count = int(np.count_nonzero(delta.max(axis=2)))
        different_pixels += count
        identical += int(count == 0)
        max_delta = max(max_delta, int(delta.max()))
        android = int(row["pixel"]) & 0xffffffff
        mismatches += int(android != qt)
        peak = max(peak, *(abs((android >> shift & 255) - (qt >> shift & 255)) for shift in range(0, 32, 8)))
        if ms in (0, 150):
            endpoints.append((hex(android), hex(qt)))
    print(stage, "center differences", mismatches, "peak", peak, "pixels", different_pixels,
          "max channel delta", max_delta, "identical frames", identical,
          "premultiplied differences", premultiplied_differences, "endpoints", endpoints)
window.close()
