"""Replay the Nyxuri segment background in Qt Quick against Android View samples."""
import gzip
import os
from pathlib import Path
import struct
import sys

os.environ.update(QT_QPA_PLATFORM="offscreen", QT_QUICK_BACKEND="software", QT_SCALE_FACTOR="1")
sys.path.insert(0, "D:/vibecoding/sdk/androiddesktop-qt")
import numpy as np
from PySide6.QtCore import QUrl
from PySide6.QtGui import QGuiApplication, QColor, QImage
from PySide6.QtQuick import QQuickView

app = QGuiApplication([])
folder = Path(__file__).resolve().parents[2] / "test/longterm"
source = QUrl.fromLocalFile(str(folder / "Segment185.qml"))


def premultiplied(image):
    pixels = image.astype(np.uint16)
    pixels[:, :, :3] = (pixels[:, :, :3] * pixels[:, :, 3:] + 127) // 255
    return pixels


capture = next((arg for arg in sys.argv[1:] if arg.endswith(".bin.gz")), "segments-coverage.bin.gz")
with gzip.open(folder / capture, "rb") as data:
    def read(fmt):
        return struct.unpack(fmt, data.read(struct.calcsize(fmt)))

    native_rgba = data.peek(4)[:4] == b"QSG1"
    if native_rgba:
        data.read(4)
    density, *colors = read(">fIIII")
    height = round(density * 40)
    size = 256 * height * 4
    for hz in (60, 90, 120):
        base, = read(">I")
        records = []
        for i in range(hz // 2 + 1):
            if i == hz // 10:
                selected, = read(">I")
            sample = read(">IIffII")
            assert sample[0] == (i * 1000 + hz // 2) // hz
            records.append((sample, data.read(size)))
        win = QQuickView()
        win.setColor(QColor.fromRgba(0))
        props = dict(zip(["inactive", "inactiveInk", "active", "activeInk"], map(QColor.fromRgba, colors)))
        props.update(density=density, height=height, initialWidth=base, finalWidth=selected)
        win.setInitialProperties(props)
        win.setSource(source)
        root = win.rootObject()
        win.show()
        app.processEvents()
        surface = root.childItems()[0]
        mismatches = np.zeros(5, dtype=int)
        equal = count = peak = interior = opaque = coverage = 0
        edge_distance = 0.0
        for (ms, width, scale, corner, fill, ink), pixels in records:
            root.setProperty("elapsed", ms)
            app.processEvents()
            if ms == 100:
                root.setProperty("released", True)
                app.processEvents()
            frame_format = QImage.Format_RGBA8888_Premultiplied if native_rgba else QImage.Format_ARGB32
            image = win.grabWindow().convertToFormat(frame_format)
            qt = np.frombuffer(image.constBits(), dtype=np.uint8).reshape(height, 256, 4)
            if native_rgba:
                android = np.frombuffer(pixels, dtype=np.uint8).reshape(qt.shape)
            else:
                raw = np.frombuffer(pixels, dtype=">u4").astype(np.uint32)
                android = raw.view(np.uint8).reshape(qt.shape)
            diff = np.abs(qt.astype(np.int16) - android)
            if ms in (0, 500):
                premul_changes = (np.count_nonzero(diff) if native_rgba else
                                  np.count_nonzero(premultiplied(qt) != premultiplied(android)))
                print(ms, "ms endpoint: different bytes, alpha pixels, premultiplied bytes",
                      np.count_nonzero(diff), np.count_nonzero(diff[:, :, 3]), premul_changes)
                if capture == "segments186.bin.gz":
                    assert premul_changes == 0
            solid = (qt[:, :, 3] == 255) & (android[:, :, 3] == 255)
            opaque += np.count_nonzero(diff[solid])
            coverage += np.count_nonzero(diff[:, :, 3])
            y, x = np.nonzero(diff.any(axis=2))
            if x.size:
                # Distance of changed pixel centers to the scaled rounded rectangle.
                radius = scale * corner
                dx = abs(x + .5 - width / 2) - scale * width / 2 + radius
                dy = abs(y + .5 - height / 2) - scale * height / 2 + radius
                distance = np.hypot(dx.clip(0), dy.clip(0)) + np.maximum(dx, dy).clip(max=0) - radius
                edge_distance = max(edge_distance, abs(distance).max())
            if "verbose" in sys.argv and hz == 60 and ms in (0, 100, 500):
                for name, image_data in [("Qt", qt), ("Android", android)]:
                    y, x = np.where(image_data[:, :, 3] != 0)
                    print(ms, name, "bounds, area, top row", x.min(), y.min(), x.max(), y.max(), len(x), np.count_nonzero(y == 0))
            equal += int(not diff.any())
            count += np.count_nonzero(diff)
            peak = max(peak, diff.max())
            interior += np.count_nonzero(diff[height // 2, width // 2])
            actual = (width, scale, corner, fill, ink)
            expected = (int(surface.width()), float(np.float32(surface.scale())),
                        float(np.float32(surface.property("topLeftRadius"))),
                        surface.property("color").rgba(), root.property("ink").rgba())
            mismatch = np.not_equal(actual, expected)
            if "verbose" in sys.argv and hz == 60 and (mismatch.any() or ms in (0, 100, 500)):
                print(ms, actual, expected)
            mismatches += mismatch
        print(hz, "Hz", len(records), "frames. Different width, scale, radius, fill, ink", mismatches)
        print("Pixel exact frames, bytes changed, bytes, peak, center bytes", equal, count, size * len(records), peak, interior)
        print("Different opaque bytes, different alpha pixels", opaque, coverage)
        print("Farthest changed pixel center from outline (px)", edge_distance)
        assert not mismatches.any() and not opaque and not interior
        if native_rgba:
            assert equal == len(records), f"{hz} Hz: {count} premultiplied RGBA bytes differ"
        win.close()
    assert not data.read(1)
