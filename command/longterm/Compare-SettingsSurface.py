"""Compare Android preferenceSurfaceFrames output with Qt Quick 6.10.2 software rendering."""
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


def compare(stream):
    app = QGuiApplication([])
    window = QQuickView()
    window.setColor(Qt.transparent)
    source = Path(__file__).resolve().parents[2] / "test/longterm/SettingsSurface.qml"
    window.setSource(QUrl.fromLocalFile(str(source)))
    root = window.rootObject()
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
        for frame in range(frames):
            ms, radius, alpha = struct.unpack(">ifi", stream.read(12))
            assert ms == (frame * 1000 + hz // 2) // hz
            android = np.frombuffer(stream.read(128 * 64 * 4), dtype=">u4").reshape(64, 128)
            root.setProperty("elapsed", ms)
            app.processEvents()
            image = window.grabWindow().convertToFormat(QImage.Format_ARGB32)
            assert (image.width(), image.height()) == (128, 64)
            qt = np.frombuffer(image.bits(), dtype="<u4").reshape(64, 128)
            opacity = int(root.property("layerOpacity") * 255 + 0.5)
            reference = struct.pack(">fi", root.property("topLeftRadius"), opacity)
            mismatched_parameters += int(struct.pack(">fi", radius, alpha) != reference)
            differences = android != qt
            changed_pixels += int(np.count_nonzero(differences))
            center_differences += int(np.count_nonzero(differences[:, 30:98]))
        print(f"{hz} Hz  {frames} frames  parameter differences {mismatched_parameters}  "
              f"pixel differences {changed_pixels} / {frames * 128 * 64}  "
              f"center differences {center_differences}")
    assert not stream.read()
    window.close()


if __name__ == "__main__":
    with open(sys.argv[1], "rb") as data:
        compare(data)