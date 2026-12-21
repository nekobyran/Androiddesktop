"""Compare the actual search overlay on Android with a controlled Qt Quick state layer."""
import os
import gzip
from pathlib import Path
import sys
import struct

os.environ.update(QT_QPA_PLATFORM="offscreen", QT_QUICK_BACKEND="software", QT_SCALE_FACTOR="1")
sys.path.insert(0, "D:/vibecoding/sdk/androiddesktop-qt")

import numpy as np
from PySide6.QtCore import QUrl
from PySide6.QtGui import QColor, QGuiApplication, QImage
from PySide6.QtQuick import QQuickView

app = QGuiApplication([])
evidence = Path(__file__).resolve().parents[2] / "test/longterm"
window = QQuickView()
window.setColor(QColor.fromRgba(0))
window.setSource(QUrl.fromLocalFile(str(evidence / "SearchHighlight.qml")))
root = window.rootObject()
with gzip.open(evidence / "reveal181.bin.gz", "rb") as file:
    base, primary = struct.unpack(">II", file.read(8))
    root.setProperty("color", QColor.fromRgba(base))
    root.setProperty("ink", QColor.fromRgba(primary))
    window.show()
    app.processEvents()
    for hz in (60, 90, 120):
        frames = equal = different = center = maximum = 0
        source_equal = source_bytes = peak = 0
        for i in range(hz * 13 // 10 + 1):
            ms, = struct.unpack(">I", file.read(4))
            assert ms == (i * 1000 + hz // 2) // hz
            root.setProperty("color", QColor.fromRgba(base))
            root.setProperty("elapsed", ms)
            app.processEvents()
            expected = min(ms, 200, 1300 - ms) / 200
            assert abs(root.childItems()[0].opacity() - expected) < 1e-7, ms
            image = window.grabWindow().convertToFormat(QImage.Format_ARGB32)
            qt = np.frombuffer(image.constBits(), dtype=np.uint8).reshape(112, 240, 4)
            argb = np.frombuffer(file.read(112 * 240 * 4), dtype=">u4")
            android = argb.astype(np.uint32).view(np.uint8).reshape(qt.shape)
            delta = np.abs(android.astype(np.int16) - qt)
            frames += 1
            equal += int(not delta.any())
            different += np.count_nonzero(delta)
            maximum = max(maximum, delta.max())
            center += np.count_nonzero(delta[4:-4, 32:-32])
            root.setProperty("color", QColor.fromRgba(0))
            app.processEvents()
            overlay = window.grabWindow().convertToFormat(QImage.Format_RGBA8888_Premultiplied)
            qt_source = np.frombuffer(overlay.constBits(), dtype=np.uint8)
            android_source = np.frombuffer(file.read(112 * 240 * 4), dtype=np.uint8)
            difference = np.abs(android_source.astype(np.int16) - qt_source)
            source_equal += int(not difference.any())
            source_bytes += np.count_nonzero(difference)
            peak = max(peak, difference.max())
        print(hz, "Hz transparent frames, exact, different bytes, peak", frames, source_equal, source_bytes, peak)
        print(hz, "Hz total, exact, different bytes, interior, maximum channel difference",
              frames, equal, different, center, maximum)
    assert not file.read(1)
