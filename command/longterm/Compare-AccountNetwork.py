"""Compare Android accountNetworkStatesAndMotion with the Nyxuri network state layer in Qt Quick."""
import os
from pathlib import Path
import struct
import sys

os.environ["QT_QPA_PLATFORM"] = "offscreen"
os.environ["QT_QUICK_BACKEND"] = "software"
os.environ["QT_SCALE_FACTOR"] = "1"
sys.path.insert(0, "D:/vibecoding/sdk/androiddesktop-qt")

import numpy as np
from PySide6.QtCore import QUrl
from PySide6.QtGui import QGuiApplication, QImage, QColor
from PySide6.QtQuick import QQuickView

app = QGuiApplication([])
window = QQuickView()
evidence = Path(__file__).resolve().parents[2] / "test/longterm"
window.setSource(QUrl.fromLocalFile(str(evidence / "AccountNetwork.qml")))
root = window.rootObject()
with (evidence / "account178.bin").open("rb") as file:
    width, height, base, ink = struct.unpack(">IIII", file.read(16))
    root.setWidth(width)
    root.setHeight(height)
    root.setProperty("color", QColor.fromRgba(base))
    root.setProperty("ink", QColor.fromRgba(ink))
    window.resize(width, height)
    window.show()
    app.processEvents()
    print(width, height, hex(base), hex(ink))
    for hz in (60, 90, 120):
        frames = opacity_errors = interior = differences = maximum = 0
        for phase in range(3):
            for i in range((hz * 150 + 999) // 1000 + 1):
                time, opacity = struct.unpack(">id", file.read(12))
                assert time == min(150, (i * 1000 + hz // 2) // hz)
                pixels = np.frombuffer(file.read(width * height * 4), dtype=">u4")
                android = pixels.astype(np.uint32).view(np.uint8).reshape(height, width, 4)
                root.setProperty("elapsed", phase * 150 + time)
                app.processEvents()
                image = window.grabWindow().convertToFormat(QImage.Format_ARGB32)
                qt = np.frombuffer(image.constBits(), dtype=np.uint8).reshape(height, width, 4)
                delta = np.abs(android.astype(np.int16) - qt)
                frames += 1
                if struct.pack(">d", opacity) != struct.pack(">d", root.property("layerOpacity")):
                    opacity_errors += 1
                    if opacity_errors == 1:
                        print("first opacity difference", hz, phase, time, opacity, root.property("layerOpacity"))
                interior += np.count_nonzero(delta[:, height // 2:-height // 2])
                differences += np.count_nonzero(delta)
                maximum = max(maximum, delta.max())
        print(hz, "Hz frames, opacity mismatches, interior bytes, total bytes different, max delta",
              frames, opacity_errors, interior, differences, maximum)
    assert not file.read(1)
