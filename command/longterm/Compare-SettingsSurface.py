"""Compare Android preferenceSurfaceFrames output with Qt Quick 6.10.2 software rendering."""
import gzip
import os
from pathlib import Path
import struct
import sys

os.environ["QT_QPA_PLATFORM"] = "offscreen"
os.environ["QT_QUICK_BACKEND"] = "software"
os.environ["QT_SCALE_FACTOR"] = "1"

import numpy as np
from PySide6.QtCore import QUrl, Qt
from PySide6.QtGui import QGuiApplication, QImage, QColor
from PySide6.QtQuick import QQuickView


def premultiplied(pixels):
    alpha = pixels >> 24
    result = alpha << 24
    for shift in (0, 8, 16):
        channel = (pixels >> shift) & 255
        result |= ((channel * alpha + 127) // 255) << shift
    return result


def compare(stream):
    app = QGuiApplication([])
    window = QQuickView()
    window.setColor(Qt.transparent)
    source = Path(__file__).resolve().parents[2] / "test/longterm/SettingsSurface.qml"
    window.setSource(QUrl.fromLocalFile(str(source)))
    root = window.rootObject()
    native_rgba = stream.peek(4)[:4] == b"ROW1"
    if native_rgba:
        stream.read(4)
    base, ink = struct.unpack(">II", stream.read(8))
    root.setProperty("color", QColor.fromRgba(base))
    root.setProperty("ink", QColor.fromRgba(ink))
    window.show()
    app.processEvents()
    for hz in (60, 90, 120):
        frames = hz // 2 + 1
        mismatched_parameters = 0
        changed_pixels = 0
        center_differences = 0
        premul_changes = 0
        equal_frames = 0
        for frame in range(frames):
            ms, radius, alpha = struct.unpack(">ifi", stream.read(12))
            assert ms == (frame * 1000 + hz // 2) // hz
            android = np.frombuffer(stream.read(128 * 64 * 4), dtype="<u4" if native_rgba else ">u4").reshape(64, 128)
            root.setProperty("elapsed", ms)
            app.processEvents()
            frame_format = QImage.Format_RGBA8888_Premultiplied if native_rgba else QImage.Format_ARGB32
            image = window.grabWindow().convertToFormat(frame_format)
            assert (image.width(), image.height()) == (128, 64)
            qt = np.frombuffer(image.bits(), dtype="<u4").reshape(64, 128)
            opacity = int(root.property("layerOpacity") * 255 + 0.5)
            reference = struct.pack(">fi", root.property("topLeftRadius"), opacity)
            mismatched_parameters += int(struct.pack(">fi", radius, alpha) != reference)
            differences = android != qt
            premul = (np.count_nonzero(differences) if native_rgba else
                      np.count_nonzero(premultiplied(android) != premultiplied(qt)))
            premul_changes += int(premul)
            equal_frames += int(not differences.any())
            if frame in (0, frames - 1):
                print(f"{ms} ms  raw {np.count_nonzero(differences)}  premultiplied {premul}")
            changed_pixels += int(np.count_nonzero(differences))
            center_differences += int(np.count_nonzero(differences[:, 30:98]))
        print(f"{hz} Hz  {frames} frames  parameter differences {mismatched_parameters}  "
              f"pixel differences {changed_pixels} / {frames * 128 * 64}  "
              f"center differences {center_differences}  premultiplied differences {premul_changes}  "
              f"identical frames {equal_frames}")
        if native_rgba:
            assert not mismatched_parameters and not changed_pixels, f"{hz} Hz row mismatch"
    assert not stream.read()
    window.close()


if __name__ == "__main__":
    path = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[2] / "test/longterm/rows-coverage.bin.gz"
    with (gzip.open if path.suffix == ".gz" else open)(path, "rb") as data:
        compare(data)
